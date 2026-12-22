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
            applyTrackingProtection(created, context.applicationContext)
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
     * 应用用户的跟踪防护配置。Runtime 未启动时不创建它，避免打开设置页带起内核。
     * ContentBlocking.Settings 支持运行时更新，已打开的会话会使用新策略。
     */
    fun applyTrackingProtection(context: Context) {
        runtime?.let { applyTrackingProtection(it, context.applicationContext) }
    }

    private fun applyTrackingProtection(target: GeckoRuntime, context: Context) {
        val enabled = BrowserPrefs.trackingEnabled(context)
        val settings = target.settings.contentBlocking
        if (!enabled) {
            settings.setAntiTracking(ContentBlocking.AntiTracking.NONE)
            settings.setEnhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.NONE)
            settings.setCookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_ALL)
            settings.setCookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_ALL)
            settings.setCookiePurging(false)
            settings.setStrictSocialTrackingProtection(false)
            return
        }

        var categories = 0
        if (BrowserPrefs.trackingAds(context)) categories = categories or ContentBlocking.AntiTracking.AD
        if (BrowserPrefs.trackingAnalytics(context)) categories = categories or ContentBlocking.AntiTracking.ANALYTIC
        if (BrowserPrefs.trackingSocial(context)) {
            categories = categories or ContentBlocking.AntiTracking.SOCIAL or ContentBlocking.AntiTracking.STP
        }
        if (BrowserPrefs.trackingFingerprinting(context)) categories = categories or ContentBlocking.AntiTracking.FINGERPRINTING
        if (BrowserPrefs.trackingCryptomining(context)) categories = categories or ContentBlocking.AntiTracking.CRYPTOMINING

        settings.setAntiTracking(categories)
        settings.setEnhancedTrackingProtectionLevel(
            if (BrowserPrefs.trackingPreset(context) == "strict") {
                ContentBlocking.EtpLevel.STRICT
            } else {
                ContentBlocking.EtpLevel.DEFAULT
            }
        )
        val cookieBehavior = if (BrowserPrefs.trackingThirdPartyCookies(context)) {
            ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS
        } else {
            ContentBlocking.CookieBehavior.ACCEPT_ALL
        }
        settings.setCookieBehavior(cookieBehavior)
        settings.setCookieBehaviorPrivateMode(cookieBehavior)
        settings.setStrictSocialTrackingProtection(false)
        settings.setCookiePurging(BrowserPrefs.trackingCookiePurging(context))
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
