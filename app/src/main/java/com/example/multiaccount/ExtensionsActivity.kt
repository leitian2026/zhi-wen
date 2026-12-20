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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Firefox WebExtension 管理页。所有网络操作都由用户明确触发。 */
class ExtensionsActivity : Activity() {

    private lateinit var controller: WebExtensionController
    private lateinit var listBox: LinearLayout
    private lateinit var statusText: TextView
    private var activePrompt: AlertDialog? = null
    private var cancelPendingPrompt: (() -> Unit)? = null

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
            menu.add(0, 4, 3, "打开 Mozilla 扩展商店")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> chooseXpiFile()
                    2 -> promptInstallUrl()
                    3 -> refreshExtensions()
                    4 -> openStore()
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
        statusText.text = "正在读取扩展列表…"
        listBox.removeAllViews()
        controller.list().accept(
            GeckoResult.Consumer<List<WebExtension>?> { extensions ->
                if (isFinishing || isDestroyed) return@Consumer
                listBox.removeAllViews()
                if (extensions.isNullOrEmpty()) {
                    statusText.text = "尚未安装扩展"
                } else {
                    statusText.text = "已安装 ${extensions.size} 个扩展"
                    for (extension in extensions.orEmpty().sortedBy { it.metaData.name ?: it.id }) {
                        listBox.addView(extensionCard(extension))
                    }
                }
            },
            GeckoResult.Consumer<Throwable?> { error ->
                if (isFinishing || isDestroyed) return@Consumer
                statusText.text = "读取失败：${error?.message ?: "未知错误"}"
            }
        )
    }

    private fun extensionCard(extension: WebExtension) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(context, 14), Ui.dp(context, 12), Ui.dp(context, 12), Ui.dp(context, 12))
        background = rounded(Color.WHITE, 14)
        elevation = Ui.dp(context, 1).toFloat()

        val meta = extension.metaData
        addView(text("✓", 20f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = rounded(Color.rgb(92, 171, 125), 12)
        }, LinearLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40)))

        val details = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 8), 0)
            addView(text(meta.name ?: extension.id, 15f, INK, true))
            addView(text("版本 ${meta.version} · ${if (meta.enabled) "已启用" else "已停用"}", 12f, MUTED).apply {
                setPadding(0, Ui.dp(context, 3), 0, 0)
            })
        }
        addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text("•••", 18f, BLUE, true).apply {
            gravity = Gravity.CENTER
            minWidth = Ui.dp(context, 38)
            setOnClickListener { showExtensionMenu(this, extension) }
        })
        layoutParams = cardParams()
    }

    private fun showExtensionMenu(anchor: View, extension: WebExtension) {
        val meta = extension.metaData
        PopupMenu(this, anchor, Gravity.END).apply {
            if (!meta.optionsPageUrl.isNullOrBlank()) menu.add(0, 1, 0, "设置")
            menu.add(0, 2, 1, if (meta.enabled) "停用" else "启用")
            menu.add(0, 3, 2, "检查更新")
            menu.add(0, 4, 3, "卸载")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> startActivity(Intent(this@ExtensionsActivity, ExtensionOptionsActivity::class.java).apply {
                        putExtra(ExtensionOptionsActivity.EXTRA_URL, meta.optionsPageUrl)
                        putExtra(ExtensionOptionsActivity.EXTRA_TITLE, meta.name ?: "扩展设置")
                    })
                    2 -> {
                        val operation = if (meta.enabled) {
                            controller.disable(extension, WebExtensionController.EnableSource.USER)
                        } else {
                            controller.enable(extension, WebExtensionController.EnableSource.USER)
                        }
                        operation.accept(
                            GeckoResult.Consumer<WebExtension> { refreshExtensions() },
                            GeckoResult.Consumer<Throwable?> { showError("操作失败", it) }
                        )
                    }
                    3 -> controller.update(extension).accept(
                        GeckoResult.Consumer<WebExtension> { updated ->
                            if (updated == null) toast("已是最新版本") else toast("扩展已更新")
                            refreshExtensions()
                        },
                        GeckoResult.Consumer<Throwable?> { showError("更新失败", it) }
                    )
                    4 -> AlertDialog.Builder(this@ExtensionsActivity)
                        .setTitle("卸载扩展")
                        .setMessage("确定从整个浏览器卸载“${meta.name ?: extension.id}”吗？所有账号的标签页都会失去该扩展；该扩展保存的数据也会被删除。")
                        .setPositiveButton("卸载") { _, _ ->
                            controller.uninstall(extension).accept(
                                GeckoResult.Consumer<Void> { refreshExtensions() },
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
        controller.install(uri, method).accept(
            GeckoResult.Consumer<WebExtension> {
                temporaryFile?.delete()
                if (isFinishing || isDestroyed) return@Consumer
                toast("扩展安装成功")
                refreshExtensions()
            },
            GeckoResult.Consumer<Throwable?> { error ->
                temporaryFile?.delete()
                if (isFinishing || isDestroyed) return@Consumer
                showError("安装失败", error)
                refreshExtensions()
            }
        )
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
                        if (detail.version.isNotBlank()) append("版本：").append(detail.version).append('\n')
                        if (detail.rating > 0) append("评分：").append(String.format(java.util.Locale.US, "%.1f / 5", detail.rating)).append('\n')
                        if (detail.users > 0) append("日活用户：").append(detail.users).append('\n')
                        append('\n')
                        append(detail.description.ifBlank { detail.summary }.take(1800))
                        append("\n\n安装时会显示扩展申请的权限，请仔细核对后再决定是否允许。")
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
        controller.setPromptDelegate(null)
        iconExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun showError(title: String, error: Throwable?) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(error?.message ?: error?.javaClass?.simpleName ?: "未知错误")
            .setPositiveButton("确定", null)
            .show()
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
        private const val REQUEST_XPI = 701
        private val BLUE = Color.rgb(35, 105, 190)
        private val INK = Color.rgb(35, 45, 58)
        private val MUTED = Color.rgb(125, 135, 148)
        private val FIELD = Color.rgb(238, 241, 245)
    }
}
