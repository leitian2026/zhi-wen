package com.example.multiaccount

import android.content.Context

/** 用户主动选择的浏览器偏好；仅在读取/保存设置时访问本地 SharedPreferences。 */
object BrowserPrefs {
    const val DEFAULT_DOH_SERVER = "https://mozilla.cloudflare-dns.com/dns-query"
    private const val FILE = "browser_settings"
    private const val KEY_SEARCH = "search_engine"
    private const val KEY_HOME = "open_home"
    private const val KEY_NOTIFY_ASKED = "notify_asked"
    private const val KEY_ASK_DOWNLOAD = "ask_download"
    private const val KEY_BOOKMARK_SORT = "bookmark_sort"
    private const val KEY_HISTORY_SORT = "history_sort"
    private const val KEY_EXT_HIDDEN = "ext_hidden"
    private const val KEY_DIAG = "diagnostics"
    private const val KEY_TR_ENGINE = "translate_engine"
    private const val KEY_TR_TARGET = "translate_target"
    private const val KEY_BACKGROUND_MEDIA = "background_media_playback"
    private const val KEY_PASSKEYS = "passkeys"
    private const val KEY_HTTPS_ONLY = "https_only"
    private const val KEY_DISABLE_HTTP3 = "disable_http3"
    private const val KEY_DISABLE_IPV6 = "disable_ipv6"
    private const val KEY_DISABLE_HTTPS_RR = "disable_https_rr"
    private const val KEY_DOH_ENABLED = "doh_enabled"
    private const val KEY_DOH_SERVER = "doh_server"
    private const val KEY_BUILTIN_MAYBE_ENABLED = "builtin_ext_maybe_enabled"
    private const val KEY_USER_EXT_MAYBE_ENABLED = "user_ext_maybe_enabled"

    private const val KEY_TRACKING_ENABLED = "tracking_enabled"
    private const val KEY_TRACKING_PRESET = "tracking_preset"
    private const val KEY_TRACKING_ADS = "tracking_ads"
    private const val KEY_TRACKING_ANALYTICS = "tracking_analytics"
    private const val KEY_TRACKING_SOCIAL = "tracking_social"
    private const val KEY_TRACKING_FINGERPRINTING = "tracking_fingerprinting"
    private const val KEY_TRACKING_CRYPTOMINING = "tracking_cryptomining"
    private const val KEY_TRACKING_COOKIE_PURGING = "tracking_cookie_purging"
    private const val KEY_TRACKING_THIRD_PARTY_COOKIES = "tracking_third_party_cookies"
    private const val KEY_TRACKING_CONTENT = "tracking_content"
    private const val KEY_TRACKING_EMAIL = "tracking_email"
    private const val KEY_TRACKING_STRICT_SOCIAL = "tracking_strict_social"
    private const val KEY_TRACKING_COOKIE_BEHAVIOR = "tracking_cookie_behavior"

