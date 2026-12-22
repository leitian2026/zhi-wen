package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 浏览器设置页。 */
class SettingsActivity : Activity() {

    private lateinit var store: EnvStore
    private lateinit var accountsBox: LinearLayout
    private lateinit var searchValue: TextView
    private lateinit var homeValue: TextView
    private lateinit var downloadValue: TextView
    private lateinit var diagValue: TextView
    private lateinit var translateValue: TextView
    private lateinit var backgroundMediaValue: TextView
    private lateinit var passkeyValue: TextView
    private var envs: List<Env> = emptyList()
    private lateinit var headerTitle: TextView
    private lateinit var backButton: TextView
    private lateinit var searchInput: EditText
    private lateinit var categoryList: LinearLayout
    private lateinit var categoryScroll: ScrollView
    private lateinit var detailPanel: LinearLayout
    private lateinit var navPanel: LinearLayout
    private var tabletLayout = false
    private var selectedCategory: String? = null
    private data class SettingCategory(val title: String, val description: String, val keywords: String)
    private data class SettingSearchItem(val title: String, val category: String, val keywords: String)
    private val settingSearchItems = listOf(
        SettingSearchItem("默认搜索引擎", "浏览器设置", "搜索 Bing Google DuckDuckGo"),
        SettingSearchItem("新标签的起始页", "浏览器设置", "新建标签 空白页 搜索引擎首页"),
        SettingSearchItem("下载前确认", "浏览器设置", "下载 文件 下载前询问 直接下载"),
        SettingSearchItem("网页翻译接口", "浏览器设置", "翻译 微软 Edge 谷歌"),
        SettingSearchItem("后台标签继续播放媒体", "运行与安全", "后台 视频 音乐 播放 耗电"),
        SettingSearchItem("通行密钥", "运行与安全", "Passkey 安全密钥 登录"),
        SettingSearchItem("诊断模式", "运行与安全", "日志 网页加载耗时 诊断"),
        SettingSearchItem("导入 Edge 收藏夹", "数据与系统", "书签 收藏夹 HTML 导入"),
        SettingSearchItem("本地备份与恢复", "数据与系统", "备份 恢复 加密 历史"),
        SettingSearchItem("设为默认浏览器", "数据与系统", "默认应用 链接")
    )
    private val settingCategories = listOf(
        SettingCategory("账号管理", "管理独立账号和网站数据", "账号 新建 重命名 删除 清除 网站数据"),
        SettingCategory("浏览器设置", "搜索、起始页、下载和网页翻译", "搜索引擎 起始页 下载 翻译 Bing Google DuckDuckGo 微软 谷歌"),
        SettingCategory("运行与安全", "后台媒体、通行密钥和诊断", "后台标签 媒体 播放 通行密钥 安全密钥 诊断"),
        SettingCategory("数据与系统", "收藏夹导入、备份和默认浏览器", "Edge 收藏夹 书签 备份 恢复 默认浏览器"),
        SettingCategory("隐私与隔离", "了解账号数据隔离和清理范围", "Cookie 存储 缓存 隔离 隐私"),
        SettingCategory("关于", "浏览器内核和版本信息", "版本 GeckoView Firefox")
    )

