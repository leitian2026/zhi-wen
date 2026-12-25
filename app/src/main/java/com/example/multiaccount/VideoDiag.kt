package com.example.multiaccount

import android.content.Context
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/**
 * 网页诊断扩展（assets/video_diag：YouTube 视频事件 + 普通网页加载分段耗时）的开关和消息接收：只在诊断模式开着时启用，关掉后停用。
 * 全部在主线程，只由启动、从设置页返回和 GeckoView 回调驱动。诊断模式从没开过时什么都不做。
 */
class VideoDiag(
    /** 当前所有已建会话及其标签 id；扩展就绪时补设消息委托。 */
    private val sessions: () -> List<Pair<String, GeckoSession>>,
    private val onLine: (String) -> Unit
) {
    private var wanted = false
    private var busy = false
    private var released = false
    private var extension: WebExtension? = null

    fun sync(context: Context, enabled: Boolean, controller: WebExtensionController) {
        wanted = enabled
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (busy || (!enabled && !prefs.getBoolean(KEY_ON, false))) return
        busy = true
        if (enabled) prefs.edit().putBoolean(KEY_ON, true).apply()
        controller.ensureBuiltIn(URI, ID).accept(
            GeckoResult.Consumer<WebExtension?> { found ->
                if (released) return@Consumer
                if (found == null) fail("未返回扩展信息") else apply(app, found, controller)
            },
            GeckoResult.Consumer<Throwable?> { error -> fail(error?.message ?: "未知错误") }
        )
    }

    /** 新建会话时调用；扩展还没就绪时什么都不做，就绪后会统一补设。 */
    fun bind(tabId: String, session: GeckoSession) {
        val target = extension ?: return
        if (!wanted) return
        session.webExtensionController.setMessageDelegate(target, delegate(tabId, session), NATIVE_APP)
    }

    /** 界面销毁后忽略迟到的回调。 */
    fun release() {
        released = true
        extension = null
    }

    private fun apply(app: Context, found: WebExtension, controller: WebExtensionController) {
        val want = wanted
        if (found.metaData.enabled == want) {
            finish(app, found, want, controller)
            return
        }
        val failed = GeckoResult.Consumer<Throwable?> { error -> fail(error?.message ?: "未知错误") }
        if (want) {
            controller.enable(found, WebExtensionController.EnableSource.APP).accept(
                GeckoResult.Consumer<WebExtension?> { changed ->
                    if (released) return@Consumer
                    if (changed == null || !changed.metaData.enabled) fail("状态没有改变")
                    else finish(app, changed, true, controller)
                },
                failed
            )
        } else {
            controller.disable(found, WebExtensionController.EnableSource.APP).accept(
                GeckoResult.Consumer<WebExtension?> { changed ->
                    if (released) return@Consumer
                    if (changed == null) fail("未返回扩展信息")
                    else if (changed.metaData.enabled) fail("状态没有改变")
                    else finish(app, changed, false, controller)
                },
                failed
            )
        }
    }

    private fun finish(app: Context, current: WebExtension, enabled: Boolean, controller: WebExtensionController) {
        busy = false
        extension = current
        if (enabled) {
            for ((tabId, session) in sessions()) bind(tabId, session)
            onLine("视频诊断：扩展已启用")
        } else {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, false).apply()
        }
        // 处理期间开关又被改过：按最新值再走一次
        if (wanted != enabled) sync(app, wanted, controller)
    }

    private fun fail(reason: String) {
        busy = false
        if (!released) onLine("视频诊断：扩展启停失败 $reason")
    }

    private fun delegate(tabId: String, session: GeckoSession) = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            if (port.sender.session !== session) return
            port.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, port: WebExtension.Port) {
                    val data = message as? JSONObject ?: return
                    val text = data.optString("text")
                    if (!wanted || text.isEmpty()) return
                    if (data.optString("kind") == "timing") {
                        onLine("网页耗时 ${tabId.take(8)} ${text.take(1400)}")
                    } else {
                        onLine("视频 ${tabId.take(8)} ${text.take(300)}")
                    }
                }
            })
        }
    }

    companion object {
        const val ID = "video-diag@multiaccount.local"
        private const val URI = "resource://android/assets/video_diag/"
        private const val NATIVE_APP = "browser"
        private const val PREFS = "video_diag"
        private const val KEY_ON = "may_be_enabled"
    }
}
