package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

/**
 * 主界面（启动入口），手机布局，多标签。
 *
 * - 一个标签属于一个账号（Env）。会话的 contextId = 账号 id，同账号的多个标签共享登录状态。
 * - 只有当前标签的会话挂在唯一的 GeckoView 上并处于 active；其他标签 setActive(false)。
 * - 后台最多保留 MAX_BACKGROUND 个还活着的会话，超过的按“最久没用”关闭；再点到它时用保存的网址重新加载。
 * - 还没打开过网页的新标签不创建会话。
 * 所有更新都由用户点击或 GeckoView 回调触发；没有定时器，没有后台工作。
 *
 * 布局：顶部「账号名(带颜色) + 地址栏」，中间网页 / 起始页，底部「后退 前进 新建标签 标签数 菜单」。
 * 点标签数进入全屏的标签切换页（卡片列表，可关闭 / 新建）。
 */
class BrowserActivity : Activity() {

    private lateinit var envStore: EnvStore
    private lateinit var tabStore: TabStore

    private lateinit var geckoView: GeckoView
    private lateinit var pageFrame: FrameLayout
    private lateinit var urlInput: EditText
    private lateinit var chip: TextView
    private lateinit var backButton: ImageView
    private lateinit var forwardButton: ImageView
    private lateinit var progressBar: ProgressBar
    private lateinit var startPage: View
    private lateinit var startTitle: TextView
    private lateinit var emptyPage: View
    private lateinit var bottomBar: LinearLayout
    private lateinit var tabCountText: TextView
    private lateinit var switcher: View
    private lateinit var switcherTitle: TextView
    private lateinit var switcherList: LinearLayout

    private var envs: Map<String, Env> = emptyMap()
    private val tabs = ArrayList<Tab>()
    private var current: Tab? = null
    private var seq = 0L
    /** 去过设置页：回来时要重新读账号列表（可能改名、新建、删除）。 */
    private var needEnvRefresh = false

