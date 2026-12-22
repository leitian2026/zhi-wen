package com.example.multiaccount

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 快捷方式的网站图标：只在用户点了一个还没有图标的快捷方式时，在后台线程拉一次，存成应用私有目录里的 PNG。
 * 文件名由网址的哈希决定，所以换了链接就自然对不上旧文件，会重新拉取。没有定时器、没有轮询、失败不自动重试。
 *
 * 书签 / 历史页按“协议://域名[:端口]”（site）拉图标：同一个网站的所有页面共用一个文件，调用时把 site 当作 url 传给 load / fetch。
 */
object Favicons {

    /**
     * 本次进程里已经拉取失败的网站（site）。只在主线程读写；进程结束就清空，下次启动再试一次。
     * 书签 / 历史页用它避免反复请求同一批没有图标的网站。
     */
    val failed = HashSet<String>()

    /** 网址对应的网站标识“协议://域名[:端口]”；不是 http / https 或解析不了返回 null。 */
    fun site(url: String): String? {
        return try {
            val u = URL(url)
            val proto = u.protocol.lowercase()
            val host = u.host
            if ((proto != "https" && proto != "http") || host.isNullOrEmpty()) return null
            if (u.port == -1) "$proto://${host.lowercase()}" else "$proto://${host.lowercase()}:${u.port}"
        } catch (e: Exception) {
            null
        }
    }

    private const val MAX_HTML = 256 * 1024
    private const val MAX_ICON = 1024 * 1024
    private const val OUT_SIZE = 128
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private fun file(context: Context, url: String): File {
        val dir = File(context.applicationContext.filesDir, "favicons")
        val hash = MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(20)
        return File(dir, "$hash.png")
    }

    /** 读已保存的图标；没有返回 null。 */
    fun load(context: Context, url: String): Bitmap? {
        val f = file(context, url)
        if (!f.isFile) return null
        return try {
            // 旧版本或外部恢复的数据可能包含远大于当前图标尺寸的图片；先读尺寸再采样解码，
            // 避免列表首次显示时在内存中展开原始大图。
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= OUT_SIZE) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                f.path,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (_: Exception) {
            null
        }
    }

    fun delete(context: Context, url: String) {
        file(context, url).delete()
    }

    /** 可由主线程取消的单次图标请求；disconnect 会尽快中止当前 HTTP 连接。 */
    class FetchControl {
        @Volatile private var cancelled = false
        @Volatile private var connection: HttpURLConnection? = null

        fun cancel() {
            cancelled = true
            connection?.disconnect()
        }

        internal fun attach(value: HttpURLConnection) {
            connection = value
            if (cancelled) value.disconnect()
        }

        internal fun detach(value: HttpURLConnection) {
            if (connection === value) connection = null
        }

        internal fun isCancelled() = cancelled
    }

    /** 阻塞，只能在后台线程调用。成功返回 true（图标已写入文件）；页面开始导航时可取消。 */
    fun fetch(context: Context, url: String, control: FetchControl): Boolean {
        return try {
            val base = URL(url)
            if (base.protocol != "https" && base.protocol != "http") return false
            // 常见站点直接提供 /favicon.ico：先试一次，避免为了找图标先下载整张首页。
            // 只有默认路径失败时才读取首页并解析自定义图标地址。
            val candidates = ArrayList<URL>()
            var pageUrl = base
            candidates.add(URL(base, "/favicon.ico"))
            for (candidate in candidates) {
                if (control.isCancelled()) return false
                val bmp = try { download(candidate, control) } catch (e: Exception) { null } ?: continue
                if (control.isCancelled()) return false
                save(file(context, url), bmp)
                return true
            }
            candidates.clear()
            try {
                val conn = open(base, control)
                try {
                    pageUrl = conn.url
                    val html = readLimited(conn, MAX_HTML)?.toString(Charsets.UTF_8)
                    if (html != null) parseIcons(html, pageUrl, candidates)
                } finally {
                    control.detach(conn)
                    conn.disconnect()
                }
            } catch (e: Exception) {
                // 首页不可用时保留失败结果，不自动重试。
            }
            if (control.isCancelled()) return false
            candidates.add(URL(pageUrl, "/favicon.ico"))

            for (c in candidates) {
                if (control.isCancelled()) return false
                val bmp = try { download(c, control) } catch (e: Exception) { null } ?: continue
                if (control.isCancelled()) return false
                save(file(context, url), bmp)
                return true
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    private fun open(u: URL, control: FetchControl): HttpURLConnection {
        val conn = u.openConnection() as HttpURLConnection
        control.attach(conn)
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", UA)
        return conn
    }

    private fun readLimited(conn: HttpURLConnection, limit: Int): ByteArray? {
        if (conn.responseCode !in 200..299) return null
        conn.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < limit) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun download(u: URL, control: FetchControl): Bitmap? {
        if (control.isCancelled() || (u.protocol != "https" && u.protocol != "http")) return null
        val conn = open(u, control)
        try {
            val bytes = readLimited(conn, MAX_ICON) ?: return null
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } finally {
            control.detach(conn)
            conn.disconnect()
        }
    }

    /** 从首页 HTML 里找 <link rel="...icon..." href="...">；apple-touch-icon 排在前面（更大更清晰），SVG 跳过。 */
    private fun parseIcons(html: String, base: URL, out: MutableList<URL>) {
        val apple = ArrayList<URL>()
        val normal = ArrayList<URL>()
        val head = html.substring(0, minOf(html.length, MAX_HTML))
        for (m in Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(head)) {
            val tag = m.value
            val rel = attr(tag, "rel")?.lowercase() ?: continue
            if (!rel.contains("icon")) continue
            val href = attr(tag, "href")?.trim() ?: continue
            if (href.isEmpty() || href.startsWith("data:", true)) continue
            val u = try { URL(base, href) } catch (e: Exception) { continue }
            if (u.path.lowercase().endsWith(".svg")) continue
            if (rel.contains("apple-touch-icon")) apple.add(u) else normal.add(u)
        }
        out.addAll(apple)
        out.addAll(normal)
    }

    private fun attr(tag: String, name: String): String? {
        val m = Regex("\\b$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", RegexOption.IGNORE_CASE)
            .find(tag) ?: return null
        return m.groups[1]?.value ?: m.groups[2]?.value ?: m.groups[3]?.value
    }

    private fun save(f: File, src: Bitmap) {
        val scale = OUT_SIZE.toFloat() / maxOf(src.width, src.height)
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                src, maxOf(1, (src.width * scale).toInt()), maxOf(1, (src.height * scale).toInt()), true
            )
        } else src
        f.parentFile?.mkdirs()
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
