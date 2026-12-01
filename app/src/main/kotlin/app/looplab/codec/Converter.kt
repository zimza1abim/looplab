package app.looplab.codec

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class Format(val label: String, val extension: String, val mime: String) {
    GIF("GIF", "gif", "image/gif"),
    WEBP("WebP", "webp", "image/webp"),
    MP4("MP4", "mp4", "video/mp4"),
}

enum class Quality(val label: String) { LOW("낮음"), MEDIUM("보통"), HIGH("높음") }

/** What was picked. [kind] MP4 stands for any video the device can decode. */
data class MediaInfo(
    val uri: Uri,
    val kind: Format,
    val width: Int,
    val height: Int,
    val durationUs: Long,
    val frameRate: Float,
    val hasAudio: Boolean,
    val sizeBytes: Long,
    /** Private copy of the input; always set for GIF and WebP, which are decoded from a file. */
    val localPath: String?,
    /** Three colours taken from the first frame, used to tint the screen around the preview. */
    val ambient: List<Int> = emptyList(),
    /** File name as the source app gave it, without the extension; empty when unknown. */
    val displayName: String = "",
)

data class Options(
    val target: Format,
    /** Longest side in pixels, 0 to keep the source size. */
    val maxSide: Int = 0,
    /** Frames per second, 0 to keep every source frame. */
    val fps: Int = 0,
    val quality: Quality = Quality.MEDIUM,
    val startUs: Long = 0,
    val endUs: Long = Long.MAX_VALUE,
    /** Size limit for the output file, 0 for none. */
    val targetBytes: Long = 0,
    val gifski: Boolean = false,
    val keepAudio: Boolean = true,
    /** Playback speed; 2 plays twice as fast. Sound is dropped at any speed other than 1. */
    val speed: Float = 1f,
    /** RGB that transparent areas are blended onto when the output cannot be transparent. */
    val background: Int = 0xFFFFFF,
)

data class ConvertResult(
    val file: File,
    val format: Format,
    val width: Int,
    val height: Int,
    val bytes: Long,
    /** Playing time of the output. */
    val durationUs: Long,
    val elapsedMs: Long,
    val attempts: Int,
    /** True when a size limit was set and even the smallest attempt stayed above it. */
    val overLimit: Boolean,
    val detail: String,
)

class Cancelled : Exception()

/** The picked file is a single still picture; its size helps find the animation it came from. */
class StillImage(message: String, val width: Int, val height: Int) : IOException(message)

class Converter(private val context: Context) {
    private val inputDir = File(context.cacheDir, "in")
    private val outputDir = File(context.cacheDir, "out")

    private val fetcher = Fetcher(File(context.cacheDir, "download"))

    /** Downloads the animation or video behind a link and identifies it like a picked file. */
    fun probeLink(link: String, hint: Pair<Int, Int>?, slot: String, progress: (Float?) -> Unit, cancelled: () -> Boolean): MediaInfo =
        probe(Uri.fromFile(fetcher.fetch(link, hint, progress, cancelled)), slot).copy(displayName = "")

    /** Identifies the picked file and reads its size, length and frame rate. */
    fun probe(uri: Uri, slot: String = "input"): MediaInfo = probeFile(uri, slot).copy(displayName = queryName(uri))

