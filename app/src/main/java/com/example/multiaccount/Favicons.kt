package com.example.multiaccount

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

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
    /** 图标文件数超过这个就清理，一次清到 KEEP_FILES。 */
    private const val MAX_FILES = 500
    private const val KEEP_FILES = 450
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

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val reader by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                runnable.run()
            }, "favicon-read")
        }
    }

    /** 在后台线程读已保存的图标，结果回到主线程；没有时给 null。 */
    fun loadAsync(context: Context, url: String, done: (Bitmap?) -> Unit) {
        val app = context.applicationContext
        reader.execute {
            val bmp = runCatching { load(app, url) }.getOrNull()
            mainHandler.post { done(bmp) }
        }
    }

    fun delete(context: Context, url: String) {
        file(context, url).delete()
    }

    /** 可由主线程取消的单次图标请求；cancel 会尽快中止当前请求。 */
    class FetchControl {
        @Volatile private var cancelled = false
        @Volatile private var call: Call? = null

        fun cancel() {
            cancelled = true
            call?.cancel()
        }

        internal fun attach(value: Call) {
            call = value
            if (cancelled) value.cancel()
        }

        internal fun detach() {
            call = null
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
                store(context, url, bmp)
                return true
            }
            candidates.clear()
            try {
                try {
                    open(base, control).use { response ->
                        pageUrl = response.request.url.toUrl()
                        val html = readLimited(response, MAX_HTML)?.toString(Charsets.UTF_8)
                        if (html != null) parseIcons(html, pageUrl, candidates)
                    }
                } finally {
                    control.detach()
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
                store(context, url, bmp)
                return true
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    private val client by lazy {
        AppNet.client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private fun open(u: URL, control: FetchControl): Response {
        val call = client.newCall(Request.Builder().url(u).header("User-Agent", UA).build())
        control.attach(call)
        return call.execute()
    }

    private fun readLimited(response: Response, limit: Int): ByteArray? {
        if (!response.isSuccessful) return null
        val body = response.body ?: return null
        body.byteStream().use { input ->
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
        try {
            val bytes = open(u, control).use { readLimited(it, MAX_ICON) } ?: return null
            // 先读尺寸再采样解码：网站给超大图时不在内存里整张展开
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= OUT_SIZE) sample *= 2
            return BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } finally {
            control.detach()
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

    private fun store(context: Context, url: String, bmp: Bitmap) {
        val target = file(context, url)
        save(target, bmp)
        runCatching { prune(context, target) }
    }

    /** 只在刚写入一个图标后调用：超过上限时删最早拉到的，快捷方式的图标保留。 */
    private fun prune(context: Context, fresh: File) {
        val files = fresh.parentFile?.listFiles() ?: return
        if (files.size <= MAX_FILES) return
        val keep = ShortcutStore(context).load().mapTo(HashSet()) { file(context, it.url).name }
        keep.add(fresh.name)
        files.filter { it.name !in keep }
            .map { it to it.lastModified() }
            .sortedBy { it.second }
            .take(files.size - KEEP_FILES)
            .forEach { it.first.delete() }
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
