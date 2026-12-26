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

    private val HTTP3_OFF = listOf("network.http.http3.enable" to false)
    private val IPV6_OFF = listOf("network.dns.disableIPv6" to true)
    private val HTTPS_RR_OFF = listOf(
        "network.dns.native_https_query" to false,
        "network.dns.upgrade_with_https_rr" to false,
        "network.dns.use_https_rr_as_altsvc" to false,
        "network.dns.echconfig.enabled" to false,
        "network.dns.http3_echconfig.enabled" to false
    )

    private val WEBRTC_LIMITED = listOf(
        "media.peerconnection.ice.no_host" to true,
        "media.peerconnection.ice.default_address_only" to true
    )

    private val LNA_ON = listOf(
        "network.lna.enabled" to true,
        "network.lna.blocking" to true,
        "network.lna.block_trackers" to true
    )

    private val CSP_REPORTS_OFF = listOf("security.csp.reporting.enabled" to false)

    private const val SPECULATIVE_LIMIT = "network.http.speculative-parallel-limit"

    /** 网页字体没到时文字最多隐藏多久（毫秒）；内核默认 3000。 */
    private const val FONT_FALLBACK_DELAY_PREF = "gfx.downloadable_fonts.fallback_delay"
    private const val FONT_FALLBACK_DELAY_MS = 300

    /** 常见的点击跟踪参数。内核按空格分隔读取；GeckoView 自带的列表接口用逗号拼接，这里不能用它。 */
    private const val TRACKING_PARAMS = "fbclid gclid dclid gbraid wbraid msclkid yclid twclid igshid mc_eid _hsenc"

    /** 已经创建的内核；不会创建。 */
    fun existing(): GeckoRuntime? = runtime

    fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        synchronized(this) {
            runtime?.let { return it }
            val created = GeckoRuntime.create(context.applicationContext)
            applyTrackingProtection(created, context.applicationContext)
            applyHttpsOnly(created, context.applicationContext)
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
            // 在任何网页会话打开之前，撤销上个进程遗留的临时定位许可
            TemporaryLocationStore.revokeLeftovers(context.applicationContext, created)
            applyPasskeys(context)
            applyAutoplay(context)
            // 字体没下完先用系统字体显示，字体到了再换
            setIntOrClear(FONT_FALLBACK_DELAY_PREF, true, FONT_FALLBACK_DELAY_MS)
            // TLS 会话票据写盘，进程重启后也能恢复会话（默认只在内存）
            GeckoPreferenceController.setGeckoPref(
                "network.ssl_tokens_cache_persistence", true, GeckoPreferenceController.PREF_BRANCH_USER
            ).accept({ _ -> }, { error -> Log.w("Gecko", "设置会话票据写盘失败", error) })
            applyCloseOnBackground(context.applicationContext)
            // 没拨过隔离开关时不增加任何调用
            if (BrowserPrefs.isolationSwitchTouched(context.applicationContext)) applyIsolationStrategy(context)
            applyTouchedNetworkSwitches(context.applicationContext)
            // 两项默认关闭；没开时启动不增加任何调用
            if (BrowserPrefs.stripTrackingParams(context.applicationContext)) applyStripTrackingParams(context)
            if (BrowserPrefs.globalPrivacyControl(context.applicationContext)) applyGlobalPrivacyControl(context)
            if (BrowserPrefs.webRtcSwitchTouched(context.applicationContext)) applyWebRtcLimit(context)
            if (BrowserPrefs.blockRemoteFonts(context.applicationContext)) applyRemoteFonts(context)
            if (BrowserPrefs.prefetchSwitchTouched(context.applicationContext)) applyPrefetch(context)
            if (BrowserPrefs.cspSwitchTouched(context.applicationContext)) applyCspReports(context)
            if (BrowserPrefs.bounceSwitchTouched(context.applicationContext)) applyBounceProtection(context)
            if (BrowserPrefs.localAccessSwitchTouched(context.applicationContext)) applyLocalAccessProtection(context)
            return created
        }
    }

    /**
     * 应用 HTTPS-only 设置。Runtime 未启动时不创建它，避免打开设置页带起内核。
     */
    fun applyHttpsOnly(context: Context) {
        runtime?.let { applyHttpsOnly(it, context.applicationContext) }
    }

    private fun applyHttpsOnly(target: GeckoRuntime, context: Context) {
        target.settings.setAllowInsecureConnections(
            if (BrowserPrefs.httpsOnly(context)) {
                org.mozilla.geckoview.GeckoRuntimeSettings.HTTPS_ONLY
            } else {
                org.mozilla.geckoview.GeckoRuntimeSettings.ALLOW_ALL
            }
        )
    }

    // 网络排查开关。下面三个 apply 在内核没启动时什么都不做；只在用户拨开关、启动内核、恢复备份后调用。
    fun applyHttp3(context: Context) {
        if (runtime == null) return
        setNetworkSwitch(HTTP3_OFF, BrowserPrefs.disableHttp3(context.applicationContext))
    }

    fun applyIpv6(context: Context) {
        if (runtime == null) return
        setNetworkSwitch(IPV6_OFF, BrowserPrefs.disableIpv6(context.applicationContext))
    }

    fun applyHttpsRr(context: Context) {
        if (runtime == null) return
        setNetworkSwitch(HTTPS_RR_OFF, BrowserPrefs.disableHttpsRr(context.applicationContext))
    }

    /**
     * 开（默认）：退后台时不再复用 HTTP/2、HTTP/3 长连接，回来后新建连接，避免在已失效的连接上干等；
     * 关：清掉用户值，回到内核默认。内核没启动时什么都不做；须在主线程。
     */
    fun applyCloseOnBackground(context: Context) {
        if (runtime == null) return
        setNetworkSwitch(
            listOf("network.http.close_connections_on_background" to true),
            BrowserPrefs.closeOnBackground(context.applicationContext)
        )
    }

    /**
     * 网站进程隔离（开关都关时写回内核默认的“全部隔离”）。内核没启动时什么都不做；须在主线程。
     * 取值和 GeckoRuntimeSettings.STRATEGY_ISOLATE_* 一致。
     */
    fun applyIsolationStrategy(context: Context) {
        val target = runtime ?: return
        target.settings.setWebContentIsolationStrategy(
            BrowserPrefs.isolationStrategy(context.applicationContext)
        )
    }

    /** 清除网址跟踪参数。内核没启动时什么都不做；须在主线程。 */
    fun applyStripTrackingParams(context: Context) {
        val target = runtime ?: return
        val enabled = BrowserPrefs.stripTrackingParams(context.applicationContext)
        target.settings.contentBlocking.setQueryParameterStrippingEnabled(enabled)
        target.settings.contentBlocking.setQueryParameterStrippingPrivateBrowsingEnabled(enabled)
        if (!enabled) return
        GeckoPreferenceController.setGeckoPref(
            "privacy.query_stripping.strip_list",
            TRACKING_PARAMS,
            GeckoPreferenceController.PREF_BRANCH_USER
        ).accept({ _ -> }, { error -> Log.w("Gecko", "设置跟踪参数列表失败", error) })
    }

    fun applyGlobalPrivacyControl(context: Context) {
        val target = runtime ?: return
        target.settings.setGlobalPrivacyControl(BrowserPrefs.globalPrivacyControl(context.applicationContext))
    }

    fun applyWebRtcLimit(context: Context) {
        if (runtime == null) return
        setNetworkSwitch(WEBRTC_LIMITED, BrowserPrefs.limitWebRtcAddresses(context.applicationContext))
    }

    fun applyRemoteFonts(context: Context) {
        val target = runtime ?: return
        target.settings.setWebFontsEnabled(!BrowserPrefs.blockRemoteFonts(context.applicationContext))
    }

    fun applyPrefetch(context: Context) {
        BrowserPrefs.Prefetch.values().forEach { applyPrefetch(context, it) }
    }

    /** 只应用一项；拨开关时用。内核没启动时什么都不做。 */
    fun applyPrefetch(context: Context, item: BrowserPrefs.Prefetch) {
        if (runtime == null) return
        val blocked = BrowserPrefs.prefetchBlocked(context.applicationContext, item)
        when (item) {
            BrowserPrefs.Prefetch.NEXT_PAGE ->
                setNetworkSwitch(listOf("network.prefetch-next" to false), blocked)
            BrowserPrefs.Prefetch.DNS ->
                setNetworkSwitch(listOf("network.dns.disablePrefetch" to true), blocked)
            BrowserPrefs.Prefetch.PREDICTOR ->
                setNetworkSwitch(listOf("network.predictor.enabled" to false), blocked)
            BrowserPrefs.Prefetch.PRECONNECT -> applyPreconnect(blocked)
        }
    }

    // 这一项是整数，不能走 setNetworkSwitch 的布尔写法
    private fun applyPreconnect(blocked: Boolean) {
        if (blocked) {
            GeckoPreferenceController.setGeckoPrefs(listOf(
                GeckoPreferenceController.SetGeckoPreference.setIntPref(
                    SPECULATIVE_LIMIT, 0, GeckoPreferenceController.PREF_BRANCH_USER
                )
            )).accept({ _ -> }, { error -> Log.w("Gecko", "设置 $SPECULATIVE_LIMIT 失败", error) })
        } else {
            GeckoPreferenceController.clearGeckoUserPref(SPECULATIVE_LIMIT).accept(
                { _ -> }, { error -> Log.w("Gecko", "恢复 $SPECULATIVE_LIMIT 失败", error) }
            )
        }
    }

    /**
     * 自动播放的内核参数：开关开着时有声、静音都拦（default=5）；严格模式再要求每个视频单独点击
     * （blocking_policy=2）。关掉时清掉用户值回到内核默认。只在启动内核、拨开关、恢复备份后调用；须在主线程。
     */
    fun applyAutoplay(context: Context) {
        if (runtime == null) return
        val block = BrowserPrefs.blockAutoplay(context.applicationContext)
        setIntOrClear("media.autoplay.default", block, 5)
        setIntOrClear("media.autoplay.blocking_policy",
            block && BrowserPrefs.strictAutoplay(context.applicationContext), 2)
    }

    private fun setIntOrClear(name: String, set: Boolean, value: Int) {
        if (set) {
            GeckoPreferenceController.setGeckoPrefs(listOf(
                GeckoPreferenceController.SetGeckoPreference.setIntPref(
                    name, value, GeckoPreferenceController.PREF_BRANCH_USER
                )
            )).accept({ _ -> }, { error -> Log.w("Gecko", "设置 $name 失败", error) })
        } else {
            GeckoPreferenceController.clearGeckoUserPref(name).accept(
                { _ -> }, { error -> Log.w("Gecko", "恢复 $name 失败", error) }
            )
        }
    }

    fun applyCspReports(context: Context) {
        if (runtime == null) return
        setNetworkSwitch(CSP_REPORTS_OFF, BrowserPrefs.blockCspReports(context.applicationContext))
    }

    fun applyBounceProtection(context: Context) {
        val target = runtime ?: return
        target.settings.contentBlocking.setBounceTrackingProtectionMode(
            if (BrowserPrefs.bounceProtection(context.applicationContext)) {
                ContentBlocking.BounceTrackingProtectionMode.BOUNCE_TRACKING_PROTECTION_MODE_ENABLED
            } else {
                // 官方建议的“关闭”状态
                ContentBlocking.BounceTrackingProtectionMode.BOUNCE_TRACKING_PROTECTION_MODE_ENABLED_STANDBY
            }
        )
    }

    /** 开：写入三个开关；关：清掉用户值，回到内核默认。 */
    fun applyLocalAccessProtection(context: Context) {
        if (runtime == null) return
        setNetworkSwitch(LNA_ON, BrowserPrefs.localAccessProtection(context.applicationContext))
    }

    /** 使用用户指定的 DoH URI；TRR-only 模式下失败不回退系统 DNS。 */
    fun applyDoh(context: Context) {
        if (runtime == null) return
        val enabled = BrowserPrefs.dohEnabled(context.applicationContext)
        val branch = GeckoPreferenceController.PREF_BRANCH_USER
        if (enabled) {
            GeckoPreferenceController.setGeckoPrefs(listOf(
                GeckoPreferenceController.SetGeckoPreference.setIntPref(
                    "network.trr.mode", 3, branch
                ),
                GeckoPreferenceController.SetGeckoPreference.setStringPref(
                    "network.trr.uri", BrowserPrefs.dohServer(context.applicationContext), branch
                ),
                GeckoPreferenceController.SetGeckoPreference.setIntPref(
                    "network.trr.request_timeout_mode_trronly_ms", 5000, branch
                )
            )).accept({ results ->
                results.orEmpty().filterValues { !it }.keys.forEach { name ->
                    Log.w("Gecko", "设置 $name 失败")
                }
            }, { error -> Log.w("Gecko", "设置安全 DNS 失败", error) })
        } else {
            listOf(
                "network.trr.mode",
                "network.trr.uri",
                "network.trr.request_timeout_mode_trronly_ms"
            ).forEach { name ->
                GeckoPreferenceController.clearGeckoUserPref(name).accept(
                    { _ -> }, { error -> Log.w("Gecko", "恢复 $name 失败", error) }
                )
            }
        }
    }

    /** 启动内核时：只处理拨过的开关，默认状态下没有任何额外调用。 */
    private fun applyTouchedNetworkSwitches(context: Context) {
        if (BrowserPrefs.http3SwitchTouched(context)) applyHttp3(context)
        if (BrowserPrefs.ipv6SwitchTouched(context)) applyIpv6(context)
        if (BrowserPrefs.httpsRrSwitchTouched(context)) applyHttpsRr(context)
        if (BrowserPrefs.dohSwitchTouched(context)) applyDoh(context)
    }

    /** disabled 时写入“禁用”值；否则清掉用户值，回到内核默认值。须在主线程。 */
    private fun setNetworkSwitch(prefs: List<Pair<String, Boolean>>, disabled: Boolean) {
        for ((name, offValue) in prefs) {
            val result = if (disabled) {
                GeckoPreferenceController.setGeckoPref(
                    name, offValue, GeckoPreferenceController.PREF_BRANCH_USER
                )
            } else {
                GeckoPreferenceController.clearGeckoUserPref(name)
            }
            result.accept({ _ -> }, { error -> Log.w("Gecko", "设置 $name 失败", error) })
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
        val settings = target.settings.contentBlocking
        // 统计库只在跟踪防护开启时记录；关闭防护时停止新增记录，保留既有统计。
        settings.setContentBlockingDatabaseStatus(BrowserPrefs.trackingEnabled(context))
        if (!BrowserPrefs.trackingEnabled(context)) {
            settings.setEnhancedTrackingProtectionCategory(ContentBlocking.EtpCategory.STANDARD)
            settings.setAntiTracking(ContentBlocking.AntiTracking.NONE)
            settings.setEnhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.NONE)
            settings.setCookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_ALL)
            settings.setCookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_ALL)
            settings.setCookiePurging(false)
            settings.setStrictSocialTrackingProtection(false)
            return
        }

        val preset = BrowserPrefs.trackingPreset(context)
        val categories = when (preset) {
            "standard" -> ContentBlocking.AntiTracking.DEFAULT or ContentBlocking.AntiTracking.STP
            "strict" -> ContentBlocking.AntiTracking.STRICT or ContentBlocking.AntiTracking.STP
            else -> {
                var custom = 0
                if (BrowserPrefs.trackingAds(context)) custom = custom or ContentBlocking.AntiTracking.AD
                if (BrowserPrefs.trackingAnalytics(context)) custom = custom or ContentBlocking.AntiTracking.ANALYTIC
                if (BrowserPrefs.trackingSocial(context)) {
                    custom = custom or ContentBlocking.AntiTracking.SOCIAL or ContentBlocking.AntiTracking.STP
                }
                if (BrowserPrefs.trackingContent(context)) custom = custom or ContentBlocking.AntiTracking.CONTENT
                if (BrowserPrefs.trackingFingerprinting(context)) custom = custom or ContentBlocking.AntiTracking.FINGERPRINTING
                if (BrowserPrefs.trackingCryptomining(context)) custom = custom or ContentBlocking.AntiTracking.CRYPTOMINING
                if (BrowserPrefs.trackingEmail(context)) custom = custom or ContentBlocking.AntiTracking.EMAIL
                custom
            }
        }

        val category = when (preset) {
            "standard" -> ContentBlocking.EtpCategory.STANDARD
            "strict" -> ContentBlocking.EtpCategory.STRICT
            else -> ContentBlocking.EtpCategory.CUSTOM
        }
        val level = when (preset) {
            "standard" -> ContentBlocking.EtpLevel.DEFAULT
            "strict" -> ContentBlocking.EtpLevel.STRICT
            else -> when {
                categories == ContentBlocking.AntiTracking.NONE -> ContentBlocking.EtpLevel.NONE
                BrowserPrefs.trackingContent(context) -> ContentBlocking.EtpLevel.STRICT
                else -> ContentBlocking.EtpLevel.DEFAULT
            }
        }
        val cookieBehavior = when (BrowserPrefs.trackingCookieBehavior(context)) {
            "partition" -> ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS
            "first_party" -> ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY
            "visited" -> ContentBlocking.CookieBehavior.ACCEPT_VISITED
            "none" -> ContentBlocking.CookieBehavior.ACCEPT_NONE
            "all" -> ContentBlocking.CookieBehavior.ACCEPT_ALL
            else -> ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS
        }

        settings.setEnhancedTrackingProtectionCategory(category)
        settings.setAntiTracking(categories)
        settings.setEnhancedTrackingProtectionLevel(level)
        settings.setCookieBehavior(cookieBehavior)
        // 当前应用没有独立隐私浏览会话入口；若 GeckoView 私密会话被引入，先沿用同一策略。
        settings.setCookieBehaviorPrivateMode(cookieBehavior)
        settings.setStrictSocialTrackingProtection(
            when (preset) {
                "strict" -> true
                "standard" -> false
                else -> BrowserPrefs.trackingStrictSocial(context) && BrowserPrefs.trackingSocial(context)
            }
        )
        val cookiePurgingSupported =
            cookieBehavior == ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS ||
                cookieBehavior == ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS
        settings.setCookiePurging(BrowserPrefs.trackingCookiePurging(context) && cookiePurgingSupported)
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
    private var processSpawningDisabled = false
    private var recoveryPromptHandled = false
    @Volatile private var processStateListener: (() -> Unit)? = null

    private val processDelegate = object : WebExtensionController.ExtensionProcessDelegate {
        override fun onDisabledProcessSpawning() {
            // GeckoView 在一次禁用事件中可能重复通知；只为新的禁用周期提示一次。
            if (processSpawningDisabled) return
            processSpawningDisabled = true
            recoveryPromptHandled = false
            processStateListener?.invoke()
        }
    }

    fun controller(context: Context): WebExtensionController {
        val controller = Gecko.runtime(context.applicationContext).webExtensionController
        controller.setExtensionProcessDelegate(processDelegate)
        return controller
    }

    fun setProcessStateListener(listener: (() -> Unit)?) {
        processStateListener = listener
    }

    fun needsRecoveryPrompt(): Boolean =
        processSpawningDisabled && !recoveryPromptHandled

    /** 扩展进程仍处于被禁用状态（即使用户点过“暂不恢复”）。 */
    fun canRecover(): Boolean = processSpawningDisabled

    fun deferRecoveryPrompt() {
        recoveryPromptHandled = true
    }

    fun recoveryRequested() {
        processSpawningDisabled = false
        recoveryPromptHandled = true
    }
}
