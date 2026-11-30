package app.looplab.codec

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.ParcelFileDescriptor
import android.view.Surface
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max

interface FrameSink : AutoCloseable {
    /** Takes the source's current frame, which starts at [ptsUs]. */
    fun write(source: FrameSource, ptsUs: Long)

    /** Ends the output; the last frame lasts until [endUs]. */
    fun finish(endUs: Long)
}

/** GIF and WebP output through the native encoders. */
class NativeSink(private val handle: Long, private val width: Int, private val height: Int) : FrameSink {
    init {
        if (handle == 0L) throw IOException("인코더를 열 수 없습니다")
    }

    override fun write(source: FrameSource, ptsUs: Long) {
        if (!Native.encoderAdd(handle, source.read(), width, height, ptsUs / 1000)) throw IOException("프레임을 인코딩하지 못했습니다")
    }

    override fun finish(endUs: Long) {
        if (!Native.encoderFinish(handle, endUs / 1000)) throw IOException("출력 파일을 쓰지 못했습니다")
    }

    override fun close() = Native.encoderClose(handle)
}

/** Copies an AAC track from the source file into the muxer, shifted to the selected part. */
class AudioCopier(private val file: ParcelFileDescriptor, private val startUs: Long, private val endUs: Long) : AutoCloseable {
    private val extractor = MediaExtractor()
    private val info = MediaCodec.BufferInfo()
    private var buffer: ByteBuffer? = null
    private var muxerTrack = -1
    var format: MediaFormat? = null
        private set

    init {
        runCatching {
            extractor.setDataSource(file.fileDescriptor)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC) {
                    extractor.selectTrack(i)
                    extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    val size = if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
                    buffer = ByteBuffer.allocateDirect(max(size, 256 * 1024))
                    format = f
                    break
                }
            }
        }
    }

    fun addTo(muxer: MediaMuxer) {
        format?.let { muxerTrack = muxer.addTrack(it) }
    }

    fun pump(muxer: MediaMuxer, untilUs: Long) {
        val data = buffer ?: return
        if (muxerTrack < 0) return
        while (true) {
            val time = extractor.sampleTime
            if (time < 0 || time >= endUs || time - startUs > untilUs) return
            val size = extractor.readSampleData(data, 0)
            if (size < 0) return
            if (time >= startUs) {
                val key = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                info.set(0, size, time - startUs, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(muxerTrack, data, info)
            }
            extractor.advance()
        }
    }

    override fun close() {
        runCatching { extractor.release() }
        runCatching { file.close() }
    }
}

/** H.264 in MP4 through the platform encoder, fed from GL. */
class Mp4Sink(
    private val egl: Egl,
    path: String,
    private val width: Int,
    private val height: Int,
    bitrate: Int,
    frameRate: Int,
    private val background: Int,
    private val audio: AudioCopier?,
) : FrameSink {
    private val codec: MediaCodec
    private val inputSurface: Surface
    private val window: EGLSurface
    private val muxer = MediaMuxer(path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var videoTrack = -1
    private var muxing = false
    private var texture = 0
    private var textureAllocated = false
    private var blitter: Blitter? = null
    private var lastPtsUs = -1L
    private var redraw: (() -> Unit)? = null

    /** Name of the encoder in use, for the result summary. */
    val encoderName: String

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate.coerceIn(1, 120))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        // Hardware encoders first; the platform's software encoder is the fallback when a
        // hardware one refuses the size or fails to start.
        var started: Triple<MediaCodec, Surface, String>? = null
        var failure: Exception? = null
        for (name in encoderNames(width, height)) {
            var candidate: MediaCodec? = null
            try {
                candidate = MediaCodec.createByCodecName(name)
                candidate.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = candidate.createInputSurface()
                candidate.start()
                started = Triple(candidate, surface, name)
                break
            } catch (e: Exception) {
                failure = e
                runCatching { candidate?.release() }
            }
        }
        if (started == null) {
            muxer.release()
            throw IOException("이 크기(${width}×$height)를 인코딩할 수 있는 H.264 인코더가 없습니다", failure)
        }
        codec = started.first
        inputSurface = started.second
        encoderName = started.third
        window = egl.window(inputSurface)
    }

    override fun write(source: FrameSource, ptsUs: Long) {
        drain(false)
        egl.makeCurrent(window)
        val draw: () -> Unit
        if (source is VideoSource) {
            draw = { source.draw(1f) }
        } else {
            upload(source.read())
            draw = {
                GLES20.glViewport(0, 0, width, height)
                // The buffer is top-down while GL is bottom-up, hence the flip.
                blitter!!.draw(texture, IDENTITY, -1f, background)
            }
        }
        draw()
        egl.swap(window, ptsUs * 1000)
        redraw = draw
        lastPtsUs = ptsUs
    }

    private fun upload(frame: ByteBuffer) {
        if (blitter == null) {
            blitter = Blitter(external = false)
            texture = newTexture(GLES20.GL_TEXTURE_2D)
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        frame.position(0)
        if (!textureAllocated) {
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, frame,
            )
            textureAllocated = true
        } else {
            GLES20.glTexSubImage2D(
                GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, frame,
            )
        }
    }

    private fun drain(untilEnd: Boolean) {
        var idleRounds = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (untilEnd) 10_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!untilEnd) return
                    if (++idleRounds > 500) throw IOException("영상 인코더가 응답하지 않습니다")
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(!muxing) { "인코더 출력 형식이 도중에 바뀌었습니다" }
                    videoTrack = muxer.addTrack(codec.outputFormat)
                    audio?.addTo(muxer)
                    muxer.start()
                    muxing = true
                }
                index >= 0 -> {
                    idleRounds = 0
                    val data = codec.getOutputBuffer(index)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxing) {
                        muxer.writeSampleData(videoTrack, data, info)
                        audio?.pump(muxer, info.presentationTimeUs)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    override fun finish(endUs: Long) {
        // An MP4 gives its last sample the same length as the one before it. When the last
        // frame should stay up longer (a slow GIF), it is drawn twice more just before the end
        // so the total length comes out right.
        val draw = redraw
        if (draw != null && endUs - lastPtsUs >= 100_000) {
            for (pts in longArrayOf(endUs - 66_000, endUs - 33_000)) {
                if (pts <= lastPtsUs) continue
                drain(false)
                egl.makeCurrent(window)
                draw()
                egl.swap(window, pts * 1000)
                lastPtsUs = pts
            }
        }
        codec.signalEndOfInputStream()
        drain(true)
        if (!muxing) throw IOException("인코더가 프레임을 만들지 못했습니다")
        audio?.pump(muxer, endUs)
        muxer.stop()
        muxing = false
    }

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { egl.destroy(window) }
        runCatching { inputSurface.release() }
        runCatching { muxer.release() }
    }

    companion object {
        private fun encoderNames(width: Int, height: Int): List<String> =
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
                .filter {
                    runCatching {
                        it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities?.isSizeSupported(width, height) == true
                    }.getOrDefault(false)
                }
                .sortedBy { if (it.isHardwareAccelerated) 0 else 1 }
                .map { it.name }

        /**
         * The nearest size some encoder accepts: even, and doubled while it is too small for
         * every encoder (tiny stickers and emoji).
         */
        fun fitSize(width: Int, height: Int): Pair<Int, Int> {
            var w = max(2, width and 1.inv())
            var h = max(2, height and 1.inv())
            repeat(4) {
                if (encoderNames(w, h).isNotEmpty()) return w to h
                w *= 2
                h *= 2
            }
            return w to h
        }
    }
}
