package app.looplab.codec

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.view.Surface
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/** A stream of frames from the selected part of an animation or video. */
interface FrameSource : AutoCloseable {
    /** Size as displayed, before scaling. */
    val width: Int
    val height: Int

    /** Length of the selected part. */
    val durationUs: Long
    val frameRate: Float

    fun start(outWidth: Int, outHeight: Int)

    /**
     * Moves to the next frame that starts at or after [minPtsUs] and returns its start time, or
     * -1 at the end. Times count from the start of the selected part.
     */
    fun advance(minPtsUs: Long): Long

    /** The current frame as top-down RGBA at the output size. Valid until the next [advance]. */
    fun read(): ByteBuffer
}

class AnimSource(path: String, webp: Boolean, private val startUs: Long, endUs: Long) : FrameSource {
    private val handle = Native.decoderOpen(path, webp)
    private val endUs: Long
    private var positionUs = 0L
    private var outWidth = 0
    private var outHeight = 0
    private lateinit var frame: ByteBuffer

    override val width: Int
    override val height: Int
    override val durationUs: Long
    override val frameRate: Float

    init {
        if (handle == 0L) throw IOException("파일을 읽을 수 없습니다. 손상되었거나 지원하지 않는 형식입니다")
        val info = Native.decoderInfo(handle)
        width = info[0].toInt()
        height = info[1].toInt()
        val totalUs = info[3] * 1000
        this.endUs = min(endUs, totalUs)
        durationUs = max(0, this.endUs - startUs)
        frameRate = if (totalUs > 0) info[2] * 1_000_000f / totalUs else 10f
    }

    override fun start(outWidth: Int, outHeight: Int) {
        this.outWidth = outWidth
        this.outHeight = outHeight
        frame = ByteBuffer.allocateDirect(outWidth * outHeight * 4)
    }

    override fun advance(minPtsUs: Long): Long {
        while (true) {
            val duration = Native.decoderNext(handle)
            if (duration == -1) return -1
            if (duration < 0) throw IOException("프레임을 디코딩하지 못했습니다")
            val pts = positionUs
            positionUs += duration * 1000L
            if (pts >= endUs) return -1
            // A frame that is still showing when the selection starts becomes its first frame.
            if (positionUs <= startUs) continue
            val relative = max(0, pts - startUs)
            if (relative >= minPtsUs) return relative
        }
    }

    override fun read(): ByteBuffer {
        if (!Native.decoderRead(handle, frame, outWidth, outHeight)) throw IOException("프레임을 읽지 못했습니다")
        return frame
    }

    override fun close() = Native.decoderClose(handle)
}

/**
 * Decodes video onto a GL texture. Frames stay on the GPU until [read] is called, so a video
 * to video conversion never copies pixels through memory.
 */
