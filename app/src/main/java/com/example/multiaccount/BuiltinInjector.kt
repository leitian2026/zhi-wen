package com.example.multiaccount

import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/**
 * 把内置扩展的入口脚本注入到指定的那一个 GeckoSession（扩展没有静态 content_scripts）。每个内置扩展一个实例。
 *
 * App 拿不到扩展 API 的标签 ID，所以反过来认：只给目标会话设置标签委托，让扩展后台对现有标签逐个调
 * tabs.update(id, {})，只有目标会话的委托放行，后台由此得到它的标签 ID，再 tabs.executeScript 注入。
 * 定位阶段同一时间只能有一个请求（否则两个会话同时放行，分不清），后来的排队。
 *
 * 全部在主线程，只由用户点击和 GeckoView 回调驱动，没有定时器。
 */
class BuiltinInjector(private val nativeApp: String) {

    private class Request(
        val id: Int,
        val tabId: String,
        val session: GeckoSession,
        val onFailure: (String) -> Unit
    ) {
        var canceled = false
    }

    private var extension: WebExtension? = null
    /** 扩展后台脚本连上来的端口；扩展停用时后台随之关闭。 */
    private var background: WebExtension.Port? = null
    private var nextId = 1
    /** 还没发给后台的请求，按标签 id，同一标签只留最新一个。 */
    private val waiting = LinkedHashMap<String, Request>()
    /** 正在定位的请求。 */
    private var locating: Request? = null
    /** 已定位、等后台回报注入结果的请求。 */
    private val injecting = HashMap<Int, Request>()

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            if (port !== background) return
            val data = message as? JSONObject ?: return
            if (data.optString("type") != "injected") return
            onResult(data.optInt("id"), data.optBoolean("success"), data.optString("error"))
        }

        override fun onDisconnect(port: WebExtension.Port) {
            if (port !== background) return
            background = null
            val failed = takeSent() + waiting.values.toList()
            waiting.clear()
            notifyFailed(failed, "扩展后台已断开")
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            val old = background
            background = port
            port.setDelegate(portDelegate)
            if (old != null && old !== port) {
                // 旧端口已作废（例如上次启动时排队、后台早已关闭的连接）：发给它的请求没人处理，改发给新端口
                try { old.disconnect() } catch (_: Exception) { }
                for (request in takeSent()) {
                    if (!request.canceled && request.tabId !in waiting) waiting[request.tabId] = request
                }
            }
            pump()
        }
    }

    /** 扩展启用前调用：接收它后台脚本的连接。重复调用没有副作用。 */
    fun attach(target: WebExtension) {
        extension = target
        target.setMessageDelegate(messageDelegate, nativeApp)
    }

    /** 往 [session] 注入入口脚本。后台还没连上就先排队，连上后处理。同一会话的重复请求忽略。 */
    fun inject(tabId: String, session: GeckoSession, onFailure: (String) -> Unit) {
        if (waiting[tabId]?.session === session) return
        val active = locating
        if (active != null && active.tabId == tabId && active.session === session && !active.canceled) return
        if (injecting.values.any { it.tabId == tabId && it.session === session && !it.canceled }) return
        waiting[tabId] = Request(nextId++, tabId, session, onFailure)
        pump()
    }

    /** 标签换页或会话关闭：丢掉它还没完成的请求。 */
    fun cancel(tabId: String) {
        waiting.remove(tabId)
        locating?.let {
            if (it.tabId == tabId) {
                // 不清 locating：要等后台回报后才能开始下一个，避免它还在遍历时匹配到别的标签
                it.canceled = true
                clearTabDelegate(it)
            }
        }
        for (request in injecting.values) if (request.tabId == tabId) request.canceled = true
    }

    /** 扩展已经停用：后台不在了，清掉所有状态。 */
    fun reset() {
        val port = background
        background = null
        try { port?.disconnect() } catch (_: Exception) { }
        locating?.let { clearTabDelegate(it) }
        locating = null
        injecting.clear()
        waiting.clear()
    }

    /** 界面销毁时调用。 */
    fun release() {
        extension?.setMessageDelegate(null, nativeApp)
        reset()
        extension = null
    }

    private fun pump() {
        if (locating != null) return
        val target = extension ?: return
        val port = background ?: return
        val tabId = waiting.keys.firstOrNull() ?: return
        val request = waiting.remove(tabId) ?: return
        locating = request
        request.session.webExtensionController.setTabDelegate(target, object : WebExtension.SessionTabDelegate {
            override fun onUpdateTab(
                extension: WebExtension,
                session: GeckoSession,
                details: WebExtension.UpdateTabDetails
            ): GeckoResult<AllowOrDeny> {
                if (locating !== request || request.canceled || session !== request.session ||
                    details.url != null || details.active != null) return GeckoResult.deny()
                locating = null
                injecting[request.id] = request
                clearTabDelegate(request)
                pump()
                return GeckoResult.allow()
            }
        })
        try {
            port.postMessage(JSONObject().put("type", "inject").put("id", request.id))
        } catch (e: Exception) {
            locating = null
            clearTabDelegate(request)
            request.onFailure("无法联系扩展后台")
            pump()
        }
    }

    private fun onResult(id: Int, success: Boolean, error: String) {
        val reason = error.ifEmpty { "无法定位当前网页" }
        val active = locating
        if (active != null && active.id == id) {
            // 还在定位阶段就收到回报：没找到目标标签
            locating = null
            clearTabDelegate(active)
            if (!active.canceled) active.onFailure(reason)
            pump()
            return
        }
        val request = injecting.remove(id) ?: return
        if (!success && !request.canceled) request.onFailure(reason)
    }

    private fun clearTabDelegate(request: Request) {
        val target = extension ?: return
        request.session.webExtensionController.setTabDelegate(target, null)
    }

    /** 取走已经发给后台的请求（定位中和注入中）。 */
    private fun takeSent(): List<Request> {
        val sent = ArrayList<Request>(injecting.values)
        injecting.clear()
        locating?.let {
            clearTabDelegate(it)
            sent.add(it)
        }
        locating = null
        return sent
    }

    private fun notifyFailed(requests: List<Request>, reason: String) {
        for (request in requests) if (!request.canceled) request.onFailure(reason)
    }
}
