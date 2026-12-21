package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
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
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(itemText("‹", 26f, Color.rgb(35, 45, 58)).apply {
            setPadding(0, 0, Ui.dp(context, 16), 0)
            setOnClickListener { finish() }
        })
        header.addView(itemText("设置", 21f, Color.rgb(35, 45, 58), true))
        root.addView(header)

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 18), Ui.dp(context, 16), Ui.dp(context, 24))
        }
        content.addView(sectionTitle("账号"))
        accountsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(accountsBox)
        content.addView(sectionTitle("常规"))
        searchValue = itemText("", 13f, Color.rgb(120, 130, 142))
        content.addView(settingRow("默认搜索引擎", "选择在地址栏搜索时使用的服务", searchValue) {
            chooseSearchEngine()
        })
        homeValue = itemText("", 13f, Color.rgb(120, 130, 142))
        content.addView(settingRow("新标签的起始页", "新建标签时显示的页面", homeValue) {
            chooseHome()
        })
        downloadValue = itemText("", 13f, Color.rgb(120, 130, 142))
        content.addView(settingRow("下载前确认", "网页下载文件时是否先弹出确认窗口", downloadValue) {
            chooseDownloadAsk()
        })
        translateValue = itemText("", 13f, Color.rgb(120, 130, 142))
        content.addView(settingRow("网页翻译接口", "菜单里“翻译”使用的免费接口；只在点翻译栏上的“翻译”时联网", translateValue) {
            chooseTranslateEngine()
        })
        backgroundMediaValue = itemText("", 13f, Color.rgb(120, 130, 142))
        content.addView(settingRow(
            "后台标签继续播放媒体",
            "切换到其他标签后，原标签的视频和音乐继续播放；开启后后台标签会保持运行，可能增加内存占用和耗电。",
            backgroundMediaValue
        ) { chooseBackgroundMedia() })
        passkeyValue = itemText("", 13f, Color.rgb(120, 130, 142))
        content.addView(settingRow(
            "通行密钥",
            "关闭时网站检测不到通行密钥功能（安全密钥同样停用），一般会改用密码或验证码登录。对所有账号生效，改完后刷新网页。",
            passkeyValue
        ) { choosePasskeys() })
        diagValue = itemText("", 13f, Color.rgb(120, 130, 142))
        content.addView(settingRow(
            "诊断模式",
            "开启后：可导出诊断日志，记录网页 DNS、TCP、TLS、服务器响应、下载和 DOM 加载阶段耗时；网页控制台信息也写入系统日志。关闭时不采集这些诊断信息。",
            diagValue
        ) { chooseDiagnostics() })
        content.addView(sectionTitle("数据管理"))
        content.addView(settingRow(
            "导入 Edge 收藏夹",
            "选择 Edge 导出的 HTML 收藏夹文件；合并到现有书签，自动跳过重复网址。",
            itemText("选择 HTML 文件", 13f, Color.rgb(35, 105, 190))
        ) { chooseEdgeBookmarks() })
        content.addView(settingRow(
            "本地备份与恢复",
            "加密导出或恢复账号、设置、书签、历史记录和密码库；不包含网站登录状态。",
            itemText("打开", 13f, Color.rgb(35, 105, 190))
        ) {
            startActivity(Intent(this, BackupActivity::class.java))
        })
        content.addView(settingRow(
            "设为默认浏览器",
            "设为默认后，其他应用里点开的链接会用本浏览器打开，并让你选择用哪个账号",
            itemText("前往系统设置", 13f, Color.rgb(35, 105, 190))
        ) { openDefaultAppsSettings() })
        content.addView(sectionTitle("隐私与隔离"))
        content.addView(infoCard(
            "独立存储空间",
            "每个账号使用独立的 GeckoView contextId，Cookie、网站存储和缓存互相隔离；同一个账号的多个标签共享登录状态。"
        ))
        content.addView(infoCard(
            "删除账号",
            "在上方“账号”里点按账号并选择“删除”，该账号的所有标签会关闭，登录状态和网站数据会一并清除。"
        ))
        content.addView(infoCard(
            "清除网站数据",
            "在上方“账号”里点按账号并选择“清除网站数据”，只清这一个账号的 Cookie、网站存储和缓存，账号、标签、历史记录都保留。"
        ))
        content.addView(sectionTitle("关于"))
        content.addView(infoCard("多账号浏览器", "基于 GeckoView（Firefox 内核）构建。"))
        val appVersion = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "未知"
        } catch (_: Exception) { "未知" }
        content.addView(TextView(this).apply {
            text = "版本 $appVersion"
            textSize = 12f
            setTextColor(Color.rgb(135, 145, 157))
            setPadding(Ui.dp(context, 4), Ui.dp(context, 10), 0, 0)
        })
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        Ui.lightSystemBarIcons(window)
        refreshAccounts()
        refreshValues()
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
        setBackgroundColor(Color.WHITE)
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
        setBackgroundColor(Color.WHITE)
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
        AlertDialog.Builder(this)
            .setTitle("清除网站数据")
            .setMessage(
                "会清除“${env.name}”里所有网站的 Cookie（登录状态）、网站存储和缓存，" +
                    "该账号需要重新登录各个网站。账号和它的标签会保留，标签会重新加载。" +
                    "其他账号、历史记录、书签、快捷方式都不受影响。"
            )
            .setPositiveButton("清除") { _, _ ->
                store.requestWipe(env.id)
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
        searchValue.text = when (BrowserPrefs.searchEngine(this)) {
            "google" -> "Google"
            "duckduckgo" -> "DuckDuckGo"
            else -> "Bing"
        }
        homeValue.text = if (BrowserPrefs.openHome(this)) "搜索引擎首页" else "空白页"
        downloadValue.text = if (BrowserPrefs.askDownload(this)) "每次询问" else "直接下载"
        diagValue.text = if (BrowserPrefs.diagnostics(this)) "已开启" else "已关闭"
        translateValue.text =
            if (BrowserPrefs.translateEngine(this) == "google") "谷歌（免费接口）" else "微软 Edge（免费接口）"
        backgroundMediaValue.text = if (BrowserPrefs.keepBackgroundMedia(this)) "已开启" else "已关闭"
        passkeyValue.text = if (BrowserPrefs.passkeys(this)) "已开启" else "已关闭"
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
        setPadding(Ui.dp(context, 4), Ui.dp(context, 18), 0, Ui.dp(context, 8))
    }

    private fun settingRow(title: String, subtitle: String, value: TextView, action: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
            setBackgroundColor(Color.WHITE)
            isClickable = true
            isFocusable = true
            addView(itemText(title, 16f, Color.rgb(35, 45, 58), true))
            addView(itemText(subtitle, 12f, Color.rgb(125, 135, 148)).apply {
                setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 6))
            })
            addView(value)
            setOnClickListener { action() }
        }.also { it.layoutParams = cardParams() }

    private fun infoCard(title: String, body: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
        setBackgroundColor(Color.WHITE)
        addView(itemText(title, 15f, Color.rgb(35, 45, 58), true))
        addView(itemText(body, 12f, Color.rgb(120, 130, 142)).apply {
            setPadding(0, Ui.dp(context, 6), 0, 0)
        })
        layoutParams = cardParams()
    }

    private fun cardParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = Ui.dp(this@SettingsActivity, 10) }

    private fun itemText(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }
}
