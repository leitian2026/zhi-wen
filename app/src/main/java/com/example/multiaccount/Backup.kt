package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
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

/** 可迁移的本地备份：白名单 SharedPreferences + 账号密码库；不包含 Cookie / 网站缓存。 */
object LocalBackup {
    private const val FORMAT = "zhi-wen-local-backup"
    private const val VERSION = 1
    private const val ITERATIONS = 240_000
    private val preferenceFiles = listOf("envs", "tabs", "bookmarks", "history", "shortcuts", "browser_settings")

    fun export(context: android.content.Context, password: CharArray): ByteArray {
        require(password.size >= 10) { "备份密码至少需要 10 个字符" }
        val root = JSONObject().put("format", FORMAT).put("version", VERSION)
            .put("created_at", System.currentTimeMillis())
        val prefs = JSONObject()
        for (name in preferenceFiles) {
            val source = context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE).all
            val values = JSONObject()
            for ((key, value) in source) {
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
            prefs.put(name, values)
        }
        root.put("preferences", prefs)

        val accountsText = context.getSharedPreferences("envs", android.content.Context.MODE_PRIVATE)
            .getString("list", "[]") ?: "[]"
        val accounts = JSONArray(accountsText)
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
        return encrypt(root.toString().toByteArray(Charsets.UTF_8), password)
    }

