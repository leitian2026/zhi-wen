package com.example.multiaccount

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * 网页下载：GeckoView 通过 onExternalResponse 把整个响应交给应用，应用自己读 body 存成文件。
 * Android 10+ 存到公共的“下载”文件夹（MediaStore，不需要权限）；更老的系统存到应用自己的下载目录。
 * 只在用户点了下载之后在一个后台线程里读写一次，没有定时器和后台常驻工作。
 * 进度：复制数据时总大小已知则每涨 1% 回调一次（最多 100 次），不知道总大小则每多 1MB 回调一次；
 * 由调用方决定怎么显示（下载页里的进度条，见 DownloadCenter / DownloadsPage）。
 */
object Downloads {

    private fun header(response: WebResponse, name: String): String? =
        response.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    fun mimeOf(response: WebResponse): String? =
        header(response, "content-type")?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    /** 文件名：优先 Content-Disposition，其次网址最后一段，都没有就叫 download。 */
    fun filenameOf(response: WebResponse): String {
        var name: String? = null
        val cd = header(response, "content-disposition")
        if (cd != null) {
            val star = Regex("filename\\*\\s*=\\s*[^']*'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(cd)
            if (star != null) {
                name = try { Uri.decode(star.groupValues[1].trim()) } catch (e: Exception) { null }
            }
            if (name.isNullOrBlank()) {
                val plain = Regex("filename\\s*=\\s*(?:\"([^\"]*)\"|([^;]+))", RegexOption.IGNORE_CASE).find(cd)
                name = plain?.let { it.groups[1]?.value ?: it.groups[2]?.value }?.trim()
            }
        }
        if (name.isNullOrBlank()) {
            name = try { Uri.parse(response.uri).lastPathSegment } catch (e: Exception) { null }
        }
        var safe = sanitize(name ?: "").ifBlank { "download" }
        if (!safe.contains('.')) {
            val ext = mimeOf(response)?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            if (ext != null) safe = "$safe.$ext"
        }
        return safe
    }

    /** 响应头里的总大小；没有或不合法返回 -1。 */
    private fun totalOf(response: WebResponse): Long =
        header(response, "content-length")?.trim()?.toLongOrNull()?.takeIf { it > 0 } ?: -1L

    /**
     * 复制数据。onProgress(已下载字节, 百分比)：总大小已知时百分比每变一次调用一次，
     * 不知道总大小时每多 1MB 调用一次（百分比给 -1）。cancel() 返回 true 就中断。
     */
    private fun copy(
        input: InputStream,
        out: OutputStream,
        total: Long,
        cancel: () -> Boolean,
        awaitResume: () -> Unit,
        onProgress: (Long, Int) -> Unit
    ): Long {
        val buf = ByteArray(64 * 1024)
        var done = 0L
        var last = -1L
        while (true) {
            awaitResume() // 暂停时在这里挂起（不占 CPU），继续或取消时被唤醒
            if (cancel()) throw IOException("cancelled")
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            done += n
            val key = if (total > 0) minOf(100L, done * 100 / total) else done / (1L shl 20)
            if (key != last) {
                last = key
                onProgress(done, if (total > 0) key.toInt() else -1)
            }
        }
        return done
    }

    /** 清理过的文件名；清完什么都不剩就用 fallback。 */
    fun cleanName(raw: String, fallback: String): String = sanitize(raw).ifBlank { fallback }

    /**
     * 路径和保留字符换成 _；去掉控制字符和改变文字方向的字符（能让扩展名看起来是假的）；
     * "." / ".." 不能当文件名；UTF-8 超过 MAX_NAME_BYTES 字节时截短主名、保留扩展名。
     */
    private fun sanitize(raw: String): String {
        val name = raw.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .filterNot { Character.isISOControl(it) || isDirectionControl(it) }
            .toString()
            .trim()
        if (name == "." || name == "..") return ""
        if (name.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0 && name.length - dot <= MAX_EXT_CHARS) name.substring(dot) else ""
        val budget = MAX_NAME_BYTES - ext.toByteArray(Charsets.UTF_8).size
        val base = name.substring(0, name.length - ext.length)
        var end = 0
        var bytes = 0
        while (end < base.length) {
            val next = end + Character.charCount(base.codePointAt(end))
            bytes += base.substring(end, next).toByteArray(Charsets.UTF_8).size
            if (bytes > budget) break
            end = next
        }
        return base.substring(0, end).trim() + ext
    }

    private fun isDirectionControl(c: Char): Boolean =
        c == '\u061C' || c == '\u200E' || c == '\u200F' || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

    const val PART_SUFFIX = ".zwpart"

    /** 文件系统上限 255 字节，留出系统追加“ (1)”和扩展名的余量。 */
    private const val MAX_NAME_BYTES = 200
    private const val MAX_EXT_CHARS = 20

    /** “下载”文件夹里是不是已经有这个名字的文件（Android 10+ 只能查到本应用保存的）。在主线程调用一次查询，只在弹窗 / 重命名时用。 */
    fun exists(app: Context, name: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= 29) {
            app.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(android.provider.BaseColumns._ID),
                "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf(name, Environment.DIRECTORY_DOWNLOADS + "%"),
                null
            )?.use { it.count > 0 } ?: false
        } else {
            val dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            dir != null && File(dir, name).exists()
        }
    } catch (e: Exception) {
        false
    }

    /** 给已保存的文件改名（只有 Android 10+ 保存的有地址）。成功返回 true。 */
    fun rename(app: Context, uri: String, newName: String): Boolean = try {
        val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, newName) }
        app.contentResolver.update(Uri.parse(uri), values, null, null) > 0
    } catch (e: Exception) {
        false
    }

    /** 保存成功的结果：uri 是可以用来打开的地址（Android 10 以下为 null），bytes 是文件大小。 */
    class Saved(val uri: String?, val bytes: Long, val path: String? = null)

    /** 响应头里的总大小（供下载页显示），没有返回 -1。 */
    fun totalSizeOf(response: WebResponse): Long = totalOf(response)

    /**
     * 文件类型：有扩展名就按扩展名定（系统不认识的用通用二进制），没有扩展名才用响应头。
     * 类型和扩展名对不上时，系统会在文件名后面自动追加扩展名（text/plain 的 a.js 会存成 a.js.txt）。
     */
    fun mimeFor(response: WebResponse, name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = if (ext.isEmpty()) mimeOf(response) else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        return mime ?: "application/octet-stream"
    }

    /**
     * 阻塞，只能在后台线程调用。成功返回 Saved，失败 / 被取消返回 null。无论成败都会关掉 body。
     * onProgress 在下载线程里调用，调用方自己切回主线程。
     */
    fun save(
        app: Context,
        response: WebResponse,
        name: String,
        cancel: () -> Boolean,
        awaitResume: () -> Unit,
        onProgress: (Long, Int) -> Unit
    ): Saved? {
        val body = response.body ?: return null
        val total = totalOf(response)
        val mime = mimeFor(response, name)
        // 压缩传输时内核解压后的字节数和 content-length 对不上，这种响应不核对
        val encoding = header(response, "content-encoding")?.trim()?.lowercase()
        val expected = if (encoding.isNullOrEmpty() || encoding == "identity") total else -1L
        fun complete(bytes: Long): Long {
            if (expected > 0 && bytes < expected) throw IOException("incomplete")
            return bytes
        }
        return try {
            body.use { input ->
                if (Build.VERSION.SDK_INT >= 29) {
                    val resolver = app.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IOException("insert failed")
                    try {
                        val out = resolver.openOutputStream(uri) ?: throw IOException("no stream")
                        val bytes = complete(out.use { copy(input, it, total, cancel, awaitResume, onProgress) })
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                        Saved(uri.toString(), bytes)
                    } catch (e: Exception) {
                        resolver.delete(uri, null, null)
                        throw e
                    }
                } else {
                    val dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                        ?: throw IOException("no dir")
                    dir.mkdirs()
                    var f = File(dir, name)
                    var n = 1
                    // 先写到 .zwpart 临时文件，完整了才改成正式文件名；进程中途被杀留下的临时文件下次启动清掉
                    var part = File(dir, f.name + PART_SUFFIX)
                    while (f.exists() || !part.createNewFile()) {
                        val base = name.substringBeforeLast('.', name)
                        val ext = name.substringAfterLast('.', "")
                        f = File(dir, if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext")
                        part = File(dir, f.name + PART_SUFFIX)
                        n++
                    }
                    try {
                        val bytes = complete(part.outputStream().use { copy(input, it, total, cancel, awaitResume, onProgress) })
                        if (!part.renameTo(f)) throw IOException("rename failed")
                        Saved(null, bytes, f.path)
                    } catch (e: Exception) {
                        part.delete()
                        throw e
                    }
                }
            }
        } catch (e: Exception) {
            null
        }
    }
}

