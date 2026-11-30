package app.looplab.codec

import java.nio.ByteBuffer

/** Bindings to libanimcore: the GIF and WebP codecs and the frame resizer. */
object Native {
    init {
        System.loadLibrary("animcore")
    }

    @JvmStatic external fun decoderOpen(path: String, webp: Boolean): Long

    /** Width, height, frame count and total duration in milliseconds. */
    @JvmStatic external fun decoderInfo(handle: Long): LongArray

    /** Decodes the next frame. Returns its duration in milliseconds, -1 at the end, -2 on error. */
    @JvmStatic external fun decoderNext(handle: Long): Int

    /** Writes the frame last decoded into [out], scaled to the given size. */
    @JvmStatic external fun decoderRead(handle: Long, out: ByteBuffer, outW: Int, outH: Int): Boolean

    @JvmStatic external fun decoderClose(handle: Long)

    @JvmStatic external fun gifOpen(path: String, w: Int, h: Int, threshold: Int, dither: Boolean, bg: Int): Long

    @JvmStatic external fun gifskiOpen(path: String, w: Int, h: Int, quality: Int): Long

    @JvmStatic external fun hasGifski(): Boolean

    @JvmStatic external fun webpOpen(path: String, w: Int, h: Int, quality: Float, method: Int, lossless: Boolean): Long

    @JvmStatic external fun encoderAdd(handle: Long, frame: ByteBuffer, w: Int, h: Int, tsMs: Long): Boolean

    @JvmStatic external fun encoderFinish(handle: Long, endMs: Long): Boolean

    @JvmStatic external fun encoderClose(handle: Long)
}
