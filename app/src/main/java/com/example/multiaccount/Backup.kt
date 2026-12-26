package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** 可迁移的本地备份：白名单 SharedPreferences、账号密码库和网站跟踪防护例外；不包含 Cookie / 网站缓存。 */
object LocalBackup {
    private const val FORMAT = "zhi-wen-local-backup"
    private const val VERSION = 2
    private const val ITERATIONS = 240_000
    const val MAX_BACKUP_BYTES = 64 * 1024 * 1024
    const val MAX_RECOVERY_KEY_BYTES = 16 * 1024
    private val preferenceFiles = listOf("envs", "tabs", "bookmarks", "history", "shortcuts", "browser_settings")

    /** 自动生成不可猜测的随机备份密码；密码通过独立恢复密钥文件迁移到新设备。 */
    fun generatePassword(): CharArray {
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP).toCharArray()
    }

    fun createRecoveryKey(password: CharArray): ByteArray {
        val raw = String(password).toByteArray(Charsets.UTF_8)
        return JSONObject().put("format", "zhi-wen-recovery-key")
            .put("version", 1)
            .put("key", Base64.encodeToString(raw, Base64.NO_WRAP))
            .toString().toByteArray(Charsets.UTF_8)
    }

    fun readRecoveryKey(data: ByteArray): CharArray {
        val root = JSONObject(String(data, Charsets.UTF_8))
        require(root.optString("format") == "zhi-wen-recovery-key" && root.optInt("version") == 1) {
            "恢复密钥文件格式无效"
        }
        val raw = Base64.decode(root.getString("key"), Base64.NO_WRAP)
        require(raw.size == 44) { "恢复密钥文件已损坏" }
        val key = String(raw, Charsets.UTF_8)
        require(key.matches(Regex("[A-Za-z0-9+/]{43}=")) && Base64.decode(key, Base64.NO_WRAP).size == 32) {
            "恢复密钥文件已损坏"
        }
        return key.toCharArray()
    }

    fun export(
        context: android.content.Context,
        password: CharArray,
        trackingPermissions: List<org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission>
    ): ByteArray {
        require(password.size >= 10) { "备份密码至少需要 10 个字符" }
        val unreadableCount = PasswordVault.unreadableCount(context)
        require(unreadableCount == 0) {
            "密码库完整性检查失败：有 $unreadableCount 条记录无法解密。为避免生成缺少密码的备份，已停止操作。请勿清除应用数据或卸载应用。"
        }
        val root = JSONObject().put("format", FORMAT).put("version", VERSION)
            .put("created_at", System.currentTimeMillis())
        val prefs = JSONObject()
        for (name in preferenceFiles) {
            // 历史记录现在存在数据库里；备份格式不变，仍按原来的 history/list 字符串写
            if (name == "history") {
                prefs.put(name, JSONObject().put("list",
                    JSONObject().put("type", "string").put("value", History.exportJson(context))))
                continue
            }
            val source = context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE).all
            val values = JSONObject()
            for ((key, value) in source) {
                // 设备本地待处理任务不可迁移，避免恢复后误清除目标设备数据。
                if (name == "envs" && (key == "pending_clear" || key == "pending_wipe")) continue
                when (value) {
                    is String -> values.put(key, JSONObject().put("type", "string").put("value", value))
                    is Boolean -> values.put(key, JSONObject().put("type", "boolean").put("value", value))
                    is Int -> values.put(key, JSONObject().put("type", "int").put("value", value))
                    is Long -> values.put(key, JSONObject().put("type", "long").put("value", value))
                    is Float -> values.put(key, JSONObject().put("type", "float").put("value", value.toDouble()))
                    is Set<*> -> {
                        val array = JSONArray()
                        value.filterIsInstance<String>().forEach { array.put(it) }
                        values.put(key, JSONObject().put("type", "string_set").put("value", array))
                    }
                }
            }
            // 会话快照存在单独的文件里，备份里仍按原来的 tabs/session_<id> 写
            if (name == "tabs") {
                for ((key, value) in TabStore.exportSnapshots(context)) {
                    if (!values.has(key)) values.put(key, JSONObject().put("type", "string").put("value", value))
                }
            }
            prefs.put(name, values)
        }
        root.put("preferences", prefs)

        val accountsText = context.getSharedPreferences("envs", android.content.Context.MODE_PRIVATE)
            .getString("list", "[]") ?: "[]"
        val accounts = JSONArray(accountsText)
        val accountIds = (0 until accounts.length()).mapNotNull { index ->
            accounts.optJSONObject(index)?.optString("id")?.takeIf { it.isNotBlank() }
        }.toSet()
        val trackingExceptions = JSONArray()
        for (permission in trackingPermissions) {
            if (permission.permission != org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_TRACKING ||
                permission.value != org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW ||
                permission.privateMode ||
                (permission.contextId != null && permission.contextId !in accountIds)
            ) continue
            trackingExceptions.put(permission.toJson())
        }
        root.put("tracking_exceptions", trackingExceptions)
        val logins = JSONArray()
        for (i in 0 until accounts.length()) {
            val accountId = accounts.getJSONObject(i).optString("id")
            if (accountId.isBlank()) continue
            for (login in PasswordVault.list(context, accountId)) {
                logins.put(JSONObject()
                    .put("account_id", login.accountId)
                    .put("origin", login.origin)
                    .put("form_action_origin", login.formActionOrigin ?: JSONObject.NULL)
                    .put("http_realm", login.httpRealm ?: JSONObject.NULL)
                    .put("username", login.username)
                    .put("password", login.password)
                    .put("guid", login.guid))
            }
        }
        root.put("passwords", logins)
        val encrypted = encrypt(root.toString().toByteArray(Charsets.UTF_8), password)
        require(encrypted.size <= MAX_BACKUP_BYTES) { "备份数据超过 64 MB，无法安全导出" }
        return encrypted
    }

    fun restore(
        context: android.content.Context,
        encrypted: ByteArray,
        password: CharArray,
        currentTrackingPermissions: List<org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission>
    ) {
        val root = JSONObject(String(decrypt(encrypted, password), Charsets.UTF_8))
        require(root.optString("format") == FORMAT) { "这不是知文浏览器备份文件" }
        require(root.optInt("version") in 1..VERSION) { "暂不支持此备份版本" }
        val prefs = root.getJSONObject("preferences")
        val replacements = LinkedHashMap<String, Map<String, Any>>()
        for (name in preferenceFiles) {
            require(prefs.has(name) && !prefs.isNull(name)) { "备份缺少设置数据：$name" }
            val values = prefs.getJSONObject(name)
            val map = LinkedHashMap<String, Any>()
            val keys = values.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val item = values.getJSONObject(key)
                val value: Any = when (item.getString("type")) {
                    "string" -> item.getString("value")
                    "boolean" -> item.getBoolean("value")
                    "int" -> item.getInt("value")
                    "long" -> item.getLong("value")
                    "float" -> item.getDouble("value").toFloat().also { require(it.isFinite()) }
                    "string_set" -> {
                        val array = item.getJSONArray("value")
                        val set = LinkedHashSet<String>()
                        for (i in 0 until array.length()) set.add(array.getString(i))
                        set
                    }
                    else -> error("备份包含不支持的设置类型：$name/$key")
                }
                map[key] = value
            }
            // 兼容旧版备份：恢复时同样丢弃待清理标记。
            if (name == "envs") {
                map.remove("pending_clear")
                map.remove("pending_wipe")
            }
            // 备份里没有历史记录 = 恢复后历史为空（下次打开历史时按这份覆盖数据库）
            if (name == "history" && "list" !in map) map["list"] = "[]"
            replacements[name] = map
        }

        val accountText = replacements["envs"]?.get("list") as? String
            ?: error("备份缺少浏览器账号列表")
        val accountArray = JSONArray(accountText)
        val accountIds = LinkedHashSet<String>()
        for (i in 0 until accountArray.length()) {
            val account = accountArray.getJSONObject(i)
            val id = account.getString("id")
            require(id.isNotBlank() && accountIds.add(id)) { "备份中的账号标识为空或重复" }
            require(account.getString("name").isNotBlank()) { "备份中存在无名称的账号" }
        }

        val logins = ArrayList<SavedLogin>()
        val array = root.getJSONArray("passwords")
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            logins.add(SavedLogin(
                id = "",
                accountId = item.getString("account_id"),
                origin = item.getString("origin"),
                formActionOrigin = item.optString("form_action_origin").takeUnless { it.isEmpty() || it == "null" },
                httpRealm = item.optString("http_realm").takeUnless { it.isEmpty() || it == "null" },
                username = item.getString("username"),
                password = item.getString("password"),
                guid = item.optString("guid")
            ))
        }
        PasswordVault.validateForRestore(logins, accountIds)

        // ContentPermission 自带 Gecko 的站点主体信息；只接受普通浏览模式下、
        // 当前备份账号环境内的“允许跟踪”例外，不能从任意 URL 自行构造权限。
        val trackingExceptions = ArrayList<org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission>()
        val savedTrackingExceptions = root.optJSONArray("tracking_exceptions") ?: JSONArray()
        val seenTrackingExceptions = HashSet<String>()
        for (i in 0 until savedTrackingExceptions.length()) {
            val json = savedTrackingExceptions.getJSONObject(i)
            val permission = org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.fromJson(json)
                ?: error("备份中的网站防护例外无效")
            val uri = android.net.Uri.parse(permission.uri)
            require(
                permission.permission == org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_TRACKING &&
                    permission.value == org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW &&
                    !permission.privateMode &&
                    (permission.contextId == null || permission.contextId in accountIds) &&
                    (uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrBlank()
            ) { "备份包含无效或不属于当前账号的网站防护例外" }
            require(seenTrackingExceptions.add(json.toString())) { "备份中的网站防护例外重复" }
            trackingExceptions.add(permission)
        }

        // 先完整保存当前状态。SharedPreferences 与 SQLite 没有共同事务，
        // 因此任何一步失败都显式恢复全部原数据。
        require(PasswordVault.unreadableCount(context) == 0) { "当前密码库存在无法解密的记录，无法安全执行覆盖恢复" }
        val oldPreferences = LinkedHashMap<String, Map<String, Any>>()
        for (name in preferenceFiles) {
            val old = context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE).all
            val copy = LinkedHashMap<String, Any>()
            for ((key, value) in old) {
                when (value) {
                    is String, is Boolean, is Int, is Long, is Float -> copy[key] = value
                    is Set<*> -> {
                        require(value.all { it is String }) { "当前设置包含无法备份的类型：$name/$key" }
                        copy[key] = LinkedHashSet(value.filterIsInstance<String>())
                    }
                    else -> error("当前设置包含无法备份的类型：$name/$key")
                }
            }
            // 回滚用：当前历史在数据库里，记成同样的 history/list
            if (name == "history") copy["list"] = History.exportJson(context)
            oldPreferences[name] = copy
        }
        val oldLogins = PasswordVault.listAll(context)

        // 覆盖数据之前就作废同步状态（中途进程被杀也不会把缺少的条目当成删除同步出去）
        ListSync.State(context).clearMeta()

        var step = "写入设置"
        try {
            for ((name, values) in replacements) {
                step = "写入设置 $name"
                writePreferences(context, name, values)
            }
            step = "写入密码库"
            PasswordVault.replaceAll(context, logins)
            step = "写入网站防护例外"
            replaceTrackingPermissions(context, currentTrackingPermissions, trackingExceptions)
        } catch (failure: Throwable) {
            var rollbackFailure: Throwable? = null
            val rollbackErrors = ArrayList<String>()
            for ((name, values) in oldPreferences) {
                try {
                    writePreferences(context, name, values)
                } catch (e: Throwable) {
                    rollbackErrors.add("设置 $name：${describe(e)}")
                    if (rollbackFailure == null) rollbackFailure = e else rollbackFailure.addSuppressed(e)
                }
            }
            try {
                PasswordVault.replaceAll(context, oldLogins)
            } catch (e: Throwable) {
                rollbackErrors.add("密码库：${describe(e)}")
                if (rollbackFailure == null) rollbackFailure = e else rollbackFailure.addSuppressed(e)
            }
            try {
                replaceTrackingPermissions(
                    context,
                    currentTrackingPermissions + trackingExceptions,
                    currentTrackingPermissions.filter {
                        it.permission == org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_TRACKING &&
                            !it.privateMode && it.value != org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
                    }
                )
            } catch (e: Throwable) {
                rollbackErrors.add("网站防护例外：${describe(e)}")
                if (rollbackFailure == null) rollbackFailure = e else rollbackFailure.addSuppressed(e)
            }
            if (rollbackFailure != null) {
                failure.addSuppressed(rollbackFailure)
                throw IllegalStateException(
                    "原数据回滚未能完整完成，请勿清除应用数据。\n\n出错步骤：$step\n${describe(failure)}\n\n回滚失败：\n" +
                        rollbackErrors.joinToString("\n"),
                    failure
                )
            }
            throw IllegalStateException("原数据已回滚。\n\n出错步骤：$step\n${describe(failure)}", failure)
        }
        // 只在全部写成功后删本机旧快照；失败回滚时它们原样保留
        TabStore.clearSnapshots(context)
    }

    private fun describe(e: Throwable): String =
        e.javaClass.simpleName + "：" + (e.message ?: "无说明").take(300)

    /** 在主线程执行一次并等待结束，异常带回调用线程；只在恢复备份时使用。 */
    private fun runOnMainAndWait(block: () -> Unit) {
        val main = android.os.Looper.getMainLooper()
        if (android.os.Looper.myLooper() == main) return block()
        val done = java.util.concurrent.CountDownLatch(1)
        var failure: Throwable? = null
        android.os.Handler(main).post {
            try {
                block()
            } catch (e: Throwable) {
                failure = e
            } finally {
                done.countDown()
            }
        }
        done.await()
        failure?.let { throw it }
    }

    private fun replaceTrackingPermissions(
        context: android.content.Context,
        existing: List<org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission>,
        desired: List<org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission>
    ) = runOnMainAndWait {
        // Gecko 的 storageController 只能在主线程访问；恢复在后台线程执行，这里切过去并等它做完
        val controller = Gecko.runtime(context.applicationContext).storageController
        val trackingType = org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_TRACKING
        val prompt = org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
        val allow = org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
        // 先清除目标设备已有的跟踪例外，再写入备份中的例外，保证恢复是替换而非合并。
        existing.filter { it.permission == trackingType && !it.privateMode && it.value != prompt }
            .forEach { controller.setPermission(it, prompt) }
        desired.forEach { controller.setPermission(it, allow) }
    }

    private fun writePreferences(
        context: android.content.Context,
        name: String,
        values: Map<String, Any>
    ) {
        val editor = context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE).edit().clear()
        for ((key, value) in values) {
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                else -> error("不支持的设置类型：$name/$key")
            }
        }
        check(editor.commit()) { "恢复设置失败：$name" }
    }

    private fun encrypt(plain: ByteArray, password: CharArray): ByteArray {
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, derive(password, salt), GCMParameterSpec(128, nonce))
        val ciphertext = cipher.doFinal(plain)
        return JSONObject().put("format", FORMAT).put("kdf", "PBKDF2-HMAC-SHA256")
            .put("iterations", ITERATIONS)
            .put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .put("nonce", Base64.encodeToString(nonce, Base64.NO_WRAP))
            .put("ciphertext", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .toString().toByteArray(Charsets.UTF_8)
    }

    private fun decrypt(data: ByteArray, password: CharArray): ByteArray {
        val envelope = JSONObject(String(data, Charsets.UTF_8))
        require(envelope.optString("format") == FORMAT && envelope.optString("kdf") == "PBKDF2-HMAC-SHA256") {
            "备份文件格式无效"
        }
        val iterations = envelope.getInt("iterations")
        require(iterations in 100_000..1_000_000) { "备份加密参数无效" }
        val salt = Base64.decode(envelope.getString("salt"), Base64.NO_WRAP)
        val nonce = Base64.decode(envelope.getString("nonce"), Base64.NO_WRAP)
        val ciphertext = Base64.decode(envelope.getString("ciphertext"), Base64.NO_WRAP)
        require(salt.size == 16 && nonce.size == 12 && ciphertext.size >= 16) { "备份文件已损坏" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, derive(password, salt, iterations), GCMParameterSpec(128, nonce))
        return cipher.doFinal(ciphertext)
    }

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int = ITERATIONS): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}

