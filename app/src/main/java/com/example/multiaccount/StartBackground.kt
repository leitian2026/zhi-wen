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
 * 联网只在：当天第一次显示起始页、用户打开壁纸中心。当天取到的列表和图片缓存下来，同一天不重复下载。
 * 在壁纸中心选的图只用到当天，第二天起始页自动换成新图；打开“固定背景图”后一直用当前这张。失败不缓存、不自动重试。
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
    /** 现在铺着的是必应的哪一张（urlbase），壁纸中心的“当前壁纸”标记用。 */
    private const val KEY_CURRENT = "current"
    /** 开关关掉之前的模式，再打开时还原。 */
    private const val KEY_LAST = "last"
    private const val KEY_PINNED = "pinned"
    /** 背景模糊百分比，0 = 清晰原图。 */
    private const val KEY_BLUR = "blur_percent"
    /** 0.31.0 存的是 0–10 档，只在还没有百分比时读一次。 */
    private const val KEY_BLUR_OLD = "blur"
    const val BLUR_MAX = 100
    private const val BLUR_DEFAULT = 50
    /** 100% 时的模糊半径是图片长边的 1 / BLUR_SPAN。 */
    private const val BLUR_SPAN = 24
    /** 半径够大时先缩图再模糊，最多缩到 1 / BLUR_SHRINK_MAX。 */
    private const val BLUR_SHRINK_MAX = 4f
    /** 图片平均亮度低于这个值（0–255）时起始页用白字。 */
    private const val DARK_BELOW = 150

    /** 必应接口最多能往前取这么多张。 */
    private const val BING_COUNT = 8
    private const val BING_HOST = "https://cn.bing.com"
    private const val MAX_JSON = 200 * 1024
    private const val MAX_IMAGE = 8 * 1024 * 1024
    private const val MAX_ALBUM_SIDE = 2160

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(context: Context): Int = prefs(context).getInt(KEY_MODE, OFF)

    /** 起始页背景开关。打开时还原上次的模式，默认必应；必应图还没下载过就允许再联网取一次。 */
    fun setEnabled(context: Context, on: Boolean) {
        val p = prefs(context)
        val old = mode(context)
        if (on == (old != OFF)) return
        if (!on) {
            p.edit().putInt(KEY_LAST, old).putInt(KEY_MODE, OFF).apply()
            return
        }
        var next = p.getInt(KEY_LAST, BING)
        if (next == ALBUM && !file(context, ALBUM).isFile) next = BING
        val editor = p.edit().putInt(KEY_MODE, next)
        if (next == BING && !file(context, BING).isFile) editor.remove(KEY_DAY)
        editor.apply()
    }

    fun blurPercent(context: Context): Int {
        val p = prefs(context)
        val old = p.getInt(KEY_BLUR_OLD, BLUR_DEFAULT / 10) * 10
        return p.getInt(KEY_BLUR, old).coerceIn(0, BLUR_MAX)
    }

    fun setBlurPercent(context: Context, percent: Int) {
        prefs(context).edit().putInt(KEY_BLUR, percent.coerceIn(0, BLUR_MAX)).apply()
    }

    /** 只在后台线程调用：按百分比生成模糊图，0 原样返回。不改动 [source]。 */
    fun blurred(source: Bitmap, percent: Int): Bitmap {
        if (percent <= 0) return source
        val longest = maxOf(source.width, source.height)
        // 原图上的模糊半径，和百分比成正比，所以每 1% 都不一样
        val wanted = longest.toFloat() * percent / (BLUR_MAX * BLUR_SPAN)
        val factor = (wanted / 3f).coerceIn(1f, BLUR_SHRINK_MAX)
        val small = shrink(source, (longest / factor).toInt())
        val radius = wanted * maxOf(small.width, small.height) / longest
        val width = small.width
        val height = small.height
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== source) small.recycle()
        val temp = IntArray(pixels.size)
        // 横竖各做三遍均值模糊，效果接近高斯模糊
        repeat(3) {
            boxBlur(pixels, temp, height, width, width, 1, radius)
            boxBlur(temp, pixels, width, height, 1, width, radius)
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /** 只在后台线程调用：图片整体偏暗返回 true。 */
    fun isDark(source: Bitmap): Boolean {
        val small = shrink(source, 32)
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        if (small !== source) small.recycle()
        var sum = 0L
        for (p in pixels) sum += (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
        return sum / pixels.size < DARK_BELOW
    }

    /** 长边缩到 [side]。每次最多缩一半，避免一步缩太多出现锯齿。 */
    private fun shrink(source: Bitmap, side: Int): Bitmap {
        var current = source
        while (maxOf(current.width, current.height) > side) {
            val longest = maxOf(current.width, current.height)
            val target = maxOf(side, longest / 2)
            val next = Bitmap.createScaledBitmap(
                current,
                maxOf(1, current.width * target / longest),
                maxOf(1, current.height * target / longest),
                true
            )
            if (current !== source) current.recycle()
            current = next
        }
        return current
    }

    /**
     * 一个方向的均值模糊：[lines] 行，每行 [length] 个像素，用滑动累加，耗时和半径无关。
     * [radius] 可以带小数：窗口两端外侧的像素按小数部分计权。
     */
    private fun boxBlur(
        from: IntArray,
        to: IntArray,
        lines: Int,
        length: Int,
        lineStep: Int,
        step: Int,
        radius: Float
    ) {
        val whole = radius.toInt()
        val part = ((radius - whole) * 256).toInt()
        val total = (whole * 2 + 1) * 256 + part * 2
        for (line in 0 until lines) {
            val base = line * lineStep
            var r = 0
            var g = 0
            var b = 0
            for (i in -whole..whole) {
                val p = from[base + i.coerceIn(0, length - 1) * step]
                r += Color.red(p)
                g += Color.green(p)
                b += Color.blue(p)
            }
            for (i in 0 until length) {
                val left = from[base + maxOf(i - whole - 1, 0) * step]
                val right = from[base + minOf(i + whole + 1, length - 1) * step]
                to[base + i * step] = Color.rgb(
                    (r * 256 + (Color.red(left) + Color.red(right)) * part) / total,
                    (g * 256 + (Color.green(left) + Color.green(right)) * part) / total,
                    (b * 256 + (Color.blue(left) + Color.blue(right)) * part) / total
                )
                val drop = from[base + maxOf(i - whole, 0) * step]
                r += Color.red(right) - Color.red(drop)
                g += Color.green(right) - Color.green(drop)
                b += Color.blue(right) - Color.blue(drop)
            }
        }
    }

    fun pinned(context: Context): Boolean = prefs(context).getBoolean(KEY_PINNED, false)

    fun setPinned(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_PINNED, on).apply()
    }

    /** 固定开着且已经有必应图：不再自动换。还没有图时照常取第一张。 */
    private fun keepBing(context: Context) = pinned(context) && file(context, BING).isFile

    fun currentBing(context: Context): String? =
        if (mode(context) == BING) prefs(context).getString(KEY_CURRENT, null) else null

    /** 模式或图片变了，这个值就变，界面据此决定要不要重新解码。 */
    fun key(context: Context): String = "${mode(context)}:${prefs(context).getInt(KEY_VERSION, 0)}"

    fun file(context: Context, mode: Int): File =
        File(File(context.filesDir, "start_bg"), if (mode == ALBUM) "album.jpg" else "bing.jpg")

    private fun today(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    /** 今天还没自动取过就返回 true，并记下今天已经试过（不管成败，当天不再自动联网）。 */
    fun claimDailyFetch(context: Context): Boolean {
        if (keepBing(context)) return false
        val today = today()
        if (prefs(context).getString(KEY_DAY, null) == today) return false
        prefs(context).edit().putString(KEY_DAY, today).apply()
        return true
    }

    /** 必应的一张图。 */
    class Wallpaper(val date: String, val place: String, val owner: String, val base: String)

    private fun cacheDir(context: Context) = File(File(context.filesDir, "start_bg"), "cache")

    private fun listFile(context: Context) = File(cacheDir(context), "list.json")

    /** 只在后台线程调用：当天的 8 张图。当天取过就读缓存；取到新一天的列表时清掉旧缓存。 */
    @Synchronized
    fun wallpapers(context: Context): List<Wallpaper> {
        val cache = listFile(context)
        val today = today()
        runCatching {
            val saved = JSONObject(cache.readText())
            if (saved.getString("day") == today) return parse(saved)
        }
        val bytes = download("$BING_HOST/HPImageArchive.aspx?format=js&idx=0&n=$BING_COUNT&mkt=zh-CN", MAX_JSON)
        val json = JSONObject(String(bytes, Charsets.UTF_8)).put("day", today)
        val list = parse(json)
        cacheDir(context).listFiles()?.forEach { it.delete() }
        replace(cache) { it.writeText(json.toString()) }
        return list
    }

    private fun parse(json: JSONObject): List<Wallpaper> {
        val images = json.getJSONArray("images")
        val list = ArrayList<Wallpaper>(images.length())
        for (i in 0 until images.length()) {
            val item = images.getJSONObject(i)
            val base = item.getString("urlbase")
            if (!base.startsWith("/")) continue
            // copyright 的格式是“地点说明 (© 作者/图库)”
            val text = item.optString("copyright")
            val cut = text.indexOf('©')
            val place = if (cut < 0) text else text.substring(0, cut).trimEnd(' ', '(', '（')
            val owner = if (cut < 0) "" else text.substring(cut).trimEnd(' ', ')', '）')
            list.add(Wallpaper(item.optString("enddate"), place.trim(), owner, base))
        }
        if (list.isEmpty()) throw IOException("返回内容无效")
        return list
    }

    /** 只在后台线程调用：这张图在应用内的缓存，没有才下载。 */
    fun image(context: Context, item: Wallpaper): File {
        val metrics = context.resources.displayMetrics
        val size = if (metrics.widthPixels > metrics.heightPixels) "1920x1080" else "1080x1920"
        val target = File(cacheDir(context), item.base.replace(Regex("[^A-Za-z0-9]"), "_") + "_$size.jpg")
        if (target.isFile) return target
        val bytes = download("$BING_HOST${item.base}_$size.jpg", MAX_IMAGE)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("返回的不是图片")
        replace(target) { it.writeBytes(bytes) }
        return target
    }

    /** 只在后台线程调用：当天第一次显示起始页时换成最新一张。下载期间用户改过背景就不覆盖。失败抛异常，旧图保留。 */
    fun fetchDaily(context: Context) {
        val before = key(context)
        val item = wallpapers(context)[0]
        val source = image(context, item)
        synchronized(this) {
            if (key(context) == before && mode(context) == BING && !keepBing(context)) select(context, item, source)
        }
    }

    /** 只在后台线程调用：把缓存里的这张设为起始页背景，今天内不再自动换。 */
    @Synchronized
    fun select(context: Context, item: Wallpaper, source: File) {
        replace(file(context, BING)) { source.copyTo(it, overwrite = true) }
        saved(context, BING) {
            putInt(KEY_MODE, BING).putString(KEY_DAY, today()).putString(KEY_CURRENT, item.base)
        }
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
        saved(context, ALBUM) { putInt(KEY_MODE, ALBUM) }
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
        // 临时文件名每次不同，两个线程同时写同一张图也不会互相踩
        val temp = File(target.path + "." + System.nanoTime() + ".tmp")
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
 * 只在系统重画这两个视图时执行；模糊图事先生成好，这里只画。
 */
class WindowImageDrawable(
    private val bitmap: Bitmap,
    private val host: View,
    private val window: View
) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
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
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
