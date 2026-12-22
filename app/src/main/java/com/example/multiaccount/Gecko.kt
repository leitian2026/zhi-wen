package com.example.multiaccount

import android.content.Context
import android.util.Log
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtensionController

/**
 * GeckoRuntime 每个进程只能创建一次，这里按需懒创建：
 * 只有打开某个环境，或删除环境要清数据时才会创建。
 */
object Gecko {
    @Volatile
    private var runtime: GeckoRuntime? = null

    fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        synchronized(this) {
            runtime?.let { return it }
            val created = GeckoRuntime.create(context.applicationContext)
            // 对齐 Firefox 推荐跟踪保护：拦截广告、分析、社交、指纹识别和加密货币挖矿跟踪器。
            // 保留非跟踪第三方 Cookie，并清理长期未交互的跟踪 Cookie。
            created.settings.contentBlocking.apply {
                setAntiTracking(
                    ContentBlocking.AntiTracking.DEFAULT or
                        ContentBlocking.AntiTracking.STP or
                        ContentBlocking.AntiTracking.CRYPTOMINING or
                        ContentBlocking.AntiTracking.FINGERPRINTING
                )
                setEnhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
                setCookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS)
                setCookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS)
                setStrictSocialTrackingProtection(false)
                setCookiePurging(true)
            }
            PasswordVault.initialize(context.applicationContext)
            created.settings.setLoginAutofillEnabled(true)
            // 忽略网站 viewport 中的 user-scalable=no，允许用户在所有网站双指缩放。
            created.settings.setForceUserScalableEnabled(true)
            created.setAutocompleteStorageDelegate(PasswordVault.storageDelegate)
            // 诊断模式开着时，网页控制台信息写进系统日志（默认关，关时没有任何额外开销）
            if (BrowserPrefs.diagnostics(context.applicationContext)) {
                created.settings.setConsoleOutputEnabled(true)
            }
            runtime = created
            applyPasskeys(context)
            return created
        }
    }

    /**
     * 按设置开关网页的通行密钥（WebAuthn）。内核还没启动时什么都不做，启动时会自动应用。
     * 只在启动内核和用户改设置时调用；须在主线程。改完后刷新网页生效。
     */
    fun applyPasskeys(context: Context) {
        if (runtime == null) return
        GeckoPreferenceController.setGeckoPref(
            "security.webauth.webauthn",
            BrowserPrefs.passkeys(context.applicationContext),
            GeckoPreferenceController.PREF_BRANCH_USER
        ).accept({ _ -> }, { error -> Log.w("Gecko", "设置通行密钥开关失败", error) })
    }
}

/** 全浏览器共用的 WebExtension 管理器；不要按账号创建独立 controller。 */
object BrowserExtensions {
    fun controller(context: Context): WebExtensionController =
        Gecko.runtime(context.applicationContext).webExtensionController
}
