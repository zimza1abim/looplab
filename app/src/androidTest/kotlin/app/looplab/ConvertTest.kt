package app.looplab

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.looplab.codec.ConvertResult
import app.looplab.codec.Converter
import app.looplab.codec.Fetcher
import app.looplab.codec.Format
import app.looplab.codec.MediaInfo
import app.looplab.codec.Native
import app.looplab.codec.Options
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/** Runs every conversion direction on a real device and checks what comes out. */
@RunWith(AndroidJUnit4::class)
class ConvertTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val converter = Converter(context)

    // Results are kept here so they can be pulled off the device and looked at.
    private val keepDir = File(context.getExternalFilesDir(null), "test-out").apply { mkdirs() }

    private fun asset(name: String): File {
        val file = File(context.cacheDir, "asset_$name")
        instrumentation.context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    private fun probe(file: File): MediaInfo = converter.probe(Uri.fromFile(file))

    private fun convert(input: MediaInfo, options: Options, name: String): Pair<File, ConvertResult> {
        val result = converter.convert(input, options, name, { _, _ -> }, { false })
        val kept = File(keepDir, result.file.name)
        result.file.copyTo(kept, overwrite = true)
        println("ConvertTest $name: ${result.width}x${result.height} ${result.bytes}B ${result.elapsedMs}ms attempts=${result.attempts} ${result.detail}")
        return kept to result
    }

    private fun firstFrame(file: File, info: MediaInfo): Bitmap {
        if (info.kind == Format.MP4) {
            return MediaMetadataRetriever().use {
                it.setDataSource(file.path)
                it.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST)!!
            }
        }
        val handle = Native.decoderOpen(file.path, info.kind == Format.WEBP)
        try {
            assertTrue(Native.decoderNext(handle) > 0)
            val buffer = ByteBuffer.allocateDirect(info.width * info.height * 4)
            assertTrue(Native.decoderRead(handle, buffer, info.width, info.height))
            // Frames are straight alpha; that only differs from a bitmap's layout where a pixel
            // is translucent, and these tests only look at solid or fully clear pixels.
            return Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(buffer) }
        } finally {
            Native.decoderClose(handle)
        }
    }

    /** Average colour of a small block around a point given as fractions of the picture. */
    private fun blockColor(bitmap: Bitmap, fx: Float, fy: Float): IntArray {
        val half = maxOf(1, minOf(bitmap.width, bitmap.height) / 30)
        val cx = (fx * bitmap.width).toInt()
        val cy = (fy * bitmap.height).toInt()
        val sum = IntArray(3)
        var count = 0
        for (y in maxOf(0, cy - half)..minOf(bitmap.height - 1, cy + half)) {
            for (x in maxOf(0, cx - half)..minOf(bitmap.width - 1, cx + half)) {
                val c = bitmap.getPixel(x, y)
                sum[0] += Color.red(c)
                sum[1] += Color.green(c)
                sum[2] += Color.blue(c)
                count++
            }
        }
        return IntArray(3) { sum[it] / count }
    }

    /**
     * Compares two pictures on a 5×5 grid. Each sample is a block average, because the test
     * pattern has fine checks and a thin stripe that a single pixel would hit or miss. The
     * points sit off-centre in their cells so none straddles two colour bars.
     */
    private fun assertSamePicture(expected: Bitmap, actual: Bitmap, tolerance: Int = 48) {
        for (gy in 0 until 5) {
            for (gx in 0 until 5) {
                val fx = (gx + 0.31f) / 5
                val fy = (gy + 0.31f) / 5
                val e = blockColor(expected, fx, fy)
                val a = blockColor(actual, fx, fy)
                val diff = (0 until 3).maxOf { abs(e[it] - a[it]) }
                assertTrue("sample $gx,$gy differs by $diff: expected ${e.toList()} got ${a.toList()}", diff <= tolerance)
            }
        }
    }

    private fun assertNear(expected: Long, actual: Long, tolerance: Long, what: String) {
        assertTrue("$what: expected about $expected, got $actual", abs(expected - actual) <= tolerance)
    }

    @Test
    fun videoToGif() {
        val input = probe(asset("land.mp4"))
        assertEquals(Format.MP4, input.kind)
        assertEquals(1280 to 720, input.width to input.height)
        assertTrue(input.hasAudio)
        val (file, _) = convert(input, Options(Format.GIF, maxSide = 480, fps = 15), "video_to_gif")
        val out = probe(file)
        assertEquals(Format.GIF, out.kind)
        assertEquals(480 to 270, out.width to out.height)
        assertNear(5_000_000, out.durationUs, 150_000, "duration")
        assertNear(15_000, (out.frameRate * 1000).toLong(), 1_500, "frame rate ×1000")
        assertSamePicture(firstFrame(asset("land.mp4"), input), firstFrame(file, out))
    }

    @Test
    fun videoToGifWithGifski() {
        assumeTrue("Gifski is not built into this APK", Native.hasGifski())
        val input = probe(asset("land.mp4"))
        val (file, result) = convert(input, Options(Format.GIF, maxSide = 480, fps = 15, gifski = true), "video_to_gifski")
        assertEquals("Gifski", result.detail)
        val out = probe(file)
        assertEquals(480 to 270, out.width to out.height)
        assertNear(5_000_000, out.durationUs, 150_000, "duration")
        assertSamePicture(firstFrame(asset("land.mp4"), input), firstFrame(file, out))
    }

    @Test
    fun speedChangesLength() {
        val input = probe(asset("land.mp4"))
        val (fast, _) = convert(input, Options(Format.GIF, maxSide = 240, fps = 15, speed = 2f), "speed_2x_gif")
        assertNear(2_500_000, probe(fast).durationUs, 100_000, "2x GIF duration")
        val (slow, _) = convert(input, Options(Format.MP4, maxSide = 320, speed = 0.5f, endUs = 2_000_000), "speed_half_mp4")
        val out = probe(slow)
        assertNear(4_000_000, out.durationUs, 200_000, "0.5x MP4 duration")
        assertFalse("sound is dropped when the speed changes", out.hasAudio)
    }

    @Test
    fun stillImageIsRefusedWithAdvice() {
        val jpeg = File(context.cacheDir, "still.jpg")
        jpeg.outputStream().use { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }
        val error = runCatching { probe(jpeg) }.exceptionOrNull()
        assertTrue("message explains the still image: ${error?.message}", error?.message?.contains("정지 이미지(JPEG)") == true)
    }

    @Test
    fun pageMediaAreFoundAndRecognised() {
        val html = """
            <meta property="og:image" content="https://cdn.example/og.png">
            <img class="a" src="/attach/one?x=1&amp;y=2"> <img data-src='https://cdn.example/two'>
            <img src="data:image/gif;base64,AAAA"> <video><source src="clip.mp4"></video> <img src="/attach/one?x=1&amp;y=2">
        """
        assertEquals(
            listOf("https://site.example/attach/one?x=1&y=2", "https://cdn.example/two", "https://site.example/board/clip.mp4", "https://cdn.example/og.png"),
            Fetcher.mediaLinks(html, "https://site.example/board/post"),
        )

        // An animated WebP header: VP8X chunk with the animation flag, canvas 680×840.
        val webp = ByteArray(30)
        "RIFF".toByteArray().copyInto(webp, 0)
        "WEBPVP8X".toByteArray().copyInto(webp, 8)
        webp[20] = 0x02
        webp[24] = (679 and 255).toByte()
        webp[25] = (679 shr 8).toByte()
        webp[27] = (839 and 255).toByte()
        webp[28] = (839 shr 8).toByte()
        val sniffed = Fetcher.sniff(webp)!!
        assertTrue(sniffed.animated)
        assertEquals(680 to 840, sniffed.width to sniffed.height)
        webp[20] = 0
        assertFalse("a still WebP is not taken for an animation", Fetcher.sniff(webp)!!.animated)
        assertEquals(null, Fetcher.sniff(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
    }

    @Test
    fun damagedWebpStillOpens() {
        // An animated WebP made by the app's own encoder, then cut short as an interrupted
        // download would leave it: the header still promises the full length.
        val whole = File(context.cacheDir, "whole.webp")
        val w = 48
        val h = 32
        val encoder = Native.webpOpen(whole.path, w, h, 75f, 2, false)
        val frame = ByteBuffer.allocateDirect(w * h * 4)
        for (i in 0 until 6) {
            for (p in 0 until w * h) {
                frame.put(p * 4, (i * 40).toByte())
                frame.put(p * 4 + 1, (p % w * 5).toByte())
                frame.put(p * 4 + 2, 90)
                frame.put(p * 4 + 3, 255.toByte())
            }
            assertTrue(Native.encoderAdd(encoder, frame, w, h, i * 100L))
        }
        assertTrue(Native.encoderFinish(encoder, 600))
        Native.encoderClose(encoder)
        val bytes = whole.readBytes()
        val cut = File(context.cacheDir, "cut.webp").apply { writeBytes(bytes.copyOf(bytes.size - 40)) }

        val info = probe(cut)
        assertEquals(Format.WEBP, info.kind)
        assertEquals(w to h, info.width to info.height)
        assertTrue("frames before the cut are kept: ${info.durationUs}", info.durationUs in 300_000..500_000)
        val (gif, _) = convert(info, Options(Format.GIF), "cut_webp_to_gif")
        assertEquals(w to h, probe(gif).let { it.width to it.height })
    }

    @Test
    fun severalOutputsAreKeptSideBySide() {
        // A batch converts one file after another into the same folder; earlier results must stay.
        val input = probe(asset("anim.gif"))
        val (first, _) = convert(input, Options(Format.WEBP, maxSide = 120), "batch_01")
        val (second, _) = convert(input, Options(Format.WEBP, maxSide = 120), "batch_02")
        val firstResult = File(context.cacheDir, "out/" + first.name)
        val secondResult = File(context.cacheDir, "out/" + second.name)
        assertTrue("first result still there", firstResult.exists() && firstResult.length() > 0)
        assertTrue("second result there", secondResult.exists() && secondResult.length() > 0)
    }

    @Test
    fun videoToWebpAndBack() {
        val input = probe(asset("land.mp4"))
        val (webp, _) = convert(input, Options(Format.WEBP, maxSide = 360, fps = 10), "video_to_webp")
        val mid = probe(webp)
        assertEquals(Format.WEBP, mid.kind)
        assertEquals(360 to 203, mid.width to mid.height)
        assertNear(5_000_000, mid.durationUs, 150_000, "webp duration")
        assertSamePicture(firstFrame(asset("land.mp4"), input), firstFrame(webp, mid))

        val (mp4, _) = convert(mid, Options(Format.MP4), "webp_to_mp4")
        val out = probe(mp4)
        assertEquals(Format.MP4, out.kind)
        assertEquals(360 to 202, out.width to out.height)
        assertNear(5_000_000, out.durationUs, 200_000, "mp4 duration")
        assertSamePicture(firstFrame(webp, mid), firstFrame(mp4, out))

        val (gif, _) = convert(mid, Options(Format.GIF), "webp_to_gif")
        val back = probe(gif)
        assertEquals(360 to 203, back.width to back.height)
        assertNear(mid.durationUs, back.durationUs, 100_000, "gif duration")
    }

    @Test
    fun videoToVideoKeepsAudioAndTrims() {
        val input = probe(asset("land.mp4"))
        val (file, result) = convert(
            input, Options(Format.MP4, maxSide = 640, startUs = 1_000_000, endUs = 3_000_000), "video_to_video",
        )
        val out = probe(file)
        assertEquals(640 to 360, out.width to out.height)
        assertTrue("audio track kept", out.hasAudio)
        assertNear(2_000_000, out.durationUs, 150_000, "trimmed duration")
        assertTrue("used an encoder", result.detail.isNotEmpty())
    }

    @Test
    fun rotatedVideoComesOutUpright() {
        val source = asset("blocks_rotated.mp4")
        val input = probe(source)
        assertEquals(360 to 640, input.width to input.height)
        val reference = firstFrame(source, input)

        val (gif, _) = convert(input, Options(Format.GIF), "rotated_to_gif")
        val gifInfo = probe(gif)
        assertEquals(360 to 640, gifInfo.width to gifInfo.height)
        assertSamePicture(reference, firstFrame(gif, gifInfo))

        val (mp4, _) = convert(input, Options(Format.MP4), "rotated_to_mp4")
        val mp4Info = probe(mp4)
        assertEquals(360 to 640, mp4Info.width to mp4Info.height)
        assertSamePicture(reference, firstFrame(mp4, mp4Info))
    }

    @Test
    fun gifToVideoAndWebp() {
        val source = asset("anim.gif")
        val input = probe(source)
        assertEquals(Format.GIF, input.kind)
        assertEquals(480 to 270, input.width to input.height)
        assertNear(3_000_000, input.durationUs, 50_000, "source duration")

        val (mp4, _) = convert(input, Options(Format.MP4), "gif_to_mp4")
        val video = probe(mp4)
        assertEquals(480 to 270, video.width to video.height)
        assertNear(3_000_000, video.durationUs, 150_000, "mp4 duration")
        assertSamePicture(firstFrame(source, input), firstFrame(mp4, video))

        val (webp, _) = convert(input, Options(Format.WEBP), "gif_to_webp")
        val anim = probe(webp)
        assertEquals(480 to 270, anim.width to anim.height)
        assertNear(3_000_000, anim.durationUs, 50_000, "webp duration")
        assertSamePicture(firstFrame(source, input), firstFrame(webp, anim))
    }

    @Test
    fun sizeLimitIsMet() {
        val input = probe(asset("land.mp4"))
        val (_, gif) = convert(input, Options(Format.GIF, maxSide = 480, fps = 15, targetBytes = 600_000), "limit_gif")
        assertFalse(gif.overLimit)
        assertTrue("gif ${gif.bytes}", gif.bytes <= 600_000)
        val (_, mp4) = convert(input, Options(Format.MP4, targetBytes = 400_000), "limit_mp4")
        assertFalse(mp4.overLimit)
        assertTrue("mp4 ${mp4.bytes}", mp4.bytes <= 400_000)
    }

    @Test
    fun transparencySurvivesGifAndWebp() {
        // A red square moving over a fully transparent canvas.
        val w = 64
        val h = 48
        val source = File(context.cacheDir, "alpha.gif")
        val encoder = Native.gifOpen(source.path, w, h, 0, false, 0xFFFFFF)
        val frame = ByteBuffer.allocateDirect(w * h * 4)
        for (i in 0 until 4) {
            for (p in 0 until w * h * 4) frame.put(p, 0)
            for (y in 10 until 30) {
                for (x in 8 + i * 8 until 28 + i * 8) {
                    val p = (y * w + x) * 4
                    frame.put(p, 255.toByte())
                    frame.put(p + 3, 255.toByte())
                }
            }
            assertTrue(Native.encoderAdd(encoder, frame, w, h, i * 200L))
        }
        assertTrue(Native.encoderFinish(encoder, 800))
        Native.encoderClose(encoder)

        val input = probe(source)
        assertNear(800_000, input.durationUs, 0, "source duration")

        val (webp, _) = convert(input, Options(Format.WEBP), "alpha_to_webp")
        val webpInfo = probe(webp)
        val webpFrame = firstFrame(webp, webpInfo)
        assertEquals("corner stays transparent in WebP", 0, Color.alpha(webpFrame.getPixel(2, 2)))
        assertEquals("square stays opaque in WebP", 255, Color.alpha(webpFrame.getPixel(18, 20)))

        val (gif, _) = convert(webpInfo, Options(Format.GIF), "alpha_webp_to_gif")
        val gifInfo = probe(gif)
        assertNear(800_000, gifInfo.durationUs, 20_000, "round-trip duration")
        // The last frame shows the square moved right, with nothing left behind where it was.
        val handle = Native.decoderOpen(gif.path, false)
        val buffer = ByteBuffer.allocateDirect(w * h * 4)
        repeat(4) { assertTrue(Native.decoderNext(handle) > 0) }
        assertTrue(Native.decoderRead(handle, buffer, w, h))
        Native.decoderClose(handle)
        assertEquals("old position is clear again", 0, buffer.get((20 * w + 12) * 4 + 3).toInt())
        assertEquals("new position is opaque", -1, buffer.get((20 * w + 40) * 4 + 3).toInt())

        val (mp4, _) = convert(input, Options(Format.MP4, background = 0xFFFFFF), "alpha_to_mp4")
        val video = firstFrame(mp4, probe(mp4))
        val corner = video.getPixel(video.width - 4, video.height - 4)
        assertTrue("transparent area is white in MP4: ${Integer.toHexString(corner)}", Color.red(corner) > 215 && Color.blue(corner) > 215)
    }
}