    private fun probeFile(uri: Uri, slot: String): MediaInfo {
        val resolver = context.contentResolver
        val head = ByteArray(12)
        val read = resolver.openInputStream(uri)?.use { input ->
            var n = 0
            while (n < head.size) {
                val r = input.read(head, n, head.size - n)
                if (r < 0) break
                n += r
            }
            n
        } ?: throw IOException("파일을 열 수 없습니다")
        val isGif = read >= 6 && String(head, 0, 4, Charsets.ISO_8859_1) == "GIF8"
        val isWebp = read >= 12 && String(head, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
            String(head, 8, 4, Charsets.ISO_8859_1) == "WEBP"

        if (isGif || isWebp) {
            val local = copyToCache(uri, slot, if (isGif) "gif" else "webp")
            val handle = Native.decoderOpen(local.path, isWebp)
            if (handle == 0L) {
                val size = local.inputStream().use { input -> ByteArray(32).also { input.read(it) } }.let(::pictureSize)
                if (size != null && size.first.toLong() * size.second > MAX_PIXELS) {
                    throw IOException("이미지가 너무 큽니다 (${size.first}×${size.second}). 3,600만 화소까지 열 수 있습니다")
                }
                throw IOException("${if (isGif) "GIF" else "WebP"} 파일이 손상되어 열 수 없습니다")
            }
            val info = Native.decoderInfo(handle)
            val small = ByteBuffer.allocateDirect(AMBIENT_SIDE * AMBIENT_SIDE * 4)
            val ambient = if (Native.decoderNext(handle) > 0 && Native.decoderRead(handle, small, AMBIENT_SIDE, AMBIENT_SIDE)) {
                ambientColors(IntArray(AMBIENT_SIDE * AMBIENT_SIDE) { i ->
                    Color.argb(small.get(i * 4 + 3).toInt() and 255, small.get(i * 4).toInt() and 255, small.get(i * 4 + 1).toInt() and 255, small.get(i * 4 + 2).toInt() and 255)
                })
            } else {
                emptyList()
            }
            Native.decoderClose(handle)
            return MediaInfo(
                uri, if (isGif) Format.GIF else Format.WEBP, info[0].toInt(), info[1].toInt(), info[3] * 1000,
                if (info[3] > 0) info[2] * 1000f / info[3] else 10f, false, local.length(), local.path, ambient,
            )
        }

        val isJpeg = read >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()
        val isPng = read >= 4 && head[0] == 0x89.toByte() && String(head, 1, 3, Charsets.ISO_8859_1) == "PNG"
        if (isJpeg || isPng) {
            // Chromium-based browsers turn an animation into a still picture when it is shared
            // as an image, so say what to do instead of only refusing.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
            throw StillImage(
                "정지 이미지(${if (isJpeg) "JPEG" else "PNG"})라서 변환할 수 없습니다. 브라우저의 '이미지 공유'는 움짤을 정지 이미지로 바꿔 보냅니다. " +
                    "'이미지 공유'나 링크 복사로 다시 보내거나, '이미지 다운로드'로 받은 뒤 '파일에서 선택'으로 열어 주세요.",
                max(0, bounds.outWidth), max(0, bounds.outHeight),
            )
        }

        // Anything else is tried as video, first straight from the provider and then from a
        // private copy, because some providers hand out streams that cannot seek.
        runCatching { probeVideo { resolver.openFileDescriptor(uri, "r")!! } }.getOrNull()?.let {
            return it.copy(uri = uri, sizeBytes = querySize(uri), ambient = videoAmbient { resolver.openFileDescriptor(uri, "r")!! })
        }
        val local = copyToCache(uri, slot, "video")
        val probed = runCatching { probeVideo { ParcelFileDescriptor.open(local, ParcelFileDescriptor.MODE_READ_ONLY) } }
            .getOrElse { throw IOException("지원하지 않는 형식입니다. GIF, WebP, 동영상만 변환할 수 있습니다") }
        return probed.copy(
            uri = uri, sizeBytes = local.length(), localPath = local.path,
            ambient = videoAmbient { ParcelFileDescriptor.open(local, ParcelFileDescriptor.MODE_READ_ONLY) },
        )
    }

    private fun videoAmbient(open: () -> ParcelFileDescriptor): List<Int> = runCatching {
        MediaMetadataRetriever().use { retriever ->
            open().use { retriever.setDataSource(it.fileDescriptor) }
            val frame = retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, AMBIENT_SIDE, AMBIENT_SIDE)!!
            val pixels = IntArray(frame.width * frame.height)
            frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
            ambientColors(pixels)
        }
    }.getOrDefault(emptyList())

