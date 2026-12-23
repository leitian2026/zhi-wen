package com.example.multiaccount

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import android.widget.FrameLayout
import android.widget.Toast
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/** Gecko 已经打开的视频克隆会话的系统画中画窗口。 */
@Suppress("UnsafeOptInUsageError")
class PictureInPictureActivity : Activity() {
    private var pipSession: GeckoSession? = null
    private lateinit var geckoView: GeckoView
    private var enteredPictureInPicture = false
    private var notifySourceOnClose = true
    private var cleaned = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val session = PictureInPictureHost.attachActivity(this)
        if (session == null) {
            finish()
            return
        }
        pipSession = session
        geckoView = GeckoView(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(geckoView, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        })
        try {
            geckoView.setSession(session)
            session.setActive(true)
        } catch (error: Exception) {
            Toast.makeText(this, "无法显示画中画视频", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (isFinishing || enteredPictureInPicture || pipSession == null) return
        val params = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
        val entered = runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
        if (entered) enteredPictureInPicture = true
        else {
            Toast.makeText(this, "系统未能开启画中画模式", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!isInPictureInPictureMode && enteredPictureInPicture) finish()
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode && !isFinishing) finish()
    }

    internal fun closeFromGecko() {
        notifySourceOnClose = false
        finish()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        if (cleaned) return
        cleaned = true
        val session = pipSession
        pipSession = null
        if (session != null) {
            if (::geckoView.isInitialized && geckoView.session === session) geckoView.releaseSession()
            runCatching { session.close() }
        }
        PictureInPictureHost.activityDestroyed(this, notifySourceOnClose)
    }
}

/** 唯一画中画窗口的进程内会话关联，不写盘、不启动后台任务。 */
@Suppress("UnsafeOptInUsageError")
internal object PictureInPictureHost {
    @Volatile private var sourceSession: GeckoSession? = null
    @Volatile private var pipActivity: java.lang.ref.WeakReference<PictureInPictureActivity>? = null
    @Volatile private var pipSession: GeckoSession? = null

    fun prepare(source: GeckoSession, tabId: String, clone: GeckoSession) {
        sourceSession = source
        pipSession = clone
    }

    fun attachActivity(activity: PictureInPictureActivity): GeckoSession? {
        pipActivity = java.lang.ref.WeakReference(activity)
        return pipSession
    }

    fun isSource(session: GeckoSession): Boolean = sourceSession === session
    fun hasActiveWindow(): Boolean = sourceSession != null

    fun closeFromGecko(source: GeckoSession) {
        if (sourceSession === source) pipActivity?.get()?.closeFromGecko()
    }

    fun closeForSource(source: GeckoSession) {
        if (sourceSession !== source) return
        val activity = pipActivity?.get()
        val clone = pipSession
        sourceSession = null
        pipActivity = null
        pipSession = null
        runCatching { source.sessionPictureInPicture.exit() }
        runCatching { source.sessionPictureInPicture.setKeepActive(false) }
        if (activity != null) activity.closeFromGecko()
        else clone?.let { runCatching { it.close() } }
    }

    fun cancelPrepare(source: GeckoSession) {
        if (sourceSession !== source) return
        val clone = pipSession
        sourceSession = null
        pipSession = null
        pipActivity = null
        clone?.let { runCatching { it.close() } }
    }

    fun activityDestroyed(activity: PictureInPictureActivity, notifySource: Boolean) {
        if (pipActivity?.get() !== activity) return
        val source = sourceSession
        sourceSession = null
        pipActivity = null
        pipSession = null
        if (source != null) {
            if (notifySource) runCatching { source.sessionPictureInPicture.exit() }
            runCatching { source.sessionPictureInPicture.setKeepActive(false) }
            source.setActive(false)
        }
    }
}