    // 搜索词固定，预先合并并规范化，输入变化时只规范化用户查询，不反复拼接分类词。
    private val categorySearchText by lazy(LazyThreadSafetyMode.NONE) {
        settingCategories.map { "${it.title} ${it.description} ${it.keywords}".lowercase() }
    }
    private val itemSearchText by lazy(LazyThreadSafetyMode.NONE) {
        settingSearchItems.map { "${it.title} ${it.keywords}".lowercase() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = EnvStore(this)
        tabletLayout = resources.configuration.screenWidthDp >= 600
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
        backButton = itemText("‹", 28f, Color.rgb(35, 45, 58)).apply {
            setPadding(0, 0, Ui.dp(context, 18), 0)
            setOnClickListener { if (!tabletLayout && selectedCategory != null) showHome() else finish() }
        }
        headerTitle = itemText("设置", 21f, Color.rgb(35, 45, 58), true)
        header.addView(backButton)
        header.addView(headerTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        navPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 10), Ui.dp(context, 16))
        }
        detailPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(if (tabletLayout) Ui.dp(context, 18) else 0,
                if (tabletLayout) Ui.dp(context, 16) else 0,
                if (tabletLayout) Ui.dp(context, 18) else 0, Ui.dp(context, 12))
        }
        searchInput = EditText(this).apply {
            setSingleLine(true)
            textSize = 14f
            setTextColor(Color.rgb(35, 45, 58))
            setHintTextColor(Color.rgb(145, 153, 164))
            hint = "搜索设置分类或设置项"
            setPadding(Ui.dp(context, 14), Ui.dp(context, 10), Ui.dp(context, 14), Ui.dp(context, 10))
            background = cardBackground()
        }
        categoryList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        categoryScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(categoryList)
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { renderCategoryList() }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        if (tabletLayout) {
            navPanel.addView(searchInput, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = Ui.dp(this@SettingsActivity, 14) })
            navPanel.addView(categoryScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            body.addView(navPanel, LinearLayout.LayoutParams(Ui.dp(this, 232), ViewGroup.LayoutParams.MATCH_PARENT))
            body.addView(detailPanel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        } else {
            body.addView(detailPanel, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(body)
        setContentView(root)
        Ui.lightSystemBarIcons(window)
        renderCategoryList()
        if (tabletLayout) showCategory("浏览器设置") else showHome()
    }

    override fun onBackPressed() {
        if (!tabletLayout && selectedCategory != null) showHome() else super.onBackPressed()
    }

    private fun showHome() {
        selectedCategory = null
        headerTitle.text = "设置"
        backButton.setOnClickListener { finish() }
        detailPanel.removeAllViews()
        if (!tabletLayout) {
            detailPanel.setPadding(0, 0, 0, Ui.dp(this, 12))
            detailPanel.addView(searchInput, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(Ui.dp(this@SettingsActivity, 16), Ui.dp(this@SettingsActivity, 16),
                Ui.dp(this@SettingsActivity, 16), Ui.dp(this@SettingsActivity, 12)) })
            detailPanel.addView(categoryScroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { setMargins(Ui.dp(this@SettingsActivity, 16), 0, Ui.dp(this@SettingsActivity, 16), 0) })
        }
        renderCategoryList()
    }

    private fun renderCategoryList() {
        if (!::categoryList.isInitialized) return
        categoryList.removeAllViews()
        val query = searchInput.text?.toString()?.trim().orEmpty()
        val normalizedQuery = query.lowercase()
        val matches = if (normalizedQuery.isBlank()) settingCategories else
            settingCategories.filterIndexed { index, _ -> categorySearchText[index].contains(normalizedQuery) }
        if (normalizedQuery.isNotBlank()) {
            val itemMatches = settingSearchItems.filterIndexed { index, _ ->
                itemSearchText[index].contains(normalizedQuery)
            }
            if (matches.isNotEmpty()) categoryList.addView(sectionTitle("设置分类"))
            matches.forEach { category ->
                val row = categoryResultRow(category.title, category.description) {
                    showCategory(category.title)
                }
                categoryList.addView(row, resultRowParams())
            }
            if (itemMatches.isNotEmpty()) {
                categoryList.addView(sectionTitle("设置项"))
                itemMatches.forEach { item ->
                    val row = categoryResultRow(item.title, item.category) {
                        showCategory(item.category, item.title)
                    }
                    categoryList.addView(row, resultRowParams())
                }
            }
            if (matches.isEmpty() && itemMatches.isEmpty()) {
                categoryList.addView(itemText("没有找到相关设置", 13f, Color.rgb(125, 135, 148)).apply {
                    setPadding(Ui.dp(context, 12), Ui.dp(context, 18), Ui.dp(context, 12), Ui.dp(context, 18))
                })
            }
            return
        }
        settingCategories.forEach { category ->
            val row = categoryResultRow(category.title, category.description) {
                showCategory(category.title)
            }
            categoryList.addView(row, resultRowParams())
        }
    }

    private fun categoryResultRow(title: String, description: String, action: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 14), Ui.dp(context, 13), Ui.dp(context, 14), Ui.dp(context, 13))
            background = if (tabletLayout && selectedCategory == title)
                selectedCategoryBackground() else cardBackground()
            isClickable = true
            isFocusable = true
            addView(itemText(title, 15f, Color.rgb(35, 45, 58), true))
            addView(itemText(description, 12f, Color.rgb(125, 135, 148)).apply {
                setPadding(0, Ui.dp(context, 4), 0, 0)
            })
            setOnClickListener { action() }
        }

    private fun resultRowParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = Ui.dp(this@SettingsActivity, 8) }

    private fun showCategory(category: String, targetSetting: String? = null) {
        selectedCategory = category
        headerTitle.text = category
        backButton.setOnClickListener { if (tabletLayout) finish() else showHome() }
        renderCategoryList()
        detailPanel.removeAllViews()
        val scroll = ScrollView(this).apply { clipToPadding = false }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@SettingsActivity, 16), Ui.dp(this@SettingsActivity, 8),
                Ui.dp(this@SettingsActivity, 16), Ui.dp(this@SettingsActivity, 24))
        }
        when (category) {
            "账号管理" -> {
                content.addView(sectionTitle("账号"))
                accountsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                content.addView(accountsBox)
                refreshAccounts()
            }
            "浏览器设置" -> {
                content.addView(sectionTitle("常规"))
                searchValue = itemText("", 13f, Color.rgb(35, 105, 190))
                homeValue = itemText("", 13f, Color.rgb(35, 105, 190))
                downloadValue = itemText("", 13f, Color.rgb(35, 105, 190))
                translateValue = itemText("", 13f, Color.rgb(35, 105, 190))
                addSettingGroup(content, listOf(
                    settingRow("默认搜索引擎", "选择在地址栏搜索时使用的服务", searchValue) { chooseSearchEngine() },
                    settingRow("新标签的起始页", "新建标签时显示的页面", homeValue) { chooseHome() },
                    settingRow("下载前确认", "网页下载文件时是否先弹出确认窗口", downloadValue) { chooseDownloadAsk() },
                    settingRow("网页翻译接口", "只在主动点击翻译按钮时联网", translateValue) { chooseTranslateEngine() }
                ))
                refreshValues()
            }
            "运行与安全" -> {
                content.addView(sectionTitle("运行与安全"))
                backgroundMediaValue = itemText("", 13f, Color.rgb(35, 105, 190))
                passkeyValue = itemText("", 13f, Color.rgb(35, 105, 190))
                diagValue = itemText("", 13f, Color.rgb(35, 105, 190))
                addSettingGroup(content, listOf(
                    settingRow("后台标签继续播放媒体",
                        "切换到其他标签后，原标签的视频和音乐继续播放；开启后可能增加内存占用和耗电。",
                        backgroundMediaValue) { chooseBackgroundMedia() },
                    settingRow("通行密钥",
                        "关闭时网站检测不到通行密钥功能（安全密钥同样停用）；对所有账号生效，改完后刷新网页。",
                        passkeyValue) { choosePasskeys() },
                    settingRow("诊断模式",
                        "开启后可导出诊断日志并记录网页加载阶段耗时；关闭时不采集这些诊断信息。",
                        diagValue) { chooseDiagnostics() }
                ))
                refreshValues()
            }
            "数据与系统" -> {
                content.addView(sectionTitle("数据管理"))
                addSettingGroup(content, listOf(
                    settingRow("导入 Edge 收藏夹",
                        "选择 Edge 导出的 HTML 收藏夹文件；合并到现有书签并跳过重复网址。",
                        itemText("选择文件", 13f, Color.rgb(35, 105, 190))) { chooseEdgeBookmarks() },
                    settingRow("本地备份与恢复",
                        "加密导出或恢复账号、设置、书签、历史记录和密码库；不包含网站登录状态。",
                        itemText("打开", 13f, Color.rgb(35, 105, 190))) {
                        startActivity(Intent(this, BackupActivity::class.java))
                    },
                    settingRow("设为默认浏览器",
                        "让其他应用打开的网页链接由本浏览器处理。",
                        itemText("系统设置", 13f, Color.rgb(35, 105, 190))) { openDefaultAppsSettings() }
                ))
            }
            "隐私与隔离" -> {
                content.addView(sectionTitle("账号数据隔离"))
                content.addView(infoCard("独立存储空间",
                    "每个账号使用独立的 GeckoView contextId，Cookie、网站存储和缓存互相隔离；同一个账号的多个标签共享登录状态。"))
                content.addView(infoCard("删除账号",
                    "在账号管理里点按账号并选择“删除”，该账号的所有标签会关闭，登录状态和网站数据会一并清除。"))
                content.addView(infoCard("清除网站数据",
                    "只清所选账号的 Cookie、网站存储和缓存；账号、标签保留。确认时可选同时清除该账号的历史记录和最近关闭记录，默认不勾选；书签不受影响。"))
            }
            "关于" -> {
                content.addView(sectionTitle("关于浏览器"))
                content.addView(infoCard("多账号浏览器", "基于 GeckoView（Firefox 内核）构建。"))
                val appVersion = try {
                    packageManager.getPackageInfo(packageName, 0).versionName ?: "未知"
                } catch (_: Exception) { "未知" }
                content.addView(infoCard("版本", appVersion))
            }
        }
        scroll.addView(content)
        detailPanel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (targetSetting != null) {
            scroll.post {
                val target = findSettingRow(content, targetSetting)
                if (target != null) {
                    val targetPosition = IntArray(2)
                    val scrollPosition = IntArray(2)
                    target.getLocationInWindow(targetPosition)
                    scroll.getLocationInWindow(scrollPosition)
                    scroll.smoothScrollTo(0, targetPosition[1] - scrollPosition[1] + scroll.scrollY)
                }
            }
        }
    }

    private fun findSettingRow(parent: ViewGroup, title: String): View? {
        for (index in 0 until parent.childCount) {
            val child = parent.getChildAt(index)
            if (child.tag == "setting:$title") return child
            if (child is ViewGroup) findSettingRow(child, title)?.let { return it }
        }
        return null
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

    /** 重画“账号”区域（只在打开设置页和账号增删改之后调用）。 */
    private fun refreshAccounts() {
        envs = store.load()
        accountsBox.removeAllViews()
        for (env in envs) accountsBox.addView(accountRow(env))
        accountsBox.addView(addAccountRow())
    }

    private fun accountRow(env: Env) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
        background = cardBackground()
        isClickable = true
        isFocusable = true
        addView(itemText(env.name, 16f, Color.rgb(35, 45, 58), true).apply {
            maxLines = 1
            compoundDrawablePadding = Ui.dp(context, 10)
            setCompoundDrawablesWithIntrinsicBounds(Ui.dot(context, env.color, 10), null, null, null)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(itemText("›", 22f, Color.rgb(150, 160, 172)))
        setOnClickListener { showAccountMenu(env) }
        layoutParams = cardParams()
    }

    private fun addAccountRow() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
        background = cardBackground()
        isClickable = true
        isFocusable = true
        addView(itemText("＋ 新建账号", 16f, Color.rgb(35, 105, 190), true))
        setOnClickListener {
            Ui.promptName(this@SettingsActivity, "新建账号", "账号 ${envs.size + 1}") { name ->
                store.add(name)
                refreshAccounts()
            }
        }
        layoutParams = cardParams()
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
        val options = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 24), Ui.dp(context, 4), Ui.dp(context, 24), Ui.dp(context, 8))
            addView(clearHistory)
            addView(clearRecentlyClosed)
        }
        AlertDialog.Builder(this)
            .setTitle("清除网站数据")
            .setMessage(
                "会清除“${env.name}”里所有网站的 Cookie（登录状态）、网站存储和缓存，" +
                    "该账号需要重新登录各个网站。账号和它的标签会保留，标签会重新加载。" +
                    "下面两项默认不勾选；不勾选时，历史记录和最近关闭记录保持不变。"
            )
            .setView(options)
            .setPositiveButton("清除") { _, _ ->
                store.requestWipe(env.id, clearHistory.isChecked, clearRecentlyClosed.isChecked)
                Toast.makeText(this, "返回浏览器后清除", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(env: Env) {
        AlertDialog.Builder(this)
            .setTitle("删除账号")
            .setMessage("删除“${env.name}”会关闭它的所有标签，并清除该账号里所有登录状态和网站数据，且无法恢复。")
            .setPositiveButton("删除") { _, _ ->
                store.remove(env.id)
                refreshAccounts()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun refreshValues() {
        if (::searchValue.isInitialized) searchValue.text = when (BrowserPrefs.searchEngine(this)) {
            "google" -> "Google"
            "duckduckgo" -> "DuckDuckGo"
            else -> "Bing"
        }
        if (::homeValue.isInitialized) homeValue.text = if (BrowserPrefs.openHome(this)) "搜索引擎首页" else "空白页"
        if (::downloadValue.isInitialized) downloadValue.text = if (BrowserPrefs.askDownload(this)) "每次询问" else "直接下载"
        if (::diagValue.isInitialized) diagValue.text = if (BrowserPrefs.diagnostics(this)) "已开启" else "已关闭"
        if (::translateValue.isInitialized) translateValue.text =
            if (BrowserPrefs.translateEngine(this) == "google") "谷歌（免费接口）" else "微软 Edge（免费接口）"
        if (::backgroundMediaValue.isInitialized) backgroundMediaValue.text =
            if (BrowserPrefs.keepBackgroundMedia(this)) "已开启" else "已关闭"
        if (::passkeyValue.isInitialized) passkeyValue.text = if (BrowserPrefs.passkeys(this)) "已开启" else "已关闭"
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
        if (requestCode != REQ_EDGE_BOOKMARKS || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        try {
            val html = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                val text = it.readText()
                if (text.length > 10 * 1024 * 1024) throw IllegalArgumentException("文件超过 10 MB")
                text
            } ?: throw IllegalArgumentException("无法读取文件")
            val entries = EdgeBookmarkImporter.parse(html)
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
                val folderId = ensureFolder(entry.folderPath ?: "")
                if (!knownUrls.add(entry.url)) continue
                newBookmarks.add(Bookmark(entry.title, entry.url, folderId, now))
            }
            val imported = newBookmarks.size
            if (imported > 0) saved.items.addAll(0, newBookmarks)
            if (imported > 0 || saved.folders.isNotEmpty()) bookmarkStore.save(saved.items, saved.folders)
            val message = if (imported > 0) "成功导入 $imported 个书签，跳过 ${entries.size - imported} 个重复网址" else "书签已存在，没有新增内容"
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "导入失败：${e.message ?: "文件格式无效"}", Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val REQ_EDGE_BOOKMARKS = 4713
    }

    private fun openDefaultAppsSettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "请在系统设置的“默认应用”里选择浏览器", Toast.LENGTH_LONG).show()
        }
    }

    private fun chooseBackgroundMedia() {
        val labels = arrayOf("已关闭", "已开启")
        val selected = if (BrowserPrefs.keepBackgroundMedia(this)) 1 else 0
        AlertDialog.Builder(this).setTitle("后台标签继续播放媒体")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setKeepBackgroundMedia(this, which == 1)
                dialog.dismiss()
                refreshValues()
            }.setNegativeButton("取消", null).show()
    }

    private fun choosePasskeys() {
        val labels = arrayOf("已关闭", "已开启")
        val selected = if (BrowserPrefs.passkeys(this)) 1 else 0
        AlertDialog.Builder(this).setTitle("通行密钥")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setPasskeys(this, which == 1)
                Gecko.applyPasskeys(this)
                dialog.dismiss()
                refreshValues()
            }.setNegativeButton("取消", null).show()
    }

    private fun chooseDiagnostics() {
        val labels = arrayOf("已关闭", "已开启")
        val selected = if (BrowserPrefs.diagnostics(this)) 1 else 0
        AlertDialog.Builder(this).setTitle("诊断模式")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setDiagnostics(this, which == 1)
                dialog.dismiss()
                refreshValues()
            }.setNegativeButton("取消", null).show()
    }

    private fun chooseDownloadAsk() {
        val labels = arrayOf("每次询问", "直接下载")
        val selected = if (BrowserPrefs.askDownload(this)) 0 else 1
        AlertDialog.Builder(this).setTitle("下载前确认")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setAskDownload(this, which == 0)
                dialog.dismiss()
                refreshValues()
            }.setNegativeButton("取消", null).show()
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

    private fun chooseHome() {
        val labels = arrayOf("空白页", "搜索引擎首页")
        val selected = if (BrowserPrefs.openHome(this)) 1 else 0
        AlertDialog.Builder(this).setTitle("新环境的起始页")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setOpenHome(this, which == 1)
                dialog.dismiss()
                refreshValues()
            }.setNegativeButton("取消", null).show()
    }

    private fun sectionTitle(title: String) = TextView(this).apply {
        text = title
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(90, 105, 122))
        setPadding(Ui.dp(context, 4), Ui.dp(context, 20), 0, Ui.dp(context, 10))
    }

    private fun settingRow(title: String, subtitle: String, value: TextView, action: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
            isClickable = true
            isFocusable = true
            tag = "setting:$title"
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(itemText(title, 15f, Color.rgb(35, 45, 58), true))
                addView(itemText(subtitle, 12f, Color.rgb(125, 135, 148)).apply {
                    setPadding(0, Ui.dp(context, 4), 0, 0)
                })
            }
            addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            value.gravity = Gravity.CENTER_VERTICAL or Gravity.END
            value.maxWidth = Ui.dp(context, 132)
            value.textAlignment = TextView.TEXT_ALIGNMENT_VIEW_END
            value.setPadding(Ui.dp(context, 8), 0, 0, 0)
            addView(value, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            background = rowRipple()
            setOnClickListener { action() }
        }

    private fun infoCard(title: String, body: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 15), Ui.dp(context, 16), Ui.dp(context, 15))
        background = cardBackground()
        addView(itemText(title, 15f, Color.rgb(35, 45, 58), true))
        addView(itemText(body, 12f, Color.rgb(120, 130, 142)).apply {
            setPadding(0, Ui.dp(context, 6), 0, 0)
        })
        layoutParams = cardParams()
    }

    private fun cardBackground() = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = Ui.dp(this@SettingsActivity, 14).toFloat()
        setColor(Color.WHITE)
    }

    private fun selectedCategoryBackground() = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = Ui.dp(this@SettingsActivity, 12).toFloat()
        setColor(Color.rgb(230, 239, 250))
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