/** 通过系统文件选择器导出 / 导入加密备份及独立恢复密钥。 */
class BackupActivity : Activity() {
    private data class PendingState(
        val password: CharArray?,
        val recoveryKey: ByteArray?,
        val backup: ByteArray?,
        val legacy: Boolean,
        val cloud: Boolean
    )

    private var pendingPassword: CharArray? = null
    private var pendingRecoveryKey: ByteArray? = null
    private var pendingBackup: ByteArray? = null
    private var legacyRestore = false
    private var cloudUpload = false
    private var cloudNote: String? = null
    private var processingDialog: AlertDialog? = null
    private var pendingRestoreBackup: ByteArray? = null
    private var pendingRestorePassword: CharArray? = null
    private var restoreAfterSafetyBackup = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        (lastNonConfigurationInstance as? PendingState)?.let {
            pendingPassword = it.password
            pendingRecoveryKey = it.recoveryKey
            pendingBackup = it.backup
            legacyRestore = it.legacy
            cloudUpload = it.cloud
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.rgb(245, 247, 250))
        }
        Ui.applyInsets(page)
        page.addView(TextView(this).apply {
            text = "‹    备份与恢复"; textSize = 20f
            setTextColor(android.graphics.Color.rgb(35, 45, 58))
            setTypeface(null, android.graphics.Typeface.BOLD)
            setBackgroundColor(android.graphics.Color.WHITE)
            setPadding(Ui.dp(context, 18), Ui.dp(context, 14), Ui.dp(context, 18), Ui.dp(context, 14))
            setOnClickListener { finish() }
        })
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 16), Ui.dp(context, 24))
        }
        root.addView(groupTitle("本地文件"))
        root.addView(card(
            action("创建加密备份", "分别保存备份文件和恢复密钥") { startAutomaticExport() },
            action("从备份恢复", "依次选择备份文件和恢复密钥") {
                legacyRestore = false
                cloudNote = null
                openDocumentPicker(REQUEST_OPEN_BACKUP)
            },
            action("恢复旧版密码备份", "用于手动设过密码的旧备份") {
                legacyRestore = true
                askLegacyPassword()
            }
        ))
        root.addView(groupTitle("坚果云"))
        root.addView(card(
            action("上传备份到坚果云", "备份和密钥一起上传") { withCloudConfig { startAutomaticExport(true) } },
            action("从坚果云恢复", "恢复最近一次上传的备份") { withCloudConfig { startCloudRestore() } },
            action("坚果云设置", "地址、账号和应用密码") { showCloudSettings() }
        ))
        root.addView(groupTitle("说明"))
        root.addView(card(
            info("备份包含", "账号、设置、快捷方式、书签、历史记录、网站防护例外、保存的网站账号和密码。"),
            info("备份不包含", "Cookie、网站登录状态、缓存、下载文件、扩展本体。恢复后可能需要重新登录网站。"),
            info("安全提示", "恢复密钥丢失就无法恢复。同时拿到备份和密钥的人可以解密；上传坚果云时两者在同一账号里。")
        ))
        // 内容铺满整个屏幕宽度
        val scroll = android.widget.ScrollView(this)
        scroll.addView(root, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        page.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(page)
        Ui.lightSystemBarIcons(window)
    }

    override fun onRetainNonConfigurationInstance(): Any =
        PendingState(pendingPassword, pendingRecoveryKey, pendingBackup, legacyRestore, cloudUpload)

    private fun readLimited(uri: android.net.Uri, limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= limit) { "所选文件超过允许大小限制" }
                output.write(buffer, 0, count)
            }
        } ?: error("无法打开所选文件")
        return output.toByteArray()
    }

    private fun startAutomaticExport(toCloud: Boolean = false) {
        if (processingDialog != null) return
        showProcessing("正在读取浏览器数据并创建加密备份…")
        Gecko.runtime(applicationContext).storageController.getAllPermissions().accept({ permissions ->
            Thread {
                var generatedPassword: CharArray? = null
                val result = runCatching {
                    val password = LocalBackup.generatePassword().also { generatedPassword = it }
                    val key = LocalBackup.createRecoveryKey(password)
                    val backup = LocalBackup.export(applicationContext, password, permissions.orEmpty())
                    Triple(password, key, backup)
                }
                runOnUiThread {
                    dismissProcessing()
                    if (isFinishing || isDestroyed) {
                        generatedPassword?.fill('\u0000')
                        return@runOnUiThread
                    }
                    result.onSuccess { (password, key, backup) ->
                        pendingPassword = password
                        pendingRecoveryKey = key
                        pendingBackup = backup
                        cloudUpload = toCloud
                        if (toCloud) uploadToCloud()
                        else openCreatePicker(REQUEST_SAVE_KEY, "zhi-wen-recovery-" +
                            java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".zwkey")
                    }.onFailure { error ->
                        generatedPassword?.fill('\u0000')
                        clearPending()
                        Toast.makeText(this, "创建备份失败：" + (error.message ?: "未知错误"), Toast.LENGTH_LONG).show()
                        if (restoreAfterSafetyBackup) {
                            restoreAfterSafetyBackup = false
                            clearRestorePending()
                        }
                    }
                }
            }.start()
        }, { error ->
            dismissProcessing()
            Toast.makeText(this, "读取网站防护例外失败，未创建备份：" + (error?.message ?: "未知错误"), Toast.LENGTH_LONG).show()
            if (restoreAfterSafetyBackup) {
                restoreAfterSafetyBackup = false
                clearRestorePending()
            }
        })
    }

    private fun askLegacyPassword() {
        val field = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "旧版备份密码"
        }
        AlertDialog.Builder(this).setTitle("恢复旧版密码备份").setView(field)
            .setPositiveButton("选择备份") { _, _ ->
                val password = field.text.toString().toCharArray()
                if (password.isEmpty()) {
                    Toast.makeText(this, "请输入备份密码", Toast.LENGTH_LONG).show()
                } else {
                    pendingPassword = password
                    openDocumentPicker(REQUEST_OPEN_BACKUP)
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun openCreatePicker(request: Int, filename: String) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, filename)
        }
        startActivityForResult(intent, request)
    }

    private fun openDocumentPicker(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // 部分文件管理器不会为自定义扩展名分配 octet-stream。
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/octet-stream", "application/json", "application/x-zwbackup"
            ))
        }
        startActivityForResult(intent, request)
    }

    @Deprecated("Uses the system document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            if (requestCode == REQUEST_SAVE_BACKUP && pendingRecoveryKey == null) {
                Toast.makeText(this, "备份文件未保存完成；已保存的恢复密钥不能单独恢复，请重新创建备份。", Toast.LENGTH_LONG).show()
            }
            if (requestCode == REQUEST_SAVE_KEY || requestCode == REQUEST_SAVE_BACKUP ||
                requestCode == REQUEST_OPEN_BACKUP || requestCode == REQUEST_OPEN_KEY) clearPending()
            if (restoreAfterSafetyBackup) {
                restoreAfterSafetyBackup = false
                clearRestorePending()
                Toast.makeText(this, "当前备份未完成，未执行恢复。", Toast.LENGTH_LONG).show()
            }
            return
        }
        val uri = data?.data ?: run {
            clearPending()
            if (restoreAfterSafetyBackup) {
                restoreAfterSafetyBackup = false
                clearRestorePending()
            }
            return
        }
        try {
            when (requestCode) {
                REQUEST_SAVE_KEY -> {
                    val key = pendingRecoveryKey ?: error("恢复密钥不存在")
                    fileIo("正在保存恢复密钥…", { contentResolver.openOutputStream(uri, "w")!!.use { it.write(key) } }) {
                        pendingRecoveryKey = null
                        if (cloudUpload) uploadToCloud()
                        else openCreatePicker(REQUEST_SAVE_BACKUP, "zhi-wen-backup-" +
                            java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".zwbackup")
                    }
                }
                REQUEST_SAVE_BACKUP -> {
                    val bytes = pendingBackup ?: error("备份数据不存在")
                    fileIo("正在保存备份文件…", { contentResolver.openOutputStream(uri, "w")!!.use { it.write(bytes) } }) {
                        clearPending()
                        Toast.makeText(this, "加密备份和恢复密钥已分别保存", Toast.LENGTH_LONG).show()
                        if (restoreAfterSafetyBackup) {
                            restoreAfterSafetyBackup = false
                            val restoreBytes = pendingRestoreBackup
                            val restorePassword = pendingRestorePassword
                            pendingRestoreBackup = null
                            pendingRestorePassword = null
                            if (restoreBytes != null && restorePassword != null) confirmRestore(restoreBytes, restorePassword)
                            else clearRestorePending()
                        }
                    }
                }
                REQUEST_OPEN_BACKUP -> {
                    fileIo("正在读取备份文件…", { readLimited(uri, LocalBackup.MAX_BACKUP_BYTES) }) { bytes ->
                        if (legacyRestore) {
                            val password = pendingPassword ?: error("未提供旧版备份密码")
                            confirmRestore(bytes, password)
                        } else {
                            pendingBackup = bytes
                            openDocumentPicker(REQUEST_OPEN_KEY)
                        }
                    }
                }
                REQUEST_OPEN_KEY -> {
                    val backup = pendingBackup ?: error("备份文件不存在")
                    fileIo("正在读取恢复密钥…", { readLimited(uri, LocalBackup.MAX_RECOVERY_KEY_BYTES) }) { data ->
                        confirmRestore(backup, LocalBackup.readRecoveryKey(data))
                    }
                }
            }
        } catch (e: Exception) {
            fileFailed(e)
        }
    }

    private fun fileFailed(e: Throwable) {
        clearPending()
        if (restoreAfterSafetyBackup) {
            restoreAfterSafetyBackup = false
            clearRestorePending()
        }
        Toast.makeText(this, "操作失败：" + (e.message ?: "请检查文件"), Toast.LENGTH_LONG).show()
    }

    /** 读写用户选的文件放到一次性后台线程（文件可能很大，或在网盘目录里）；完成后回主线程继续。 */
    private fun <T> fileIo(message: String, work: () -> T, done: (T) -> Unit) {
        showProcessing(message)
        Thread {
            val result = runCatching(work)
            runOnUiThread {
                dismissProcessing()
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.mapCatching(done).onFailure { fileFailed(it) }
            }
        }.start()
    }

    override fun onDestroy() {
        dismissProcessing()
        super.onDestroy()
    }

    private fun confirmRestore(bytes: ByteArray, password: CharArray) {
        AlertDialog.Builder(this).setTitle("确认恢复")
            .setMessage((cloudNote?.let { "云端备份时间：$it\n\n" } ?: "") + "恢复会替换本机当前的账号、设置、书签、历史记录、密码库和网站跟踪防护例外，并立即应用跟踪防护与 HTTPS-only 策略。可以先创建当前数据的加密备份；备份完成后会返回此确认步骤。")
            .setPositiveButton("替换并恢复") { _, _ -> restoreInBackground(bytes, password) }
            .setNeutralButton("先备份当前数据") { _, _ ->
                pendingRestoreBackup = bytes
                pendingRestorePassword = password
                restoreAfterSafetyBackup = true
                startAutomaticExport()
            }
            .setNegativeButton("取消") { _, _ ->
                cloudNote = null
                password.fill('\u0000')
                clearPending()
                if (pendingRestorePassword === password) clearRestorePending()
            }.show()
    }

    private fun restoreInBackground(bytes: ByteArray, password: CharArray) {
        if (processingDialog != null) return
        cloudNote = null
        showProcessing("正在校验备份并恢复数据…")
        Gecko.runtime(applicationContext).storageController.getAllPermissions().accept({ currentPermissions ->
            Thread {
                val result = runCatching {
                    LocalBackup.restore(applicationContext, bytes, password, currentPermissions.orEmpty())
                }
                runOnUiThread {
                    dismissProcessing()
                    if (isFinishing || isDestroyed) {
                        password.fill('\u0000')
                        return@runOnUiThread
                    }
                    result.onSuccess {
                        // SharedPreferences 已替换；把正在运行的 GeckoRuntime 同步到恢复后的策略。
                        Gecko.applyTrackingProtection(applicationContext)
                        Gecko.applyHttpsOnly(applicationContext)
                        Gecko.applyHttp3(applicationContext)
                        Gecko.applyIpv6(applicationContext)
                        Gecko.applyHttpsRr(applicationContext)
                        Gecko.applyCloseOnBackground(applicationContext)
                        Gecko.applyIsolationStrategy(applicationContext)
                        Gecko.applyDoh(applicationContext)
                        Gecko.applyStripTrackingParams(applicationContext)
                        Gecko.applyGlobalPrivacyControl(applicationContext)
                        Gecko.applyWebRtcLimit(applicationContext)
                        Gecko.applyRemoteFonts(applicationContext)
                        Gecko.applyPrefetch(applicationContext)
                        Gecko.applyCspReports(applicationContext)
                        Gecko.applyAutoplay(applicationContext)
                        Gecko.applyBounceProtection(applicationContext)
                        Gecko.applyLocalAccessProtection(applicationContext)
                        BrowserActivity.markRestoreApplied()
                        Toast.makeText(this, "恢复完成，防护设置和网站例外已应用，浏览器数据已重新载入", Toast.LENGTH_LONG).show()
                    }.onFailure { error ->
                        // 用对话框显示：Toast 会截断，也没法停留着截图
                        AlertDialog.Builder(this).setTitle("恢复失败")
                            .setMessage(error.message ?: "备份文件无效或恢复密钥不匹配")
                            .setPositiveButton("关闭", null).show()
                    }
                    password.fill('\u0000')
                    clearPending()
                    if (pendingRestorePassword === password) clearRestorePending()
                }
            }.start()
        }, { error ->
            dismissProcessing()
            password.fill('\u0000')
            Toast.makeText(this, "读取当前网站防护例外失败，未执行恢复：" + (error?.message ?: "未知错误"), Toast.LENGTH_LONG).show()
            clearPending()
            if (pendingRestorePassword === password) clearRestorePending()
        })
    }

    private fun showProcessing(message: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 22), Ui.dp(context, 18), Ui.dp(context, 22), Ui.dp(context, 18))
            addView(ProgressBar(context), LinearLayout.LayoutParams(Ui.dp(context, 28), Ui.dp(context, 28)))
            addView(TextView(context).apply {
                text = message
                textSize = 14f
                setTextColor(android.graphics.Color.rgb(55, 65, 78))
                setPadding(Ui.dp(context, 14), 0, 0, 0)
            })
        }
        processingDialog = AlertDialog.Builder(this).setView(row).setCancelable(false).create().also { it.show() }
    }

    private fun dismissProcessing() {
        processingDialog?.dismiss()
        processingDialog = null
    }

    private fun clearRestorePending() {
        pendingRestorePassword?.fill('\u0000')
        pendingRestorePassword = null
        pendingRestoreBackup?.fill(0)
        pendingRestoreBackup = null
    }

    private fun clearPending() {
        pendingPassword?.fill('\u0000')
        pendingPassword = null
        pendingRecoveryKey?.fill(0)
        pendingRecoveryKey = null
        pendingBackup?.fill(0)
        pendingBackup = null
        cloudUpload = false
    }

    // ---------- 坚果云：都由按钮点击触发，网络请求在一次性后台线程里做，失败只提示、不重试 ----------

    private fun withCloudConfig(run: () -> Unit) {
        if (CloudSync.load(this) == null) showCloudSettings(run) else run()
    }

    private fun showCloudSettings(then: (() -> Unit)? = null) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0)
        }
        val url = EditText(this).apply {
            setText(CloudSync.savedUrl(context)); hint = "坚果云 WebDAV 地址"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        val user = EditText(this).apply {
            setText(CloudSync.savedUser(context)); hint = "坚果云账号（注册邮箱）"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setSingleLine()
        }
        val pass = EditText(this).apply {
            hint = if (CloudSync.hasPass(context)) "应用密码（已保存，留空则不修改）" else "坚果云应用密码（不是登录密码）"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        form.addView(url)
        form.addView(user)
        form.addView(pass)
        AlertDialog.Builder(this).setTitle("坚果云设置").setView(form)
            .setPositiveButton("保存") { _, _ ->
                try {
                    CloudSync.save(this, url.text.toString(), user.text.toString(), pass.text.toString().takeIf { it.isNotEmpty() })
                    Toast.makeText(this, "已保存坚果云设置", Toast.LENGTH_SHORT).show()
                    then?.invoke()
                } catch (e: IllegalArgumentException) {
                    Toast.makeText(this, e.message ?: "设置无效", Toast.LENGTH_LONG).show()
                }
            }.setNegativeButton("取消", null).show()
    }

    /** 将加密备份与对应恢复密钥作为同一版本上传；云端清单最后更新，避免新旧密钥错配。 */
    private fun uploadToCloud() {
        val bytes = pendingBackup
        val key = pendingRecoveryKey
        val config = CloudSync.load(this)
        if (bytes == null || key == null || config == null) {
            clearPending()
            Toast.makeText(this, "无法上传：备份数据、恢复密钥或坚果云设置不存在", Toast.LENGTH_LONG).show()
            return
        }
        showProcessing("正在上传加密备份到坚果云…")
        Thread {
            val result = runCatching { CloudSync.upload(config, bytes, key) }
            runOnUiThread {
                dismissProcessing()
                clearPending()
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess {
                    Toast.makeText(this, "坚果云备份已上传，可直接从坚果云恢复", Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    Toast.makeText(this, error.message ?: "上传失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** 备份与对应恢复密钥均从坚果云直接读入内存，不写入本地文件、不打开系统选择器。 */
    private fun startCloudRestore() {
        if (processingDialog != null) return
        val config = CloudSync.load(this) ?: run { showCloudSettings(); return }
        legacyRestore = false
        showProcessing("正在从坚果云读取备份…")
        Thread {
            val result = runCatching { CloudSync.download(config, LocalBackup.MAX_BACKUP_BYTES, LocalBackup.MAX_RECOVERY_KEY_BYTES) }
            runOnUiThread {
                dismissProcessing()
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { downloaded ->
                    try {
                        val password = LocalBackup.readRecoveryKey(downloaded.recoveryKey)
                        pendingBackup = downloaded.bytes
                        cloudNote = downloaded.modified
                        confirmRestore(downloaded.bytes, password)
                    } catch (error: Exception) {
                        downloaded.bytes.fill(0)
                        downloaded.recoveryKey.fill(0)
                        Toast.makeText(this, "云端恢复密钥无效：" + (error.message ?: "文件格式错误"), Toast.LENGTH_LONG).show()
                    } finally {
                        downloaded.recoveryKey.fill(0)
                    }
                }.onFailure { error ->
                    Toast.makeText(this, error.message ?: "下载失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun groupTitle(title: String) = TextView(this).apply {
        text = title; textSize = 14f
        setTextColor(android.graphics.Color.rgb(35, 105, 190))
        setTypeface(null, android.graphics.Typeface.BOLD)
        setPadding(Ui.dp(context, 4), Ui.dp(context, 20), 0, Ui.dp(context, 8))
    }

    /** 白色圆角卡片，行之间一条分隔线。 */
    private fun card(vararg rows: android.view.View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = Ui.dp(this@BackupActivity, 14).toFloat()
            setColor(android.graphics.Color.WHITE)
        }
        clipToOutline = true
        rows.forEachIndexed { index, row ->
            if (index > 0) addView(android.view.View(context).apply {
                setBackgroundColor(android.graphics.Color.rgb(235, 238, 242))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 1)).apply {
                leftMargin = Ui.dp(this@BackupActivity, 16)
                rightMargin = Ui.dp(this@BackupActivity, 16)
            })
            addView(row)
        }
    }

    private fun info(title: String, body: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
        addView(TextView(context).apply {
            text = title; textSize = 14f; setTextColor(android.graphics.Color.rgb(35, 45, 58))
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        addView(TextView(context).apply {
            text = body; textSize = 12f; setTextColor(android.graphics.Color.rgb(125, 135, 148))
            setPadding(0, Ui.dp(context, 4), 0, 0)
        })
    }

    private fun action(label: String, hint: String, run: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
        addView(info(label, hint).apply { setPadding(0, 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(context).apply {
            text = "›"; textSize = 20f; setTextColor(android.graphics.Color.rgb(150, 160, 172))
        })
        val out = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
        if (out.resourceId != 0) background = getDrawable(out.resourceId)
        isClickable = true
        isFocusable = true
        setOnClickListener { run() }
    }

    companion object {
        private const val REQUEST_SAVE_BACKUP = 701
        private const val REQUEST_OPEN_BACKUP = 702
        private const val REQUEST_SAVE_KEY = 703
        private const val REQUEST_OPEN_KEY = 704
    }
}
