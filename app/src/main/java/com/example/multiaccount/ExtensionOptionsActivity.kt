package com.example.multiaccount

import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.AllowOrDeny
import android.net.Uri
import android.content.Intent
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/** 在浏览器内显示已安装扩展声明的 options_ui 页面。 */
class ExtensionOptionsActivity : Activity() {
    private var session: GeckoSession? = null
    private var geckoView: GeckoView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        if (url.isNullOrBlank()) {
            finish()
            return
        }
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "扩展设置"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 8), Ui.dp(context, 16), Ui.dp(context, 8))
        }
        header.addView(TextView(this).apply {
            text = "‹"
            textSize = 28f
            setTextColor(Color.rgb(35, 45, 58))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)))
        header.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(Color.rgb(35, 45, 58))
            maxLines = 1
        })
        root.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val view = GeckoView(this)
        geckoView = view
        root.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
        Ui.lightSystemBarIcons(window)

        val page = GeckoSession()
        session = page
        // 设置页会话不属于任何账号：里面的网页链接交给浏览器，先选账号再打开
        page.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny>? {
                if (!isWebUrl(request.uri)) return null
                if (request.hasUserGesture) openInBrowser(request.uri)
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (isWebUrl(uri)) openInBrowser(uri)
                return null
            }
        })
        page.open(Gecko.runtime(this))
        view.setSession(page)
        page.loadUri(url)
    }

    private fun isWebUrl(url: String) =
        url.startsWith("http://", true) || url.startsWith("https://", true)

    private fun openInBrowser(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url), this, BrowserActivity::class.java))
    }

    override fun onDestroy() {
        geckoView?.releaseSession()
        session?.close()
        session = null
        geckoView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "com.example.multiaccount.extra.EXTENSION_OPTIONS_URL"
        const val EXTRA_TITLE = "com.example.multiaccount.extra.EXTENSION_OPTIONS_TITLE"
    }
}
