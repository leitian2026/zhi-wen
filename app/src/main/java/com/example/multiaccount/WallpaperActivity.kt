package com.example.multiaccount

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * 壁纸中心：左右滑动看必应最近 8 张图，选一张设为起始页背景、下载，或改用相册图片。
 * 只解码当前和左右各一张；打开页面和滑动时才读缓存或联网，失败的图点一下才重试。
 */
class WallpaperActivity : Activity() {

    private class Card(val image: ImageView, val status: TextView, val badge: TextView)

    private val worker = Executors.newFixedThreadPool(2) { task ->
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }
    }

    private var items: List<StartBackground.Wallpaper> = emptyList()
    private val cards = ArrayList<Card>()
    private val loading = HashSet<Int>()
    private val failed = HashSet<Int>()
    private var page = 0
    private var listLoading = false
    private var busy = false

    /** 界面每重建一次加一，旧界面发起的解码结果丢掉。 */
    private var generation = 0

    private lateinit var body: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = savedInstanceState?.getInt(STATE_PAGE) ?: 0
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = BACKGROUND
            window.navigationBarColor = BACKGROUND
        }
        buildUi()
        Ui.lightSystemBarIcons(window)
        loadList()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_PAGE, page)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        buildUi()
        if (items.isNotEmpty()) showPages() else loadList()
    }

    private fun dp(value: Int) = Ui.dp(this, value)

    private fun label(text: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun iconButton(kind: Icon.Kind, description: String, onClick: () -> Unit) = ImageView(this).apply {
        setImageDrawable(Icon(kind, Color.WHITE, dp(24)))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = description
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        generation++
        cards.clear()
        loading.clear()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BACKGROUND)
        }
        Ui.applyInsets(root)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(8), dp(8), dp(8))
        }
        header.addView(label("壁纸中心", 21f).apply { typeface = Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(iconButton(Icon.Kind.IMAGE, "从相册选图") { chooseImage() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(iconButton(Icon.Kind.CLOSE, "关闭") { finish() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(header)
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(16))
        }
        buttons.addView(roundButton(Icon.Kind.DOWNLOAD, "下载这张图") { download() },
            LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(48) })
        buttons.addView(roundButton(Icon.Kind.CHECK, "设为起始页背景") { choose() },
            LinearLayout.LayoutParams(dp(56), dp(56)))
        root.addView(buttons)
        setContentView(root)
    }

    private fun roundButton(kind: Icon.Kind, description: String, onClick: () -> Unit) =
        iconButton(kind, description, onClick).apply { background = rounded(Color.rgb(62, 62, 66), 28) }

    private fun message(text: String, onClick: (() -> Unit)?) {
        body.removeAllViews()
        body.addView(label(text, 15f, Color.LTGRAY).apply {
            gravity = Gravity.CENTER
            setPadding(dp(32), 0, dp(32), 0)
            if (onClick != null) setOnClickListener { onClick() }
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun loadList() {
        message("正在获取图片…", null)
        if (listLoading) return
        listLoading = true
        val app = applicationContext
        worker.execute {
            val result = runCatching { StartBackground.wallpapers(app) }
            runOnUiThread {
                listLoading = false
                if (isDestroyed) return@runOnUiThread
                result.fold(
                    {
                        items = it
                        showPages()
                    },
                    { e -> message("没有取到图片：${e.message ?: "未知错误"}\n点一下重试") { loadList() } }
                )
            }
        }
    }

    private fun showPages() {
        cards.clear()
        loading.clear()
        failed.clear()
        page = page.coerceIn(0, items.size - 1)
        val screen = resources.displayMetrics.widthPixels
        val cardWidth = minOf(screen * 84 / 100, dp(640))
        val gap = dp(10)
        val pager = Pager(this, cardWidth + gap) { onPage(it) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // 两头留白，让第一张和最后一张也能停在中间
            val side = maxOf(0, (screen - cardWidth - gap) / 2)
            setPadding(side, 0, side, 0)
            clipToPadding = false
        }
        val current = StartBackground.currentBing(this)
        for (item in items) {
            val frame = FrameLayout(this).apply {
                background = rounded(Color.rgb(48, 48, 52), 16)
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dp(16).toFloat())
                    }
                }
            }
            val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            frame.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val status = label("", 14f, Color.LTGRAY).apply { gravity = Gravity.CENTER }
            frame.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            val badge = label("当前壁纸", 12f).apply {
                background = rounded(Color.argb(170, 0, 0, 0), 12)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                visibility = if (item.base == current) View.VISIBLE else View.GONE
            }
            frame.addView(badge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START).apply { setMargins(dp(12), dp(12), 0, 0) })
            frame.addView(caption(item), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            row.addView(frame, LinearLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginStart = gap / 2
                marginEnd = gap / 2
            })
            cards.add(Card(image, status, badge))
        }
        pager.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        body.removeAllViews()
        body.addView(pager, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        onPage(page)
        val start = page
        pager.post { pager.scrollTo(start * (cardWidth + gap), 0) }
    }

    private fun caption(item: StartBackground.Wallpaper) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(40), dp(16), dp(14))
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, Color.argb(190, 0, 0, 0)))
        val date = item.date
        if (date.length == 8) {
            addView(label("${date.substring(4, 6).trimStart('0')}月${date.substring(6).trimStart('0')}日", 13f))
        }
        addView(label(item.place, 17f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(4))
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesWithIntrinsicBounds(null, null, Icon(Icon.Kind.SEARCH, Color.WHITE, dp(18)), null)
            setOnClickListener { search(item.place) }
        })
        if (item.owner.isNotEmpty()) addView(label(item.owner, 12f, Color.LTGRAY))
    }

    /** 只保留当前和左右各一张的位图。 */
    private fun onPage(index: Int) {
        page = index
        for (i in cards.indices) {
            if (i < index - 1 || i > index + 1) cards[i].image.setImageDrawable(null)
        }
        loadImage(index)
        loadImage(index - 1)
        loadImage(index + 1)
    }

    private fun loadImage(index: Int) {
        val card = cards.getOrNull(index) ?: return
        if (card.image.drawable != null || index in failed || !loading.add(index)) return
        card.status.text = "加载中…"
        card.status.setOnClickListener(null)
        card.status.isClickable = false
        val item = items[index]
        val app = applicationContext
        val built = generation
        worker.execute {
            val result = runCatching<Bitmap> {
                BitmapFactory.decodeFile(StartBackground.image(app, item).path) ?: throw IOException("图片损坏")
            }
            runOnUiThread {
                if (isDestroyed || built != generation) return@runOnUiThread
                loading.remove(index)
                result.fold(
                    { bitmap ->
                        card.status.text = ""
                        // 解码期间已经滑远了就不挂上去
                        if (index >= page - 1 && index <= page + 1) card.image.setImageBitmap(bitmap)
                    },
                    {
                        failed.add(index)
                        card.status.text = "加载失败，点这里重试"
                        card.status.setPadding(dp(16), dp(16), dp(16), dp(16))
                        card.status.setOnClickListener {
                            failed.remove(index)
                            loadImage(index)
                        }
                    }
                )
            }
        }
    }

    private fun search(query: String) {
        if (query.isEmpty()) return
        setResult(RESULT_OK, Intent().putExtra(EXTRA_QUERY, query))
        finish()
    }

    private fun choose() {
        val item = items.getOrNull(page) ?: return
        val app = applicationContext
        runTask("正在设置…") {
            StartBackground.select(app, item, StartBackground.image(app, item))
            "已设为起始页背景" to true
        }
    }

    private fun download() {
        val item = items.getOrNull(page) ?: return
        val app = applicationContext
        runTask("正在下载…") {
            saveToDownloads(app, StartBackground.image(app, item), "bing_${item.date}.jpg")
            "已保存到下载文件夹" to false
        }
    }

    /** 同一时间只做一件；work 返回提示文字和是否关闭页面。 */
    private fun runTask(message: String, work: () -> Pair<String, Boolean>) {
        if (busy) return
        busy = true
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        val app = applicationContext
        worker.execute {
            val result = runCatching(work)
            runOnUiThread {
                busy = false
                val text = result.fold({ it.first }, { e -> "没有成功：${e.message ?: "未知错误"}" })
                Toast.makeText(app, text, Toast.LENGTH_SHORT).show()
                if (!isDestroyed && result.getOrNull()?.second == true) finish()
            }
        }
    }

    /** Android 10+ 存到公共“下载”文件夹；更老的系统存到应用自己的下载目录。 */
    private fun saveToDownloads(context: Context, source: File, name: String) {
        if (Build.VERSION.SDK_INT < 29) {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("没有存储空间")
            source.copyTo(File(dir, name), overwrite = true)
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "image/jpeg")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val resolver = context.contentResolver
        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("无法创建文件")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("无法写入文件")
            out.use { target -> source.inputStream().use { it.copyTo(target) } }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun chooseImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(intent, REQ_IMAGE)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "找不到文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQ_IMAGE) {
            @Suppress("DEPRECATION")
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        val image = data?.data ?: return
        if (resultCode != RESULT_OK) return
        val app = applicationContext
        runTask("正在保存图片…") {
            StartBackground.saveAlbum(app, image)
            "已设为起始页背景" to true
        }
    }

    /** 一次滑一张、停在正中的横向滚动。 */
    private class Pager(context: Context, private val step: Int, private val onPage: (Int) -> Unit) :
        HorizontalScrollView(context) {
        private var shown = -1
        private var downPage = 0
        private var flung = false

        init {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        private fun nearest() = (scrollX + step / 2) / step

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                downPage = nearest()
                flung = false
            }
            return super.dispatchTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val handled = super.onTouchEvent(ev)
            val action = ev.actionMasked
            if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && !flung) {
                smoothScrollTo(nearest() * step, 0)
            }
            return handled
        }

        override fun fling(velocityX: Int) {
            flung = true
            val target = (downPage + if (velocityX > 0) 1 else -1).coerceAtLeast(0)
            val max = maxOf(0, (getChildAt(0)?.width ?: 0) - width)
            smoothScrollTo(minOf(target * step, max), 0)
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            val page = nearest()
            if (page != shown) {
                shown = page
                onPage(page)
            }
        }
    }

    companion object {
        /** 点地点后的搜索词，交给浏览器界面在当前标签里搜索。 */
        const val EXTRA_QUERY = "query"
        private const val REQ_IMAGE = 4716
        private const val STATE_PAGE = "page"
        private val BACKGROUND = Color.rgb(32, 32, 34)
    }
}
