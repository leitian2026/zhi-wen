package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

/**
 * 一个环境对应一个浏览页面。会话的 contextId = 环境 id，Cookie、本地存储、缓存都按它隔离。
 * 所有更新都由 GeckoView 的回调或用户点击触发；没有定时器，没有后台工作。
 *
 * 布局：顶部是「环境名 + 地址栏」，中间是网页（或起始页），底部是「后退 前进 起始页 刷新 更多」。
 */
class BrowserActivity : Activity() {

    private lateinit var store: EnvStore
    private lateinit var envId: String
    private lateinit var geckoView: GeckoView
    private lateinit var session: GeckoSession
    private lateinit var urlInput: EditText
    private lateinit var backButton: ImageView
    private lateinit var forwardButton: ImageView
    private lateinit var progress: ProgressBar
    private lateinit var startPage: View
    private lateinit var bottomBar: LinearLayout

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

        // 顶栏：当前环境名 + 地址栏
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.WHITE)
        }
        topBar.addView(envChip(name), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)
        ))
        urlInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            hint = "搜索或输入网址"
            setTextColor(INK)
            setHintTextColor(MUTED)
            textSize = 14f
            setSingleLine(true)
            setSelectAllOnFocus(true)
            setPadding(dp(16), 0, dp(16), 0)
            background = rounded(FIELD, 20)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    loadFromInput()
                    true
                } else false
            }
            // 输入网址时收起底栏，让出空间；失去焦点后恢复
            setOnFocusChangeListener { _, hasFocus ->
                bottomBar.visibility = if (hasFocus) View.GONE else View.VISIBLE
            }
        }
        topBar.addView(urlInput, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
            leftMargin = dp(8)
        })
        root.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(BLUE)
            progressBackgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        }
        root.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(2)
        ))

        // 中间：网页 / 起始页
        val page = FrameLayout(this)
        geckoView = GeckoView(this)
        page.addView(geckoView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        startPage = buildStartPage(name)
        page.addView(startPage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.addView(page, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // 底栏：后退 前进 起始页 刷新 更多
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        bottomBar.addView(View(this).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
        ))
        backButton = iconButton(Icon.Kind.BACK, "后退") { if (canGoBackFlag) session.goBack() }
        forwardButton = iconButton(Icon.Kind.FORWARD, "前进") { if (canGoForwardFlag) session.goForward() }
        setNavEnabled(backButton, false)
        setNavEnabled(forwardButton, false)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cell = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f) }
        actions.addView(backButton, cell())
        actions.addView(forwardButton, cell())
        actions.addView(iconButton(Icon.Kind.HOME, "起始页") { session.loadUri(BLANK) }, cell())
        actions.addView(iconButton(Icon.Kind.REFRESH, "刷新") { session.reload() }, cell())
        actions.addView(iconButton(Icon.Kind.MORE, "更多") { showBrowserMenu() }, cell())
        bottomBar.addView(actions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ))
        root.addView(bottomBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        setContentView(root)
        Ui.darkSystemBarIcons(window)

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

    /** 顶栏左侧的环境名标签：同时登录多个账号时一眼看出当前是哪个环境。 */
    private fun envChip(name: String): TextView {
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(BLUE)
            setSize(dp(8), dp(8))
        }
        return TextView(this).apply {
            text = name
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(BLUE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(120)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(14), 0)
            compoundDrawablePadding = dp(6)
            setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null)
            background = rounded(CHIP, 18)
        }
    }

    private fun buildStartPage(name: String): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(245, 247, 250))
            setPadding(dp(24), 0, dp(24), dp(56))
        }
        page.addView(TextView(this).apply {
            text = name
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        page.addView(TextView(this).apply {
            text = "独立环境 · 登录状态单独保存"
            textSize = 13f
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })

        // 看起来是搜索框，点一下把焦点交给顶部地址栏，避免页面里出现第二个输入框
        val search = TextView(this).apply {
            text = "搜索或输入网址"
            textSize = 15f
            setTextColor(MUTED)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
            compoundDrawablePadding = dp(10)
            setCompoundDrawablesWithIntrinsicBounds(
                Icon(Icon.Kind.SEARCH, MUTED, dp(20)), null, null, null
            )
            background = rounded(Color.WHITE, 26).apply { setStroke(dp(1), DIVIDER) }
            setOnClickListener { focusUrl() }
        }
        page.addView(search, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(32) })

        val shortcuts = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        shortcuts.addView(shortcut("AI", "Claude", Color.rgb(204, 120, 92)) {
            session.loadUri("https://claude.ai")
        })
        page.addView(shortcuts, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(32) })
        return page
    }

    private fun shortcut(symbol: String, label: String, color: Int, action: () -> Unit): View {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { action() }
        }
        item.addView(TextView(this).apply {
            text = symbol
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(color, 16)
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        item.addView(TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(MUTED)
            setPadding(0, dp(7), 0, 0)
        })
        return item
    }

    private fun focusUrl() {
        urlInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(urlInput, 0)
    }

    private fun showBrowserMenu() {
        AlertDialog.Builder(this)
            .setItems(arrayOf("设置", "关闭当前环境")) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, SettingsActivity::class.java))
                    1 -> finish()
                }
            }.show()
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

    private fun iconButton(kind: Icon.Kind, description: String, onClick: () -> Unit) =
        ImageView(this).apply {
            setImageDrawable(Icon(kind, ICON, dp(24)))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = description
            background = ripple()
            setOnClickListener { onClick() }
        }

    /** 系统自带的圆形点按反馈。取不到就不加。 */
    private fun ripple(): Drawable? {
        val value = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, value, true)
        return if (value.resourceId != 0) getDrawable(value.resourceId) else null
    }

    private fun setNavEnabled(button: View, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.35f
    }

    private fun dp(value: Int) = Ui.dp(this, value)

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    companion object {
        const val EXTRA_ID = "env_id"
        const val EXTRA_NAME = "env_name"
        private const val BLANK = "about:blank"

        private val BLUE = Color.rgb(35, 105, 190)
        private val INK = Color.rgb(35, 45, 58)
        private val MUTED = Color.rgb(125, 135, 148)
        private val ICON = Color.rgb(55, 65, 80)
        private val FIELD = Color.rgb(238, 241, 245)
        private val CHIP = Color.rgb(230, 240, 252)
        private val DIVIDER = Color.rgb(228, 232, 237)
    }
}
