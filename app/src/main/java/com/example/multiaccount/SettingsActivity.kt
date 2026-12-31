package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import org.mozilla.geckoview.GeckoRuntimeSettings
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 浏览器设置页：所有设置在一页里，按小标题分组。 */
class SettingsActivity : Activity() {

    private lateinit var store: EnvStore
    private lateinit var content: LinearLayout
    private lateinit var accountsBox: LinearLayout
    private lateinit var searchValue: TextView
    private lateinit var translateValue: TextView
    private lateinit var trackingBox: LinearLayout
    private lateinit var dohServerValue: TextView
    private lateinit var autoplayBox: LinearLayout
    private lateinit var backgroundValue: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = EnvStore(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
        }
        Ui.applyInsets(root)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 18), Ui.dp(context, 12), Ui.dp(context, 18), Ui.dp(context, 12))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(itemText("‹", 28f, Color.rgb(35, 45, 58)).apply {
            setPadding(0, 0, Ui.dp(context, 18), 0)
            setOnClickListener { finish() }
        })
        header.addView(itemText("设置", 21f, Color.rgb(35, 45, 58), true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 16), Ui.dp(context, 24))
        }
        val scroll = ScrollView(this).apply {
            addView(content, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        Ui.lightSystemBarIcons(window)
        buildContent()
    }

    /** 填充整页（只在打开设置页、从备份恢复页返回时各调用一次）。 */
    private fun buildContent() {
        content.removeAllViews()

        content.addView(sectionTitle("账号", "点账号可重命名、清除数据或删除"))
        accountsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(accountsBox)
        refreshAccounts()

        content.addView(sectionTitle("常用"))
        searchValue = valueText("")
        translateValue = valueText("")
        // 两个开关二选一：打开一个时把另一个拨回关
        var bottomSwitch: Switch? = null
        var bothSwitch: Switch? = null
        fun setAutoHide(mode: Int, on: Boolean, other: Switch?) {
            if (on) {
                BrowserPrefs.setAutoHideBars(this, mode)
                other?.isChecked = false
            } else if (BrowserPrefs.autoHideBars(this) == mode) {
                BrowserPrefs.setAutoHideBars(this, AutoHideLayout.OFF)
            }
        }
        val autoHideBoth = switchRow(
            "滑动时收起顶栏和底栏", "上滑收起、下滑展开；平板收起标签条和工具栏",
            BrowserPrefs.autoHideBars(this) == AutoHideLayout.BOTH
        ) { on -> setAutoHide(AutoHideLayout.BOTH, on, bottomSwitch) }
        val autoHideBottom = switchRow(
            "滑动时只收起底栏", "地址栏和账号名保留；平板没有底栏，无效果",
            BrowserPrefs.autoHideBars(this) == AutoHideLayout.BOTTOM
        ) { on -> setAutoHide(AutoHideLayout.BOTTOM, on, bothSwitch) }
        bothSwitch = autoHideBoth.getChildAt(1) as Switch
        bottomSwitch = autoHideBottom.getChildAt(1) as Switch
        addSettingGroup(content, listOf(
            settingRow("默认搜索引擎", "", searchValue) { chooseSearchEngine() },
            settingRow("网页翻译接口", "点翻译按钮时才联网", translateValue) { chooseTranslateEngine() },
            switchRow("新标签打开搜索首页", "关闭时是空白页", BrowserPrefs.openHome(this)) { on ->
                BrowserPrefs.setOpenHome(this, on)
            },
            switchRow("下载前确认", "", BrowserPrefs.askDownload(this)) { on ->
                BrowserPrefs.setAskDownload(this, on)
            },
            autoHideBoth,
            autoHideBottom
        ))
        refreshValues()

        content.addView(sectionTitle("起始页背景", "铺到标签、地址栏和底栏后面，打开网页后恢复"))
        backgroundValue = valueText("")
        addSettingGroup(content, listOf(
            settingRow("背景图", "必应图片每天联网取一次", backgroundValue) { chooseStartBackground() },
            settingRow("换一张", "换成必应较早几天的图片", valueText("")) { fetchStartBackground(true) },
            settingRow("从相册选图", "固定使用这一张，不联网", valueText("")) { chooseStartImage() }
        ))
        refreshStartBackground()

        content.addView(sectionTitle("视频和声音", "改完后刷新网页"))
        autoplayBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(autoplayBox)
        refreshAutoplaySettings()

        content.addView(sectionTitle("跟踪防护"))
        trackingBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(trackingBox)
        refreshTrackingSettings()

        content.addView(sectionTitle("隐私增强"))
        addSettingGroup(content, listOf(
            switchRow("清除网址跟踪参数", "去掉链接里的 fbclid、gclid 等", BrowserPrefs.stripTrackingParams(this)) { on ->
                BrowserPrefs.setStripTrackingParams(this, on)
                Gecko.applyStripTrackingParams(this)
            },
            switchRow("全局隐私控制（GPC）", "要求网站不出售你的数据，网站不一定遵守", BrowserPrefs.globalPrivacyControl(this)) { on ->
                BrowserPrefs.setGlobalPrivacyControl(this, on)
                Gecko.applyGlobalPrivacyControl(this)
            },
            switchRow("跳转跟踪防护", "清除中转跳转网站的数据；内核会定时清理", BrowserPrefs.bounceProtection(this)) { on ->
                BrowserPrefs.setBounceProtection(this, on)
                Gecko.applyBounceProtection(this)
            },
            switchRow("限制 WebRTC 暴露本地地址", "部分语音、视频通话可能连不上", BrowserPrefs.limitWebRtcAddresses(this)) { on ->
                BrowserPrefs.setLimitWebRtcAddresses(this, on)
                Gecko.applyWebRtcLimit(this)
            },
            switchRow("屏蔽远程字体", "部分网站图标可能显示异常", BrowserPrefs.blockRemoteFonts(this)) { on ->
                BrowserPrefs.setBlockRemoteFonts(this, on)
                Gecko.applyRemoteFonts(this)
            },
            switchRow("屏蔽 CSP 报告", "不向网站发送安全策略违规报告", BrowserPrefs.blockCspReports(this)) { on ->
                BrowserPrefs.setBlockCspReports(this, on)
                Gecko.applyCspReports(this)
            }
        ))

        content.addView(sectionTitle("安全"))
        addSettingGroup(content, listOf(
            switchRow("HTTPS-only 模式", "不支持 HTTPS 的网站会被阻止", BrowserPrefs.httpsOnly(this)) { on ->
                BrowserPrefs.setHttpsOnly(this, on)
                Gecko.applyHttpsOnly(this)
            },
            switchRow("局域网访问防护", "访问局域网或本机前先问你；fake-ip 代理下基本无效", BrowserPrefs.localAccessProtection(this)) { on ->
                BrowserPrefs.setLocalAccessProtection(this, on)
                Gecko.applyLocalAccessProtection(this)
            },
            switchRow("通行密钥", "关闭时安全密钥也停用；改完后刷新网页", BrowserPrefs.passkeys(this)) { on ->
                BrowserPrefs.setPasskeys(this, on)
                Gecko.applyPasskeys(this)
            },
            settingRow("网站权限", "跨站存储、DRM、局域网访问等；可撤销", itemText("管理", 13f, Color.rgb(35, 105, 190))) {
                showSitePermissions()
            }
        ))

        content.addView(sectionTitle("省流量和省电"))
        addSettingGroup(content, listOf(
            switchRow("后台标签继续播放媒体", "开启后可能增加内存占用和耗电", BrowserPrefs.keepBackgroundMedia(this)) { on ->
                BrowserPrefs.setKeepBackgroundMedia(this, on)
            },
            prefetchRow("禁止预取下一页", "不提前下载下一页", BrowserPrefs.Prefetch.NEXT_PAGE),
            prefetchRow("禁止 DNS 预解析", "不提前查询链接的域名", BrowserPrefs.Prefetch.DNS),
            prefetchRow("禁止访问预测", "不按访问记录提前连接", BrowserPrefs.Prefetch.PREDICTOR),
            prefetchRow("禁止预连接", "打开新页面可能略慢", BrowserPrefs.Prefetch.PRECONNECT)
        ))

        content.addView(sectionTitle("网站进程隔离", "两个都关 = 全部隔离；改完后划掉应用重新打开"))
        // 两个开关二选一；都关时是内核默认的全部隔离
        var noneSwitch: Switch? = null
        var highSwitch: Switch? = null
        fun setIsolation(value: Int, on: Boolean, other: Switch?) {
            if (on) {
                BrowserPrefs.setIsolationStrategy(this, value)
                other?.isChecked = false
            } else if (BrowserPrefs.isolationStrategy(this) == value) {
                BrowserPrefs.setIsolationStrategy(this, GeckoRuntimeSettings.STRATEGY_ISOLATE_EVERYTHING)
            } else {
                return
            }
            Gecko.applyIsolationStrategy(this)
        }
        val isolateNone = switchRow(
            "全部不隔离（0）", "普通网站共用进程；防恶意网页跨站读取的保护降低最多",
            BrowserPrefs.isolationStrategy(this) == GeckoRuntimeSettings.STRATEGY_ISOLATE_NOTHING
        ) { on -> setIsolation(GeckoRuntimeSettings.STRATEGY_ISOLATE_NOTHING, on, highSwitch) }
        val isolateHigh = switchRow(
            "只隔离重要网站（2）", "登录过等网站由内核识别后单独隔离，不保证全部认出",
            BrowserPrefs.isolationStrategy(this) == GeckoRuntimeSettings.STRATEGY_ISOLATE_HIGH_VALUE
        ) { on -> setIsolation(GeckoRuntimeSettings.STRATEGY_ISOLATE_HIGH_VALUE, on, noneSwitch) }
        noneSwitch = isolateNone.getChildAt(1) as Switch
        highSwitch = isolateHigh.getChildAt(1) as Switch
        addSettingGroup(content, listOf(isolateNone, isolateHigh))

        content.addView(sectionTitle("连接", "改完后划掉应用重新打开，效果最完整"))
        dohServerValue = valueText(Uri.parse(BrowserPrefs.dohServer(this)).host ?: BrowserPrefs.dohServer(this))
        addSettingGroup(content, listOf(
            switchRow("安全 DNS（DoH）", "失败时不回退系统 DNS", BrowserPrefs.dohEnabled(this)) { on ->
                BrowserPrefs.setDohEnabled(this, on)
                Gecko.applyDoh(this)
            },
            settingRow("DoH 服务器地址", "默认 Cloudflare", dohServerValue) { editDohServer() },
            switchRow("禁用 HTTP/3", "只走 TCP", BrowserPrefs.disableHttp3(this)) { on ->
                BrowserPrefs.setDisableHttp3(this, on)
                Gecko.applyHttp3(this)
            },
            switchRow("禁用 IPv6 DNS 查询", "只支持 IPv6 的网站会打不开", BrowserPrefs.disableIpv6(this)) { on ->
                BrowserPrefs.setDisableIpv6(this, on)
                Gecko.applyIpv6(this)
            },
            switchRow("禁用 HTTPS 记录和 ECH", "访问的域名少一层加密保护", BrowserPrefs.disableHttpsRr(this)) { on ->
                BrowserPrefs.setDisableHttpsRr(this, on)
                Gecko.applyHttpsRr(this)
            },
            switchRow("退后台断开长连接", "回来后重新连接；关掉为内核默认", BrowserPrefs.closeOnBackground(this)) { on ->
                BrowserPrefs.setCloseOnBackground(this, on)
                Gecko.applyCloseOnBackground(this)
            }
        ))

        content.addView(sectionTitle("数据与系统"))
        addSettingGroup(content, listOf(
            settingRow("备份与恢复", "本地文件或坚果云", valueText("")) {
                startActivityForResult(Intent(this, BackupActivity::class.java), REQ_BACKUP)
            },
            settingRow("导入 Edge 收藏夹", "选择 HTML 文件，跳过重复网址", valueText("")) { chooseEdgeBookmarks() },
            settingRow("设为默认浏览器", "打开系统设置", valueText("")) { openDefaultAppsSettings() },
            switchRow("诊断模式", "开启后记录网页、视频和纵向滑动性能；可导出诊断日志", BrowserPrefs.diagnostics(this)) { on ->
                BrowserPrefs.setDiagnostics(this, on)
            }
        ))

        val appVersion = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "未知"
        } catch (_: Exception) { "未知" }
        content.addView(itemText(
            "${getString(R.string.app_name)} $appVersion\n基于 GeckoView（Firefox 内核）构建",
            12f, Color.rgb(125, 135, 148)
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, Ui.dp(context, 16), 0, 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        content.addView(itemText("检查内核更新", 14f, Color.rgb(35, 105, 190), true).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(context, 14), 0, Ui.dp(context, 14))
            background = rowRipple()
            isClickable = true
            isFocusable = true
            setOnClickListener { checkKernelUpdate(this) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** 严格模式依赖“禁止自动播放”，总开关变化时只重画这一组。 */
    private fun refreshAutoplaySettings() {
        autoplayBox.removeAllViews()
        val block = BrowserPrefs.blockAutoplay(this)
        addSettingGroup(autoplayBox, listOf(
            switchRow("禁止自动播放", "有声和静音视频都拦；点过页面后仍可能自动播放", block) { on ->
                BrowserPrefs.setBlockAutoplay(this, on)
                Gecko.applyAutoplay(this)
                refreshAutoplaySettings()
            },
            switchRow("严格模式", "每个视频都要点一下才播；个别网站可能要多点一次",
                block && BrowserPrefs.strictAutoplay(this), enabled = block) { on ->
                BrowserPrefs.setStrictAutoplay(this, on)
                Gecko.applyAutoplay(this)
            }
        ))
    }

    private fun prefetchRow(title: String, subtitle: String, item: BrowserPrefs.Prefetch) =
        switchRow(title, subtitle, BrowserPrefs.prefetchBlocked(this, item)) { on ->
            BrowserPrefs.setPrefetchBlocked(this, item, on)
            Gecko.applyPrefetch(this, item)
        }

    /**
     * 只在点击时联网：读版本清单和打包进来的内核版本比较，再读一份更新说明（有新版读新版的，
     * 没有就读当前版本的）并翻译成中文。任何一步失败都不重试。
     */
    private fun checkKernelUpdate(button: TextView) {
        button.isEnabled = false
        button.text = "正在检查…"
        Thread {
            val result = runCatching { fetchLatestKernel() }
            val notes = result.getOrNull()?.let { latest ->
                val hasNew = compareVersions(latest, BuildConfig.GECKO_VERSION) > 0
                runCatching { releaseNotes(hasNew) }
                    .getOrElse { "更新说明读取失败：${it.message ?: it.javaClass.simpleName}" }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                button.isEnabled = true
                button.text = "检查内核更新"
                val current = BuildConfig.GECKO_VERSION
                val message = result.fold(
                    { latest ->
                        if (compareVersions(latest, current) > 0)
                            "发现新版内核。\n\n当前：$current\n最新：$latest\n\n内核打包在应用里，需要改版本号重新构建才能升级。"
                        else "当前已是最新正式版。\n\n版本：$current"
                    },
                    { error -> "检查失败：${error.message ?: error.javaClass.simpleName}" }
                ) + if (notes != null) "\n\n$notes" else ""
                AlertDialog.Builder(this)
                    .setTitle("内核更新")
                    .setMessage(message)
                    .setPositiveButton("确定", null)
                    .show()
            }
        }.start()
    }

    /** 只能在后台线程调用。 */
    private fun fetchLatestKernel(): String =
        Regex("<version>([0-9.]+)</version>")
            .findAll(httpText(GECKO_METADATA))
            .map { it.groupValues[1] }
            .maxWithOrNull { a, b -> compareVersions(a, b) }
            ?: throw IOException("版本清单里没有版本号")

    /**
     * 只能在后台线程调用。内核版本号里没有小版本（162.0.x 的 x），所以当前版本取内核自带的
     * MOZILLA_VERSION；有新版时向 Mozilla 查安卓正式版的版本号。
     */
    private fun releaseNotes(hasNew: Boolean): String {
        val current = org.mozilla.geckoview.BuildConfig.MOZILLA_VERSION
        var version = current
        var header = ""
        if (hasNew) {
            val released = JSONObject(httpText(MOBILE_VERSIONS)).getString("version")
            if (compareVersions(released, current) > 0) version = released
            else header = "新版构建还没有单独的更新说明，下面是当前版本的。\n\n"
        }
        if (!version.matches(Regex("[0-9]+(\\.[0-9]+){1,3}"))) throw IOException("版本号格式异常")

        val notes = JSONObject(httpText("$RELEASE_NOTES$version-release.json")).getJSONArray("notes")
        val items = (0 until notes.length())
            .map { notes.getJSONObject(it) }
            .filter { it.optBoolean("is_public", true) && !it.optString("note").startsWith("Reference link") }
            .sortedByDescending { it.optInt("sort_num") }
            .take(20)
        if (items.isEmpty()) return "$header$version 没有列出具体的更新内容。"

        val english = items.map { plainNote(it.optString("note")) }
        var footer = ""
        val texts = try {
            TranslationService.translateBatch(BrowserPrefs.translateEngine(this), "zh-CN", english)
        } catch (e: Exception) {
            footer = "\n\n翻译失败，以上是英文原文。"
            english
        }
        val lines = items.indices.joinToString("\n\n") { i ->
            val tag = when (items[i].optString("tag")) {
                "New" -> "新增："
                "Fixed" -> "修复："
                "Changed" -> "变更："
                else -> ""
            }
            "• $tag${texts[i]}"
        }
        return "$header$version 更新内容\n\n$lines$footer\n\n（这是 Firefox 安卓版的说明，其中的界面功能本浏览器不一定有。）"
    }

    /** 去掉说明里的链接标记，只留文字。 */
    private fun plainNote(raw: String): String = raw
        .replace(Regex("""(?m)^\s*\[[^\]]+\]:.*$"""), "")
        .replace(Regex("""\(\[(Bug [0-9]+|Learn more)\](\[[^\]]*\]|\([^)]*\))\)"""), "")
        .replace(Regex("""\[([^\]]+)\](\[[^\]]*\]|\([^)]*\))"""), "$1")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(3000)
        .ifEmpty { "（无文字说明）" }

    /** 只能在后台线程调用：读一个小的文本文件。 */
    private fun httpText(address: String): String {
        val client = AppNet.client.newBuilder()
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        client.newCall(okhttp3.Request.Builder().url(address).build()).execute().use { response ->
            if (response.code != 200) throw IOException("服务器返回 ${response.code}")
            val body = response.body ?: throw IOException("服务器返回了空内容")
            val bytes = body.byteStream().use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_METADATA_BYTES) throw IOException("返回内容过大")
                }
                out.toByteArray()
            }
            return String(bytes, Charsets.UTF_8)
        }
    }

    /** 按点分段逐段比较数字，例如 162.0.20261214154921。 */
    private fun compareVersions(a: String, b: String): Int {
        val x = a.split('.')
        val y = b.split('.')
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrNull(i)?.toLongOrNull() ?: 0L).compareTo(y.getOrNull(i)?.toLongOrNull() ?: 0L)
            if (c != 0) return c
        }
        return 0
    }

    private fun addSettingGroup(parent: LinearLayout, rows: List<View>) {
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground()
            clipToOutline = true
        }
        rows.forEachIndexed { index, row ->
            if (index > 0) {
                group.addView(View(this).apply { setBackgroundColor(Color.rgb(235, 238, 242)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1)).apply {
                        leftMargin = Ui.dp(this@SettingsActivity, 16)
                        rightMargin = Ui.dp(this@SettingsActivity, 16)
                    })
            }
            group.addView(row)
        }
        parent.addView(group, cardParams())
    }

    /** 重画“账号”区域（只在填充页面和账号改名、删除之后调用）。新建账号在浏览器首页的 ＋ 里。 */
    private fun refreshAccounts() {
        val envs = store.load()
        accountsBox.removeAllViews()
        if (envs.isEmpty()) {
            accountsBox.addView(itemText("还没有账号，在浏览器首页点 ＋ 新建", 13f, Color.rgb(125, 135, 148)).apply {
                setPadding(Ui.dp(context, 4), 0, 0, Ui.dp(context, 12))
            })
        } else {
            addSettingGroup(accountsBox, envs.map { accountRow(it) })
        }
    }

    private fun accountRow(env: Env) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
        background = rowRipple()
        isClickable = true
        isFocusable = true
        addView(itemText(env.name, 16f, Color.rgb(35, 45, 58), true).apply {
            maxLines = 1
            compoundDrawablePadding = Ui.dp(context, 10)
            setCompoundDrawablesWithIntrinsicBounds(Ui.dot(context, env.color, 10), null, null, null)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(itemText("›", 22f, Color.rgb(150, 160, 172)))
        setOnClickListener { showAccountMenu(env) }
    }

    private fun showAccountMenu(env: Env) {
        AlertDialog.Builder(this)
            .setTitle(env.name)
            .setItems(arrayOf("重命名", "清除网站数据", "删除")) { _, which ->
                when (which) {
                    0 -> Ui.promptName(this, "重命名", env.name) { name ->
                        store.rename(env.id, name)
                        refreshAccounts()
                    }
                    1 -> confirmWipe(env)
                    else -> confirmDelete(env)
                }
            }
            .show()
    }

    private fun confirmWipe(env: Env) {
        val clearHistory = CheckBox(this).apply {
            text = "同时清除该账号的历史记录"
            textSize = 14f
            setTextColor(Color.rgb(45, 55, 68))
            isChecked = false
        }
        val clearRecentlyClosed = CheckBox(this).apply {
            text = "同时清除该账号的最近关闭记录"
            textSize = 14f
            setTextColor(Color.rgb(45, 55, 68))
            isChecked = false
        }
        val clearDownloads = CheckBox(this).apply {
            text = "同时清除该账号的下载记录（文件保留）"
            textSize = 14f
            setTextColor(Color.rgb(45, 55, 68))
            isChecked = false
        }
        val options = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 24), Ui.dp(context, 4), Ui.dp(context, 24), Ui.dp(context, 8))
            addView(clearHistory)
            addView(clearRecentlyClosed)
            addView(clearDownloads)
        }
        AlertDialog.Builder(this)
            .setTitle("清除网站数据")
            .setMessage(
                "会清除“${env.name}”里所有网站的 Cookie（登录状态）、网站存储和缓存，" +
                    "该账号需要重新登录各个网站。账号和它的标签会保留，标签会重新加载。" +
                    "网页和图片缓存无法只清一个账号，所有账号的缓存会一起清除（不影响其他账号的登录状态）。" +
                    "下面三项默认不勾选；不勾选时，历史记录、最近关闭记录和下载记录保持不变。"
            )
            .setView(options)
            .setPositiveButton("清除") { _, _ ->
                store.requestWipe(env.id, clearHistory.isChecked, clearRecentlyClosed.isChecked, clearDownloads.isChecked)
                Toast.makeText(this, "返回浏览器后清除", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(env: Env) {
        AlertDialog.Builder(this)
            .setTitle("删除账号")
            .setMessage("删除“${env.name}”会关闭它的所有标签，并清除该账号里所有登录状态、网站数据和下载记录（下载的文件保留），且无法恢复。")
            .setPositiveButton("删除") { _, _ ->
                store.remove(env.id)
                refreshAccounts()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun refreshTrackingSettings() {
        trackingBox.removeAllViews()
        val preset = BrowserPrefs.trackingPreset(this)
        val presetLabel = when (preset) {
            "standard" -> "标准"
            "custom" -> "自定义"
            else -> "严格"
        }
        val rows = ArrayList<View>()
        rows.add(switchRow("跟踪防护总开关", "关闭后暂停跟踪器拦截、Cookie 限制和跟踪 Cookie 清理。", BrowserPrefs.trackingEnabled(this)) { on ->
            BrowserPrefs.setTrackingEnabled(this, on)
            Gecko.applyTrackingProtection(this)
            refreshTrackingSettings()
        })
        val cookieBehavior = BrowserPrefs.trackingCookieBehavior(this)
        val etpLevelDescription = if (cookieBehavior == "non_trackers" || cookieBehavior == "partition") {
            "标准兼容性更好；严格拦截更多内容；自定义可逐项配置。"
        } else {
            "当前 Cookie 策略不启用 ETP 标准/严格列表；独立跟踪器类别仍按所选类别执行。"
        }
        rows.add(settingRow("防护级别", etpLevelDescription, itemText(presetLabel, 13f, Color.rgb(35, 105, 190))) {
            chooseTrackingPreset()
        })
        if (preset == "custom") {
            rows.addAll(listOf(
                switchRow("广告跟踪器", "拦截广告网络用于跨网站追踪的请求。", BrowserPrefs.trackingAds(this)) { on ->
                    BrowserPrefs.setTrackingAds(this, on)
                    Gecko.applyTrackingProtection(this)
                    refreshTrackingSettings()
                },
                switchRow("分析跟踪器", "拦截用于用户画像和行为分析的跟踪器。", BrowserPrefs.trackingAnalytics(this)) { on ->
                    BrowserPrefs.setTrackingAnalytics(this, on)
                    Gecko.applyTrackingProtection(this)
                    refreshTrackingSettings()
                },
                switchRow("社交媒体跟踪", "拦截社交平台跟踪器及其社交跟踪名单。", BrowserPrefs.trackingSocial(this)) { on ->
                    BrowserPrefs.setTrackingSocial(this, on)
                    if (!on) BrowserPrefs.setTrackingStrictSocial(this, false)
                    Gecko.applyTrackingProtection(this)
                    refreshTrackingSettings()
                },
                switchRow(
                    "严格社交跟踪拦截",
                    "需要同时开启社交媒体跟踪；关闭基础社交跟踪时，此项会自动关闭并禁用。",
                    BrowserPrefs.trackingStrictSocial(this) && BrowserPrefs.trackingSocial(this),
                    enabled = BrowserPrefs.trackingSocial(this)
                ) { on ->
                    BrowserPrefs.setTrackingStrictSocial(this, on && BrowserPrefs.trackingSocial(this))
                    Gecko.applyTrackingProtection(this)
                    refreshTrackingSettings()
                },
                switchRow("跟踪内容", "拦截已知的跟踪内容资源；可能影响部分网站功能。", BrowserPrefs.trackingContent(this)) { on ->
                    BrowserPrefs.setTrackingContent(this, on)
                    Gecko.applyTrackingProtection(this)
                    refreshTrackingSettings()
                },
                switchRow("邮件跟踪器", "拦截已知邮件打开跟踪资源。", BrowserPrefs.trackingEmail(this)) { on ->
                    BrowserPrefs.setTrackingEmail(this, on)
                    Gecko.applyTrackingProtection(this)
                    refreshTrackingSettings()
                },
                switchRow("指纹识别防护", "阻止已知用于设备指纹识别的跟踪器。", BrowserPrefs.trackingFingerprinting(this)) { on ->
                    BrowserPrefs.setTrackingFingerprinting(this, on)
                    Gecko.applyTrackingProtection(this)
                    refreshTrackingSettings()
                },
                switchRow("加密货币挖矿防护", "阻止已知的网页加密货币挖矿脚本。", BrowserPrefs.trackingCryptomining(this)) { on ->
                    BrowserPrefs.setTrackingCryptomining(this, on)
                    Gecko.applyTrackingProtection(this)
                    refreshTrackingSettings()
                }
            ))
        }
        rows.add(switchRow("跟踪 Cookie 清理", "清理长期未交互的跟踪 Cookie；仅在兼容的 Cookie 策略下生效。", BrowserPrefs.trackingCookiePurging(this)) { on ->
            BrowserPrefs.setTrackingCookiePurging(this, on)
            Gecko.applyTrackingProtection(this)
            refreshTrackingSettings()
        })
        rows.add(settingRow("Cookie 策略", "应用到所有账号环境；当前浏览器没有独立的隐私浏览会话。", itemText(trackingCookieBehaviorLabel(), 13f, Color.rgb(35, 105, 190))) {
            chooseTrackingCookieBehavior()
        })
        rows.add(settingRow("网站例外名单", "按账号环境隔离例外；移除例外后刷新网站恢复防护。", itemText("管理", 13f, Color.rgb(35, 105, 190))) {
            showTrackingExceptions()
        })
        rows.add(settingRow("全局防护统计", "查看累计防护事件、最近 30 天分类统计和每日记录。", itemText("查看", 13f, Color.rgb(35, 105, 190))) {
            showGlobalTrackingReport()
        })
        addSettingGroup(trackingBox, rows)
    }

    private fun trackingCookieBehaviorLabel(): String =
        when (BrowserPrefs.trackingCookieBehavior(this)) {
            "partition" -> "动态第一方隔离（dFPI）"
            "first_party" -> "仅第一方 Cookie"
            "visited" -> "仅允许已访问网站"
            "none" -> "拒绝全部 Cookie"
            "all" -> "接受全部 Cookie"
            else -> "仅允许非跟踪器 Cookie"
        }

    private fun chooseTrackingCookieBehavior() {
        val values = arrayOf("non_trackers", "partition", "first_party", "visited", "all", "none")
        val labels = arrayOf(
            "仅允许非跟踪器 Cookie",
            "动态第一方隔离（dFPI）",
            "仅第一方 Cookie",
            "仅允许已访问网站",
            "接受全部 Cookie",
            "拒绝全部 Cookie"
        )
        val selected = values.indexOf(BrowserPrefs.trackingCookieBehavior(this)).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("Cookie 策略")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setTrackingCookieBehavior(this, values[which])
                Gecko.applyTrackingProtection(this)
                dialog.dismiss()
                refreshTrackingSettings()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun sitePermissionName(type: Int): String? {
        return when (type) {
            org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS -> "跨站存储访问"
            org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> "DRM 内容播放"
            org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> "持久存储"
            org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS -> "访问局域网"
            org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS -> "访问本机服务"
            else -> null
        }
    }

    /** 内核按账号保存的网站权限（摄像头 / 麦克风 / 定位在地址栏盾牌里管理）。只在点开时读取一次。 */
    private fun showSitePermissions() {
        val runtime = Gecko.runtime(applicationContext)
        runtime.storageController.getAllPermissions().accept({ permissions ->
            val saved = permissions.orEmpty().filter {
                !it.privateMode && sitePermissionName(it.permission) != null &&
                    it.value != org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (saved.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("网站权限")
                        .setMessage("目前没有保存的网站权限。")
                        .setPositiveButton("完成", null)
                        .show()
                    return@runOnUiThread
                }
                val names = store.load().associate { it.id to it.name }
                val labels = saved.map { permission ->
                    val account = permission.contextId?.let { names[it] } ?: "默认环境"
                    val host = Uri.parse(permission.uri).host ?: permission.uri
                    val third = permission.thirdPartyOrigin?.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: ""
                    val state = if (permission.value == org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW) "已允许" else "已拒绝"
                    "$account · $host\n${sitePermissionName(permission.permission)}$third · $state"
                }
                AlertDialog.Builder(this)
                    .setTitle("网站权限")
                    .setItems(labels.toTypedArray()) { _, which ->
                        AlertDialog.Builder(this)
                            .setTitle("撤销权限")
                            .setMessage(labels[which] + "\n\n撤销后，网站下次需要时会重新询问。")
                            .setPositiveButton("撤销") { _, _ ->
                                runtime.storageController.setPermission(
                                    saved[which],
                                    org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
                                )
                                // 重新列一次：撤掉的条目应当消失
                                showSitePermissions()
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }
        }, { error ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this, "读取网站权限失败：${error?.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                }
            }
        })
    }

    private fun showTrackingExceptions() {
        val runtime = Gecko.runtime(applicationContext)
        runtime.storageController.getAllPermissions().accept({ permissions ->
            val exceptions = permissions.orEmpty().filter {
                it.permission == org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_TRACKING &&
                    it.value == org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (exceptions.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("网站例外名单")
                        .setMessage("目前没有暂停跟踪防护的网站。")
                        .setPositiveButton("完成", null)
                        .show()
                    return@runOnUiThread
                }
                val names = store.load().associate { it.id to it.name }
                val labels = exceptions.map { permission ->
                    val account = permission.contextId?.let { names[it] } ?: "默认环境"
                    val host = Uri.parse(permission.uri).host ?: permission.uri
                    "$account · $host"
                }
                AlertDialog.Builder(this)
                    .setTitle("网站例外名单")
                    .setItems(labels.toTypedArray()) { _, which ->
                        val permission = exceptions[which]
                        val host = Uri.parse(permission.uri).host ?: permission.uri
                        AlertDialog.Builder(this)
                            .setTitle("恢复网站防护")
                            .setMessage("移除“$host”的跟踪防护例外？")
                            .setPositiveButton("恢复防护") { _, _ ->
                                runtime.storageController.setPermission(
                                    permission,
                                    org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                                )
                                Toast.makeText(this, "已恢复该网站防护；刷新页面后生效", Toast.LENGTH_LONG).show()
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }
        }, { error ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this, "读取网站例外失败：${error?.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                }
            }
        })
    }

    private fun showGlobalTrackingReport() {
        val controller = Gecko.runtime(applicationContext).contentBlockingController
        val now = System.currentTimeMillis()
        val thirtyDaysAgo = now - 30L * 24L * 60L * 60L * 1000L
        controller.sumAllTrackingDbEvents().accept({ total ->
            controller.getTrackingDbEarliestRecordedDate().accept({ earliest ->
                controller.getTrackingDbEventsByDateRange(thirtyDaysAgo, now).accept({ events ->
                    val records = events.orEmpty()
                    val typeNames = mapOf(
                        org.mozilla.geckoview.ContentBlockingController.TrackingDbEvent.TRACKERS_ID to "跟踪器脚本",
                        org.mozilla.geckoview.ContentBlockingController.TrackingDbEvent.TRACKING_COOKIES_ID to "跟踪 Cookie",
                        org.mozilla.geckoview.ContentBlockingController.TrackingDbEvent.OTHER_COOKIES_BLOCKED_ID to "其他 Cookie",
                        org.mozilla.geckoview.ContentBlockingController.TrackingDbEvent.CRYPTOMINERS_ID to "加密货币挖矿",
                        org.mozilla.geckoview.ContentBlockingController.TrackingDbEvent.FINGERPRINTERS_ID to "指纹识别器",
                        org.mozilla.geckoview.ContentBlockingController.TrackingDbEvent.SOCIAL_ID to "社交跟踪器",
                        org.mozilla.geckoview.ContentBlockingController.TrackingDbEvent.SUSPICIOUS_FINGERPRINTERS_ID to "可疑指纹脚本",
                        org.mozilla.geckoview.ContentBlockingController.TrackingDbEvent.BOUNCETRACKERS_ID to "跳转跟踪器"
                    )
                    val byType = records.groupBy { it.type }
                        .map { (type, items) -> (typeNames[type] ?: "其他事件") to items.sumOf { it.count } }
                        .sortedByDescending { it.second }
                    val byDate = records.groupBy { it.date ?: "日期未知" }
                        .map { (date, items) -> date to items.sumOf { it.count } }
                        .sortedByDescending { it.first }
                        .take(7)
                    val recentTotal = records.sumOf { it.count }
                    val earliestMillis = earliest ?: 0L
                    val earliestLabel = if (earliestMillis > 0L) {
                        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(earliestMillis))
                    } else {
                        "暂无记录"
                    }
                    val body = buildString {
                        append("累计防护事件：").append(total ?: 0).append(" 次\n")
                        append("最早记录日期：").append(earliestLabel).append("\n\n")
                        append("最近 30 天：").append(recentTotal).append(" 次\n")
                        if (byType.isEmpty()) {
                            append("暂无分类记录")
                        } else {
                            byType.forEach { (name, count) ->
                                append(name).append("：").append(count).append(" 次\n")
                            }
                        }
                        if (byDate.isNotEmpty()) {
                            append("\n最近 7 个有记录的日期：\n")
                            byDate.forEach { (date, count) ->
                                append(date).append("：").append(count).append(" 次\n")
                            }
                        }
                        append("\n统计从启用防护统计数据库后开始累计；不包含启用前的历史数据。")
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        AlertDialog.Builder(this)
                            .setTitle("全局防护统计")
                            .setMessage(body)
                            .setPositiveButton("完成", null)
                            .show()
                    }
                }, { error -> showTrackingStatsError(error) })
            }, { error -> showTrackingStatsError(error) })
        }, { error -> showTrackingStatsError(error) })
    }

    private fun showTrackingStatsError(error: Throwable?) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this, "读取全局防护统计失败：${error?.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun chooseTrackingPreset() {
        val labels = arrayOf("标准", "严格", "自定义")
        val values = arrayOf("standard", "strict", "custom")
        val selected = values.indexOf(BrowserPrefs.trackingPreset(this)).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("跟踪防护级别")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setTrackingPreset(this, values[which])
                Gecko.applyTrackingProtection(this)
                dialog.dismiss()
                refreshTrackingSettings()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun refreshValues() {
        searchValue.text = when (BrowserPrefs.searchEngine(this)) {
            "google" -> "Google"
            "duckduckgo" -> "DuckDuckGo"
            else -> "Bing"
        }
        translateValue.text =
            if (BrowserPrefs.translateEngine(this) == "google") "谷歌（免费接口）" else "微软 Edge（免费接口）"
    }

    private fun chooseTranslateEngine() {
        val labels = arrayOf("微软 Edge（免费接口）", "谷歌（免费接口）")
        val selected = if (BrowserPrefs.translateEngine(this) == "google") 1 else 0
        AlertDialog.Builder(this).setTitle("网页翻译接口")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setTranslateEngine(this, if (which == 1) "google" else "microsoft")
                dialog.dismiss()
                refreshValues()
            }.setNegativeButton("取消", null).show()
    }

    private fun refreshStartBackground() {
        backgroundValue.text = when (StartBackground.mode(this)) {
            StartBackground.BING -> "必应每日"
            StartBackground.ALBUM -> "相册图片"
            else -> "关闭"
        }
    }

    private fun chooseStartBackground() {
        val names = arrayOf("关闭", "必应每日图片", "相册图片")
        AlertDialog.Builder(this).setTitle("起始页背景图")
            .setSingleChoiceItems(names, StartBackground.mode(this)) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    StartBackground.BING -> {
                        // 先切到必应：下载失败时起始页用以前存的图，没有就保持纯色
                        StartBackground.setMode(this, StartBackground.BING)
                        refreshStartBackground()
                        fetchStartBackground(false)
                    }
                    StartBackground.ALBUM -> {
                        if (StartBackground.file(this, StartBackground.ALBUM).isFile) {
                            StartBackground.setMode(this, StartBackground.ALBUM)
                            refreshStartBackground()
                        } else {
                            chooseStartImage()
                        }
                    }
                    else -> {
                        StartBackground.setMode(this, StartBackground.OFF)
                        refreshStartBackground()
                    }
                }
            }.setNegativeButton("取消", null).show()
    }

    /** 用户点了才联网；next = true 是“换一张”。 */
    private fun fetchStartBackground(next: Boolean) {
        val app = applicationContext
        runStartBackgroundTask("正在下载图片…", StartBackground.BING) { StartBackground.fetchBing(app, next) }
    }

    private fun chooseStartImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(intent, REQ_START_IMAGE)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "找不到文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    /** 在一次性后台线程里下载 / 保存背景图，成功后切到对应模式。 */
    private fun runStartBackgroundTask(message: String, mode: Int, work: () -> Unit) {
        val progress = AlertDialog.Builder(this).setMessage(message).setCancelable(false).create()
        progress.show()
        Thread {
            val result = runCatching(work)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.dismiss()
                result.fold(
                    {
                        StartBackground.setMode(this, mode)
                        refreshStartBackground()
                    },
                    { e -> Toast.makeText(this, "没有成功：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show() }
                )
            }
        }.start()
    }

    private fun chooseEdgeBookmarks() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/html"
        }
        try {
            startActivityForResult(intent, REQ_EDGE_BOOKMARKS)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "找不到文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // 备份页里可能恢复了账号和设置，回来后按最新数据重新填一次。
        if (requestCode == REQ_BACKUP) {
            buildContent()
            return
        }
        if (requestCode == REQ_START_IMAGE) {
            val image = data?.data
            if (resultCode == RESULT_OK && image != null) {
                val app = applicationContext
                runStartBackgroundTask("正在保存图片…", StartBackground.ALBUM) { StartBackground.saveAlbum(app, image) }
            }
            return
        }
        if (requestCode != REQ_EDGE_BOOKMARKS || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        importEdgeBookmarks(uri)
    }

    /**
     * 读文件和解析网页放到一次性后台线程；合并和保存回到主线程，且只在本页还在时做：
     * 本页被关掉说明浏览器界面已经回来并读过书签，这时再写会和它互相覆盖。
     */
    private fun importEdgeBookmarks(uri: Uri) {
        val progress = AlertDialog.Builder(this)
            .setMessage("正在导入书签…")
            .setCancelable(false)
            .create()
        progress.show()
        val app = applicationContext
        Thread {
            val parsed = runCatching {
                val html = app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                    val text = it.readText()
                    if (text.length > 10 * 1024 * 1024) throw IllegalArgumentException("文件超过 10 MB")
                    text
                } ?: throw IllegalArgumentException("无法读取文件")
                EdgeBookmarkImporter.parse(html)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    Toast.makeText(app, "导入已中断，请重新导入", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                progress.dismiss()
                parsed.fold(
                    { mergeEdgeBookmarks(it) },
                    { e -> Toast.makeText(this, "导入失败：${e.message ?: "文件格式无效"}", Toast.LENGTH_LONG).show() }
                )
            }
        }.start()
    }

    private fun mergeEdgeBookmarks(entries: List<EdgeBookmarkImporter.Entry>) {
        try {
            if (entries.isEmpty()) {
                Toast.makeText(this, "没有找到可导入的 HTTP/HTTPS 书签", Toast.LENGTH_LONG).show()
                return
            }
            val bookmarkStore = BookmarkStore(this)
            val saved = bookmarkStore.load()
            val knownUrls = saved.items.mapTo(HashSet()) { it.url }
            val now = System.currentTimeMillis()
            val folderIds = HashMap<String, String>()
            val folderById = saved.folders.associateBy { it.id }
            val pathById = HashMap<String, String>()
            fun savedPath(id: String, visiting: MutableSet<String> = HashSet()): String {
                if (!visiting.add(id)) return ""
                val folder = folderById[id] ?: return ""
                val parent = folder.parentId?.let { savedPath(it, visiting) }.orEmpty()
                return if (parent.isBlank()) folder.name else "$parent / ${folder.name}"
            }
            for (folder in saved.folders) {
                val path = savedPath(folder.id)
                pathById[folder.id] = path
                folderIds[path] = folder.id
            }
            fun ensureFolder(path: String): String? {
                if (path.isBlank()) return null
                var parentId: String? = null
                var currentPath = ""
                for (part in path.split(" / ").filter { it.isNotBlank() }) {
                    currentPath = if (currentPath.isEmpty()) part else "$currentPath / $part"
                    val id = folderIds[currentPath] ?: BookmarkFolder.newId().also { newId ->
                        saved.folders.add(BookmarkFolder(newId, part, now, parentId = parentId))
                        folderIds[currentPath] = newId
                    }
                    parentId = id
                }
                return parentId
            }
            val newBookmarks = ArrayList<Bookmark>()
            for (entry in entries) {
                // 先去重再建文件夹：全部跳过的目录不会留下空文件夹
                if (!knownUrls.add(entry.url)) continue
                val folderId = ensureFolder(entry.folderPath ?: "")
                newBookmarks.add(Bookmark(entry.title, entry.url, folderId, now))
            }
            val imported = newBookmarks.size
            if (imported > 0) saved.items.addAll(0, newBookmarks)
            if (imported > 0) bookmarkStore.save(saved.items, saved.folders)
            val message = if (imported > 0) "成功导入 $imported 个书签，跳过 ${entries.size - imported} 个重复网址" else "书签已存在，没有新增内容"
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "导入失败：${e.message ?: "文件格式无效"}", Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val REQ_EDGE_BOOKMARKS = 4713
        const val REQ_BACKUP = 4714
        const val REQ_START_IMAGE = 4715
        const val GECKO_METADATA =
            "https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview-omni/maven-metadata.xml"
        const val MOBILE_VERSIONS = "https://product-details.mozilla.org/1.0/mobile_versions.json"
        const val RELEASE_NOTES =
            "https://raw.githubusercontent.com/mozilla/release-notes/master/releases/firefox-for-android-"
        const val MAX_METADATA_BYTES = 2 * 1024 * 1024
    }

    private fun openDefaultAppsSettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "请在系统设置的“默认应用”里选择浏览器", Toast.LENGTH_LONG).show()
        }
    }

    private fun editDohServer() {
        val field = EditText(this).apply {
            setText(BrowserPrefs.dohServer(this@SettingsActivity))
            hint = "https://example.com/dns-query"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("DoH 服务器地址")
            .setMessage("填写 HTTPS DoH 服务地址。留空会恢复默认 Cloudflare 地址。保存后立即应用；DoH 关闭时只保存，开启后生效。")
            .setView(field)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val server = try {
                    BrowserPrefs.normalizeDohServer(field.text.toString())
                } catch (error: IllegalArgumentException) {
                    field.error = error.message ?: "服务器地址无效"
                    return@setOnClickListener
                }
                BrowserPrefs.setDohServer(this, server)
                Gecko.applyDoh(this)
                dohServerValue.text = Uri.parse(server).host ?: server
                Toast.makeText(this, "DoH 服务器地址已保存", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun chooseSearchEngine() {
        val labels = arrayOf("Bing", "Google", "DuckDuckGo")
        val values = arrayOf("bing", "google", "duckduckgo")
        val selected = values.indexOf(BrowserPrefs.searchEngine(this)).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("默认搜索引擎")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setSearchEngine(this, values[which])
                dialog.dismiss()
                refreshValues()
            }.setNegativeButton("取消", null).show()
    }

    private fun sectionTitle(title: String, hint: String = "") = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 4), Ui.dp(context, 20), 0, Ui.dp(context, 8))
        addView(itemText(title, 14f, Color.rgb(35, 105, 190), true))
        if (hint.isNotEmpty()) addView(itemText(hint, 12f, Color.rgb(125, 135, 148)).apply {
            setPadding(0, Ui.dp(context, 2), 0, 0)
        })
    }

    /** 行右侧的当前值。 */
    private fun valueText(value: String) = itemText(value, 13f, Color.rgb(35, 105, 190))

    private fun settingRow(title: String, subtitle: String, value: TextView, action: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
            isClickable = true
            isFocusable = true
            addView(rowLabels(title, subtitle),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            value.gravity = Gravity.CENTER_VERTICAL or Gravity.END
            value.maxWidth = Ui.dp(context, 132)
            value.textAlignment = TextView.TEXT_ALIGNMENT_VIEW_END
            value.setPadding(Ui.dp(context, 8), 0, 0, 0)
            addView(value, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(itemText("›", 20f, Color.rgb(150, 160, 172)).apply {
                setPadding(Ui.dp(context, 8), 0, 0, 0)
            })
            background = rowRipple()
            setOnClickListener { action() }
        }

    /** 开关项：点整行或点开关都直接切换并保存。 */
    private fun switchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        enabled: Boolean = true,
        onChange: (Boolean) -> Unit
    ) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
        isClickable = enabled
        isFocusable = enabled
        addView(rowLabels(title, subtitle),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = Switch(context).apply {
            contentDescription = title
            isChecked = checked
            isEnabled = enabled
            setPadding(Ui.dp(context, 8), 0, 0, 0)
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        addView(toggle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        background = rowRipple()
        setOnClickListener { if (enabled) toggle.toggle() }
    }

    private fun rowLabels(title: String, subtitle: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(itemText(title, 15f, Color.rgb(35, 45, 58), true))
        if (subtitle.isNotEmpty()) addView(itemText(subtitle, 12f, Color.rgb(125, 135, 148)).apply {
            setPadding(0, Ui.dp(context, 4), 0, 0)
        })
    }

    private fun cardBackground() = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = Ui.dp(this@SettingsActivity, 14).toFloat()
        setColor(Color.WHITE)
    }

    private fun rowRipple(): android.graphics.drawable.Drawable {
        val out = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
        return if (out.resourceId != 0) getDrawable(out.resourceId) ?: cardBackground() else cardBackground()
    }

    private fun cardParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = Ui.dp(this@SettingsActivity, 12) }

    private fun itemText(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }
}
