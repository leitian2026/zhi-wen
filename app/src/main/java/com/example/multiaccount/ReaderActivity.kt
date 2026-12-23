package com.example.multiaccount

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/** 仅显示 GeckoView 提取结果的独立阅读页；不会加载或修改原网页。 */
class ReaderActivity : Activity() {
    private class Article(
        val title: String,
        val url: String,
        val body: String,
        val filter: Int,
        val wordCount: Int
    ) {
        /** 第一次打开时分块，旋转屏幕等重建页面时复用。 */
        val blocks: List<String> by lazy { splitBlocks(body) }
    }

    private class Palette(
        val page: Int,
        val bar: Int,
        val title: Int,
        val body: Int,
        val muted: Int,
        val accent: Int
    )

    private var article: Article? = null
    private lateinit var palette: Palette
    private var bodySizeSp = DEFAULT_SIZE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val current = pending
        if (current == null) {
            finish()
            return
        }
        article = current
        bodySizeSp = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat(KEY_SIZE, DEFAULT_SIZE).coerceIn(MIN_SIZE, MAX_SIZE)

        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        palette = if (dark) {
            Palette(
                Color.rgb(24, 25, 27), Color.rgb(32, 34, 37), Color.rgb(228, 228, 224),
                Color.rgb(204, 204, 198), Color.rgb(140, 142, 146), Color.rgb(138, 180, 248)
            )
        } else {
            Palette(
                Color.rgb(250, 248, 242), Color.WHITE, Color.rgb(32, 35, 39),
                Color.rgb(48, 49, 47), Color.rgb(112, 118, 124), Color.rgb(45, 92, 145)
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.page)
        }
        Ui.applyInsets(root)

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(palette.bar)
        }
        val list = ListView(this)
        val adapter = BlockAdapter(current.blocks)
        toolbar.addView(action("‹", "返回") { finish() }, LinearLayout.LayoutParams(dp(42), dp(42)))
        toolbar.addView(TextView(this).apply {
            text = "阅读模式"
            textSize = 17f
            setTextColor(palette.title)
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        toolbar.addView(action("A−", "缩小字号") { changeFont(-1f, adapter) }, LinearLayout.LayoutParams(dp(42), dp(42)))
        toolbar.addView(action("A+", "放大字号") { changeFont(1f, adapter) }, LinearLayout.LayoutParams(dp(42), dp(42)))
        toolbar.addView(action("复制", "复制正文") { copyBody() }, LinearLayout.LayoutParams(dp(54), dp(42)))
        root.addView(toolbar)

        // 宽屏（平板、横屏）两侧留白，正文限宽；屏幕尺寸变化时页面会重建，这里只算一次
        val side = maxOf(dp(22), dp((resources.configuration.screenWidthDp - MAX_WIDTH_DP) / 2))
        list.apply {
            id = android.R.id.list // 固定 id：重建页面时系统恢复阅读位置
            divider = null
            dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            clipToPadding = false
            setPadding(side, dp(26), side, dp(48))
            addHeaderView(header(current), null, false)
            this.adapter = adapter
        }
        root.addView(list, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)

        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = palette.bar
            window.navigationBarColor = palette.page
        }
        if (dark) Ui.lightSystemBarIcons(window) else Ui.darkSystemBarIcons(window)
    }

    override fun onDestroy() {
        // 真正关闭时释放正文；旋转等重建（isFinishing 为 false）时保留
        if (isFinishing && pending === article) pending = null
        super.onDestroy()
    }

    private fun header(current: Article): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply {
            text = current.title.ifBlank { "阅读模式" }
            textSize = 25f
            setTextColor(palette.title)
            typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(dp(3).toFloat(), 1.05f)
        })
        addView(TextView(context).apply {
            text = current.url
            textSize = 12f
            setTextColor(palette.muted)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(12), 0, dp(8))
        })
        val method = when (current.filter) {
            FILTER_READER -> "已按阅读模式过滤正文"
            FILTER_MAYBE_FULL -> "此页不适合阅读模式，内容可能是整页文字（含菜单、页脚）"
            FILTER_FULL -> "整页文字，未过滤（含菜单、页脚）"
            else -> "无法判断是否已过滤"
        }
        addView(TextView(context).apply {
            text = if (current.wordCount > 0) "$method · 约 ${current.wordCount} 词" else method
            textSize = 12f
            setTextColor(palette.muted)
            setPadding(0, 0, 0, dp(22))
        })
    }

    /** ListView 只为屏幕上可见的分块建视图、排版，滚出去的视图复用。 */
    private inner class BlockAdapter(private val blocks: List<String>) : BaseAdapter() {
        override fun getCount(): Int = blocks.size
        override fun getItem(position: Int): Any = blocks[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView as? TextView ?: blockView()
            view.textSize = bodySizeSp
            view.text = blocks[position]
            return view
        }

        private fun blockView(): TextView = TextView(this@ReaderActivity).apply {
            setTextColor(palette.body)
            setLineSpacing(dp(7).toFloat(), 1.12f)
            includeFontPadding = false
            setPadding(0, 0, 0, dp(18))
            setTextIsSelectable(true)
            // 列表复用的可选择文本重新挂上来后要重置一次，否则长按可能选不中
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    setTextIsSelectable(false)
                    setTextIsSelectable(true)
                }

                override fun onViewDetachedFromWindow(v: View) {}
            })
        }
    }

    private fun action(label: String, description: String, click: () -> Unit): View =
        TextView(this).apply {
            text = label
            textSize = if (label.length > 2) 13f else 17f
            gravity = Gravity.CENTER
            setTextColor(palette.accent)
            contentDescription = description
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        }

    private fun changeFont(delta: Float, adapter: BaseAdapter) {
        val size = (bodySizeSp + delta).coerceIn(MIN_SIZE, MAX_SIZE)
        if (size == bodySizeSp) return
        bodySizeSp = size
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(KEY_SIZE, size).apply()
        adapter.notifyDataSetChanged()
    }

    private fun copyBody() {
        val body = article?.body ?: return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("网页正文", body))
            Toast.makeText(this, "正文已复制", Toast.LENGTH_SHORT).show()
        } catch (_: RuntimeException) {
            // 超过系统剪贴板的传输上限
            Toast.makeText(this, "正文太长，无法整篇复制，请长按分段复制", Toast.LENGTH_LONG).show()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        /** 阅读模式过滤过的正文。 */
        const val FILTER_READER = 0
        /** 页面不适合阅读模式，内核可能退回整页提取。 */
        const val FILTER_MAYBE_FULL = 1
        /** 明确按整页提取。 */
        const val FILTER_FULL = 2
        /** 页面信息读取失败。 */
        const val FILTER_UNKNOWN = 3

        private const val PREFS = "reader"
        private const val KEY_SIZE = "size"
        private const val DEFAULT_SIZE = 18f
        private const val MIN_SIZE = 14f
        private const val MAX_SIZE = 26f
        private const val MAX_WIDTH_DP = 680
        private const val MAX_BLOCK = 1500
        private const val BREAKS = "。！？；.!?; "

        /** 当前阅读页的内容。只在内存里，只在主线程读写。 */
        private var pending: Article? = null

        fun open(activity: Activity, title: String, url: String, body: String, filter: Int, wordCount: Int) {
            pending = Article(title, url, body, filter, wordCount)
            activity.startActivity(Intent(activity, ReaderActivity::class.java))
        }

        /** 空行分段；相邻的行合在一块里并保留换行；超长的行在标点处切开。 */
        private fun splitBlocks(body: String): List<String> {
            val blocks = ArrayList<String>()
            val block = StringBuilder()
            fun flush() {
                if (block.isNotEmpty()) {
                    blocks.add(block.toString())
                    block.setLength(0)
                }
            }
            for (raw in body.lineSequence()) {
                val line = raw.trimEnd()
                if (line.isEmpty()) {
                    flush()
                    continue
                }
                if (block.length + line.length > MAX_BLOCK) flush()
                var start = 0
                while (line.length - start > MAX_BLOCK) {
                    var end = start + MAX_BLOCK
                    var cut = end - 1
                    while (cut > start + MAX_BLOCK / 2 && line[cut] !in BREAKS) cut--
                    if (line[cut] in BREAKS) end = cut + 1
                    // 不把一个代理对（表情等）拆成两半
                    if (Character.isHighSurrogate(line[end - 1])) end--
                    blocks.add(line.substring(start, end))
                    start = end
                }
                if (block.isNotEmpty()) block.append('\n')
                block.append(line, start, line.length)
            }
            flush()
            return blocks
        }
    }
}
