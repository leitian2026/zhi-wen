package com.example.multiaccount

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.IOException

/**
 * 网页下载：GeckoView 通过 onExternalResponse 把整个响应交给应用，应用自己读 body 存成文件。
 * Android 10+ 存到公共的“下载”文件夹（MediaStore，不需要权限）；更老的系统存到应用自己的下载目录。
 * 只在用户点了下载之后在一个后台线程里读写一次，没有定时器和后台常驻工作。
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

    /** 阻塞，只能在后台线程调用。成功返回 true。无论成败都会关掉 body。 */
    fun save(app: Context, response: WebResponse, name: String): Boolean {
        val body = response.body ?: return false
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
                        out.use { input.copyTo(it) }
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
                    f.outputStream().use { input.copyTo(it) }
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }
}
