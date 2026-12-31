package com.example.multiaccount

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.view.View
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 起始页背景图：关闭 / 必应每日图片 / 相册图片。
 * 必应图片只在两种情况下联网：当天第一次显示起始页、用户在设置里点选或点“换一张”。失败不重试。
 * 单独的偏好文件，不进备份（图片文件本身也不备份）。
 */
object StartBackground {
    const val OFF = 0
    const val BING = 1
    const val ALBUM = 2

    private const val PREFS = "start_bg"
    private const val KEY_MODE = "mode"
    private const val KEY_VERSION = "version"
    private const val KEY_DAY = "day"
    private const val KEY_INDEX = "index"

    /** 必应接口最多能往前取这么多张。 */
    private const val BING_COUNT = 8
    private const val BING_HOST = "https://cn.bing.com"
    private const val MAX_JSON = 200 * 1024
    private const val MAX_IMAGE = 8 * 1024 * 1024
    private const val MAX_ALBUM_SIDE = 2160

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(context: Context): Int = prefs(context).getInt(KEY_MODE, OFF)

    fun setMode(context: Context, mode: Int) {
        prefs(context).edit().putInt(KEY_MODE, mode).apply()
    }

    /** 模式或图片变了，这个值就变，界面据此决定要不要重新解码。 */
    fun key(context: Context): String = "${mode(context)}:${prefs(context).getInt(KEY_VERSION, 0)}"

    fun file(context: Context, mode: Int): File =
        File(File(context.filesDir, "start_bg"), if (mode == ALBUM) "album.jpg" else "bing.jpg")

    private fun today(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    /** 今天还没自动取过就返回 true，并记下今天已经试过（不管成败，当天不再自动联网）。 */
    fun claimDailyFetch(context: Context): Boolean {
        val today = today()
        if (prefs(context).getString(KEY_DAY, null) == today) return false
        prefs(context).edit().putString(KEY_DAY, today).apply()
        return true
    }

    /** 只在后台线程调用。next = false 取当天的图，true 换成更早的下一张（8 张轮换）。失败抛异常，旧图保留。 */
    @Synchronized
    fun fetchBing(context: Context, next: Boolean) {
        val index = if (next) (prefs(context).getInt(KEY_INDEX, 0) + 1) % BING_COUNT else 0
        val json = download("$BING_HOST/HPImageArchive.aspx?format=js&idx=$index&n=1&mkt=zh-CN", MAX_JSON)
        val base = JSONObject(String(json, Charsets.UTF_8))
            .getJSONArray("images").getJSONObject(0).getString("urlbase")
        if (!base.startsWith("/")) throw IOException("返回内容无效")
        val metrics = context.resources.displayMetrics
        val size = if (metrics.widthPixels > metrics.heightPixels) "1920x1080" else "1080x1920"
        val bytes = download("$BING_HOST${base}_$size.jpg", MAX_IMAGE)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("返回的不是图片")
        replace(file(context, BING)) { it.writeBytes(bytes) }
        saved(context, BING) { putInt(KEY_INDEX, index).putString(KEY_DAY, today()) }
    }

    /** 只在后台线程调用：把相册图片缩小后存一份到应用内，之后不再读原图。 */
    fun saveAlbum(context: Context, uri: Uri) {
        val bitmap = readScaled(context, uri) ?: throw IOException("无法读取图片")
        try {
            replace(file(context, ALBUM)) { out ->
                out.outputStream().use {
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) throw IOException("保存失败")
                }
            }
        } finally {
            bitmap.recycle()
        }
        saved(context, ALBUM) { this }
    }

    private fun saved(
        context: Context,
        mode: Int,
        extra: android.content.SharedPreferences.Editor.() -> android.content.SharedPreferences.Editor
    ) {
        val p = prefs(context)
        p.edit().extra().putInt(KEY_VERSION, p.getInt(KEY_VERSION, 0) + 1).apply()
    }

    /** 先写临时文件再改名，读的一方不会看到写了一半的图。 */
    private fun replace(target: File, write: (File) -> Unit) {
        target.parentFile?.mkdirs()
        val temp = File(target.path + ".tmp")
        try {
            write(temp)
            if (!temp.renameTo(target)) throw IOException("保存失败")
        } finally {
            temp.delete()
        }
    }

    private fun readScaled(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder 会按照片的方向信息摆正
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val side = maxOf(info.size.width, info.size.height)
                if (side > MAX_ALBUM_SIDE) {
                    decoder.setTargetSize(
                        maxOf(1, info.size.width * MAX_ALBUM_SIDE / side),
                        maxOf(1, info.size.height * MAX_ALBUM_SIDE / side)
                    )
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_ALBUM_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    private fun download(url: String, limit: Int): ByteArray {
        val client = AppNet.client.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("服务器返回 ${response.code}")
            val body = response.body ?: throw IOException("没有内容")
            return body.byteStream().use { readLimited(it, limit) }
        }
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > limit) throw IOException("内容过大")
            out.write(buffer, 0, n)
        }
    }
}

/**
 * 把同一张图按整个窗口居中裁剪，只画出 [host] 自己占的那一块，所以窗口底和起始页两层能对齐。
 * 图上盖一层半透明白，保证深色文字和图标看得清。只在系统重画这两个视图时执行。
 */
class WindowImageDrawable(
    private val bitmap: Bitmap,
    private val host: View,
    private val window: View
) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val location = IntArray(2)

    override fun draw(canvas: Canvas) {
        val width = window.width.toFloat()
        val height = window.height.toFloat()
        if (width <= 0f || height <= 0f) return
        host.getLocationInWindow(location)
        val scale = maxOf(width / bitmap.width, height / bitmap.height)
        canvas.save()
        canvas.clipRect(bounds)
        canvas.save()
        canvas.translate(
            (width - bitmap.width * scale) / 2f - location[0],
            (height - bitmap.height * scale) / 2f - location[1]
        )
        canvas.scale(scale, scale)
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        canvas.restore()
        canvas.drawColor(SCRIM)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE

    private companion object {
        /** 白色遮罩，数值越大图越淡。 */
        val SCRIM = Color.argb(140, 255, 255, 255)
    }
}