    fun trackingEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_ENABLED, true)

    fun setTrackingEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_ENABLED, value).apply()
    }

    fun trackingPreset(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_TRACKING_PRESET, "strict") ?: "strict"

    fun setTrackingPreset(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_TRACKING_PRESET, value).apply()
    }

    fun trackingAds(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_ADS, true)

    fun setTrackingAds(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_ADS, value).apply()
    }

    fun trackingAnalytics(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_ANALYTICS, true)

    fun setTrackingAnalytics(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_ANALYTICS, value).apply()
    }

    fun trackingSocial(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_SOCIAL, true)

    fun setTrackingSocial(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_SOCIAL, value).apply()
    }

    fun trackingFingerprinting(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_FINGERPRINTING, true)

    fun setTrackingFingerprinting(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_FINGERPRINTING, value).apply()
    }

    fun trackingCryptomining(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_CRYPTOMINING, true)

    fun setTrackingCryptomining(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_CRYPTOMINING, value).apply()
    }

    fun trackingCookiePurging(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_COOKIE_PURGING, true)

    fun setTrackingCookiePurging(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_COOKIE_PURGING, value).apply()
    }

    fun trackingThirdPartyCookies(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_THIRD_PARTY_COOKIES, true)

    fun setTrackingThirdPartyCookies(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_THIRD_PARTY_COOKIES, value).apply()
    }

    fun trackingContent(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_CONTENT, false)

    fun setTrackingContent(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_CONTENT, value).apply()
    }

    fun trackingEmail(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_EMAIL, false)

    fun setTrackingEmail(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_EMAIL, value).apply()
    }

    fun trackingStrictSocial(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_TRACKING_STRICT_SOCIAL, false)

    fun setTrackingStrictSocial(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRACKING_STRICT_SOCIAL, value).apply()
    }

    /** GeckoView CookieBehavior 的策略名；旧版布尔开关会在首次读取时映射为兼容值。 */
    fun trackingCookieBehavior(context: Context): String {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return prefs.getString(KEY_TRACKING_COOKIE_BEHAVIOR, null)
            ?: if (prefs.getBoolean(KEY_TRACKING_THIRD_PARTY_COOKIES, true)) "non_trackers" else "all"
    }

    fun setTrackingCookieBehavior(context: Context, value: String) {
        val safeValue = when (value) {
            "non_trackers", "partition", "first_party", "visited", "none", "all" -> value
            else -> "non_trackers"
        }
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_TRACKING_COOKIE_BEHAVIOR, safeValue)
            .putBoolean(KEY_TRACKING_THIRD_PARTY_COOKIES, safeValue != "all")
            .apply()
    }

    fun searchEngine(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_SEARCH, "bing") ?: "bing"

    fun setSearchEngine(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_SEARCH, value).apply()
    }

    fun openHome(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_HOME, false)

    fun setOpenHome(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_HOME, value).apply()
    }

    /** 通知权限只在第一次下载时问一次，用户拒绝后不再反复弹。 */
    fun notifyAsked(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_NOTIFY_ASKED, false)

    fun setNotifyAsked(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_NOTIFY_ASKED, true).apply()
    }

    /** 下载前是否弹出确认窗口（默认弹；弹窗里勾“不再显示”后变成 false，设置里可以改回来）。 */
    fun askDownload(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_ASK_DOWNLOAD, true)

    fun setAskDownload(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ASK_DOWNLOAD, value).apply()
    }

    /** 书签页的排列方式（0 手动顺序 1 从新到旧 2 从旧到新 3 按上次打开时间 4 A 到 Z 5 Z 到 A），默认 3。 */
    fun bookmarkSort(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_BOOKMARK_SORT, 3)

    fun bookmarkSortChangedAt(context: Context): Long =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getLong("bookmark_sort_changed_at", 0L)

    fun setBookmarkSort(context: Context, value: Int, changedAt: Long? = null) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val stamp = changedAt ?: maxOf(System.currentTimeMillis(), prefs.getLong("bookmark_sort_changed_at", 0L) + 1L)
        prefs.edit().putInt(KEY_BOOKMARK_SORT, value)
            .putLong("bookmark_sort_changed_at", stamp).apply()
    }

    /** 历史页的排列方式（0 从新到旧 1 从旧到新 2 按网站分组 3 A 到 Z 4 Z 到 A），默认 0。 */
    fun historySort(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_HISTORY_SORT, 0)

    fun setHistorySort(context: Context, value: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putInt(KEY_HISTORY_SORT, value).apply()
    }

    /** 收进主菜单、不在工具栏显示图标的扩展 id（默认空 = 全部显示在工具栏）。 */
    fun extensionHidden(context: Context): Set<String> =
        HashSet(
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getStringSet(KEY_EXT_HIDDEN, emptySet()) ?: emptySet()
        )

    /** 只在用户在扩展管理页点选项时写一次。 */
    fun setExtensionHidden(context: Context, id: String, hidden: Boolean) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val set = HashSet(prefs.getStringSet(KEY_EXT_HIDDEN, emptySet()) ?: emptySet())
        val changed = if (hidden) set.add(id) else set.remove(id)
        if (changed) prefs.edit().putStringSet(KEY_EXT_HIDDEN, set).apply()
    }

    /** 诊断模式（默认关）：开了才显示“复制诊断日志”、才把网页控制台信息写进系统日志、点扩展按钮时才显示阶段提示。 */
    fun diagnostics(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_DIAG, false)

    fun setDiagnostics(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DIAG, value).apply()
    }

    /** 网页翻译用的接口（microsoft / google），默认微软。 */
    fun translateEngine(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_TR_ENGINE, "microsoft") ?: "microsoft"

    fun setTranslateEngine(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_TR_ENGINE, value).apply()
    }

    /** 网页翻译的目标语言代码，默认简体中文。 */
    fun translateTarget(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_TR_TARGET, "zh-CN") ?: "zh-CN"

    fun setTranslateTarget(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_TR_TARGET, value).apply()
    }

    /** 切换到其他标签后是否继续播放后台标签的媒体；默认关闭。 */
    fun keepBackgroundMedia(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_BACKGROUND_MEDIA, false)

    fun setKeepBackgroundMedia(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BACKGROUND_MEDIA, value).apply()
    }

    /** 是否允许网页使用通行密钥；默认关闭，让网站改用密码等方式登录。 */
    fun passkeys(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_PASSKEYS, false)

    fun setPasskeys(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PASSKEYS, value).apply()
    }

    /** 是否启用 HTTPS-only：默认关闭，避免影响仅支持 HTTP 的旧网站。 */
    fun httpsOnly(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_HTTPS_ONLY, false)

    fun setHttpsOnly(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_HTTPS_ONLY, value).apply()
    }

    /** 是否禁用 HTTP/3；默认关闭。 */
    fun disableHttp3(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_DISABLE_HTTP3, false)

    fun setDisableHttp3(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DISABLE_HTTP3, value).apply()
    }

    /** 清除网址跟踪参数；默认关闭。 */
    fun stripTrackingParams(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("strip_tracking_params", false)

    fun setStripTrackingParams(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("strip_tracking_params", value).apply()
    }

    /** 全局隐私控制（GPC）；默认关闭。 */
    fun globalPrivacyControl(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("global_privacy_control", false)

    fun setGlobalPrivacyControl(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("global_privacy_control", value).apply()
    }

    /** 限制 WebRTC 暴露本地网络地址；默认关闭。 */
    fun limitWebRtcAddresses(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("limit_webrtc_addresses", false)

    fun setLimitWebRtcAddresses(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("limit_webrtc_addresses", value).apply()
    }

    fun webRtcSwitchTouched(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains("limit_webrtc_addresses")

    /** 屏蔽网页的远程字体；默认关闭。 */
    /** 滑动时收起工具栏：AutoHideLayout.OFF / BOTH / BOTTOM，默认关。 */
    fun autoHideBars(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt("auto_hide_bars", AutoHideLayout.OFF)

    fun setAutoHideBars(context: Context, value: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putInt("auto_hide_bars", value).apply()
    }

    fun blockRemoteFonts(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("block_remote_fonts", false)

    fun setBlockRemoteFonts(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("block_remote_fonts", value).apply()
    }

    /** 预读取的四个独立开关（true = 禁止）。 */
    enum class Prefetch(val key: String) {
        NEXT_PAGE("block_prefetch_next"),
        DNS("block_dns_prefetch"),
        PREDICTOR("block_predictor"),
        PRECONNECT("block_preconnect")
    }

    /** 拆分前的总开关；只读，作为四项没单独设置过时的默认值（旧版升级、旧备份）。 */
    private const val OLD_PREFETCH_KEY = "disable_prefetch"

    fun prefetchBlocked(context: Context, item: Prefetch): Boolean {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return prefs.getBoolean(item.key, prefs.getBoolean(OLD_PREFETCH_KEY, false))
    }

    fun setPrefetchBlocked(context: Context, item: Prefetch, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(item.key, value).apply()
    }

    fun prefetchSwitchTouched(context: Context): Boolean {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return prefs.contains(OLD_PREFETCH_KEY) || Prefetch.values().any { prefs.contains(it.key) }
    }

    /** 屏蔽 CSP 违规报告；默认关闭。 */
    fun blockCspReports(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("block_csp_reports", false)

    fun setBlockCspReports(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("block_csp_reports", value).apply()
    }

    fun cspSwitchTouched(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains("block_csp_reports")

    /** 禁止网页视频 / 声音自动播放；默认开启。 */
    fun blockAutoplay(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("block_autoplay", true)

    fun setBlockAutoplay(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("block_autoplay", value).apply()
    }

    /** 自动播放严格模式：每个视频都要用户点击才播；默认关闭，只在“禁止自动播放”开着时生效。 */
    fun strictAutoplay(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("strict_autoplay", false)

    fun setStrictAutoplay(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("strict_autoplay", value).apply()
    }

    /** 跳转跟踪防护；默认关闭。 */
    fun bounceProtection(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("bounce_protection", false)

    fun setBounceProtection(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("bounce_protection", value).apply()
    }

    fun bounceSwitchTouched(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains("bounce_protection")

    /** 局域网访问防护；默认关闭（沿用内核默认值）。 */
    fun localAccessProtection(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("local_access_protection", false)

    fun setLocalAccessProtection(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("local_access_protection", value).apply()
    }

    fun localAccessSwitchTouched(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains("local_access_protection")

    /** 是否禁用 IPv6；默认关闭。 */
    fun disableIpv6(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_DISABLE_IPV6, false)

    fun setDisableIpv6(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DISABLE_IPV6, value).apply()
    }

    /** 是否禁用 HTTPS 记录查询和 ECH；默认关闭。 */
    fun disableHttpsRr(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_DISABLE_HTTPS_RR, false)

    fun setDisableHttpsRr(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DISABLE_HTTPS_RR, value).apply()
    }

    /** 退后台时是否断开长连接；默认开启。 */
    fun closeOnBackground(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean("close_connections_on_background", true)

    fun setCloseOnBackground(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean("close_connections_on_background", value).apply()
    }

    /** 网站进程隔离取值：0 全部不隔离，1 全部隔离（内核默认），2 只隔离高价值网站。 */
    fun isolationStrategy(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt("isolation_strategy", 1)

    fun setIsolationStrategy(context: Context, value: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putInt("isolation_strategy", value).apply()
    }

    fun isolationSwitchTouched(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains("isolation_strategy")

    /** 是否启用安全 DNS（DoH）；默认关闭。 */
    fun dohEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_DOH_ENABLED, false)

    fun setDohEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DOH_ENABLED, value).apply()
    }

    /** DoH 服务器地址；未设置或恢复到空值时使用默认 Cloudflare 地址。 */
    fun dohServer(context: Context): String {
        val stored = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_DOH_SERVER, DEFAULT_DOH_SERVER).orEmpty()
        return runCatching { normalizeDohServer(stored) }.getOrDefault(DEFAULT_DOH_SERVER)
    }

    fun setDohServer(context: Context, value: String) {
        val normalized = normalizeDohServer(value)
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_DOH_SERVER, normalized).apply()
    }

    fun normalizeDohServer(value: String): String {
        val address = value.trim()
        if (address.isEmpty()) return DEFAULT_DOH_SERVER
        require(address.startsWith("https://", ignoreCase = true)) {
            "服务器地址必须以 https:// 开头"
        }
        val uri = try {
            java.net.URI(address)
        } catch (_: Exception) {
            throw IllegalArgumentException("服务器地址格式无效")
        }
        require(uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawFragment == null &&
            address.none { it.isWhitespace() }) {
            "请输入有效的 HTTPS DoH 服务器地址"
        }
        return address
    }

    /** 网络设置有没有被拨过：从没拨过的，启动内核时不碰对应配置。 */
    fun http3SwitchTouched(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains(KEY_DISABLE_HTTP3)

    fun ipv6SwitchTouched(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains(KEY_DISABLE_IPV6)

    fun httpsRrSwitchTouched(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains(KEY_DISABLE_HTTPS_RR)

    fun dohSwitchTouched(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains(KEY_DOH_ENABLED)

    /**
     * 内置扩展（翻译 / 直播聊天）上次退出时是否可能还处于启用状态。
     * 没有记录时按“可能”处理（冷启动会像以前一样先等扩展列表）；确认都已停用后才记成 false，
     * 之后的冷启动不再等扩展列表，首个网页会话和列表读取同时进行。
     */
    fun builtinMayBeEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_BUILTIN_MAYBE_ENABLED, true)

    fun setBuiltinMayBeEnabled(context: Context, value: Boolean) {
        val editor = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BUILTIN_MAYBE_ENABLED, value)
        // 记成“可能启用”要立刻落盘（用户点击触发，一次）；记成“已停用”用异步写，丢了只是多等一次
        if (value) editor.commit() else editor.apply()
    }

    /**
     * 用户装的扩展是否可能有启用着的。没有记录时按“可能”。
     * 为 false 时启动不读扩展列表；安装 / 启用扩展时记回 true。
     */
    fun userExtensionsMayBeEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_USER_EXT_MAYBE_ENABLED, true)

    fun setUserExtensionsMayBeEnabled(context: Context, value: Boolean) {
        if (userExtensionsMayBeEnabled(context) == value) return
        val editor = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_USER_EXT_MAYBE_ENABLED, value)
        if (value) editor.commit() else editor.apply()
    }

    fun searchUrl(context: Context, query: String): String {
        val encoded = android.net.Uri.encode(query)
        return when (searchEngine(context)) {
            "google" -> "https://www.google.com/search?q=$encoded"
            "duckduckgo" -> "https://duckduckgo.com/?q=$encoded"
            else -> "https://www.bing.com/search?q=$encoded"
        }
    }

    fun homeUrl(context: Context): String =
        when (searchEngine(context)) {
            "google" -> "https://www.google.com"
            "duckduckgo" -> "https://duckduckgo.com"
            else -> "https://www.bing.com"
        }
}