    private fun probeVideo(open: () -> ParcelFileDescriptor): MediaInfo {
        val extractor = MediaExtractor()
        try {
            open().use { extractor.setDataSource(it.fileDescriptor) }
            var video: MediaFormat? = null
            var hasAudio = false
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && video == null) video = f
                if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) hasAudio = true
            }
            val f = video ?: throw IOException("영상 트랙이 없습니다")
            val rotation = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0
            val sideways = rotation == 90 || rotation == 270
            val w = f.getInteger(MediaFormat.KEY_WIDTH)
            val h = f.getInteger(MediaFormat.KEY_HEIGHT)
            return MediaInfo(
                Uri.EMPTY, Format.MP4, if (sideways) h else w, if (sideways) w else h,
                if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0,
                (f.getNumber(MediaFormat.KEY_FRAME_RATE)?.toFloat() ?: 30f).coerceIn(1f, 240f), hasAudio, 0, null,
            )
        } finally {
            extractor.release()
        }
    }

    /** Removes the private copies of earlier inputs. Call before opening a new set of files. */
    fun clearInputs() {
        inputDir.deleteRecursively()
    }

    /** Removes earlier outputs. Call before a new conversion or set of conversions. */
    fun clearOutputs() {
        outputDir.deleteRecursively()
    }

    private fun copyToCache(uri: Uri, slot: String, extension: String): File {
        inputDir.mkdirs()
        val file = File(inputDir, "$slot.$extension")
        context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { input.copyTo(it) }
        } ?: throw IOException("파일을 열 수 없습니다")
        return file
    }

    private fun queryName(uri: Uri): String = runCatching {
        if (uri.scheme == "file") return@runCatching uri.lastPathSegment.orEmpty()
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else ""
        } ?: ""
    }.getOrDefault("").substringBeforeLast('.').trim()

    private fun querySize(uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
        } ?: 0L
    }.getOrDefault(0L)

    private fun openInput(info: MediaInfo): ParcelFileDescriptor =
        if (info.localPath != null) {
            ParcelFileDescriptor.open(File(info.localPath), ParcelFileDescriptor.MODE_READ_ONLY)
        } else {
            context.contentResolver.openFileDescriptor(info.uri, "r") ?: throw IOException("파일을 열 수 없습니다")
        }

    /**
     * Converts on the calling thread. [progress] gets the fraction done and the attempt number;
     * more than one attempt happens only when a size limit is set.
     */
    fun convert(
        info: MediaInfo,
        options: Options,
        name: String,
        progress: (Float, Int) -> Unit,
        cancelled: () -> Boolean,
    ): ConvertResult {
        val started = SystemClock.elapsedRealtime()
        outputDir.mkdirs()
        val out = File(outputDir, "$name.${options.target.extension}")
        val startUs = options.startUs
        val endUs = if (info.durationUs > 0) min(options.endUs, info.durationUs) else options.endUs
        val seconds = if (info.durationUs > 0) max(0.05, (endUs - startUs) / 1e6 / options.speed) else 0.0
        var attempts = 1
        var run: Run
        var maxProgress = 0f
        fun reportMonotonic(fraction: Float, attempt: Int) {
            val next = max(maxProgress, fraction.coerceIn(0f, 1f))
            maxProgress = next
            progress(next, attempt)
        }

        if (cancelled()) throw Cancelled()
        val egl = Egl()
        try {
            if (options.targetBytes <= 0 || seconds <= 0.0) {
                if (cancelled()) throw Cancelled()
                run = runOnce(egl, info, options, 1f, 0, startUs, endUs, out, { reportMonotonic(it, 1) }, cancelled)
            } else if (options.target == Format.MP4) {
                // Video bitrate is predictable, so the limit is turned into a bitrate up front and
                // only corrected if the encoder overshoots.
                val audioBits = if (keepsAudio(info, options)) 192_000 * seconds else 0.0
                var bitrate = max(60_000.0, (options.targetBytes * 8 * 0.96 - audioBits) / seconds)
                // An encoder stops obeying the bitrate once there are too few bits per pixel, so
                // the picture shrinks first when the limit is that tight, and again on every retry.
                val pixelsPerSecond = info.width.toDouble() * info.height * min(info.frameRate, 30f) *
                    outputSize(info.width, info.height, options.maxSide, 1f).let { it.first.toDouble() / info.width }.let { it * it }
                var scale = sqrt(bitrate / pixelsPerSecond / 0.03).coerceIn(0.1, 1.0).toFloat()
                if (cancelled()) throw Cancelled()
                while (true) {
                    if (cancelled()) throw Cancelled()
                    val currentAttempt = attempts
                    run = runOnce(egl, info, options, scale, bitrate.toInt(), startUs, endUs, out, {
                        reportMonotonic((currentAttempt - 1 + it) / 6f, currentAttempt)
                    }, cancelled)
                    if (run.bytes <= options.targetBytes) {
                        Log.d(
                            LOG_TAG,
                            "MP4 success: attempt=$attempts bytes=${run.bytes} targetBytes=${options.targetBytes} scale=$scale bitrate=${bitrate.toInt()}",
                        )
                        reportMonotonic(1f, attempts)
                        break
                    }
                    if (attempts >= 6) {
                        Log.d(
                            LOG_TAG,
                            "MP4 give-up: attempt=$attempts bytes=${run.bytes} targetBytes=${options.targetBytes} scale=$scale bitrate=${bitrate.toInt()}",
                        )
                        reportMonotonic(1f, attempts)
                        break
                    }
                    val ratio = options.targetBytes.toDouble() / run.bytes
                    bitrate = max(40_000.0, bitrate * ratio * 0.93)
                    scale *= sqrt(ratio * 0.93).toFloat()
                    Log.d(
                        LOG_TAG,
                        "MP4 retry: attempt=$attempts bytes=${run.bytes} targetBytes=${options.targetBytes} scale=$scale bitrate=${bitrate.toInt()}",
                    )
                    attempts++
                }
            } else {
                // GIF and WebP sizes depend on the content. A one-second sample from the middle
                // gives a first estimate; the real result then corrects it.
                var scale = 1f
                if (seconds > 2.5) {
                    if (cancelled()) throw Cancelled()
                    val middle = startUs + ((endUs - startUs) / 2) - 500_000
                    val sample = runOnce(egl, info, options, 1f, 0, middle, middle + 1_000_000, out, {
                        reportMonotonic(it * 0.05f, 1)
                    }, cancelled)
                    val estimate = sample.bytes * seconds
                    if (estimate > options.targetBytes) scale = (sqrt(options.targetBytes / estimate) * 0.97).toFloat()
                }
                if (cancelled()) throw Cancelled()
                while (true) {
                    if (cancelled()) throw Cancelled()
                    val currentAttempt = attempts
                    run = runOnce(egl, info, options, scale, 0, startUs, endUs, out, {
                        reportMonotonic((currentAttempt - 1 + it) / 5f, currentAttempt)
                    }, cancelled)
                    if (run.bytes <= options.targetBytes) {
                        Log.d(
                            LOG_TAG,
                            "${options.target.name} success: attempt=$attempts bytes=${run.bytes} targetBytes=${options.targetBytes} scale=$scale bitrate=0",
                        )
                        reportMonotonic(1f, attempts)
                        break
                    }
                    if (attempts >= 5 || min(run.width, run.height) <= 32) {
                        Log.d(
                            LOG_TAG,
                            "${options.target.name} give-up: attempt=$attempts bytes=${run.bytes} targetBytes=${options.targetBytes} scale=$scale bitrate=0",
                        )
                        reportMonotonic(1f, attempts)
                        break
                    }
                    scale *= (sqrt(options.targetBytes.toDouble() / run.bytes) * 0.93).toFloat()
                    Log.d(
                        LOG_TAG,
                        "${options.target.name} retry: attempt=$attempts bytes=${run.bytes} targetBytes=${options.targetBytes} scale=$scale bitrate=0",
                    )
                    attempts++
                }
            }
        } finally {
            egl.close()
        }

        return ConvertResult(
            out, options.target, run.width, run.height, run.bytes, (seconds * 1e6).toLong(),
            SystemClock.elapsedRealtime() - started, attempts,
            options.targetBytes > 0 && run.bytes > options.targetBytes, run.detail,
        )
    }

    private class Run(val width: Int, val height: Int, val bytes: Long, val detail: String)

    private fun runOnce(
        egl: Egl,
        info: MediaInfo,
        options: Options,
        scale: Float,
        bitrateOverride: Int,
        startUs: Long,
        endUs: Long,
        out: File,
        progress: (Float) -> Unit,
        cancelled: () -> Boolean,
    ): Run {
        out.delete()
        var detail = ""
        var size = 0 to 0
        try {
            val source: FrameSource = if (info.kind == Format.MP4) {
                VideoSource(egl, openInput(info), startUs, endUs)
            } else {
                AnimSource(info.localPath!!, info.kind == Format.WEBP, startUs, endUs)
            }
            source.use {
                val speed = options.speed
                val sourceRate = source.frameRate * speed
                val fps = if (options.fps > 0) min(options.fps.toFloat(), sourceRate) else min(sourceRate, 60f)
                size = outputSize(source.width, source.height, options.maxSide, scale)
                if (options.target == Format.MP4) size = Mp4Sink.fitSize(size.first, size.second)
                val (w, h) = size
                source.start(w, h)

                val sink: FrameSink = when (options.target) {
                    Format.GIF ->
                        if (options.gifski) {
                            detail = "Gifski"
                            NativeSink(Native.gifskiOpen(out.path, w, h, 90), w, h)
                        } else {
                            val threshold = when (options.quality) {
                                Quality.LOW -> 147
                                Quality.MEDIUM -> 48
                                Quality.HIGH -> 12
                            }
                            NativeSink(Native.gifOpen(out.path, w, h, threshold, true, options.background), w, h)
                        }

                    Format.WEBP -> {
                        val (quality, method) = when (options.quality) {
                            Quality.LOW -> 55f to 1
                            Quality.MEDIUM -> 75f to 2
                            Quality.HIGH -> 90f to 4
                        }
                        NativeSink(Native.webpOpen(out.path, w, h, quality, method, false), w, h)
                    }

                    Format.MP4 -> {
                        val bitsPerPixel = when (options.quality) {
                            Quality.LOW -> 0.06
                            Quality.MEDIUM -> 0.11
                            Quality.HIGH -> 0.2
                        }
                        val natural = (bitsPerPixel * w * h * fps).toInt().coerceIn(150_000, 60_000_000)
                        val bitrate = if (bitrateOverride > 0) min(bitrateOverride, natural) else natural
                        val audio = if (keepsAudio(info, options)) {
                            AudioCopier(openInput(info), startUs, endUs)
                        } else {
                            null
                        }
                        val mp4 = try {
                            Mp4Sink(egl, out.path, w, h, bitrate, fps.roundToInt(), options.background, audio)
                        } catch (e: Exception) {
                            audio?.close()
                            throw e
                        }
                        detail = "${mp4.encoderName} · ${bitrate / 1000}kbps"
                        ClosingSink(mp4, audio)
                    }
                }

                sink.use {
                    // Frames are picked on a fixed time grid so the output averages the
                    // requested rate whatever the source's own rate is.
                    // GIF cannot show frames closer than 20 ms apart, and sped-up output
                    // is capped at 60 frames a second; the grid is laid out in source time.
                    val floorUs = if (options.target == Format.GIF) 20_000L else if (speed > 1f) 16_666L else 0L
                    val outIntervalUs = max(if (options.fps > 0) 1_000_000L / options.fps else 0L, floorUs)
                    val intervalUs = (outIntervalUs * speed).toLong()
                    val toleranceUs = 2_000L
                    var minPts = 0L
                    var base = -1L
                    var last = -1L
                    while (true) {
                        if (cancelled()) throw Cancelled()
                        val pts = source.advance(minPts)
                        if (pts < 0) break
                        if (base < 0) base = pts
                        sink.write(source, ((pts - base) / speed).toLong())
                        last = pts - base
                        minPts = if (intervalUs > 0) ((pts + toleranceUs) / intervalUs + 1) * intervalUs - toleranceUs else pts + 1
                        if (source.durationUs > 0) progress((pts.toFloat() / source.durationUs).coerceIn(0f, 1f))
                    }
                    if (last < 0) throw IOException("선택한 구간에 프레임이 없습니다")
                    val frameUs = max(10_000L, (1_000_000 / fps).toLong())
                    sink.finish((max(source.durationUs - base, last + min(frameUs, 100_000L)) / speed).toLong())
                }
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        progress(1f)
        return Run(size.first, size.second, out.length(), detail)
    }

    private class ClosingSink(private val sink: FrameSink, private val extra: AutoCloseable?) : FrameSink by sink {
        override fun close() {
            sink.close()
            extra?.close()
        }
    }

    companion object {
        private const val LOG_TAG = "LooplabConvert"
        private const val AMBIENT_SIDE = 24
        private const val MAX_PIXELS = 36_000_000L

        /** Width and height from the header of a GIF or any kind of WebP, or null. */
        fun pictureSize(head: ByteArray): Pair<Int, Int>? {
            fun u(at: Int) = if (at < head.size) head[at].toInt() and 255 else 0
            fun text(from: Int, length: Int) = if (head.size >= from + length) String(head, from, length, Charsets.ISO_8859_1) else ""
            if (text(0, 4) == "GIF8") return (u(6) or (u(7) shl 8)) to (u(8) or (u(9) shl 8))
            if (text(0, 4) != "RIFF" || text(8, 4) != "WEBP") return null
            return when (text(12, 4)) {
                "VP8X" -> (1 + (u(24) or (u(25) shl 8) or (u(26) shl 16))) to (1 + (u(27) or (u(28) shl 8) or (u(29) shl 16)))
                "VP8 " -> ((u(26) or (u(27) shl 8)) and 0x3FFF) to ((u(28) or (u(29) shl 8)) and 0x3FFF)
                "VP8L" -> {
                    val bits = u(21) or (u(22) shl 8) or (u(23) shl 16) or (u(24) shl 24)
                    (1 + (bits and 0x3FFF)) to (1 + ((bits shr 14) and 0x3FFF))
                }
                else -> null
            }
        }

        /**
         * Averages the top, middle and bottom thirds of a small frame and lifts each into a
         * range that glows on a dark screen without washing it out.
         */
        fun ambientColors(pixels: IntArray): List<Int> {
            val third = pixels.size / 3
            return (0 until 3).map { band ->
                var r = 0L
                var g = 0L
                var b = 0L
                var n = 0L
                for (i in band * third until (band + 1) * third) {
                    val c = pixels[i]
                    if (Color.alpha(c) < 128) continue
                    r += Color.red(c)
                    g += Color.green(c)
                    b += Color.blue(c)
                    n++
                }
                if (n == 0L) return@map 0xFF6A5CFF.toInt()
                val hsv = FloatArray(3)
                Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (b / n).toInt(), hsv)
                if (hsv[1] > 0.08f) hsv[1] = hsv[1].coerceIn(0.45f, 0.85f)
                hsv[2] = hsv[2].coerceIn(0.5f, 0.85f)
                Color.HSVToColor(hsv)
            }
        }

        private fun keepsAudio(info: MediaInfo, options: Options) =
            options.keepAudio && options.speed == 1f && info.hasAudio && info.kind == Format.MP4

        fun outputSize(width: Int, height: Int, maxSide: Int, scale: Float): Pair<Int, Int> {
            val longest = max(width, height)
            val limit = if (maxSide in 1 until longest) maxSide.toFloat() / longest else 1f
            val factor = limit * scale.coerceIn(0.02f, 1f)
            return max(1, (width * factor).roundToInt()) to max(1, (height * factor).roundToInt())
        }
    }
}
