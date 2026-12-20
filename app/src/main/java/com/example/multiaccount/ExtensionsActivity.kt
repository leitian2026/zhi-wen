package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 只有用户进入扩展管理页时才取得 GeckoRuntime / 扩展列表。
        controller = Gecko.runtime(this).webExtensionController
        controller.setPromptDelegate(extensionPromptDelegate)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        Ui.applyInsets(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 16), Ui.dp(context, 8))
            setBackgroundColor(Color.WHITE)
            elevation = Ui.dp(context, 2).toFloat()
        }
        header.addView(text("‹", 26f, Color.rgb(35, 45, 58)).apply {
            setPadding(0, 0, Ui.dp(context, 16), 0)
            setOnClickListener { finish() }
        })
        header.addView(text("扩展管理", 21f, Color.rgb(35, 45, 58), true))
        root.addView(header)

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 18), Ui.dp(context, 16), Ui.dp(context, 28))
        }

        content.addView(infoCard(
            "低功耗说明",
            "扩展只在用户安装、更新或管理时进行相应操作；不自动检查更新、不轮询、不运行浏览器自建的后台任务。扩展自身可能运行后台脚本，实际耗电取决于扩展。建议只保留必要扩展。"
        ))
        content.addView(actionButton("从 XPI 文件安装") { chooseXpiFile() })
        content.addView(actionButton("从下载链接安装") { promptInstallUrl() })
        content.addView(actionButton("打开 Mozilla 扩展商店") { openStore() })
        content.addView(buildStorePanel())
        content.addView(actionButton("刷新已安装列表") { refreshExtensions() })

        content.addView(sectionTitle("已安装扩展"))
        statusText = text("正在读取扩展列表…", 13f, Color.rgb(120, 130, 142))
        content.addView(statusText)
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listBox)

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
        Ui.lightSystemBarIcons(window)
        refreshExtensions()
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
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
        setBackgroundColor(Color.WHITE)

        val meta = extension.metaData
        addView(text(meta.name ?: extension.id, 16f, Color.rgb(35, 45, 58), true))
        addView(text(
            "版本 ${meta.version} · ${if (meta.enabled) "已启用" else "已停用"}",
            12f,
            Color.rgb(105, 115, 128)
        ).apply { setPadding(0, Ui.dp(context, 4), 0, 0) })
        val description = meta.description?.takeIf { it.isNotBlank() }
        if (description != null) {
            addView(text(description, 12f, Color.rgb(120, 130, 142)).apply {
                setPadding(0, Ui.dp(context, 6), 0, 0)
            })
        }

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(context, 10), 0, 0)
        }
        if (!meta.optionsPageUrl.isNullOrBlank()) {
            actions.addView(smallButton("设置") {
                startActivity(Intent(this@ExtensionsActivity, ExtensionOptionsActivity::class.java).apply {
                    putExtra(ExtensionOptionsActivity.EXTRA_URL, meta.optionsPageUrl)
                    putExtra(ExtensionOptionsActivity.EXTRA_TITLE, meta.name ?: "扩展设置")
                })
            })
        }
        actions.addView(smallButton(if (meta.enabled) "停用" else "启用") {
            val operation = if (meta.enabled) {
                controller.disable(extension, WebExtensionController.EnableSource.USER)
            } else {
                controller.enable(extension, WebExtensionController.EnableSource.USER)
            }
            operation.accept(
                GeckoResult.Consumer<WebExtension> { refreshExtensions() },
                GeckoResult.Consumer<Throwable?> { showError("操作失败", it) }
            )
        })
        actions.addView(smallButton("检查更新") {
            controller.update(extension).accept(
                GeckoResult.Consumer<WebExtension> { updated ->
                    if (updated == null) toast("已是最新版本") else toast("扩展已更新")
                    refreshExtensions()
                },
                GeckoResult.Consumer<Throwable?> { showError("更新失败", it) }
            )
        })
        actions.addView(smallButton("卸载") {
            AlertDialog.Builder(this@ExtensionsActivity)
                .setTitle("卸载扩展")
                .setMessage("确定卸载“${meta.name ?: extension.id}”吗？该扩展保存的数据也会被删除。")
                .setPositiveButton("卸载") { _, _ ->
                    controller.uninstall(extension).accept(
                        GeckoResult.Consumer<Void> { refreshExtensions() },
                        GeckoResult.Consumer<Throwable?> { showError("卸载失败", it) }
                    )
                }
                .setNegativeButton("取消", null)
                .show()
        })
        addView(actions)
        layoutParams = cardParams()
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
        storePanel = this
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setPadding(Ui.dp(context, 14), Ui.dp(context, 14), Ui.dp(context, 14), Ui.dp(context, 14))
        background = rounded(Color.rgb(246, 248, 251), 18)

        val searchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        storeSearch = EditText(context).apply {
            hint = "搜索扩展名称或关键词"
            setSingleLine(true)
            textSize = 14f
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setTextColor(INK)
            setHintTextColor(MUTED)
            background = rounded(FIELD, 14)
            setPadding(Ui.dp(context, 14), 0, Ui.dp(context, 14), 0)
        }
        searchRow.addView(storeSearch, LinearLayout.LayoutParams(0, Ui.dp(context, 48), 1f))
        searchRow.addView(smallButton("搜索") {
            loadStorePage(reset = true)
        }, LinearLayout.LayoutParams(Ui.dp(context, 88), ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(searchRow)

        storeStatus = text("打开商店后加载推荐扩展", 12f, Color.rgb(110, 120, 132)).apply {
            setPadding(0, Ui.dp(context, 8), 0, Ui.dp(context, 8))
        }
        addView(storeStatus)
        storeResults = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addView(storeResults)
        storeLoadMore = Button(context).apply {
            text = "加载更多"
            isAllCaps = false
            setTextColor(BLUE)
            background = rounded(Color.rgb(231, 240, 251), 14)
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
    }

    private fun loadStorePage(reset: Boolean) {
        if (storeLoading) return
        if (reset) {
            storeQuery = storeSearch.text.toString().trim()
            storePage = 1
            storeResults.removeAllViews()
            storeLoaded = false
        }
        val page = storePage
        val requestId = ++storeRequestId
        storeLoading = true
        storeStatus.text = if (storeQuery.isBlank()) "正在加载 Mozilla 推荐扩展…" else "正在搜索…"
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
                    storeStatus.text = if (total == 0) {
                        "没有找到扩展。可以换一个关键词再搜索。"
                    } else {
                        "已显示 $total 个扩展 · 数据来自 Mozilla Add-ons"
                    }
                    storeLoadMore.visibility = if (addons.size >= AmoStore.PAGE_SIZE) View.VISIBLE else View.GONE
                    storeLoadMore.isEnabled = true
                }.onFailure { error ->
                    storeStatus.text = "商店加载失败：${error.message ?: error.javaClass.simpleName}"
                    storeLoadMore.isEnabled = true
                }
            }
        }.start()
    }

    private fun storeAddonCard(addon: AmoAddon) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
        background = rounded(Color.WHITE, 16)
        elevation = Ui.dp(context, 1).toFloat()
        addView(text(addon.name, 15f, Color.rgb(35, 45, 58), true))
        if (addon.summary.isNotBlank()) {
            addView(text(addon.summary, 12f, Color.rgb(105, 115, 128)).apply {
                setPadding(0, Ui.dp(context, 5), 0, 0)
            })
        }
        val rating = if (addon.rating > 0) String.format(java.util.Locale.US, "%.1f", addon.rating) else "暂无评分"
        val users = if (addon.users > 0) "${addon.users} 位日活用户" else "用户数据暂缺"
        addView(text("版本 ${addon.version.ifBlank { "未知" }} · $rating · $users", 11f, Color.rgb(125, 135, 146)).apply {
            setPadding(0, Ui.dp(context, 6), 0, 0)
        })
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(context, 6), 0, 0)
        }
        row.addView(smallButton("详情 / 安装") { loadAddonDetails(addon) })
        addView(row)
        layoutParams = cardParams()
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
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(90, 105, 122))
        setPadding(Ui.dp(context, 4), Ui.dp(context, 18), 0, Ui.dp(context, 8))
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
