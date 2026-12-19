package com.example.multiaccount

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * 网页下载：GeckoView 通过 onExternalResponse 把整个响应交给应用，应用自己读 body 存成文件。
 * Android 10+ 存到公共的“下载”文件夹（MediaStore，不需要权限）；更老的系统存到应用自己的下载目录。
 * 只在用户点了下载之后在一个后台线程里读写一次，没有定时器和后台常驻工作。
 * 进度：复制数据时每涨 1% 回调一次（总大小不明时不回调），由调用方决定怎么显示。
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
        var safe = (name ?: "").replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "download" }
        if (!safe.contains('.')) {
            val ext = mimeOf(response)?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            if (ext != null) safe = "$safe.$ext"
        }
        return safe
    }

    /** 响应头里的总大小；没有或不合法返回 -1。 */
    private fun totalOf(response: WebResponse): Long =
        header(response, "content-length")?.trim()?.toLongOrNull()?.takeIf { it > 0 } ?: -1L

    /** 复制数据；总大小已知时，百分比每变一次调用一次 onProgress（最多 100 次）。 */
    private fun copy(input: InputStream, out: OutputStream, total: Long, onProgress: ((Int) -> Unit)?) {
        val buf = ByteArray(64 * 1024)
        var done = 0L
        var last = -1
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            done += n
            if (onProgress != null && total > 0) {
                val p = minOf(100L, done * 100 / total).toInt()
                if (p != last) {
                    last = p
                    onProgress(p)
                }
            }
        }
    }

    /** 阻塞，只能在后台线程调用。成功返回 true。无论成败都会关掉 body。 */
    fun save(app: Context, response: WebResponse, name: String, onProgress: ((Int) -> Unit)? = null): Boolean {
        val body = response.body ?: return false
        val total = totalOf(response)
        val mime = mimeOf(response)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', ""))
            ?: "application/octet-stream"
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
                        out.use { copy(input, it, total, onProgress) }
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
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
                    while (f.exists()) {
                        val base = name.substringBeforeLast('.', name)
                        val ext = name.substringAfterLast('.', "")
                        f = File(dir, if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext")
                        n++
                    }
                    f.outputStream().use { copy(input, it, total, onProgress) }
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }
}

/**
 * 下载通知：开始（不确定进度）、进度（每涨 1% 更新一次）、完成 / 失败。
 * 只在下载线程里随下载进度发出，没有定时器；点通知打开系统的“下载”列表。
 * 没有通知权限时 notify 什么也不会显示，下载照常进行。
 */
object DownloadNotice {
    private const val CHANNEL = "downloads"
    @Volatile private var channelReady = false

    private fun manager(app: Context): NotificationManager {
        val nm = app.getSystemService(NotificationManager::class.java)
        if (!channelReady) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "下载", NotificationManager.IMPORTANCE_LOW)
            )
            channelReady = true
        }
        return nm
    }

    private fun openDownloads(app: Context): PendingIntent {
        val intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            app, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /** percent < 0 表示不知道总大小，显示不确定进度条。 */
    fun progress(app: Context, id: Int, name: String, percent: Int) {
        try {
            val b = Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(name)
                .setContentText(if (percent >= 0) "$percent%" else "正在下载")
                .setProgress(100, maxOf(percent, 0), percent < 0)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setContentIntent(openDownloads(app))
            manager(app).notify(id, b.build())
        } catch (e: Exception) {
            // 通知发不出去不影响下载
        }
    }

    fun done(app: Context, id: Int, name: String, ok: Boolean) {
        try {
            val b = Notification.Builder(app, CHANNEL)
                .setSmallIcon(
                    if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error
                )
                .setContentTitle(name)
                .setContentText(if (ok) "下载完成，已保存到“下载”文件夹" else "下载失败")
                .setAutoCancel(true)
                .setContentIntent(openDownloads(app))
            manager(app).notify(id, b.build())
        } catch (e: Exception) {
            // 同上
        }
    }
}
