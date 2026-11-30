package app.looplab.codec

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Gets an animation or video from a link. The link may point at the file itself or at a web
 * page; for a page, the media on it are looked through and the animated one is taken.
 */
class Fetcher(private val dir: File) {
    /** What the first bytes of a file say it is. Width and height are 0 when the header has none. */
    class Sniffed(val animated: Boolean, val width: Int, val height: Int)

    /**
     * Downloads to a private file and returns it. [hint] is the size of a still picture the
     * browser shared in place of the animation; on a page with several, the one of that size wins.
     */
    fun fetch(link: String, hint: Pair<Int, Int>?, progress: (Float?) -> Unit, cancelled: () -> Boolean): File {
        dir.deleteRecursively()
        dir.mkdirs()
        val file = File(dir, "download")
        val type = download(link, link, file, progress, cancelled)
        val head = file.inputStream().use { it.readHead(64) }
        if (sniff(head) != null) return file
        val looksLikePage = type.startsWith("text/html") || String(head, Charsets.ISO_8859_1).trimStart().startsWith("<")
        if (!looksLikePage) return file  // Let the prober decide; it may still be a video.

        val candidates = mediaLinks(file.readText(), link)
        if (candidates.isEmpty()) throw IOException("이 페이지에서 이미지나 동영상을 찾지 못했습니다")
        var first: String? = null
        var match: String? = null
        for (candidate in candidates) {
            if (cancelled()) throw Cancelled()
            val sniffed = runCatching { sniff(open(candidate, link, "bytes=0-63").let { c -> c.inputStream.use { it.readHead(64) }.also { c.disconnect() } }) }.getOrNull()
            if (sniffed == null || !sniffed.animated) continue
            if (first == null) first = candidate
            if (hint == null) break
            if (sniffed.width == hint.first && sniffed.height == hint.second) {
                match = candidate
                break
            }
        }
        val chosen = match ?: first ?: throw IOException("이 페이지에는 움짤이나 동영상이 없습니다")
        download(chosen, link, file, progress, cancelled)
        return file
    }

    private fun open(link: String, referer: String, range: String? = null): HttpURLConnection {
        var current = link
        repeat(6) {
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = true
            // Image hosts commonly refuse requests that do not look like a browser on the page.
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
            connection.setRequestProperty("Accept", "image/webp,image/gif,video/*,text/html;q=0.9,*/*;q=0.8")
            connection.setRequestProperty("Referer", referer)
            if (range != null) connection.setRequestProperty("Range", range)
            val code = connection.responseCode
            // A redirect between http and https is not followed automatically.
            if (code in 300..399) {
                val next = connection.getHeaderField("Location") ?: throw IOException("링크를 열 수 없습니다 ($code)")
                connection.disconnect()
                current = URL(URL(current), next).toString()
                return@repeat
            }
            if (code !in 200..299) {
                connection.disconnect()
                throw IOException("링크를 열 수 없습니다 (서버 응답 $code)")
            }
            return connection
        }
        throw IOException("링크가 계속 다른 곳으로 넘어갑니다")
    }

    /** Returns the content type the server reported. */
    private fun download(link: String, referer: String, file: File, progress: (Float?) -> Unit, cancelled: () -> Boolean): String {
        val connection = open(link, referer)
        try {
            val total = connection.contentLengthLong
            if (total > MAX_BYTES) throw IOException("파일이 너무 큽니다 (${total / 1_000_000}MB)")
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        if (cancelled()) throw Cancelled()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (done > MAX_BYTES) throw IOException("파일이 너무 큽니다")
                        progress(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null)
                    }
                }
            }
            return connection.contentType?.lowercase() ?: ""
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val MAX_BYTES = 500L * 1024 * 1024

        private fun java.io.InputStream.readHead(size: Int): ByteArray {
            val head = ByteArray(size)
            var n = 0
            while (n < size) {
                val r = read(head, n, size - n)
                if (r < 0) break
                n += r
            }
            return head.copyOf(n)
        }

        /** Recognises GIF, WebP and the common video containers; null for anything else. */
        fun sniff(head: ByteArray): Sniffed? {
            fun text(from: Int, length: Int) = if (head.size >= from + length) String(head, from, length, Charsets.ISO_8859_1) else ""
            fun u(at: Int) = head[at].toInt() and 255
            if (text(0, 4) == "GIF8" && head.size >= 10) {
                // Whether a GIF moves cannot be told from its header; nearly all shared ones do.
                return Sniffed(true, u(6) or (u(7) shl 8), u(8) or (u(9) shl 8))
            }
            if (text(0, 4) == "RIFF" && text(8, 4) == "WEBP") {
                if (text(12, 4) == "VP8X" && head.size >= 30) {
                    val width = 1 + (u(24) or (u(25) shl 8) or (u(26) shl 16))
                    val height = 1 + (u(27) or (u(28) shl 8) or (u(29) shl 16))
                    return Sniffed(u(20) and 0x02 != 0, width, height)
                }
                return Sniffed(false, 0, 0)
            }
            val webm = head.size >= 4 && u(0) == 0x1A && u(1) == 0x45 && u(2) == 0xDF && u(3) == 0xA3
            if (text(4, 4) == "ftyp" || webm) return Sniffed(true, 0, 0)
            return null
        }

        /** Addresses of pictures and videos in a page, in page order, without repeats. */
        fun mediaLinks(html: String, base: String): List<String> {
            val found = LinkedHashSet<String>()
            val tags = Regex("""<(?:img|video|source)\b[^>]*>""", RegexOption.IGNORE_CASE)
            val attribute = Regex("""\b(?:src|data-src|data-original|data-lazy-src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            val meta = Regex("""<meta\b[^>]*property\s*=\s*["']og:(?:video|image)(?::url)?["'][^>]*content\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            fun add(raw: String) {
                val cleaned = raw.replace("&amp;", "&").trim()
                if (cleaned.isEmpty() || cleaned.startsWith("data:")) return
                runCatching { URL(URL(base), cleaned).toString() }.getOrNull()?.takeIf { it.startsWith("http") }?.let(found::add)
            }
            for (tag in tags.findAll(html)) attribute.findAll(tag.value).forEach { add(it.groupValues[1]) }
            meta.findAll(html).forEach { add(it.groupValues[1]) }
            return found.take(60)
        }
    }
}