class VideoSource(
    private val egl: Egl,
    private val file: ParcelFileDescriptor,
    private val startUs: Long,
    endUs: Long,
) : FrameSource {
    private val extractor = MediaExtractor()
    private val format: MediaFormat
    private val endUs: Long
    private var codec: MediaCodec? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var callbackThread: HandlerThread? = null
    private var pbuffer: EGLSurface? = null

    private var oesTexture = 0
    private var mipTexture = 0
    private var mipFramebuffer = 0
    private var mipWidth = 0
    private var mipHeight = 0
    private lateinit var oesBlitter: Blitter
    private lateinit var plainBlitter: Blitter
    private val matrix = FloatArray(16)

    private var outWidth = 0
    private var outHeight = 0
    private lateinit var frame: ByteBuffer
    private val pboIds = IntArray(2)
    private var pboEnabled = false
    private var pboIndex = 0
    private val bufferInfo = MediaCodec.BufferInfo()
    private var inputDone = false
    private var done = false

    private val frameLock = Object()
    private var frameAvailable = false

    override val width: Int
    override val height: Int
    override val durationUs: Long
    override val frameRate: Float

    init {
        try {
            extractor.setDataSource(file.fileDescriptor)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IOException("영상 트랙이 없습니다")
            extractor.selectTrack(track)
            format = extractor.getTrackFormat(track)
            val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
            val w = format.getInteger(MediaFormat.KEY_WIDTH)
            val h = format.getInteger(MediaFormat.KEY_HEIGHT)
            val sideways = rotation == 90 || rotation == 270
            width = if (sideways) h else w
            height = if (sideways) w else h
            val totalUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else Long.MAX_VALUE
            this.endUs = min(endUs, totalUs)
            durationUs = if (this.endUs == Long.MAX_VALUE) 0 else max(0, this.endUs - startUs)
            frameRate = (format.getNumber(MediaFormat.KEY_FRAME_RATE)?.toFloat() ?: 30f).coerceIn(1f, 240f)
        } catch (e: Exception) {
            extractor.release()
            file.close()
            throw e
        }
    }

    override fun start(outWidth: Int, outHeight: Int) {
        this.outWidth = outWidth
        this.outHeight = outHeight
        frame = ByteBuffer.allocateDirect(outWidth * outHeight * 4).order(ByteOrder.nativeOrder())

        val buffer = egl.pbuffer(outWidth, outHeight)
        pbuffer = buffer
        egl.makeCurrent(buffer)
        oesBlitter = Blitter(external = true)
        plainBlitter = Blitter(external = false)
        oesTexture = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        initPbos(frame.capacity())

        // A plain bilinear sample skips most source pixels once the picture shrinks a lot. For
        // those cases the frame goes through a mipmapped texture first.
        if (width > outWidth * 3 / 2) {
            mipWidth = min(width, outWidth * 4)
            mipHeight = min(height, outHeight * 4)
            mipTexture = newTexture(GLES20.GL_TEXTURE_2D, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, mipWidth, mipHeight, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            val id = IntArray(1)
            GLES20.glGenFramebuffers(1, id, 0)
            mipFramebuffer = id[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, mipFramebuffer)
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, mipTexture, 0,
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }

        val thread = HandlerThread("frame-callback").also { it.start() }
        callbackThread = thread
        val texture = SurfaceTexture(oesTexture)
        texture.setDefaultBufferSize(width, height)
        texture.setOnFrameAvailableListener({
            synchronized(frameLock) {
                frameAvailable = true
                frameLock.notifyAll()
            }
        }, Handler(thread.looper))
        surfaceTexture = texture
        surface = Surface(texture)

        // Ask for HDR video to be tone-mapped down, since every output here is 8-bit. Only HDR
        // streams get the request: some hardware decoders fail outright when an ordinary
        // stream carries it.
        val transfer = if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) format.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else 0
        val hdr = transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG
        if (hdr && Build.VERSION.SDK_INT >= 31) {
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val decoder = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            // Dolby Vision streams that carry an HEVC base layer play on a plain HEVC decoder.
            if (mime != MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION) throw IOException("이 기기에서 재생할 수 없는 영상 코덱입니다 ($mime)")
            format.setString(MediaFormat.KEY_MIME, MediaFormat.MIMETYPE_VIDEO_HEVC)
            MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
        }
        codec = decoder
        decoder.configure(format, surface, null, 0)
        decoder.start()
        extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    }

    override fun advance(minPtsUs: Long): Long {
        if (done) return -1
        val decoder = codec!!
        var idleRounds = 0
        while (true) {
            if (!inputDone) {
                val index = decoder.dequeueInputBuffer(5_000)
                if (index >= 0) {
                    val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                    val time = extractor.sampleTime
                    // Reordered frames from before the end can follow one from after it, so
                    // feeding continues a second past the end.
                    if (size < 0 || (endUs != Long.MAX_VALUE && time > endUs + 1_000_000)) {
                        decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(index, 0, size, time, 0)
                        extractor.advance()
                    }
                }
            }
            val index = decoder.dequeueOutputBuffer(bufferInfo, 5_000)
            if (index < 0) {
                if (inputDone && ++idleRounds > 1_000) throw IOException("영상 디코더가 응답하지 않습니다")
                continue
            }
            idleRounds = 0
            val pts = bufferInfo.presentationTimeUs
            val last = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            val hasFrame = bufferInfo.size > 0
            if (hasFrame && pts >= endUs) {
                decoder.releaseOutputBuffer(index, false)
                done = true
                return -1
            }
            val render = hasFrame && pts >= startUs && pts - startUs >= minPtsUs
            decoder.releaseOutputBuffer(index, render)
            if (render) {
                awaitFrame()
                egl.makeCurrent(pbuffer!!)
                surfaceTexture!!.updateTexImage()
                surfaceTexture!!.getTransformMatrix(matrix)
                done = last
                return pts - startUs
            }
            if (last) {
                done = true
                return -1
            }
        }
    }

    private fun awaitFrame() {
        synchronized(frameLock) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!frameAvailable) {
                val leftMs = (deadline - System.nanoTime()) / 1_000_000
                if (leftMs <= 0) throw IOException("영상 프레임을 받지 못했습니다")
                frameLock.wait(leftMs)
            }
            frameAvailable = false
        }
    }

    /** Draws the current frame onto whichever surface is current, at the output size. */
    fun draw(flip: Float) {
        if (mipFramebuffer != 0) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, mipFramebuffer)
            GLES20.glViewport(0, 0, mipWidth, mipHeight)
            oesBlitter.draw(oesTexture, matrix, 1f)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mipTexture)
            GLES30.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            GLES20.glViewport(0, 0, outWidth, outHeight)
            plainBlitter.draw(mipTexture, IDENTITY, flip)
        } else {
            GLES20.glViewport(0, 0, outWidth, outHeight)
            oesBlitter.draw(oesTexture, matrix, flip)
        }
    }

    override fun read(): ByteBuffer {
        egl.makeCurrent(pbuffer!!)
        draw(-1f)
        if (pboEnabled && readWithPbo()) return frame
        return readSync()
    }

    private fun initPbos(frameBytes: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || frameBytes <= 0) return
        while (GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* drain */ }
        GLES30.glGenBuffers(pboIds.size, pboIds, 0)
        if (GLES20.glGetError() != GLES20.GL_NO_ERROR || pboIds.any { it == 0 }) {
            releasePbos()
            return
        }
        for (pbo in pboIds) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo)
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, frameBytes, null, GLES30.GL_STREAM_READ)
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                releasePbos()
                return
            }
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        pboIndex = 0
        pboEnabled = true
    }

    private fun readWithPbo(): Boolean {
        val frameBytes = frame.capacity()
        val pbo = pboIds[pboIndex]
        pboIndex = (pboIndex + 1) and 1

        var sync = 0L
        var mapped = false
        try {
            while (GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* drain */ }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo)
            GLES30.glReadPixels(0, 0, outWidth, outHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, 0)
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                releasePbos()
                return false
            }

            sync = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            if (sync == 0L) {
                releasePbos()
                return false
            }
            GLES20.glFlush()

            val waitStatus = GLES30.glClientWaitSync(
                sync,
                GLES30.GL_SYNC_FLUSH_COMMANDS_BIT,
                PBO_SYNC_TIMEOUT_NS,
            )
            GLES30.glDeleteSync(sync)
            sync = 0L
            if (waitStatus != GLES30.GL_ALREADY_SIGNALED && waitStatus != GLES30.GL_CONDITION_SATISFIED) {
                releasePbos()
                return false
            }

            val buffer = GLES30.glMapBufferRange(
                GLES30.GL_PIXEL_PACK_BUFFER,
                0,
                frameBytes,
                GLES30.GL_MAP_READ_BIT,
            ) as? ByteBuffer
            if (buffer == null || buffer.remaining() < frameBytes) {
                if (buffer != null) {
                    GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                }
                releasePbos()
                return false
            }
            mapped = true
            frame.clear()
            buffer.position(0)
            buffer.limit(frameBytes)
            frame.put(buffer)
            frame.position(0)

            val unmapped = GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
            mapped = false
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            if (!unmapped) {
                releasePbos()
                return false
            }
            return true
        } finally {
            if (sync != 0L) GLES30.glDeleteSync(sync)
            if (mapped) GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        }
    }

    private fun readSync(): ByteBuffer {
        frame.clear()
        GLES20.glReadPixels(0, 0, outWidth, outHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, frame)
        frame.position(0)
        return frame
    }

    private fun releasePbos() {
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        if (pboIds.any { it != 0 }) {
            GLES30.glDeleteBuffers(pboIds.size, pboIds, 0)
            pboIds.fill(0)
        }
        pboEnabled = false
        pboIndex = 0
    }

    override fun close() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { surface?.release() }
        runCatching { surfaceTexture?.release() }
        callbackThread?.quitSafely()
        pbuffer?.let {
            runCatching {
                egl.makeCurrent(it)
                releasePbos()
            }
            egl.destroy(it)
        }
        runCatching { extractor.release() }
        runCatching { file.close() }
    }

    private companion object {
        private const val PBO_SYNC_TIMEOUT_NS = 5_000_000_000L
    }
}