/** 一条下载记录。除了 cancelled，其余字段都只在主线程里读写。 */
class DownloadItem(
    val id: Long,
    var name: String,
    val mime: String,
    /** 下载来源账号；旧记录没有该字段时保持 null，不猜测归属。账号数据被清掉时置空。 */
    var envId: String? = null,
    var envName: String? = null,
    /** 下载网址（只记 http / https）；旧记录、blob: / data: 下载为 null。 */
    val url: String? = null,
    /** 触发下载时所在的网页（只记 http / https）；没有时为 null。 */
    val pageUrl: String? = null
) {
    /** 下载速度（字节 / 秒），-1 = 还没算出来。和下面两个采样值都只在主线程读写，不写盘。 */
    var speed = -1L
    var speedAt = 0L
    var speedDone = 0L

    var state = RUNNING
    /** 已下载字节。 */
    var done = 0L
    /** 总字节；不知道时 -1，下载完成后改成实际大小。 */
    var total = -1L
    /** 保存后的内容地址（Android 10+），点击打开用。 */
    var uri: String? = null
    /** Android 10 以下保存在应用下载目录里的文件路径，删除记录时用。 */
    var path: String? = null
    /** 开始下载的时间；下载页按它分“刚才 / 今天 / 昨天 / 更早”，结束时不改，保证列表顺序和分组一致。 */
    var time = System.currentTimeMillis()
    /** 用户点了取消；下载线程每读一块数据检查一次。 */
    @Volatile var cancelled = false
        private set
    /** 用户点了暂停：下载线程在读下一块数据之前挂起，直到继续或取消（不读数据，服务器那边连接保持着）。 */
    @Volatile var paused = false
        private set
    private val lock = ReentrantLock()
    private val resumed = lock.newCondition()

    fun setPaused(value: Boolean) {
        lock.withLock {
            paused = value
            if (!value) resumed.signalAll()
        }
    }

    /** 取消（同时唤醒暂停中的下载线程）。 */
    fun cancel() {
        lock.withLock {
            cancelled = true
            resumed.signalAll()
        }
    }

    /** 下载线程调用：暂停时挂起，直到继续或取消。 */
    fun awaitResume() {
        lock.withLock {
            while (paused && !cancelled) resumed.await()
        }
    }

    /** 0..100；不知道总大小返回 -1。 */
    val percent: Int
        get() = if (total > 0) minOf(100L, done * 100 / total).toInt() else -1

    companion object {
        const val RUNNING = 0
        const val DONE = 1
        const val FAILED = 2
        const val CANCELED = 3
    }
}

