package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Html
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import org.mozilla.geckoview.WebExtension.InstallException.ErrorCodes
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Firefox WebExtension 管理页。所有网络操作都由用户明确触发。 */
class ExtensionsActivity : Activity() {

    private lateinit var controller: WebExtensionController
    private lateinit var listBox: LinearLayout
    private lateinit var statusText: TextView
    private var activePrompt: AlertDialog? = null
    /** 安装进行中的弹窗；只在安装期间存在。 */
    private var installDialog: AlertDialog? = null
    private var cancelPendingPrompt: (() -> Unit)? = null
    // 扩展 id → 已安装列表里的卡片；启用 / 停用 / 更新 / 卸载只换这一张
    private val cardViews = HashMap<String, View>()
    /** 丢弃较早的异步列表结果，避免旧请求覆盖刚完成的安装 / 卸载状态。 */
    private var extensionRefreshGeneration = 0L
    private var hiddenIds: MutableSet<String> = HashSet()
    private var updatingAll = false

    private lateinit var storePanel: LinearLayout
    private lateinit var storeSearch: EditText
    private lateinit var storeStatus: TextView
    private lateinit var storeResults: LinearLayout
    private lateinit var storeLoadMore: Button
    private var storeQuery = ""
    private var storePage = 1
    private var storeLoading = false
    private var storeLoaded = false
    private var storeRequestId = 0
    private var storePendingSearch = false
    private val iconExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "amo-addon-icons").apply { isDaemon = true }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = BrowserExtensions.controller(this)
        controller.setPromptDelegate(extensionPromptDelegate)
        hiddenIds = BrowserPrefs.extensionHidden(this).toMutableSet()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(244, 244, 244))
        }
        Ui.applyInsets(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 18), Ui.dp(context, 10), Ui.dp(context, 14), Ui.dp(context, 10))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(text("扩展", 20f, INK, true))
        header.addView(text("Beta", 12f, Color.rgb(75, 80, 88)).apply {
            setPadding(Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4))
            background = rounded(Color.rgb(232, 233, 235), 6)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = Ui.dp(context, 8)
            }
        })
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        header.addView(text("⋮", 25f, INK).apply {
            gravity = Gravity.CENTER
            minWidth = Ui.dp(context, 42)
            setOnClickListener { showManagerMenu(this) }
        })
        header.addView(text("×", 28f, INK).apply {
            gravity = Gravity.CENTER
            minWidth = Ui.dp(context, 36)
            setOnClickListener { finish() }
        })
        root.addView(header)
        root.addView(infoCard(
            "全浏览器共用",
            "扩展只安装和管理一次，所有账号的标签页都会使用。账号网站的 Cookie 和站点存储仍按账号隔离；扩展自身保存的数据不保证按账号隔离。"
        ).apply {
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(Ui.dp(this@ExtensionsActivity, 18), Ui.dp(this@ExtensionsActivity, 10), Ui.dp(this@ExtensionsActivity, 18), 0)
            }
        })

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 18), Ui.dp(context, 12), Ui.dp(context, 18), Ui.dp(context, 8))
            setBackgroundColor(Color.rgb(244, 244, 244))
        }
        storeSearch = EditText(this).apply {
            hint = "⌕  搜索扩展"
            textSize = 14f
            setSingleLine(true)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setTextColor(INK)
            setHintTextColor(MUTED)
            background = rounded(Color.WHITE, 24)
            setPadding(Ui.dp(context, 18), 0, Ui.dp(context, 14), 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    loadStorePage(reset = true)
                    true
                } else false
            }
        }
        searchRow.addView(storeSearch, LinearLayout.LayoutParams(0, Ui.dp(this@ExtensionsActivity, 48), 1f))
        searchRow.addView(text("搜索", 14f, BLUE, true).apply {
            gravity = Gravity.CENTER
            setPadding(Ui.dp(context, 14), 0, 0, 0)
            setOnClickListener { loadStorePage(reset = true) }
        })
        root.addView(searchRow)

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 18), Ui.dp(context, 8), Ui.dp(context, 18), Ui.dp(context, 24))
        }

        content.addView(sectionTitle("已安装"))
        statusText = text("正在读取扩展列表…", 12f, MUTED).apply {
            setPadding(0, 0, 0, Ui.dp(context, 8))
        }
        content.addView(statusText)
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listBox)

        content.addView(sectionTitle("浏览"))
        storePanel = buildStorePanel()
        content.addView(storePanel)

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
        Ui.lightSystemBarIcons(window)
        refreshExtensions()
        loadStorePage(reset = true)
    }

    private fun showManagerMenu(anchor: View) {
        PopupMenu(this, anchor, Gravity.END).apply {
            menu.add(0, 1, 0, "从 XPI 文件安装")
            menu.add(0, 2, 1, "从下载链接安装")
            menu.add(0, 3, 2, "刷新已安装列表")
            menu.add(0, 5, 3, "检查全部更新")
            menu.add(0, 4, 4, "打开 Mozilla 扩展商店")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> chooseXpiFile()
                    2 -> promptInstallUrl()
                    3 -> refreshExtensions()
                    4 -> openStore()
                    5 -> checkAllUpdates()
                }
                true
            }
        }.show()
    }

    private val extensionPromptDelegate = object : WebExtensionController.PromptDelegate {
        override fun onInstallPromptRequest(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>
        ): GeckoResult<WebExtension.PermissionPromptResponse> {
            val result = GeckoResult<WebExtension.PermissionPromptResponse>()
            askPermission(
                "安装扩展：${extension.metaData.name ?: extension.id}",
                permissionDetails(permissions, origins, dataCollectionPermissions)
            ) { granted ->
                result.complete(WebExtension.PermissionPromptResponse(granted, false, false))
            }
            return result
        }

        override fun onOptionalPrompt(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>
        ): GeckoResult<AllowOrDeny> {
            val result = GeckoResult<AllowOrDeny>()
            askPermission(
                "扩展请求额外权限：${extension.metaData.name ?: extension.id}",
                permissionDetails(permissions, origins, dataCollectionPermissions)
            ) { granted ->
                result.complete(if (granted) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }
            return result
        }

        override fun onUpdatePrompt(
            extension: WebExtension,
            newPermissions: Array<String>,
            newOrigins: Array<String>,
            newDataCollectionPermissions: Array<String>
        ): GeckoResult<AllowOrDeny> {
            val result = GeckoResult<AllowOrDeny>()
            askPermission(
                "更新扩展权限：${extension.metaData.name ?: extension.id}",
                permissionDetails(newPermissions, newOrigins, newDataCollectionPermissions)
            ) { granted ->
                result.complete(if (granted) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }
            return result
        }
    }

    private fun permissionDetails(
        permissions: Array<String>,
        origins: Array<String>,
        dataCollectionPermissions: Array<String>
    ): String {
        val parts = ArrayList<String>()
        fun addGroup(title: String, values: Array<String>) {
            if (values.isEmpty()) return
            parts.add("$title：")
            parts.addAll(values.take(30).map { "• $it" })
            if (values.size > 30) parts.add("…另有 ${values.size - 30} 项")
        }
        addGroup("功能权限", permissions)
        addGroup("网站访问范围", origins)
        addGroup("数据收集声明", dataCollectionPermissions)
        if (parts.isEmpty()) parts.add("该扩展没有声明额外权限。")
        parts.add("")
        parts.add("扩展可能读取或修改其获准访问的网站数据。只安装你信任的扩展。")
        parts.add("扩展不按账号隔离：它对所有账号生效，可能看到并关联不同账号里的数据。")
        return parts.joinToString("\n")
    }

    private fun askPermission(title: String, details: String, onResult: (Boolean) -> Unit) {
        cancelPendingPrompt?.invoke()
        val completed = AtomicBoolean(false)
        fun finishPrompt(granted: Boolean) {
            if (!completed.compareAndSet(false, true)) return
            cancelPendingPrompt = null
            activePrompt = null
            onResult(granted)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(details)
            .setPositiveButton("允许", null)
            .setNegativeButton("拒绝", null)
            .setOnCancelListener { finishPrompt(false) }
            .create()
        activePrompt = dialog
        cancelPendingPrompt = {
            finishPrompt(false)
            dialog.dismiss()
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                finishPrompt(true)
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                finishPrompt(false)
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun refreshExtensions() {
        val generation = ++extensionRefreshGeneration
        statusText.text = "正在读取扩展列表…"
        // 保留当前列表直到新结果返回，避免刷新时整页闪空；旧请求的回调不再覆盖新结果。
        controller.list().accept(
            GeckoResult.Consumer<List<WebExtension>?> { extensions ->
                if (isFinishing || isDestroyed || generation != extensionRefreshGeneration) return@Consumer
                listBox.removeAllViews()
                cardViews.clear()
                for (extension in extensions.orEmpty().sortedBy { it.metaData.name ?: it.id }) {
                    if (extension.id == "page-translation@multiaccount.local" || extension.id == VideoDiag.ID) continue
                    listBox.addView(extensionCard(extension))
                }
                updateInstalledStatus()
            },
            GeckoResult.Consumer<Throwable?> { error ->
                if (isFinishing || isDestroyed || generation != extensionRefreshGeneration) return@Consumer
                statusText.text = "读取失败：${error?.message ?: "未知错误"}"
            }
        )
    }

    private fun updateInstalledStatus() {
        val count = listBox.childCount
        statusText.text = if (count == 0) "尚未安装扩展" else "已安装 $count 个扩展"
    }

    /** 只换这一个扩展的卡片（位置不变），不重建整个列表。 */
    private fun replaceCard(id: String, extension: WebExtension) {
        val old = cardViews[id]
        val index = if (old != null) listBox.indexOfChild(old) else -1
        if (index >= 0) listBox.removeViewAt(index)
        val card = extensionCard(extension)
        if (index >= 0) listBox.addView(card, index) else listBox.addView(card)
    }

    private fun removeCard(id: String) {
        cardViews.remove(id)?.let { listBox.removeView(it) }
        updateInstalledStatus()
    }

    private fun extensionCard(extension: WebExtension): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(context, 14), Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 12))
        background = rounded(Color.WHITE, 14)
        elevation = Ui.dp(context, 1).toFloat()

        val meta = extension.metaData
        addView(extensionIcon(extension, meta.name ?: extension.id),
            LinearLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40)))

        val details = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 8), 0)
            addView(text(meta.name ?: extension.id, 15f, INK, true))
            addView(text("版本 ${meta.version} · ${if (meta.enabled) "已启用" else "已停用"}", 12f, MUTED).apply {
                setPadding(0, Ui.dp(context, 3), 0, 0)
            })
        }
        addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // 先设状态再挂监听，避免设初始值时触发；操作失败时整张卡片按旧状态重建，开关随之复原
        addView(Switch(context).apply {
            isChecked = meta.enabled
            setOnCheckedChangeListener { button, checked -> toggleExtension(extension, checked, button) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(text("•••", 18f, BLUE, true).apply {
            gravity = Gravity.CENTER
            minWidth = Ui.dp(context, 38)
            setOnClickListener { showExtensionMenu(this, extension) }
        })
        layoutParams = cardParams()
        cardViews[extension.id] = this
    }

    /** 卡片左边的图标：先显示名称首字母，扩展自带图标解码完再盖上去（只在建卡片时解码一次）。 */
    private fun extensionIcon(extension: WebExtension, name: String): View {
        val box = FrameLayout(this).apply { background = rounded(Color.rgb(226, 231, 238), 12) }
        val letter = text(name.take(1).uppercase(), 18f, MUTED, true).apply { gravity = Gravity.CENTER }
        box.addView(letter, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val pic = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            val pad = Ui.dp(context, 5)
            setPadding(pad, pad, pad, pad)
        }
        box.addView(pic, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        extension.metaData.icon.getBitmap(Ui.dp(this, 32)).accept(
            GeckoResult.Consumer<Bitmap> { bitmap ->
                if (isFinishing || isDestroyed) return@Consumer
                pic.setImageBitmap(bitmap)
                pic.visibility = View.VISIBLE
                letter.visibility = View.GONE
            },
            GeckoResult.Consumer<Throwable?> { }
        )
        return box
    }

    private fun toggleExtension(extension: WebExtension, enable: Boolean, toggle: View) {
        toggle.isEnabled = false
        val app = applicationContext
        if (enable) BrowserPrefs.setUserExtensionsMayBeEnabled(app, true)
        val operation = if (enable) {
            controller.enable(extension, WebExtensionController.EnableSource.USER)
        } else {
            controller.disable(extension, WebExtensionController.EnableSource.USER)
        }
        operation.accept(
            GeckoResult.Consumer<WebExtension> { updated ->
                // 页面可能已经关掉、浏览器刚记成“没有扩展”：完成时再记一次
                if (enable) BrowserPrefs.setUserExtensionsMayBeEnabled(app, true)
                markChanged()
                if (isFinishing || isDestroyed) return@Consumer
                replaceCard(extension.id, updated ?: extension)
            },
            GeckoResult.Consumer<Throwable?> { error ->
                if (isFinishing || isDestroyed) return@Consumer
                replaceCard(extension.id, extension)
                showError(if (enable) "启用失败" else "停用失败", error)
            }
        )
    }

    private fun showExtensionMenu(anchor: View, extension: WebExtension) {
        val meta = extension.metaData
        val inMenu = extension.id in hiddenIds
        PopupMenu(this, anchor, Gravity.END).apply {
            if (!meta.optionsPageUrl.isNullOrBlank()) menu.add(0, 1, 0, "设置")
            menu.add(0, 5, 1, "查看权限")
            menu.add(0, 6, 2, if (inMenu) "显示在工具栏" else "收进主菜单")
            menu.add(0, 3, 3, "检查更新")
            menu.add(0, 4, 4, "卸载")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> startActivity(Intent(this@ExtensionsActivity, ExtensionOptionsActivity::class.java).apply {
                        putExtra(ExtensionOptionsActivity.EXTRA_URL, meta.optionsPageUrl)
                        putExtra(ExtensionOptionsActivity.EXTRA_TITLE, meta.name ?: "扩展设置")
                    })
                    5 -> showPermissions(extension)
                    6 -> {
                        val moveToMenu = extension.id !in hiddenIds
                        if (moveToMenu) hiddenIds.add(extension.id) else hiddenIds.remove(extension.id)
                        BrowserPrefs.setExtensionHidden(this@ExtensionsActivity, extension.id, moveToMenu)
                        markChanged()
                        toast(if (moveToMenu) "已收进主菜单" else "已显示在工具栏")
                    }
                    3 -> {
                        toast("正在检查更新…")
                        controller.update(extension).accept(
                            GeckoResult.Consumer<WebExtension> { updated ->
                                if (updated != null) markChanged()
                                if (isFinishing || isDestroyed) return@Consumer
                                if (updated == null) {
                                    toast("已是最新版本")
                                } else {
                                    toast("扩展已更新")
                                    replaceCard(extension.id, updated)
                                }
                            },
                            GeckoResult.Consumer<Throwable?> { showError("更新失败", it) }
                        )
                    }
                    4 -> AlertDialog.Builder(this@ExtensionsActivity)
                        .setTitle("卸载扩展")
                        .setMessage("确定从整个浏览器卸载“${meta.name ?: extension.id}”吗？所有账号的标签页都会失去该扩展；该扩展保存的数据也会被删除。")
                        .setPositiveButton("卸载") { _, _ ->
                            controller.uninstall(extension).accept(
                                GeckoResult.Consumer<Void> {
                                    markChanged()
                                    if (isFinishing || isDestroyed) return@Consumer
                                    if (hiddenIds.remove(extension.id)) {
                                        BrowserPrefs.setExtensionHidden(this@ExtensionsActivity, extension.id, false)
                                    }
                                    removeCard(extension.id)
                                },
                                GeckoResult.Consumer<Throwable?> { showError("卸载失败", it) }
                            )
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
                true
            }
        }.show()
    }

    /** 已安装扩展当前拥有的权限：声明的必需权限 + 用户已授予的可选权限。 */
    private fun showPermissions(extension: WebExtension) {
        val meta = extension.metaData
        val permissions = (meta.requiredPermissions + meta.grantedOptionalPermissions).distinct().toTypedArray()
        val origins = (meta.requiredOrigins + meta.grantedOptionalOrigins).distinct().toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("权限：${meta.name ?: extension.id}")
            .setMessage(permissionDetails(permissions, origins, emptyArray()))
            .setPositiveButton("确定", null)
            .show()
    }

    /** 用户点“检查全部更新”才联网；一个接一个检查，失败不重试，只统计个数。 */
    private fun checkAllUpdates() {
        if (updatingAll) {
            toast("正在检查更新，请稍候")
            return
        }
        updatingAll = true
        statusText.text = "正在读取扩展列表…"
        controller.list().accept(
            GeckoResult.Consumer<List<WebExtension>?> { extensions ->
                if (isFinishing || isDestroyed) {
                    updatingAll = false
                    return@Consumer
                }
                if (extensions.isNullOrEmpty()) {
                    updatingAll = false
                    updateInstalledStatus()
                    toast("尚未安装扩展")
                    return@Consumer
                }
                updateNext(extensions.sortedBy { it.metaData.name ?: it.id }, 0, 0, 0)
            },
            GeckoResult.Consumer<Throwable?> { error ->
                updatingAll = false
                if (isFinishing || isDestroyed) return@Consumer
                updateInstalledStatus()
                showError("读取扩展列表失败", error)
            }
        )
    }

    private fun updateNext(list: List<WebExtension>, index: Int, updatedCount: Int, failedCount: Int) {
        if (isFinishing || isDestroyed) {
            updatingAll = false
            return
        }
        if (index >= list.size) {
            updatingAll = false
            if (updatedCount > 0) refreshExtensions() else updateInstalledStatus()
            toast(when {
                failedCount > 0 -> "检查完成：$updatedCount 个已更新，$failedCount 个失败"
                updatedCount > 0 -> "$updatedCount 个扩展已更新"
                else -> "所有扩展已是最新版本"
            })
            return
        }
        val extension = list[index]
        statusText.text = "正在检查更新（${index + 1}/${list.size}）：${extension.metaData.name ?: extension.id}"
        controller.update(extension).accept(
            GeckoResult.Consumer<WebExtension> { updated ->
                if (updated != null) markChanged()
                updateNext(list, index + 1, if (updated != null) updatedCount + 1 else updatedCount, failedCount)
            },
            GeckoResult.Consumer<Throwable?> {
                updateNext(list, index + 1, updatedCount, failedCount + 1)
            }
        )
    }

    private fun chooseXpiFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_XPI)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_XPI || resultCode != RESULT_OK) return
        val source = data?.data ?: return
        copyAndInstallXpi(source)
    }

    private fun copyAndInstallXpi(source: Uri) {
        statusText.text = "正在导入扩展文件…"
        Thread {
            val directory = File(cacheDir, "extensions")
            val file = File(directory, "import-${System.nanoTime()}.xpi")
            try {
                directory.mkdirs()
                val input = contentResolver.openInputStream(source)
                    ?: throw IllegalStateException("无法读取所选文件")
                input.use { stream ->
                    file.outputStream().use { output -> stream.copyTo(output) }
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        file.delete()
                    } else {
                        installXpi(Uri.fromFile(file).toString(),
                            WebExtensionController.INSTALLATION_METHOD_FROM_FILE, file)
                    }
                }
            } catch (error: Throwable) {
                file.delete()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) showError("导入失败", error)
                }
            }
        }.start()
    }

    private fun promptInstallUrl() {
        val input = EditText(this).apply {
            hint = "https://…/extension.xpi"
            setSingleLine(true)
            setText("https://")
        }
        AlertDialog.Builder(this)
            .setTitle("安装扩展下载链接")
            .setMessage("粘贴 Mozilla 扩展商店提供的 XPI 下载链接。只接受 HTTPS；GeckoView 会验证扩展签名。")
            .setView(input)
            .setPositiveButton("安装", null)
            .setNegativeButton("取消", null)
            .show()
            .also { dialog ->
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val value = input.text.toString().trim()
                    val uri = Uri.parse(value)
                    if (uri.scheme != "https" || uri.host.isNullOrBlank()) {
                        input.error = "请输入有效的 HTTPS 下载链接"
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    installXpi(value, WebExtensionController.INSTALLATION_METHOD_MANAGER)
                }
            }
    }

    private fun installXpi(uri: String, method: String, temporaryFile: File? = null) {
        statusText.text = "正在安装扩展…"
        storeStatus.text = "正在安装扩展…"
        val app = applicationContext
        BrowserPrefs.setUserExtensionsMayBeEnabled(app, true)
        val operation = controller.install(uri, method)
        showInstallProgress {
            operation.cancel().accept(
                GeckoResult.Consumer<Boolean> { canceled ->
                    if (canceled != true && !isFinishing && !isDestroyed) toast("现在无法取消，请等待安装结果")
                },
                GeckoResult.Consumer<Throwable?> { error -> showError("取消失败", error) }
            )
        }
        operation.accept(
            GeckoResult.Consumer<WebExtension> {
                BrowserPrefs.setUserExtensionsMayBeEnabled(app, true)
                markChanged()
                temporaryFile?.delete()
                if (isFinishing || isDestroyed) return@Consumer
                dismissInstallProgress()
                storeStatus.text = "扩展安装成功"
                toast("扩展安装成功")
                refreshExtensions()
            },
            GeckoResult.Consumer<Throwable?> { error ->
                temporaryFile?.delete()
                if (isFinishing || isDestroyed) return@Consumer
                dismissInstallProgress()
                storeStatus.text = "扩展没有安装"
                showError("安装失败", error)
                refreshExtensions()
            }
        )
    }

    private fun showInstallProgress(onCancel: () -> Unit) {
        dismissInstallProgress()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 24), Ui.dp(context, 20), Ui.dp(context, 24), Ui.dp(context, 8))
            addView(ProgressBar(context))
            addView(text("正在下载并验证扩展，请稍候…", 14f, INK).apply {
                setPadding(Ui.dp(context, 16), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        installDialog = AlertDialog.Builder(this)
            .setTitle("正在安装")
            .setView(body)
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ -> onCancel() }
            .show()
    }

    private fun dismissInstallProgress() {
        installDialog?.dismiss()
        installDialog = null
    }

    private fun buildStorePanel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        storeStatus = text("正在加载 Mozilla 扩展…", 12f, MUTED).apply {
            setPadding(0, 0, 0, Ui.dp(context, 8))
        }
        addView(storeStatus)
        storeResults = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addView(storeResults)
        storeLoadMore = Button(context).apply {
            text = "加载更多"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            gravity = Gravity.CENTER
            setTextColor(BLUE)
            background = rounded(Color.WHITE, 12)
            minimumHeight = Ui.dp(context, 44)
            visibility = View.GONE
            setOnClickListener { loadStorePage(reset = false) }
        }
        addView(storeLoadMore, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun openStore() {
        storePanel.visibility = View.VISIBLE
        if (!storeLoaded && !storeLoading) loadStorePage(reset = true)
        storeSearch.requestFocus()
    }

    private fun loadStorePage(reset: Boolean) {
        if (storeLoading) {
            if (reset) storePendingSearch = true
            return
        }
        if (reset) {
            storeQuery = storeSearch.text.toString().trim()
            storePage = 1
            storeResults.removeAllViews()
            storeLoaded = false
        }
        val page = storePage
        val requestId = ++storeRequestId
        storeLoading = true
        storeStatus.text = if (storeQuery.isBlank()) "正在加载推荐扩展…" else "正在搜索…"
        storeLoadMore.isEnabled = false
        Thread {
            val result = runCatching { AmoStore.search(storeQuery, page) }
            runOnUiThread {
                if (isFinishing || isDestroyed || requestId != storeRequestId) return@runOnUiThread
                storeLoading = false
                result.onSuccess { addons ->
                    addons.forEach { storeResults.addView(storeAddonCard(it)) }
                    storePage = page + 1
                    storeLoaded = true
                    val total = storeResults.childCount
                    storeStatus.text = when {
                        total == 0 -> "没有找到扩展。可以尝试英文名称或关键词。"
                        storeQuery.isBlank() -> "推荐扩展 · Mozilla Add-ons"
                        else -> "搜索结果：$total 个扩展"
                    }
                    storeLoadMore.visibility = if (addons.size >= AmoStore.PAGE_SIZE) View.VISIBLE else View.GONE
                    storeLoadMore.isEnabled = true
                }.onFailure { error ->
                    storeStatus.text = "商店加载失败：${error.message ?: error.javaClass.simpleName}"
                    storeLoadMore.isEnabled = true
                }
                if (storePendingSearch) {
                    storePendingSearch = false
                    loadStorePage(reset = true)
                }
            }
        }.start()
    }

    private fun storeAddonCard(addon: AmoAddon) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(context, 14), Ui.dp(context, 12), Ui.dp(context, 12), Ui.dp(context, 12))
        background = rounded(Color.WHITE, 14)
        elevation = Ui.dp(context, 1).toFloat()

        val iconBox = FrameLayout(context).apply {
            background = rounded(Color.rgb(235, 241, 249), 8)
        }
        val first = addon.name.firstOrNull()?.uppercaseChar()?.toString() ?: "＋"
        val fallback = text(first, 20f, BLUE, true).apply {
            gravity = Gravity.CENTER
        }
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            contentDescription = "${addon.name} 图标"
            tag = addon.slug
        }
        iconBox.addView(fallback, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        iconBox.addView(icon, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        addView(iconBox, LinearLayout.LayoutParams(Ui.dp(context, 42), Ui.dp(context, 42)))
        if (!addon.iconUrl.isNullOrBlank()) {
            iconExecutor.execute {
                val bitmap = AmoStore.loadIcon(applicationContext, addon)
                if (bitmap != null) runOnUiThread {
                    if (!isFinishing && !isDestroyed && icon.tag == addon.slug) {
                        icon.setImageBitmap(bitmap)
                        icon.visibility = View.VISIBLE
                        fallback.visibility = View.GONE
                    }
                }
            }
        }

        val details = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 8), 0)
            addView(text(addon.name, 14f, INK, true))
            if (addon.summary.isNotBlank()) {
                addView(text(addon.summary, 12f, MUTED).apply {
                    maxLines = 2
                    setPadding(0, Ui.dp(context, 3), 0, 0)
                })
            }
            val rating = if (addon.rating > 0) "★".repeat(addon.rating.toInt().coerceIn(1, 5)) else "暂无评分"
            val users = if (addon.users > 0) " · ${compactCount(addon.users)}" else ""
            addView(text("$rating  $users", 11f, MUTED).apply {
                setPadding(0, Ui.dp(context, 4), 0, 0)
            })
        }
        addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text("获取", 14f, BLUE, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = Ui.dp(context, 8).toFloat()
                setStroke(Ui.dp(context, 1), BLUE)
            }
            setPadding(Ui.dp(context, 10), Ui.dp(context, 8), Ui.dp(context, 10), Ui.dp(context, 8))
            isClickable = true
            isFocusable = true
            setOnClickListener { loadAddonDetails(addon) }
        })
        layoutParams = cardParams()
    }

    private fun compactCount(value: Int): String = when {
        value >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
        value >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", value / 1_000.0)
        else -> value.toString()
    }

    private fun loadAddonDetails(addon: AmoAddon) {
        storeStatus.text = "正在读取“${addon.name}”的详情…"
        Thread {
            val result = runCatching { AmoStore.detail(addon.slug) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { detail ->
                    val message = buildString {
                        val info = ArrayList<String>(3)
                        if (detail.version.isNotBlank()) info.add("版本 ${detail.version}")
                        if (detail.rating > 0) info.add("评分 ${String.format(java.util.Locale.US, "%.1f", detail.rating)}")
                        if (detail.users > 0) info.add(if (detail.users >= 10_000) "${detail.users / 10_000} 万用户" else "${detail.users} 用户")
                        append(info.joinToString(" · "))
                        // 只放一段短简介，去掉里面的网页代码；完整介绍看 AMO 页面
                        val intro = Html.fromHtml(detail.summary, Html.FROM_HTML_MODE_LEGACY).toString().trim()
                        if (intro.isNotEmpty()) {
                            append("\n\n")
                            append(if (intro.length > 200) intro.take(200) + "…" else intro)
                        }
                        if (detail.downloadUrl == null) append("\n\n商店没有返回可直接安装的文件。")
                    }
                    val builder = AlertDialog.Builder(this)
                        .setTitle(detail.name)
                        .setMessage(message)
                        .setNegativeButton("关闭", null)
                        .setNeutralButton("AMO 页面") { _, _ ->
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(detail.pageUrl)))
                        }
                    if (detail.downloadUrl != null) {
                        builder.setPositiveButton("安装") { _, _ -> installFromStore(detail) }
                    } else {
                        builder.setPositiveButton("打开商店") { _, _ ->
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(detail.pageUrl)))
                        }
                    }
                    builder.show()
                    storeStatus.text = "已显示商店详情"
                }.onFailure { error ->
                    storeStatus.text = "读取详情失败：${error.message ?: error.javaClass.simpleName}"
                    showError("读取扩展详情失败", error)
                }
            }
        }.start()
    }

    private fun installFromStore(addon: AmoAddon) {
        val downloadUrl = addon.downloadUrl ?: return
        storeStatus.text = "正在检查扩展安装状态…"
        controller.list().accept(
            GeckoResult.Consumer<List<WebExtension>?> { extensions ->
                if (isFinishing || isDestroyed) return@Consumer
                if (extensions.orEmpty().any { it.id == addon.guid }) {
                    toast("这个扩展已经安装")
                    storeStatus.text = "扩展已安装"
                } else {
                    installXpi(downloadUrl, WebExtensionController.INSTALLATION_METHOD_MANAGER)
                }
            },
            GeckoResult.Consumer<Throwable?> { error ->
                if (!isFinishing && !isDestroyed) showError("检查已安装扩展失败", error)
            }
        )
    }

    override fun onDestroy() {
        cancelPendingPrompt?.invoke()
        dismissInstallProgress()
        controller.setPromptDelegate(null)
        iconExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun showError(title: String, error: Throwable?) {
        if (isFinishing || isDestroyed) return
        val install = error as? WebExtension.InstallException
        if (error is java.util.concurrent.CancellationException ||
            (install != null && install.code == ErrorCodes.ERROR_USER_CANCELED)
        ) {
            toast("已取消")
            return
        }
        val message = if (install != null) {
            val reason = installErrorText(install.code) ?: install.message ?: "内核没有给出具体说明。"
            "$reason\n\n错误码：${install.code}"
        } else {
            error?.message ?: error?.javaClass?.simpleName ?: "未知错误"
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("确定", null)
            .show()
    }

    /** 安装 / 更新失败的错误码翻成人话；不认识的返回 null，沿用原始报错。 */
    private fun installErrorText(code: Int): String? = when (code) {
        ErrorCodes.ERROR_NETWORK_FAILURE -> "网络连接失败，请检查网络后重试。"
        ErrorCodes.ERROR_INCORRECT_HASH, ErrorCodes.ERROR_CORRUPT_FILE -> "扩展文件已损坏或校验不通过，请重新下载。"
        ErrorCodes.ERROR_FILE_ACCESS -> "无法写入存储空间，请检查剩余空间。"
        ErrorCodes.ERROR_SIGNEDSTATE_REQUIRED -> "扩展没有有效的 Mozilla 签名，无法安装。"
        ErrorCodes.ERROR_UNEXPECTED_ADDON_TYPE, ErrorCodes.ERROR_UNSUPPORTED_ADDON_TYPE -> "这个文件不是可安装的扩展。"
        ErrorCodes.ERROR_UNEXPECTED_ADDON_VERSION -> "扩展版本与预期不符。"
        ErrorCodes.ERROR_INCORRECT_ID -> "扩展 ID 与预期不符。"
        ErrorCodes.ERROR_INVALID_DOMAIN -> "下载地址的域名不被允许。"
        ErrorCodes.ERROR_BLOCKLISTED -> "该扩展已被 Mozilla 列入阻止名单，无法安装。"
        ErrorCodes.ERROR_INCOMPATIBLE -> "该扩展与当前浏览器版本不兼容。"
        ErrorCodes.ERROR_POSTPONED -> "安装已被推迟。"
        else -> null
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun actionButton(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(if (label.contains("Mozilla")) Color.WHITE else INK)
        background = rounded(if (label.contains("Mozilla")) BLUE else FIELD, 14)
        minimumHeight = Ui.dp(context, 48)
        setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = Ui.dp(this@ExtensionsActivity, 10) }
    }

    private fun smallButton(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(BLUE)
        background = rounded(Color.rgb(231, 240, 251), 12)
        minimumHeight = Ui.dp(context, 42)
        setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), 0)
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = Ui.dp(this@ExtensionsActivity, 6)
        }
    }

    private fun infoCard(title: String, body: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
        background = rounded(Color.WHITE, 16)
        elevation = Ui.dp(context, 1).toFloat()
        addView(text(title, 15f, INK, true))
        addView(text(body, 12f, Color.rgb(120, 130, 142)).apply {
            setPadding(0, Ui.dp(context, 6), 0, 0)
        })
        layoutParams = cardParams()
    }

    private fun sectionTitle(value: String) = TextView(this).apply {
        text = value
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(INK)
        setPadding(0, Ui.dp(context, 14), 0, Ui.dp(context, 8))
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = Ui.dp(this@ExtensionsActivity, radiusDp).toFloat()
    }

    private fun cardParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = Ui.dp(this@ExtensionsActivity, 10) }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }

    companion object {
        /** 安装 / 卸载 / 启停 / 更新 / 显示位置改过、浏览器还没重读。只在主线程读写。 */
        private var changed = false
        /** 浏览器主界面登记：扩展页关掉后才完成的操作靠它通知。 */
        var lateChangeListener: (() -> Unit)? = null

        private fun markChanged() {
            changed = true
            lateChangeListener?.invoke()
        }

        fun consumeChanged(): Boolean {
            val result = changed
            changed = false
            return result
        }

        private const val REQUEST_XPI = 701
        private val BLUE = Color.rgb(35, 105, 190)
        private val INK = Color.rgb(35, 45, 58)
        private val MUTED = Color.rgb(125, 135, 148)
        private val FIELD = Color.rgb(238, 241, 245)
    }
}
