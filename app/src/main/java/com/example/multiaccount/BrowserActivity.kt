package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

/**
 * 一个环境对应一个浏览页面。会话的 contextId = 环境 id，Cookie、本地存储、缓存都按它隔离。
 * 所有更新都由 GeckoView 的回调或用户点击触发；没有定时器，没有后台工作。
 */
class BrowserActivity : Activity() {

    private lateinit var store: EnvStore
    private lateinit var envId: String
    private lateinit var geckoView: GeckoView
    private lateinit var session: GeckoSession
    private lateinit var urlInput: EditText
    private lateinit var backButton: TextView
    private lateinit var forwardButton: TextView
    private lateinit var progress: ProgressBar
    private lateinit var startPage: View

    private var canGoBackFlag = false
    private var canGoForwardFlag = false
    private var currentUrl: String? = null
    private var savedUrl: String? = null

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean
        ) {
            currentUrl = url
            val isStartPage = url == null || url == BLANK
            startPage.visibility = if (isStartPage) View.VISIBLE else View.GONE
            geckoView.visibility = if (isStartPage) View.INVISIBLE else View.VISIBLE
            if (!urlInput.hasFocus()) {
                urlInput.setText(if (isStartPage) "" else url)
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            canGoBackFlag = canGoBack
            setNavEnabled(backButton, canGoBack)
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            canGoForwardFlag = canGoForward
            setNavEnabled(forwardButton, canGoForward)
        }

        // target="_blank" / window.open：本版本没有多标签，直接在当前页面打开
        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            session.loadUri(uri)
            return null
        }
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            progress.progress = 0
            progress.visibility = View.VISIBLE
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            this@BrowserActivity.progress.progress = progress
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            progress.visibility = View.GONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = EnvStore(this)

        val id = intent.getStringExtra(EXTRA_ID)
        val name = intent.getStringExtra(EXTRA_NAME)
        if (id == null || name == null) {
            finish()
            return
        }
        envId = id
        savedUrl = store.load().firstOrNull { it.id == id }?.lastUrl

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        Ui.applyInsets(root)

        // 顶部标签栏
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), 0)
            setBackgroundColor(Color.rgb(238, 238, 238))
        }
        val tab = TextView(this).apply {
            text = "▯  $name     ×"
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Color.rgb(35, 35, 35))
            setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 16), 0)
            background = rounded(Color.WHITE, 8)
        }
        tabBar.addView(tab, LinearLayout.LayoutParams(Ui.dp(this, 220), Ui.dp(this, 42)))
        tabBar.addView(TextView(this).apply {
            text = "+"
            textSize = 27f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(35, 35, 35))
            setOnClickListener { showAddAddressDialog() }
        }, LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 42)))
        tabBar.addView(TextView(this).apply {
            text = "⋯"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(105, 105, 105))
        }, LinearLayout.LayoutParams(0, Ui.dp(this, 32), 1f))
        root.addView(tabBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48)
        ))

        // 地址栏和浏览器操作
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4))
            setBackgroundColor(Color.rgb(248, 248, 248))
        }
        val profile = TextView(this).apply {
            text = "●"
            textSize = 27f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(35, 112, 220))
        }
        toolbar.addView(profile, toolParams(42))
        backButton = toolbarButton("‹") { if (canGoBackFlag) session.goBack() }
        forwardButton = toolbarButton("›") { if (canGoForwardFlag) session.goForward() }
        toolbar.addView(backButton, toolParams(42))
        toolbar.addView(forwardButton, toolParams(42))
        toolbar.addView(toolbarButton("⌂") { session.loadUri(BLANK) }, toolParams(42))

        urlInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            hint = "搜索或键入 URL"
            setTextColor(Color.rgb(35, 35, 35))
            setHintTextColor(Color.rgb(105, 105, 105))
            textSize = 14f
            setSingleLine(true)
            setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 12), 0)
            background = rounded(Color.WHITE, 28)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    loadFromInput()
                    true
                } else false
            }
        }
        toolbar.addView(urlInput, LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f).apply {
            leftMargin = Ui.dp(this@BrowserActivity, 4)
            rightMargin = Ui.dp(this@BrowserActivity, 4)
        })
        toolbar.addView(toolbarButton("⟳") { session.reload() }, toolParams(42))
        toolbar.addView(toolbarButton("▢") {
            Toast.makeText(this, "当前只有一个标签页", Toast.LENGTH_SHORT).show()
        }, toolParams(42))
        toolbar.addView(toolbarButton("☰") { showBrowserMenu() }, toolParams(42))
        root.addView(toolbar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56)
        ))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 2)
        ))

        val page = FrameLayout(this)
        geckoView = GeckoView(this)
        page.addView(geckoView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        startPage = buildStartPage()
        page.addView(startPage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.addView(page, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
        Ui.lightSystemBarIcons(window)

        val settings = GeckoSessionSettings.Builder().contextId(id).build()
        session = GeckoSession(settings)
        session.setNavigationDelegate(navigationDelegate)
        session.setProgressDelegate(progressDelegate)
        session.open(Gecko.runtime(this))
        geckoView.setSession(session)
        session.loadUri(savedUrl ?: if (BrowserPrefs.openHome(this)) BrowserPrefs.homeUrl(this) else BLANK)
    }

    override fun onStart() {
        super.onStart()
        if (::session.isInitialized) session.setActive(true)
    }

    override fun onStop() {
        if (::session.isInitialized) {
            session.setActive(false)
            persistUrl()
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (::session.isInitialized) session.close()
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (::session.isInitialized && canGoBackFlag) session.goBack() else super.onBackPressed()
    }

    private fun buildStartPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(249, 251, 254), Color.rgb(226, 239, 250))
            )
            setPadding(Ui.dp(context, 22), Ui.dp(context, 22), Ui.dp(context, 22), Ui.dp(context, 24))
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val weather = TextView(this).apply {
            text = "☁  天气"
            textSize = 13f
            setTextColor(Color.rgb(90, 100, 110))
            setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 12), Ui.dp(context, 8))
            background = rounded(Color.rgb(255, 255, 255), 24).apply { setStroke(Ui.dp(context, 1), Color.rgb(224, 230, 236)) }
        }
        top.addView(weather, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(this).apply {
            text = "☷"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(35, 40, 45))
            setOnClickListener { startActivity(android.content.Intent(this@BrowserActivity, SettingsActivity::class.java)) }
        }, LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)))
        page.addView(top)

        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, Ui.dp(context, 70))
        }
        page.addView(center, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val squares = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val colors = listOf(
            Color.rgb(242, 80, 34), Color.rgb(127, 186, 0),
            Color.rgb(0, 164, 239), Color.rgb(255, 185, 0)
        )
        colors.forEachIndexed { index, color ->
            val square = View(this).apply { setBackgroundColor(color) }
            val params = LinearLayout.LayoutParams(Ui.dp(this, 15), Ui.dp(this, 15)).apply {
                rightMargin = Ui.dp(this@BrowserActivity, 2)
                bottomMargin = Ui.dp(this@BrowserActivity, 2)
            }
            if (index < 2) row1.addView(square, params) else row2.addView(square, params)
        }
        squares.addView(row1)
        squares.addView(row2)
        brand.addView(squares)
        brand.addView(TextView(this).apply {
            text = "Microsoft"
            textSize = 27f
            setTextColor(Color.rgb(115, 115, 115))
            setPadding(Ui.dp(context, 8), 0, 0, 0)
        })
        center.addView(brand)

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.WHITE, 30).apply {
                setStroke(Ui.dp(context, 1), Color.rgb(232, 235, 238))
            }
            elevation = Ui.dp(context, 3).toFloat()
            setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 12), 0)
        }
        val search = EditText(this).apply {
            hint = "搜索或键入 URL"
            textSize = 15f
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(Color.rgb(45, 45, 45))
            setHintTextColor(Color.rgb(125, 125, 125))
            background = null
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    val value = text.toString().trim()
                    if (value.isNotEmpty()) {
                        urlInput.setText(value)
                        loadFromInput()
                    }
                    true
                } else false
            }
        }
        searchRow.addView(search, LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1f))
        searchRow.addView(pageAction("▧") {
            Toast.makeText(this, "暂不支持以图搜图", Toast.LENGTH_SHORT).show()
        })
        searchRow.addView(pageAction("♩") {
            Toast.makeText(this, "暂不支持语音输入", Toast.LENGTH_SHORT).show()
        })
        center.addView(searchRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = Ui.dp(this@BrowserActivity, 42)
            leftMargin = Ui.dp(this@BrowserActivity, 2)
            rightMargin = Ui.dp(this@BrowserActivity, 2)
        })

        val shortcuts = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        shortcuts.addView(shortcut("★", "收藏夹", Color.rgb(35, 105, 220)) {
            Toast.makeText(this, "收藏夹功能暂未开放", Toast.LENGTH_SHORT).show()
        })
        shortcuts.addView(shortcut("AI", "claude", Color.rgb(195, 145, 112)) {
            session.loadUri("https://claude.ai")
        })
        shortcuts.addView(shortcut("+", "添加", Color.rgb(35, 45, 55)) {
            showAddAddressDialog()
        })
        center.addView(shortcuts, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = Ui.dp(this@BrowserActivity, 34) })
        return page
    }

    private fun shortcut(symbol: String, label: String, color: Int, action: () -> Unit): View {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), 0)
            setOnClickListener { action() }
        }
        val icon = TextView(this).apply {
            text = symbol
            textSize = if (symbol == "AI") 22f else 27f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(color)
            background = rounded(if (symbol == "AI") Color.rgb(207, 164, 132) else Color.WHITE, 12)
            elevation = Ui.dp(context, 1).toFloat()
        }
        item.addView(icon, LinearLayout.LayoutParams(Ui.dp(this, 58), Ui.dp(this, 58)))
        item.addView(TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(105, 110, 115))
            setPadding(0, Ui.dp(context, 7), 0, 0)
        })
        return item
    }

    private fun pageAction(symbol: String, action: () -> Unit) = TextView(this).apply {
        text = symbol
        textSize = 23f
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(35, 40, 45))
        setPadding(Ui.dp(context, 7), 0, Ui.dp(context, 7), 0)
        setOnClickListener { action() }
    }

    private fun showBrowserMenu() {
        AlertDialog.Builder(this)
            .setItems(arrayOf("设置", "新建标签页", "关闭当前环境")) { _, which ->
                when (which) {
                    0 -> startActivity(android.content.Intent(this, SettingsActivity::class.java))
                    1 -> session.loadUri(BLANK)
                    2 -> finish()
                }
            }.show()
    }

    private fun showAddAddressDialog() {
        val input = EditText(this).apply {
            hint = "输入网址或搜索内容"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(this).setTitle("打开网页").setView(input)
            .setPositiveButton("打开") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isNotEmpty()) {
                    urlInput.setText(value)
                    loadFromInput()
                }
            }
            .setNegativeButton("取消", null).show()
    }

    private fun persistUrl() {
        val url = currentUrl
        if (url != null && url != savedUrl && !url.startsWith("about:")) {
            store.updateUrl(envId, url)
            savedUrl = url
        }
    }

    private fun loadFromInput() {
        val text = urlInput.text.toString().trim()
        if (text.isEmpty()) return
        session.loadUri(normalize(text))
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlInput.windowToken, 0)
        urlInput.clearFocus()
        geckoView.requestFocus()
    }

    private fun normalize(input: String): String {
        if (input.contains("://") || input.startsWith("about:")) return input
        if (!input.contains(' ') && input.contains('.')) return "https://$input"
        return BrowserPrefs.searchUrl(this, input)
    }

    private fun toolbarButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 25f
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(35, 35, 35))
        setOnClickListener { onClick() }
    }

    private fun toolParams(width: Int) = LinearLayout.LayoutParams(
        Ui.dp(this, width), Ui.dp(this, 44)
    )

    private fun setNavEnabled(button: TextView, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.4f
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = Ui.dp(this@BrowserActivity, radiusDp).toFloat()
    }

    companion object {
        const val EXTRA_ID = "env_id"
        const val EXTRA_NAME = "env_name"
        private const val BLANK = "about:blank"
    }
}