    private inner class NavDelegate(private val tab: Tab) : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean
        ) {
            if (tab.session !== session) return
            tab.url = if (url == null || url == BLANK) null else url
            if (tab === current) updateLocation(tab)
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            if (tab.session !== session) return
            tab.canGoBack = canGoBack
            if (tab === current) setNavEnabled(backButton, canGoBack)
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            if (tab.session !== session) return
            tab.canGoForward = canGoForward
            if (tab === current) setNavEnabled(forwardButton, canGoForward)
        }

        // target="_blank" / window.open：在同一个账号下开新标签。
        // 只响应当前标签（后台页面不能自己弹标签）；返回 null 表示不交给网页新窗口，所以 window.opener 不可用。
        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            if (tab === current && tab.session === session) openTab(tab.envId, uri)
            return null
        }
    }

    private inner class ProgDelegate(private val tab: Tab) : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            if (tab.session !== session) return
            tab.loading = true
            tab.progress = 0
            if (tab === current) {
                progressBar.progress = 0
                progressBar.visibility = View.VISIBLE
            }
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            if (tab.session !== session) return
            tab.progress = progress
            if (tab === current) progressBar.progress = progress
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            if (tab.session !== session) return
            tab.loading = false
            if (tab === current) progressBar.visibility = View.GONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        envStore = EnvStore(this)
        tabStore = TabStore(this)

        setContentView(buildUi())
        Ui.darkSystemBarIcons(window)

        envs = envStore.load().associateBy { it.id }
        val requestedEnvId = intent.getStringExtra(EXTRA_ID)
        val first = restoreTabs()
        clearDeletedData()
        val requestedTab = requestedEnvId?.let { id -> tabs.firstOrNull { it.envId == id } }
        when {
            requestedTab != null -> selectTab(requestedTab)
            requestedEnvId != null && envs.containsKey(requestedEnvId) -> {
                val env = envs.getValue(requestedEnvId)
                openTab(env.id, env.lastUrl ?: startUrl())
            }
            first != null -> selectTab(first)
            else -> {
                updateChrome()
                newTab()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (needEnvRefresh) {
            needEnvRefresh = false
            reconcileEnvs()
        }
        current?.session?.setActive(true)
    }

    override fun onStop() {
        current?.session?.setActive(false)
        tabStore.save(tabs, current)
        super.onStop()
    }

    override fun onDestroy() {
        for (t in tabs) {
            t.session?.close()
            t.session = null
        }
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (switcher.visibility == View.VISIBLE) {
            closeSwitcher()
            return
        }
        val tab = current
        val s = tab?.session
        if (tab != null && s != null && tab.canGoBack) {
            s.goBack()
        } else {
            super.onBackPressed()
        }
    }

    // ───────────────────────── 标签：恢复、切换、新建、关闭 ─────────────────────────

    /** 读出上次保存的标签，返回应该显示的那一个。第一次升级时，用旧版每个账号最后访问的网址生成标签。 */
    private fun restoreTabs(): Tab? {
        val saved = tabStore.load()
        var wantedId: String? = null
        if (saved != null) {
            for (t in saved.tabs) if (envs.containsKey(t.envId)) tabs.add(t)
            wantedId = saved.currentId
        } else {
            for (env in envs.values) {
                val url = env.lastUrl ?: continue
                tabs.add(Tab(TabStore.newId(), env.id, url))
            }
        }
        for (t in tabs) t.lastUsed = ++seq
        return tabs.firstOrNull { it.id == wantedId } ?: tabs.lastOrNull()
    }

    /** 让 tab 成为当前标签。上一个当前标签暂停；必要时（回收过的标签）重新创建会话并加载。 */
    private fun selectTab(tab: Tab) {
        val prev = current
        if (prev != null && prev !== tab) prev.session?.setActive(false)
        current = tab
        tab.lastUsed = ++seq

        val url = tab.url
        var s = tab.session
        if (s == null && url != null) {
            s = createSession(tab)
            attach(s)
            s.loadUri(url)
        } else if (s != null) {
            attach(s)
        }
        updateChrome()
        trimBackground()
    }

    private fun openTab(envId: String, url: String?) {
        val tab = Tab(TabStore.newId(), envId, url)
        tabs.add(tab)
        switcher.visibility = View.GONE
        selectTab(tab)
    }

    /** 只在标签切换页里调用。关闭的是当前标签时，等离开切换页再决定显示哪一个。 */
    private fun closeTab(tab: Tab, card: View) {
        if (tab === current) current = null
        discardSession(tab)
        tabs.remove(tab)
        switcherList.removeView(card)
        switcherTitle.text = "标签页 · ${tabs.size}"
        if (tabs.isEmpty()) switcherList.addView(emptyHint())
        updateTabCount()
    }

    private fun createSession(tab: Tab): GeckoSession {
        val settings = GeckoSessionSettings.Builder().contextId(tab.envId).build()
        val s = GeckoSession(settings)
        s.setNavigationDelegate(NavDelegate(tab))
        s.setProgressDelegate(ProgDelegate(tab))
        tab.session = s
        s.open(Gecko.runtime(this))
        return s
    }

    /** 把会话显示到唯一的 GeckoView 上并设为 active。 */
    private fun attach(s: GeckoSession) {
        if (geckoView.session !== s) {
            geckoView.releaseSession()
            geckoView.setSession(s)
        }
        s.setActive(true)
    }

    /** 关闭一个标签的会话（标签本身和网址保留）。如果它还挂在 GeckoView 上，先摘下来。 */
    private fun discardSession(tab: Tab) {
        val s = tab.session ?: return
        tab.session = null
        tab.canGoBack = false
        tab.canGoForward = false
        tab.loading = false
        tab.progress = 0
        if (geckoView.session === s) geckoView.releaseSession()
        s.close()
    }

    /** 后台（不含当前标签）最多保留 MAX_BACKGROUND 个会话，超过的关掉最久没用的。 */
    private fun trimBackground() {
        while (true) {
            val live = tabs.filter { it.session != null && it !== current }
            if (live.size <= MAX_BACKGROUND) return
            val victim = live.minByOrNull { it.lastUsed } ?: return
            discardSession(victim)
        }
    }

    /** 去设置页回来：账号可能被改名 / 删除。删除的账号先关掉它的所有会话，再清它的网站数据。 */
    private fun reconcileEnvs() {
        envs = envStore.load().associateBy { it.id }
        val gone = tabs.filter { !envs.containsKey(it.envId) }
        var currentGone = false
        for (t in gone) {
            if (t === current) currentGone = true
            discardSession(t)
            tabs.remove(t)
        }
        clearDeletedData()
        if (currentGone) {
            current = null
            val next = tabs.maxByOrNull { it.lastUsed }
            if (next != null) selectTab(next) else updateChrome()
        } else {
            updateChrome()
        }
    }

    /** 清掉已删除账号的网站数据。必须在它们的会话都关闭之后调用。 */
    private fun clearDeletedData() {
        val ids = envStore.takePendingClear()
        if (ids.isEmpty()) return
        val storage = Gecko.runtime(this).storageController
        for (id in ids) storage.clearDataForSessionContext(id)
    }

    /** 新建标签：先选账号。没有账号时直接让用户起名新建。 */
    private fun newTab() {
        val list = envs.values.toList()
        if (list.isEmpty()) {
            createAccountAndOpen()
            return
        }
        val labels = Array<CharSequence>(list.size + 1) { i ->
            if (i < list.size) coloredName(list[i]) else "＋ 新建账号"
        }
        AlertDialog.Builder(this)
            .setTitle("选择账号")
            .setItems(labels) { _, which ->
                if (which < list.size) openTab(list[which].id, startUrl()) else createAccountAndOpen()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun createAccountAndOpen() {
        Ui.promptName(this, "新建账号", "账号 ${envs.size + 1}") { name ->
            val env = envStore.add(name)
            envs = envs + (env.id to env)
            openTab(env.id, startUrl())
        }
    }

    /** 新标签的起始网址：设置里选了“搜索引擎首页”就加载首页，否则显示起始页（不创建会话）。 */
    private fun startUrl(): String? =
        if (BrowserPrefs.openHome(this)) BrowserPrefs.homeUrl(this) else null

    private fun coloredName(env: Env): CharSequence {
        val text = SpannableString("●  ${env.name}")
        text.setSpan(ForegroundColorSpan(env.color), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }

    // ───────────────────────── 标签切换页 ─────────────────────────

    private fun showSwitcher() {
        switcherTitle.text = "标签页 · ${tabs.size}"
        switcherList.removeAllViews()
        if (tabs.isEmpty()) {
            switcherList.addView(emptyHint())
        } else {
            for (t in tabs) switcherList.addView(tabCard(t), cardParams())
        }
        switcher.visibility = View.VISIBLE
    }

    /** 不选标签直接离开切换页。如果当前标签在里面被关掉了，显示最近用过的那个。 */
    private fun closeSwitcher() {
        switcher.visibility = View.GONE
        if (current == null) {
            val next = tabs.maxByOrNull { it.lastUsed }
            if (next != null) selectTab(next) else updateChrome()
        }
    }

    private fun tabCard(tab: Tab): View {
        val env = envs[tab.envId]
        val color = env?.color ?: BLUE
        val isCurrent = tab === current
        val url = tab.url

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(6), dp(10))
            background = rounded(Ui.tint(color, 0.10f), 12).apply {
                if (isCurrent) setStroke(dp(2), color) else setStroke(dp(1), Ui.tint(color, 0.35f))
            }
            setOnClickListener {
                selectTab(tab)
                switcher.visibility = View.GONE
            }
        }
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(TextView(this).apply {
            text = env?.name ?: ""
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            compoundDrawablePadding = dp(6)
            setCompoundDrawablesWithIntrinsicBounds(Ui.dot(context, color, 8), null, null, null)
            gravity = Gravity.CENTER_VERTICAL
        })
        info.addView(TextView(this).apply {
            text = if (url != null) hostOf(url) else "新标签页"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        })
        if (url != null) {
            info.addView(TextView(this).apply {
                text = url
                textSize = 12f
                setTextColor(MUTED)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        card.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(
            iconButton(Icon.Kind.CLOSE, "关闭标签") { closeTab(tab, card) },
            LinearLayout.LayoutParams(dp(44), dp(44))
        )
        return card
    }

    private fun emptyHint() = TextView(this).apply {
        text = "没有标签页，点右上角＋新建"
        textSize = 14f
        setTextColor(MUTED)
        gravity = Gravity.CENTER
        setPadding(0, dp(48), 0, 0)
    }

    private fun cardParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(10) }

    private fun hostOf(url: String): String = Uri.parse(url).host ?: url

    // ───────────────────────── 界面刷新（只更新用到的那一块） ─────────────────────────

    /** 切换标签 / 没有标签时，把顶栏、页面区、底栏按钮整体对到当前标签。 */
    private fun updateChrome() {
        updateTabCount()
        val tab = current
        if (tab == null) {
            chip.visibility = View.GONE
            urlInput.isEnabled = false
            urlInput.hint = "先新建标签"
            urlInput.setText("")
            startPage.visibility = View.GONE
            emptyPage.visibility = View.VISIBLE
            geckoView.visibility = View.INVISIBLE
            setNavEnabled(backButton, false)
            setNavEnabled(forwardButton, false)
            progressBar.visibility = View.GONE
            return
        }
        val env = envs[tab.envId]
        if (env != null) {
            bindChip(env)
            startTitle.text = env.name
            startTitle.setTextColor(env.color)
        }
        chip.visibility = View.VISIBLE
        urlInput.isEnabled = true
        urlInput.hint = "搜索或输入网址"
        emptyPage.visibility = View.GONE
        if (urlInput.hasFocus()) releaseUrlFocus()
        updateLocation(tab)
        setNavEnabled(backButton, tab.canGoBack)
        setNavEnabled(forwardButton, tab.canGoForward)
        progressBar.progress = tab.progress
        progressBar.visibility = if (tab.loading) View.VISIBLE else View.GONE
    }

    /** 网址变化：起始页 / 网页切换，地址栏文字。输入中不动地址栏。 */
    private fun updateLocation(tab: Tab) {
        val blank = tab.url == null
        startPage.visibility = if (blank) View.VISIBLE else View.GONE
        geckoView.visibility = if (blank) View.INVISIBLE else View.VISIBLE
        if (!urlInput.hasFocus()) urlInput.setText(tab.url ?: "")
    }

    private fun updateTabCount() {
        val n = tabs.size
        tabCountText.text = if (n > 99) "99+" else n.toString()
        tabCountText.textSize = if (n > 99) 9f else if (n > 9) 11f else 12f
    }

    private fun bindChip(env: Env) {
        chip.text = env.name
        chip.setTextColor(env.color)
        chip.setCompoundDrawablesWithIntrinsicBounds(Ui.dot(this, env.color, 8), null, null, null)
        chip.background = rounded(Ui.tint(env.color, 0.14f), 18)
    }

    private fun setNavEnabled(button: View, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.35f
    }

    // ───────────────────────── 构建界面 ─────────────────────────

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        Ui.applyInsets(root)

        val browser = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        browser.addView(buildTopBar(), LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(BLUE)
            progressBackgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        }
        browser.addView(progressBar, LinearLayout.LayoutParams(MATCH, dp(2)))

        // 中间：网页 / 起始页 / 没有标签时的提示
        pageFrame = FrameLayout(this).apply { isFocusableInTouchMode = true }
        geckoView = GeckoView(this)
        pageFrame.addView(geckoView, FrameLayout.LayoutParams(MATCH, MATCH))
        startPage = buildStartPage()
        pageFrame.addView(startPage, FrameLayout.LayoutParams(MATCH, MATCH))
        emptyPage = buildEmptyPage()
        pageFrame.addView(emptyPage, FrameLayout.LayoutParams(MATCH, MATCH))
        browser.addView(pageFrame, LinearLayout.LayoutParams(MATCH, 0, 1f))

        browser.addView(buildBottomBar(), LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(browser, FrameLayout.LayoutParams(MATCH, MATCH))

        switcher = buildSwitcher()
        root.addView(switcher, FrameLayout.LayoutParams(MATCH, MATCH))
        return root
    }

    private fun buildTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.WHITE)
        }
        // 左侧：当前标签的账号名 + 颜色，同时登录多个账号时一眼看出是哪个
        chip = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(120)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(14), 0)
            compoundDrawablePadding = dp(6)
            visibility = View.GONE
        }
        bar.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))

        urlInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            hint = "搜索或输入网址"
            setTextColor(INK)
            setHintTextColor(MUTED)
            textSize = 14f
            setSingleLine(true)
            setSelectAllOnFocus(true)
            setPadding(dp(16), 0, dp(16), 0)
            background = rounded(FIELD, 20)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    loadFromInput()
                    true
                } else false
            }
            // 输入网址时收起底栏，让出空间；失去焦点后恢复
            setOnFocusChangeListener { _, hasFocus ->
                bottomBar.visibility = if (hasFocus) View.GONE else View.VISIBLE
            }
        }
        bar.addView(urlInput, LinearLayout.LayoutParams(0, dp(40), 1f).apply { leftMargin = dp(8) })
        return bar
    }

    private fun buildBottomBar(): View {
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        bottomBar.addView(View(this).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(
            MATCH, dp(1)
        ))
        backButton = iconButton(Icon.Kind.BACK, "后退") { goBack() }
        forwardButton = iconButton(Icon.Kind.FORWARD, "前进") { goForward() }
        setNavEnabled(backButton, false)
        setNavEnabled(forwardButton, false)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cell = { LinearLayout.LayoutParams(0, MATCH, 1f) }
        actions.addView(backButton, cell())
        actions.addView(forwardButton, cell())
        actions.addView(iconButton(Icon.Kind.ADD, "新建标签") { newTab() }, cell())
        actions.addView(tabCountButton(), cell())
        actions.addView(iconButton(Icon.Kind.MORE, "菜单") { showBrowserMenu() }, cell())
        bottomBar.addView(actions, LinearLayout.LayoutParams(MATCH, dp(52)))
        return bottomBar
    }

    /** 标签数量按钮：圆角方框里写数字，点一下进入标签切换页。 */
    private fun tabCountButton(): View {
        val cell = FrameLayout(this).apply {
            contentDescription = "标签页"
            background = ripple()
            setOnClickListener { showSwitcher() }
        }
        tabCountText = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ICON)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), ICON)
                cornerRadius = dp(6).toFloat()
            }
        }
        cell.addView(tabCountText, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        return cell
    }

    private fun buildSwitcher(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
            visibility = View.GONE
            isClickable = true // 吞掉触摸，免得点穿到下面的网页
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(
            iconButton(Icon.Kind.BACK, "返回") { closeSwitcher() },
            LinearLayout.LayoutParams(dp(48), dp(48))
        )
        switcherTitle = TextView(this).apply {
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            setPadding(dp(8), 0, 0, 0)
        }
        header.addView(switcherTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(
            iconButton(Icon.Kind.ADD, "新建标签") { newTab() },
            LinearLayout.LayoutParams(dp(48), dp(48))
        )
        box.addView(header, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(View(this).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(MATCH, dp(1)))

        val scroll = ScrollView(this)
        switcherList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(16))
        }
        scroll.addView(switcherList)
        box.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return box
    }

    private fun buildStartPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(245, 247, 250))
            setPadding(dp(24), 0, dp(24), dp(56))
            visibility = View.GONE
        }
        startTitle = TextView(this).apply {
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        page.addView(startTitle)
        page.addView(TextView(this).apply {
            text = "独立账号 · 登录状态单独保存"
            textSize = 13f
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })

        // 看起来是搜索框，点一下把焦点交给顶部地址栏，避免页面里出现第二个输入框
        val search = TextView(this).apply {
            text = "搜索或输入网址"
            textSize = 15f
            setTextColor(MUTED)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
            compoundDrawablePadding = dp(10)
            setCompoundDrawablesWithIntrinsicBounds(
                Icon(Icon.Kind.SEARCH, MUTED, dp(20)), null, null, null
            )
            background = rounded(Color.WHITE, 26).apply { setStroke(dp(1), DIVIDER) }
            setOnClickListener { focusUrl() }
        }
        page.addView(search, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(32) })

        val shortcuts = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        shortcuts.addView(shortcut("AI", "Claude", Color.rgb(204, 120, 92)) {
            current?.let { load(it, "https://claude.ai") }
        })
        page.addView(shortcuts, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(32) })
        return page
    }

    /** 所有标签都关掉之后显示的页面。 */
    private fun buildEmptyPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(245, 247, 250))
            setPadding(dp(24), 0, dp(24), dp(56))
            visibility = View.GONE
        }
        page.addView(TextView(this).apply {
            text = "没有打开的标签"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            gravity = Gravity.CENTER
        })
        page.addView(TextView(this).apply {
            text = "新建标签"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(BLUE, 22)
            setOnClickListener { newTab() }
        }, LinearLayout.LayoutParams(dp(160), dp(44)).apply { topMargin = dp(24) })
        return page
    }

    private fun shortcut(symbol: String, label: String, color: Int, action: () -> Unit): View {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { action() }
        }
        item.addView(TextView(this).apply {
            text = symbol
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(color, 16)
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        item.addView(TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(MUTED)
            setPadding(0, dp(7), 0, 0)
        })
        return item
    }

    // ───────────────────────── 用户操作 ─────────────────────────

    private fun goBack() {
        val tab = current ?: return
        if (tab.canGoBack) tab.session?.goBack()
    }

    private fun goForward() {
        val tab = current ?: return
        if (tab.canGoForward) tab.session?.goForward()
    }

    /** 在当前标签里加载网址。没有会话（新标签）时才创建，并挂到 GeckoView 上。 */
    private fun load(tab: Tab, uri: String) {
        val s = tab.session ?: createSession(tab)
        attach(s)
        s.loadUri(uri)
    }

    private fun focusUrl() {
        urlInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(urlInput, 0)
    }

    /** 收起键盘，把焦点还给网页区域（地址栏不要自己抢回焦点，否则底栏会一直藏着）。 */
    private fun releaseUrlFocus() {
        urlInput.clearFocus()
        if (!geckoView.requestFocus()) pageFrame.requestFocus()
    }

    private fun loadFromInput() {
        val tab = current ?: return
        val text = urlInput.text.toString().trim()
        if (text.isEmpty()) return
        load(tab, normalize(text))
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlInput.windowToken, 0)
        releaseUrlFocus()
    }

    private fun normalize(input: String): String {
        if (input.contains("://") || input.startsWith("about:")) return input
        if (!input.contains(' ') && input.contains('.')) return "https://$input"
        return BrowserPrefs.searchUrl(this, input)
    }

    private fun showBrowserMenu() {
        AlertDialog.Builder(this)
            .setItems(arrayOf("刷新", "设置")) { _, which ->
                when (which) {
                    0 -> current?.session?.reload()
                    1 -> {
                        needEnvRefresh = true
                        startActivity(Intent(this, SettingsActivity::class.java))
                    }
                }
            }.show()
    }

    private fun iconButton(kind: Icon.Kind, description: String, onClick: () -> Unit) =
        ImageView(this).apply {
            setImageDrawable(Icon(kind, ICON, dp(24)))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = description
            background = ripple()
            setOnClickListener { onClick() }
        }

    /** 系统自带的圆形点按反馈。取不到就不加。 */
    private fun ripple(): Drawable? {
        val value = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, value, true)
        return if (value.resourceId != 0) getDrawable(value.resourceId) else null
    }

    private fun dp(value: Int) = Ui.dp(this, value)

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    companion object {
        const val EXTRA_ID = "com.example.multiaccount.extra.ENV_ID"
        const val EXTRA_NAME = "com.example.multiaccount.extra.ENV_NAME"

        /** 后台最多保留几个还活着的会话（不含当前标签）。 */
        private const val MAX_BACKGROUND = 4
        private const val BLANK = "about:blank"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

        private val BLUE = Color.rgb(35, 105, 190)
        private val INK = Color.rgb(35, 45, 58)
        private val MUTED = Color.rgb(125, 135, 148)
        private val ICON = Color.rgb(55, 65, 80)
        private val FIELD = Color.rgb(238, 241, 245)
        private val DIVIDER = Color.rgb(228, 232, 237)
    }
}
