package com.example.multiaccount

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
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
 */
class BrowserActivity : Activity() {

    private lateinit var store: EnvStore
    private lateinit var envId: String
    private lateinit var geckoView: GeckoView
    private lateinit var session: GeckoSession
    private lateinit var urlInput: EditText
    private lateinit var backButton: Button
    private lateinit var forwardButton: Button
    private lateinit var progress: ProgressBar

    private var canGoBackFlag = false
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
            if (!urlInput.hasFocus()) {
                urlInput.setText(if (url == null || url == BLANK) "" else url)
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            canGoBackFlag = canGoBack
            setNavEnabled(backButton, canGoBack)
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            setNavEnabled(forwardButton, canGoForward)
        }

        // target="_blank" / window.open：本版本没有多标签，直接在当前页面打开
        override fun onNewSession(
            session: GeckoSession,
            uri: String
        ): GeckoResult<GeckoSession>? {
            session.loadUri(uri)
            return null
        }
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            progress.progress = 0
            progress.visibility = android.view.View.VISIBLE
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            this@BrowserActivity.progress.progress = progress
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            progress.visibility = android.view.View.GONE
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
            setBackgroundColor(Ui.BAR_COLOR)
        }
        Ui.applyInsets(root)

        val nameText = TextView(this).apply {
            text = name
            setTextColor(Color.LTGRAY)
            textSize = 12f
            setPadding(Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 12), 0)
        }
        root.addView(
            nameText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        backButton = toolButton("‹") { session.goBack() }
        forwardButton = toolButton("›") { session.goForward() }
        val reloadButton = toolButton("⟳") { session.reload() }
        urlInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            hint = "输入网址或搜索内容"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            textSize = 14f
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    loadFromInput()
                    true
                } else {
                    false
                }
            }
        }
        val goButton = toolButton("→") { loadFromInput() }
        row.addView(backButton)
        row.addView(forwardButton)
        row.addView(reloadButton)
        row.addView(urlInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(goButton)
        root.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        setNavEnabled(backButton, false)
        setNavEnabled(forwardButton, false)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = android.view.View.GONE
        }
        root.addView(
            progress,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 3))
        )

        geckoView = GeckoView(this)
        root.addView(
            geckoView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        setContentView(root)
        Ui.lightSystemBarIcons(window)

        val settings = GeckoSessionSettings.Builder()
            .contextId(id)
            .build()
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
        // 关掉会话，之后删除环境时才能把数据清干净
        if (::session.isInitialized) session.close()
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (::session.isInitialized && canGoBackFlag) {
            session.goBack()
        } else {
            super.onBackPressed()
        }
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

    private fun toolButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 18f
            setBackgroundColor(Color.TRANSPARENT)
            minWidth = Ui.dp(context, 40)
            minimumWidth = Ui.dp(context, 40)
            setOnClickListener { onClick() }
        }

    private fun setNavEnabled(button: Button, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.4f
    }

    companion object {
        const val EXTRA_ID = "env_id"
        const val EXTRA_NAME = "env_name"
        private const val BLANK = "about:blank"
    }
}