/**
 * 下载记录中心：下载页显示和管理的数据。
 * 进度只在“下载线程读完一块、百分比变了”时由线程 post 到主线程更新那一条记录，页面不开时只改内存里的数字；
 * 记录只在开始 / 结束 / 删除时写一次 SharedPreferences（进度不写盘）。没有定时器，没有通知。
 * 进程被杀时还在下载的记录，下次启动读出来标成“失败”。
 */
object DownloadCenter {
    interface Listener {
        /** 某一条的进度 / 状态变了：只刷新这一行。 */
        fun onItemChanged(item: DownloadItem)
        /** 增加 / 删除了记录：重建列表。 */
        fun onListChanged()
    }

    private const val FILE = "downloads"
    private const val KEY = "items"
    private const val MAX_ITEMS = 100

    /** 下载线程池，整个进程共用：界面重建后仍是最多两个任务同时下载，不会另起一个池。 */
    val executor: ExecutorService = Executors.newFixedThreadPool(2)

    /** 最新的在前。只在主线程访问。 */
    val items = ArrayList<DownloadItem>()
    var listener: Listener? = null
    private var loaded = false
    private var seq = 0L
    private val main = Handler(Looper.getMainLooper())
    /** 每条下载只在百分比变化时通知界面；未知总大小时按 256 KB 合并一次进度通知。 */
    private val lastProgressBucket = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    private fun ensureLoaded(app: Context) {
        if (loaded) return
        loaded = true
        // 读记录时还没有本进程的下载在写（begin 也先走这里），残留的临时文件可以直接删
        if (Build.VERSION.SDK_INT < 29) {
            app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.listFiles()
                ?.filter { it.name.endsWith(Downloads.PART_SUFFIX) }?.forEach { it.delete() }
        }
        try {
            val raw = app.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null) ?: return
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val d = DownloadItem(
                    o.getLong("id"),
                    o.getString("name"),
                    o.optString("mime", "application/octet-stream"),
                    o.optString("envId", "").takeIf { it.isNotEmpty() },
                    o.optString("envName", "").takeIf { it.isNotEmpty() },
                    o.optString("url", "").takeIf { it.isNotEmpty() },
                    o.optString("page", "").takeIf { it.isNotEmpty() }
                )
                var state = o.optInt("state", DownloadItem.FAILED)
                if (state == DownloadItem.RUNNING) state = DownloadItem.FAILED
                d.state = state
                d.done = o.optLong("done", 0L)
                d.total = o.optLong("total", -1L)
                d.uri = o.optString("uri", "").takeIf { it.isNotEmpty() }
                d.path = o.optString("path", "").takeIf { it.isNotEmpty() }
                d.time = o.optLong("time", 0L)
                items.add(d)
                if (d.id > seq) seq = d.id
            }
        } catch (e: Exception) {
            items.clear()
        }
    }

    private fun persist(app: Context) {
        try {
            val arr = JSONArray()
            for (d in items) {
                arr.put(
                    JSONObject()
                        .put("id", d.id).put("name", d.name).put("mime", d.mime)
                        .put("state", d.state).put("done", d.done).put("total", d.total)
                        .put("uri", d.uri ?: "").put("path", d.path ?: "").put("time", d.time)
                        .put("envId", d.envId ?: "").put("envName", d.envName ?: "")
                        .put("url", d.url ?: "").put("page", d.pageUrl ?: "")
                )
            }
            app.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
        } catch (e: Exception) {
            // 记录写不进去不影响下载
        }
    }

    /** 打开下载页时调用：保证记录已经读进内存。 */
    fun load(app: Context) = ensureLoaded(app)

    /** 有没有正在传输（未暂停）的下载。 */
    fun hasActive(): Boolean = items.any { it.state == DownloadItem.RUNNING && !it.paused }

    fun hasFinished(): Boolean = items.any { it.state != DownloadItem.RUNNING }

    /** 主线程。新增一条正在下载的记录（排在最前）。 */
    fun begin(
        app: Context,
        name: String,
        mime: String,
        total: Long,
        envId: String?,
        envName: String?,
        url: String?,
        pageUrl: String?
    ): DownloadItem {
        ensureLoaded(app)
        fun web(u: String?) = u?.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
        val item = DownloadItem(++seq, name, mime, envId, envName, web(url), web(pageUrl)?.takeIf { it != url })
        item.total = total
        lastProgressBucket[item.id] = -1L
        items.add(0, item)
        // 超过上限时丢掉最老的、已结束的记录
        while (items.size > MAX_ITEMS) {
            val idx = items.indexOfLast { it.state != DownloadItem.RUNNING }
            if (idx < 0) break
            items.removeAt(idx)
        }
        persist(app)
        listener?.onListChanged()
        DownloadService.sync(app)
        return item
    }

    /** 任意线程。下载线程每读一块数据、进度变化时调用。 */
    fun progress(item: DownloadItem, done: Long) {
        // 下载线程先合并通知，再投递主线程；避免每读取一个小数据块都排队刷新 UI。
        val bucket = if (item.total > 0L) {
            (done.toDouble() * 100.0 / item.total.toDouble()).toInt().coerceIn(0, 100).toLong()
        } else {
            done / (256L * 1024L)
        }
        val previous = lastProgressBucket.put(item.id, bucket)
        if (previous == bucket) return
        main.post {
            if (item.state != DownloadItem.RUNNING) return@post
            item.done = done
            // 速度跟着进度回调算，两次采样至少隔 500 毫秒；不加定时器
            val now = SystemClock.elapsedRealtime()
            if (item.speedAt == 0L) {
                item.speedAt = now
                item.speedDone = done
            } else if (now - item.speedAt >= 500L) {
                item.speed = (done - item.speedDone) * 1000L / (now - item.speedAt)
                item.speedAt = now
                item.speedDone = done
            }
            listener?.onItemChanged(item)
        }
    }

    /** 任意线程。下载结束：saved 为 null 表示失败或被取消。 */
    fun finish(app: Context, item: DownloadItem, saved: Downloads.Saved?) {
        lastProgressBucket.remove(item.id)
        main.post {
            when {
                saved != null -> {
                    item.state = DownloadItem.DONE
                    item.done = saved.bytes
                    item.total = saved.bytes
                    item.uri = saved.uri
                    item.path = saved.path
                }
                item.cancelled -> item.state = DownloadItem.CANCELED
                else -> item.state = DownloadItem.FAILED
            }
            persist(app)
            listener?.onItemChanged(item)
            DownloadService.sync(app)
        }
    }

    /** 删除一条记录；deleteFile 为 true 时同时删除“下载”文件夹里的文件（只有 Android 10+ 保存的才有地址）。 */
    fun remove(app: Context, item: DownloadItem, deleteFile: Boolean) {
        if (item.state == DownloadItem.RUNNING) return
        if (deleteFile) {
            item.path?.let { File(it).delete() }
            item.uri?.let {
                try { app.contentResolver.delete(Uri.parse(it), null, null) } catch (e: Exception) { }
            }
        }
        items.remove(item)
        persist(app)
        listener?.onListChanged()
    }

    /** 主线程。批量删除已结束的记录：记录只写一次盘；删文件放到一次性后台线程，避免卡界面。 */
    fun removeMany(app: Context, selected: List<DownloadItem>, deleteFile: Boolean) {
        val targets = selected.filter { it.state != DownloadItem.RUNNING }
        if (targets.isEmpty()) return
        if (deleteFile) {
            val paths = targets.mapNotNull { it.path }
            val uris = targets.mapNotNull { it.uri }
            Thread {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                for (p in paths) File(p).delete()
                for (u in uris) {
                    try { app.contentResolver.delete(Uri.parse(u), null, null) } catch (e: Exception) { }
                }
            }.start()
        }
        items.removeAll(targets.toHashSet())
        persist(app)
        listener?.onListChanged()
    }

    /** 主线程。文件已经改名成功后，同步记录里的名字。 */
    fun rename(app: Context, item: DownloadItem, newName: String) {
        item.name = newName
        persist(app)
        listener?.onItemChanged(item)
    }

    /**
     * 主线程。删账号 / 清网站数据时：删掉这个账号已结束的记录（文件保留）；
     * 还在下载的不打断，只去掉账号归属。
     */
    fun removeEnv(app: Context, envId: String) {
        ensureLoaded(app)
        if (items.none { it.envId == envId }) return
        items.removeAll { it.envId == envId && it.state != DownloadItem.RUNNING }
        for (item in items) {
            if (item.envId != envId) continue
            item.envId = null
            item.envName = null
        }
        persist(app)
        listener?.onListChanged()
    }

    /** 清掉所有已结束的记录（文件保留）。 */
    fun clearFinished(app: Context) {
        items.removeAll { it.state != DownloadItem.RUNNING }
        persist(app)
        listener?.onListChanged()
    }
}
