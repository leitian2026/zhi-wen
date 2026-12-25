package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 当前浏览器账号的密码管理页。 */
class PasswordsActivity : Activity() {
    private lateinit var accountId: String
    private lateinit var rows: LinearLayout
    private lateinit var searchInput: EditText
    private var unlocked = false
    private var authInProgress = false
    private var copiedClipLabel: String? = null
    private var copiedClipManager: ClipboardManager? = null
    private var cachedLogins: List<SavedLogin>? = null
    /** 按网站和更新时间预排序；搜索输入只过滤，不再重复排序整个密码库。 */
    private var cachedSortedLogins: List<SavedLogin>? = null
    private var cachedUnreadableCount = 0
    private var cachedAuditText = ""
    private var cachedAuditColor = Color.GRAY
    /** 后台读取的批次号：离开页面或发起新的读取后，旧结果直接丢弃。 */
    private var loadGeneration = 0
    private var loading = false
    /** 已建好的卡片按网站分组；搜索时只切换显示，不重建。 */
    private class HostGroup(val header: View) { val cards = ArrayList<Pair<SavedLogin, View>>() }
    private val groups = ArrayList<HostGroup>()
    private var auditView: View? = null
    private var emptyView: TextView? = null

    private class VaultData(
        val logins: List<SavedLogin>,
        val sorted: List<SavedLogin>,
        val unreadable: Int,
        val auditText: String,
        val auditColor: Int
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        accountId = intent.getStringExtra(EXTRA_ACCOUNT_ID) ?: run { finish(); return }
        val account = EnvStore(this).load().firstOrNull { it.id == accountId } ?: run { finish(); return }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
        }
        Ui.applyInsets(root)

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(text("‹", 27f, Color.DKGRAY).apply {
            setPadding(0, 0, Ui.dp(context, 18), 0)
            setOnClickListener { finish() }
            contentDescription = "返回"
        })
        header.addView(text("密码管理 · " + account.name, 19f, Color.DKGRAY, true))
        root.addView(header)

        searchInput = EditText(this).apply {
            hint = "搜索网站或用户名"
            setSingleLine(true)
            textSize = 15f
            setTextColor(Color.rgb(35, 45, 58))
            setPadding(Ui.dp(context, 14), 0, Ui.dp(context, 14), 0)
            setBackgroundColor(Color.WHITE)
        }
        root.addView(searchInput, LinearLayout.LayoutParams(-1, Ui.dp(this, 48)).apply {
            setMargins(Ui.dp(this@PasswordsActivity, 16), Ui.dp(this@PasswordsActivity, 12), Ui.dp(this@PasswordsActivity, 16), 0)
        })