    fun restore(context: android.content.Context, encrypted: ByteArray, password: CharArray) {
        val root = JSONObject(String(decrypt(encrypted, password), Charsets.UTF_8))
        require(root.optString("format") == FORMAT) { "这不是知文浏览器备份文件" }
        require(root.optInt("version") == VERSION) { "暂不支持此备份版本" }
        val prefs = root.getJSONObject("preferences")
        val replacements = LinkedHashMap<String, Map<String, Any>>()
        for (name in preferenceFiles) {
            val values = prefs.optJSONObject(name) ?: JSONObject()
            val map = LinkedHashMap<String, Any>()
            val keys = values.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val item = values.getJSONObject(key)
                when (item.optString("type")) {
                    "string" -> map[key] = item.getString("value")
                    "boolean" -> map[key] = item.getBoolean("value")
                    "int" -> map[key] = item.getInt("value")
                    "long" -> map[key] = item.getLong("value")
                    "float" -> map[key] = item.getDouble("value").toFloat()
                    "string_set" -> {
                        val array = item.getJSONArray("value")
                        val set = LinkedHashSet<String>()
                        for (i in 0 until array.length()) set.add(array.getString(i))
                        map[key] = set
                    }
                }
            }
            replacements[name] = map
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

        // 先完成格式和密码校验，再写入；偏好设置按文件整体替换，避免旧数据混入。
        for ((name, values) in replacements) {
            val editor = context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE).edit().clear()
            for ((key, value) in values) {
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            check(editor.commit()) { "恢复设置失败：$name" }
        }
        PasswordVault.replaceAll(context, logins)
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

/** 通过系统文件选择器导出 / 导入单个加密备份文件。 */
class BackupActivity : Activity() {
    private var pendingPassword: CharArray? = null
    private var restoring = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 16), Ui.dp(context, 20), Ui.dp(context, 24))
            setBackgroundColor(android.graphics.Color.rgb(245, 247, 250))
        }
        Ui.applyInsets(root)
        root.addView(TextView(this).apply {
            text = "‹    本地备份与恢复"; textSize = 20f
            setTextColor(android.graphics.Color.rgb(35, 45, 58))
            setPadding(0, Ui.dp(context, 8), 0, Ui.dp(context, 20))
            setOnClickListener { finish() }
        })
        root.addView(info("备份内容", "浏览器账号、设置、快捷方式、书签、文件夹、历史记录，以及各账号保存的网站账号和密码。"))
        root.addView(info("安全加密", "备份文件使用独立备份密码进行 AES-GCM 加密。请妥善保管密码；忘记密码无法恢复。建议使用至少 12 位的强密码。"))
        root.addView(info("不包含", "Cookie、网站登录状态、网站缓存、下载文件和已安装扩展本体。恢复后可能需要重新登录网站。"))
        root.addView(action("创建加密备份") { askPassword(false) })
        root.addView(action("从备份恢复") { askPassword(true) })
        setContentView(root)
        Ui.lightSystemBarIcons(window)
    }

    private fun askPassword(restore: Boolean) {
        restoring = restore
        val field = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "备份密码（至少 10 个字符）"
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0)
            addView(field)
        }
        AlertDialog.Builder(this).setTitle(if (restore) "输入备份密码" else "设置备份密码")
            .setView(box).setPositiveButton("继续") { _, _ ->
                val chars = field.text.toString().toCharArray()
                if (chars.size < 10) {
                    Toast.makeText(this, "密码至少需要 10 个字符", Toast.LENGTH_LONG).show()
                } else if (restore) {
                    pendingPassword = chars
                    openPicker()
                } else confirmExportPassword(chars)
            }.setNegativeButton("取消", null).show()
    }

    private fun confirmExportPassword(first: CharArray) {
        val field = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "再次输入备份密码"
        }
        AlertDialog.Builder(this).setTitle("确认备份密码").setView(field)
            .setPositiveButton("创建") { _, _ ->
                val second = field.text.toString().toCharArray()
                if (!first.contentEquals(second)) {
                    first.fill('\u0000')
                    Toast.makeText(this, "两次输入的密码不一致", Toast.LENGTH_LONG).show()
                } else {
                    first.fill('\u0000')
                    pendingPassword = second
                    openPicker()
                }
            }.setNegativeButton("取消") { _, _ -> first.fill('\u0000') }.show()
    }

    private fun openPicker() {
        val intent = if (restoring) {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/octet-stream"
            }
        } else {
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/octet-stream"
                putExtra(Intent.EXTRA_TITLE, "zhi-wen-backup-" +
                    java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".zwbackup")
            }
        }
        startActivityForResult(intent, if (restoring) REQUEST_OPEN else REQUEST_SAVE)
    }

    @Deprecated("Uses the system document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            pendingPassword?.fill('\u0000'); pendingPassword = null
            return
        }
        val uri = data?.data ?: return
        val password = pendingPassword ?: return
        pendingPassword = null
        try {
            if (requestCode == REQUEST_SAVE) {
                val bytes = LocalBackup.export(this, password)
                contentResolver.openOutputStream(uri, "w")!!.use { it.write(bytes) }
                password.fill('\u0000')
                Toast.makeText(this, "加密备份已保存", Toast.LENGTH_LONG).show()
            } else if (requestCode == REQUEST_OPEN) {
                val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                AlertDialog.Builder(this).setTitle("确认恢复")
                    .setMessage("恢复会替换本机当前的账号、设置、书签、历史记录和密码库。建议先为当前数据创建备份。")
                    .setPositiveButton("替换并恢复") { _, _ ->
                        try {
                            LocalBackup.restore(this, bytes, password)
                            Toast.makeText(this, "恢复完成，请重新打开浏览器", Toast.LENGTH_LONG).show()
                        } catch (e: Exception) {
                            Toast.makeText(this, "恢复失败：" + (e.message ?: "备份文件无效"), Toast.LENGTH_LONG).show()
                        } finally { password.fill('\u0000') }
                    }.setNegativeButton("取消") { _, _ -> password.fill('\u0000') }.show()
            } else password.fill('\u0000')
        } catch (e: Exception) {
            password.fill('\u0000')
            Toast.makeText(this, "操作失败：" + (e.message ?: "请检查文件和密码"), Toast.LENGTH_LONG).show()
        }
    }

    private fun info(title: String, body: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
        setBackgroundColor(android.graphics.Color.WHITE)
        addView(TextView(context).apply {
            text = title; textSize = 15f; setTextColor(android.graphics.Color.rgb(35, 45, 58))
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        addView(TextView(context).apply {
            text = body; textSize = 13f; setTextColor(android.graphics.Color.rgb(115, 125, 138))
            setPadding(0, Ui.dp(context, 6), 0, 0)
        })
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = Ui.dp(this@BackupActivity, 10) }
    }

    private fun action(label: String, run: () -> Unit) = TextView(this).apply {
        text = label; textSize = 16f; gravity = Gravity.CENTER
        setTextColor(android.graphics.Color.rgb(35, 105, 190))
        setPadding(Ui.dp(context, 16), Ui.dp(context, 17), Ui.dp(context, 16), Ui.dp(context, 17))
        setBackgroundColor(android.graphics.Color.WHITE)
        isClickable = true; isFocusable = true; setOnClickListener { run() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = Ui.dp(this@BackupActivity, 8) }
    }

    companion object {
        private const val REQUEST_SAVE = 701
        private const val REQUEST_OPEN = 702
    }
}
