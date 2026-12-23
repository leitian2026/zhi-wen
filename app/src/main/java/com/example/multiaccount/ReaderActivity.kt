package com.example.multiaccount

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 仅显示 GeckoView 提取结果的独立阅读页；不会加载或修改原网页。 */
class ReaderActivity : Activity() {
    private lateinit var articleBody: TextView
    private var bodyText: String = ""
    private var bodySizeSp = 18f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bodyText = intent.getStringExtra(EXTRA_CONTENT).orEmpty()
        if (bodyText.isBlank()) {
            finish()
            return
        }
        val titleText = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "阅读模式" }
        val sourceUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        val wordCount = intent.getIntExtra(EXTRA_WORD_COUNT, -1)
        val readerable = intent.getBooleanExtra(EXTRA_READERABLE, false)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(250, 248, 242))
        }
        Ui.applyInsets(root)

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.WHITE)
        }
        toolbar.addView(action("‹", "返回") { finish() }, LinearLayout.LayoutParams(dp(42), dp(42)))
        toolbar.addView(TextView(this).apply {
            text = "阅读模式"
            textSize = 17f
            setTextColor(Color.rgb(40, 45, 52))
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        toolbar.addView(action("A−", "缩小字号") { changeFont(-1f) }, LinearLayout.LayoutParams(dp(42), dp(42)))
        toolbar.addView(action("A+", "放大字号") { changeFont(1f) }, LinearLayout.LayoutParams(dp(42), dp(42)))
        toolbar.addView(action("复制", "复制正文") { copyBody() }, LinearLayout.LayoutParams(dp(54), dp(42)))
        root.addView(toolbar)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(22), dp(26), dp(22), dp(48))
        }
        val article = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(20))
        }
        article.addView(TextView(this).apply {
            text = titleText
            textSize = 25f
            setTextColor(Color.rgb(32, 35, 39))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setLineSpacing(dp(3).toFloat(), 1.05f)
        })
        article.addView(TextView(this).apply {
            text = sourceUrl
            textSize = 12f
            setTextColor(Color.rgb(112, 118, 124))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(12), 0, dp(8))
        })
        val info = when {
            wordCount > 0 -> "约 $wordCount 词"
            !readerable -> "已使用通用正文提取"
            else -> "正文"
        }
        article.addView(TextView(this).apply {
            text = info
            textSize = 12f
            setTextColor(Color.rgb(130, 130, 125))
            setPadding(0, 0, 0, dp(22))
        })
        articleBody = TextView(this).apply {
            text = bodyText
            textSize = bodySizeSp
            setTextColor(Color.rgb(48, 49, 47))
            setLineSpacing(dp(7).toFloat(), 1.12f)
            setTextIsSelectable(true)
            includeFontPadding = false
        }
        article.addView(articleBody)
        scroll.addView(article)
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
    }

    private fun action(label: String, description: String, click: () -> Unit): View =
        TextView(this).apply {
            text = label
            textSize = if (label.length > 2) 13f else 17f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(45, 92, 145))
            contentDescription = description
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        }

    private fun changeFont(delta: Float) {
        bodySizeSp = (bodySizeSp + delta).coerceIn(14f, 26f)
        articleBody.textSize = bodySizeSp
    }

    private fun copyBody() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("网页正文", bodyText))
        Toast.makeText(this, "正文已复制", Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        const val EXTRA_TITLE = "reader_title"
        const val EXTRA_URL = "reader_url"
        const val EXTRA_CONTENT = "reader_content"
        const val EXTRA_WORD_COUNT = "reader_word_count"
        const val EXTRA_READERABLE = "reader_is_readerable"
    }
}
