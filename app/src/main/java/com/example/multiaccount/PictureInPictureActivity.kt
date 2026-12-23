package com.example.multiaccount

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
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
    private var stopped = false
    private var returnOnResume = false
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val session = PictureInPictureHost.attachActivity(this)
        if (session == null) {
            finishAndRemoveTask()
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
            // 不加载空白页，视图收不到首帧，小窗会一直是白底（官方示例同样处理）
            session.loadUri("about:blank")
        } catch (error: Exception) {
            Toast.makeText(this, "无法显示画中画视频", Toast.LENGTH_SHORT).show()
            finishAndRemoveTask()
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
            finishAndRemoveTask()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!isInPictureInPictureMode && enteredPictureInPicture) {
            // 点“放大”时界面仍在显示；点关闭时系统会先走 onStop
            if (stopped || isFinishing) finishAndRemoveTask()
            // 放大：onResume 可能比本回调先到，已在前台就直接跳回，否则等 onResume
            else if (resumed) returnToSource()
            else returnOnResume = true
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (!returnOnResume) return
        returnOnResume = false
        returnToSource()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    /** 切回来源标签、把浏览器带到前台，并移除画中画自己的任务。 */
    private fun returnToSource() {
        if (PictureInPictureHost.expand(this)) {
            startActivity(Intent(this, BrowserActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finishAndRemoveTask()
    }

    override fun onStart() {
        super.onStart()
        stopped = false
    }

    override fun onStop() {
        super.onStop()
        stopped = true
        if (!isInPictureInPictureMode && !isFinishing) finishAndRemoveTask()
    }

    internal fun closeFromGecko() {
        notifySourceOnClose = false
        finishAndRemoveTask()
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
    /** 由浏览器主界面实现，窗口关闭 / 放大时回调（主线程）。 */
    interface Listener {
        fun onPipExpand(source: GeckoSession)
        fun onPipClosed(source: GeckoSession)
    }

    private var listener: Listener? = null
    @Volatile private var sourceSession: GeckoSession? = null
    @Volatile private var pipActivity: java.lang.ref.WeakReference<PictureInPictureActivity>? = null
    @Volatile private var pipSession: GeckoSession? = null

    fun prepare(source: GeckoSession, clone: GeckoSession, listener: Listener) {
        this.listener = listener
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

    fun expand(activity: PictureInPictureActivity): Boolean {
        if (pipActivity?.get() !== activity) return false
        val source = sourceSession ?: return false
        val current = listener ?: return false
        current.onPipExpand(source)
        return true
    }

    fun closeForSource(source: GeckoSession) {
        if (sourceSession !== source) return
        val activity = pipActivity?.get()
        val clone = pipSession
        sourceSession = null
        pipActivity = null
        pipSession = null
        listener = null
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
        listener = null
        clone?.let { runCatching { it.close() } }
    }

    fun activityDestroyed(activity: PictureInPictureActivity, notifySource: Boolean) {
        if (pipActivity?.get() !== activity) return
        val source = sourceSession
        val closedListener = listener
        sourceSession = null
        pipActivity = null
        pipSession = null
        listener = null
        if (source != null) {
            if (notifySource) runCatching { source.sessionPictureInPicture.exit() }
            closedListener?.onPipClosed(source)
        }
    }
}