        val scroll = ScrollView(this)
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 16))
        }
        scroll.addView(rows)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(text("＋ 添加密码", 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(context, 15), 0, Ui.dp(context, 15))
            setBackgroundColor(Color.rgb(35, 105, 190))
            setOnClickListener { edit(null) }
        }, LinearLayout.LayoutParams(-1, -2))

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = applyFilter()
            override fun afterTextChanged(s: Editable?) = Unit
        })

        setContentView(root)
        Ui.lightSystemBarIcons(window)
    }

    override fun onResume() {
        super.onResume()
        if (!unlocked && !authInProgress) requestDeviceAuthentication()
        if (unlocked && ::rows.isInitialized && cachedLogins == null && !loading) reloadData()
    }

    override fun onPause() {
        if (!authInProgress) {
            unlocked = false
            if (::rows.isInitialized) rows.removeAllViews()
            clearMemoryCache()
        }
        clearCopiedPassword()
        super.onPause()
    }

    private fun requestDeviceAuthentication() {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (!keyguard.isDeviceSecure) {
            AlertDialog.Builder(this)
                .setTitle("需要设备锁屏")
                .setMessage("查看和复制已保存的密码前，请先在 Android 系统设置中设置 PIN、图案或密码。")
                .setPositiveButton("知道了") { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
            return
        }
        val intent = keyguard.createConfirmDeviceCredentialIntent("验证身份", "验证后才能查看和管理已保存的密码")
        if (intent == null) {
            Toast.makeText(this, "无法启动设备身份验证", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        authInProgress = true
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_DEVICE_AUTH)
    }

    @Deprecated("Deprecated in Android API; retained for minSdk 26 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_DEVICE_AUTH) return
        authInProgress = false
        if (resultCode == RESULT_OK) {
            unlocked = true
            reloadData()
        } else {
            finish()
        }
    }

    private fun clearCopiedPassword() {
        val label = copiedClipLabel ?: return
        try {
            if (copiedClipManager?.primaryClipDescription?.label?.toString() == label) {
                copiedClipManager?.setPrimaryClip(ClipData.newPlainText("已清理", ""))
            }
        } catch (_: Exception) {}
        copiedClipLabel = null
        copiedClipManager = null
    }

    private fun clearMemoryCache() {
        loadGeneration++
        loading = false
        groups.clear()
        auditView = null
        emptyView = null
        cachedLogins = null
        cachedSortedLogins = null
        cachedUnreadableCount = 0
        cachedAuditText = ""
        cachedAuditColor = Color.GRAY
    }

    private fun reloadData() {
        if (!unlocked) return
        val generation = ++loadGeneration
        loading = true
        if (cachedLogins == null) showMessage("正在读取…")
        val app = applicationContext
        val account = accountId
        // 逐条解密要调用系统密钥库，放到一次性后台线程
        Thread {
            val result = runCatching { readVault(app, account) }
            runOnUiThread {
                if (isDestroyed || generation != loadGeneration) return@runOnUiThread
                loading = false
                if (!unlocked) return@runOnUiThread
                val data = result.getOrNull()
                if (data == null) {
                    showMessage("读取密码失败，请返回后重试")
                    return@runOnUiThread
                }
                cachedLogins = data.logins
                cachedSortedLogins = data.sorted
                cachedUnreadableCount = data.unreadable
                cachedAuditText = data.auditText
                cachedAuditColor = data.auditColor
                refresh()
            }
        }.start()
    }

    private fun readVault(app: Context, account: String): VaultData {
        val snapshot = PasswordVault.listWithIntegrity(app, account)
        val data = snapshot.first
        val sorted = data.sortedWith(compareBy<SavedLogin> {
            try { java.net.URI(it.origin).host?.lowercase(Locale.ROOT) ?: it.origin.lowercase(Locale.ROOT) }
            catch (_: Exception) { it.origin.lowercase(Locale.ROOT) }
        }.thenByDescending { it.updatedAt })
        val weakCount = data.count { isWeakPassword(it.password) }
        val duplicateCount = data.map { it.password }.let { it.size - it.toSet().size }
        val auditText = when {
            data.isEmpty() -> ""
            weakCount == 0 && duplicateCount == 0 -> "安全检查：未发现明显的弱密码或重复密码"
            else -> "安全检查：$weakCount 条弱密码，$duplicateCount 条重复密码。建议修改为不同的强密码。"
        }
        val auditColor = if (weakCount == 0 && duplicateCount == 0) Color.rgb(45, 125, 75) else Color.rgb(180, 90, 35)
        return VaultData(data, sorted, snapshot.second, auditText, auditColor)
    }

    private fun showMessage(message: String) {
        groups.clear()
        auditView = null
        emptyView = null
        rows.removeAllViews()
        rows.addView(text(message, 14f, Color.GRAY).apply { setPadding(Ui.dp(context, 4), Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 12)) })
    }

    /** 数据变化时建一次全部卡片；搜索只走 applyFilter()。 */
    private fun refresh() {
        if (!unlocked) return
        rows.removeAllViews()
        groups.clear()
        auditView = null
        emptyView = null
        if (cachedUnreadableCount > 0) {
            rows.addView(text("密码库异常：有 $cachedUnreadableCount 条记录无法解密，已暂时隐藏。请勿清除应用数据或卸载应用；如果有此前的加密备份，请保留并通过备份恢复。当前备份也会因这些记录而被阻止，避免生成不完整文件。", 13f, Color.rgb(175, 55, 45)).apply {
                setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 10))
                setBackgroundColor(Color.rgb(255, 238, 235))
            })
        }
        val data = cachedSortedLogins.orEmpty()
        if (data.isNotEmpty() && cachedAuditText.isNotEmpty()) {
            auditView = text(cachedAuditText, 13f, cachedAuditColor).apply {
                setPadding(Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 12))
            }.also { rows.addView(it) }
        }
        emptyView = text("", 14f, Color.GRAY).apply {
            setPadding(Ui.dp(context, 4), Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 12))
        }.also { rows.addView(it) }
        var previousHost = ""
        for (item in data) {
            val host = try { java.net.URI(item.origin).host ?: item.origin } catch (_: Exception) { item.origin }
            if (host != previousHost) {
                val header = text(host, 14f, Color.rgb(35, 105, 190), true).apply { setPadding(Ui.dp(context, 4), Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 6)) }
                rows.addView(header)
                groups.add(HostGroup(header))
                previousHost = host
            }
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(context, 14), Ui.dp(context, 10), Ui.dp(context, 14), Ui.dp(context, 8)); setBackgroundColor(Color.WHITE) }
            card.addView(text(item.username, 14f, Color.rgb(35, 45, 58), true))
            val modified = if (item.updatedAt > 0L) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(item.updatedAt)) else "时间未知"
            card.addView(text("最近修改：" + modified, 12f, Color.GRAY).apply { setPadding(0, Ui.dp(context, 3), 0, Ui.dp(context, 6)) })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
            actions.addView(actionText("查看") { showDetails(item) })
            actions.addView(actionText("复制密码") { copy("password", item.password, "密码已复制") })
            actions.addView(actionText("编辑") { edit(item) })
            actions.addView(actionText("删除") { confirmDelete(item) })
            card.addView(actions)
            rows.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(this@PasswordsActivity, 5) })
            groups.last().cards.add(item to card)
        }
        applyFilter()
    }

    private fun applyFilter() {
        val empty = emptyView ?: return
        val query = searchInput.text.toString().trim()
        var any = false
        for (group in groups) {
            var groupShown = false
            for ((item, card) in group.cards) {
                val show = query.isBlank() || item.origin.contains(query, ignoreCase = true) ||
                    item.username.contains(query, ignoreCase = true)
                card.visibility = if (show) View.VISIBLE else View.GONE
                if (show) groupShown = true
            }
            group.header.visibility = if (groupShown) View.VISIBLE else View.GONE
            if (groupShown) any = true
        }
        auditView?.visibility = if (any) View.VISIBLE else View.GONE
        if (!any) {
            empty.text = if (query.isBlank()) "暂无密码。登录网站并确认保存后，密码会显示在这里。" else "没有找到匹配的登录信息。"
        }
        empty.visibility = if (any) View.GONE else View.VISIBLE
    }
    private fun showDetails(item: SavedLogin) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 22), Ui.dp(context, 8), Ui.dp(context, 22), 0)
        }
        content.addView(text("用户名", 12f, Color.GRAY))
        content.addView(text(item.username, 15f, Color.rgb(35, 45, 58)).apply {
            setPadding(0, Ui.dp(context, 3), 0, Ui.dp(context, 12))
        })
        content.addView(text("密码", 12f, Color.GRAY))
        content.addView(text(item.password, 15f, Color.rgb(35, 45, 58)).apply {
            setPadding(0, Ui.dp(context, 3), 0, Ui.dp(context, 8))
        })
        AlertDialog.Builder(this)
            .setTitle(item.origin)
            .setView(content)
            .setPositiveButton("复制用户名") { _, _ -> copy("username", item.username, "用户名已复制") }
            .setNeutralButton("复制密码") { _, _ -> copy("password", item.password, "密码已复制") }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun copy(label: String, value: String, message: String) {
        if (!unlocked) return
        clearCopiedPassword()
        val manager = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clipLabel = "zhiwen-password-" + System.currentTimeMillis()
        manager.setPrimaryClip(ClipData.newPlainText(clipLabel, value))
        if (label == "password") {
            copiedClipLabel = clipLabel
            copiedClipManager = manager
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun edit(item: SavedLogin?) {
        if (!unlocked) return
        val site = EditText(this).apply {
            hint = "网站地址，例如 https://example.com"
            setSingleLine()
            setText(item?.origin ?: "")
        }
        val user = EditText(this).apply {
            hint = "用户名"
            setSingleLine()
            setText(item?.username ?: "")
        }
        val pass = EditText(this).apply {
            hint = "密码"
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(item?.password ?: "")
        }
        val strength = text("", 12f, Color.GRAY).apply {
            setPadding(Ui.dp(context, 2), Ui.dp(context, 4), 0, Ui.dp(context, 4))
        }
        fun updateStrength() {
            val value = pass.text.toString()
            val score = passwordStrength(value)
            strength.text = if (value.isEmpty()) "密码强度：未填写" else "密码强度：" + listOf("弱", "一般", "强", "很强")[score]
            strength.setTextColor(when (score) {
                0 -> Color.rgb(190, 65, 55)
                1 -> Color.rgb(190, 125, 35)
                2 -> Color.rgb(55, 125, 75)
                else -> Color.rgb(35, 105, 190)
            })
        }
        val passRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(pass, LinearLayout.LayoutParams(0, Ui.dp(context, 48), 1f))
            addView(actionText("生成") {
                pass.setText(generatePassword())
                pass.setSelection(pass.text.length)
            })
        }
        pass.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updateStrength()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0)
            addView(site)
            addView(user)
            addView(passRow)
            addView(strength)
        }
        updateStrength()
        AlertDialog.Builder(this)
            .setTitle(if (item == null) "添加密码" else "编辑密码")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                try {
                    val newSite = site.text.toString().trim()
                    val newUser = user.text.toString()
                    // 只改密码时不查：以前已经存重的记录仍然可以改
                    val renamed = item == null || newSite != item.origin || newUser != item.username
                    if (renamed && PasswordVault.hasSameLogin(this, accountId, newSite, newUser, item?.id)) {
                        Toast.makeText(this, "这个网站已有同名用户，请编辑原来那一条", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    PasswordVault.save(
                        this,
                        accountId,
                        site.text.toString().trim(),
                        user.text.toString(),
                        pass.text.toString(),
                        item?.guid ?: java.util.UUID.randomUUID().toString()
                    )
                    reloadData()
                } catch (_: Exception) {
                    Toast.makeText(this, "保存失败，请检查网站地址、用户名和密码", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(item: SavedLogin) {
        if (!unlocked) return
        AlertDialog.Builder(this)
            .setTitle("删除密码")
            .setMessage("删除 " + item.origin + " 的登录信息？")
            .setPositiveButton("删除") { _, _ ->
                PasswordVault.delete(this, accountId, item.id)
                reloadData()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun actionText(label: String, onClick: () -> Unit) = text(label, 13f, Color.rgb(35, 105, 190)).apply {
        setPadding(Ui.dp(context, 9), Ui.dp(context, 6), Ui.dp(context, 9), Ui.dp(context, 6))
        setOnClickListener { onClick() }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }

    private fun generatePassword(length: Int = 20): String {
        val lower = "abcdefghijkmnopqrstuvwxyz"
        val upper = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        val digits = "23456789"
        val symbols = "!@#%+=_-"
        val all = lower + upper + digits + symbols
        val random = SecureRandom()
        val chars = ArrayList<Char>(length)
        chars.add(lower[random.nextInt(lower.length)])
        chars.add(upper[random.nextInt(upper.length)])
        chars.add(digits[random.nextInt(digits.length)])
        chars.add(symbols[random.nextInt(symbols.length)])
        while (chars.size < length) chars.add(all[random.nextInt(all.length)])
        for (i in chars.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = chars[i]
            chars[i] = chars[j]
            chars[j] = tmp
        }
        return chars.joinToString("")
    }

    private fun passwordStrength(password: String): Int {
        if (password.isEmpty()) return 0
        val classes = listOf(
            password.any { it.isLowerCase() },
            password.any { it.isUpperCase() },
            password.any { it.isDigit() },
            password.any { !it.isLetterOrDigit() }
        ).count { it }
        return when {
            password.length < 8 || classes < 2 -> 0
            password.length < 12 || classes < 3 -> 1
            password.length >= 16 && classes >= 4 -> 3
            else -> 2
        }
    }

    private fun isWeakPassword(password: String): Boolean {
        if (password.length < 10) return true
        val classes = listOf(
            password.any { it.isLowerCase() },
            password.any { it.isUpperCase() },
            password.any { it.isDigit() },
            password.any { !it.isLetterOrDigit() }
        ).count { it }
        return classes < 3 || password.all { it == password.firstOrNull() }
    }

    companion object {
        private const val REQUEST_DEVICE_AUTH = 8107
        const val EXTRA_ACCOUNT_ID = "password_account_id"
    }
}
