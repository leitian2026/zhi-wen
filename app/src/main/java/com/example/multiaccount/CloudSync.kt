package com.example.multiaccount

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.KeyStore
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 坚果云（WebDAV）同步：只上传 / 下载一份已加密的备份文件（.zwbackup），全部由用户点击触发。
 * 没有定时器、轮询、自动重试；失败只提示。网盘地址 / 账号 / 应用密码存在单独的 SharedPreferences
 * （cloud_sync，不在备份白名单里，不会被备份带走），应用密码用 Android Keystore AES-GCM 加密。
 */
object CloudSync {
    const val DEFAULT_URL = "https://dav.jianguoyun.com/dav/"
    private const val PREFS = "cloud_sync"
    private const val DIR = "zhi-wen-browser"
    private const val FILE = "zhi-wen-backup.zwbackup"
    private const val ALIAS = "zhi_wen_cloud_sync_key"

    class Config(val url: String, val user: String, val pass: String)
    class Downloaded(val bytes: ByteArray, val recoveryKey: ByteArray, val modified: String?)

    // 空闲 30 秒的连接自己关（和互传一致），不发心跳；只在点击上传 / 下载时才会用到
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(okhttp3.ConnectionPool(1, 30, TimeUnit.SECONDS))
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    // ---------- 配置 ----------

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun savedUrl(context: Context): String = prefs(context).getString("url", null) ?: DEFAULT_URL
    fun savedUser(context: Context): String = prefs(context).getString("user", null) ?: ""
    fun hasPass(context: Context): Boolean = !prefs(context).getString("pass", null).isNullOrEmpty()

    /** 已配置完整才返回；密码解密失败（比如 Keystore 被重置）按未配置处理，让用户重新填。 */
    fun load(context: Context): Config? {
        val p = prefs(context)
        val url = p.getString("url", null)?.trim().orEmpty()
        val user = p.getString("user", null)?.trim().orEmpty()
        val enc = p.getString("pass", null).orEmpty()
        if (url.isEmpty() || user.isEmpty() || enc.isEmpty()) return null
        val pass = runCatching { decrypt(enc) }.getOrNull() ?: return null
        return Config(url, user, pass)
    }

    /** pass 为 null 表示不修改已保存的密码。参数不合法抛 IllegalArgumentException（消息直接给用户看）。 */
    fun save(context: Context, url: String, user: String, pass: String?) {
        val u = url.trim()
        require(u.startsWith("https://", ignoreCase = true)) { "地址必须以 https:// 开头（账号密码只走加密连接）" }
        require(user.isNotBlank()) { "请填写坚果云账号" }
        require(pass != null || hasPass(context)) { "请填写坚果云应用密码" }
        val edit = prefs(context).edit().putString("url", u).putString("user", user.trim())
        if (pass != null) edit.putString("pass", encrypt(pass))
        edit.apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build()
        )
        return gen.generateKey()
    }

    private fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        require(b.size > 12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b.copyOfRange(0, 12)))
        return String(c.doFinal(b.copyOfRange(12, b.size)), Charsets.UTF_8)
    }

    // ---------- WebDAV（只用 MKCOL / PUT / GET，在后台线程里调用） ----------

    private fun dirUrl(c: Config) = c.url.trim().trimEnd('/') + "/" + DIR
    private fun fileUrl(c: Config) = dirUrl(c) + "/" + FILE

    private fun request(c: Config, url: String): Request.Builder = try {
        Request.Builder().url(url).header("Authorization", Credentials.basic(c.user, c.pass, Charsets.UTF_8))
    } catch (e: IllegalArgumentException) {
        throw IOException("坚果云地址格式不对：$url（应该像 $DEFAULT_URL）", e)
    }

    private fun exec(req: Request): Response = try {
        client.newCall(req).execute()
    } catch (e: IOException) {
        throw IOException("连接坚果云失败：" + (e.message ?: e.javaClass.simpleName), e)
    }

    private fun why(code: Int): String = when (code) {
        401 -> "账号或应用密码不对（坚果云要用“应用密码”，不是登录密码；账号是注册邮箱）"
        403 -> "被坚果云拒绝（可能是本月上传 / 下载流量用完了、请求太频繁被限制，或没有写入权限）"
        404 -> "找不到这个文件或文件夹"
        405 -> "坚果云不允许这个操作"
        409 -> "上级文件夹不存在"
        413 -> "文件太大，超过了单文件上限"
        423 -> "文件被锁定"
        429 -> "请求太频繁，被限速了，请稍后再试"
        507 -> "坚果云空间不足"
        in 500..599 -> "坚果云服务器出错"
        else -> "坚果云返回了意外的状态"
    }

    private fun fail(op: String, r: Response): IOException {
        val body = runCatching { r.body?.string()?.take(2000) }.getOrNull().orEmpty()
        val text = if (body.contains("BlockedTemporarily", ignoreCase = true))
            "请求太频繁，被坚果云临时封了（一般持续几小时），请过几小时再试"
        else why(r.code)
        return IOException("坚果云${op}失败：$text（HTTP ${r.code}）")
    }

    /** 上传一组版本化的备份与恢复密钥，最后写入清单，避免中途失败造成新旧文件错配。 */
    fun upload(c: Config, bytes: ByteArray, recoveryKey: ByteArray) {
        exec(request(c, dirUrl(c)).method("MKCOL", null).build()).use { r ->
            if (r.code !in setOf(200, 201, 204, 301, 302, 405)) throw fail("创建文件夹", r)
        }
        val version = java.util.UUID.randomUUID().toString()
        putBytes(c, "$DIR-backup-$version.zwbackup", bytes)
        putBytes(c, "$DIR-recovery-$version.zwkey", recoveryKey)
        val manifest = org.json.JSONObject()
            .put("version", 1)
            .put("backup", "$DIR-backup-$version.zwbackup")
            .put("key", "$DIR-recovery-$version.zwkey")
            .toString().toByteArray(Charsets.UTF_8)
        putBytes(c, "$DIR-latest.json", manifest)
    }

    private fun putBytes(c: Config, name: String, bytes: ByteArray) {
        val body = bytes.toRequestBody("application/octet-stream".toMediaType())
        exec(request(c, dirUrl(c) + "/" + name).put(body).build()).use { r ->
            if (!r.isSuccessful) throw fail("上传", r)
        }
    }

    private fun getBytes(c: Config, name: String, limit: Int): Pair<ByteArray, String?> {
        return exec(request(c, dirUrl(c) + "/" + name).get().build()).use { r ->
            if (r.code == 404) throw IOException("坚果云上缺少备份文件，请重新上传备份")
            if (!r.isSuccessful) throw fail("下载", r)
            val body = r.body ?: throw IOException("坚果云返回了空内容")
            if (body.contentLength() > limit) throw IOException("云端文件超过允许的大小限制")
            val out = ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw IOException("云端文件超过允许的大小限制")
                    out.write(buffer, 0, n)
                }
            }
            val bytes = out.toByteArray()
            if (bytes.isEmpty()) throw IOException("坚果云文件是空的")
            Pair(bytes, modifiedText(r.header("Last-Modified")))
        }
    }

    /** 直接从坚果云读取匹配版本的备份与恢复密钥；数据只保存在内存中。 */
    fun download(c: Config, limit: Int, keyLimit: Int): Downloaded {
        val (manifestBytes, _) = getBytes(c, "$DIR-latest.json", 16 * 1024)
        val manifest = org.json.JSONObject(String(manifestBytes, Charsets.UTF_8))
        require(manifest.optInt("version") == 1) { "坚果云备份清单版本不支持" }
        val backupName = manifest.getString("backup")
        val keyName = manifest.getString("key")
        require(backupName.matches(Regex("zhi-wen-browser-backup-[0-9a-f-]{36}\\.zwbackup")) &&
            keyName.matches(Regex("zhi-wen-browser-recovery-[0-9a-f-]{36}\\.zwkey"))) {
            "坚果云备份清单无效"
        }
        val (bytes, modified) = getBytes(c, backupName, limit)
        val (key, _) = getBytes(c, keyName, keyLimit)
        return Downloaded(bytes, key, modified)
    }

    // ---------- 书签 / 历史同步用：云端 zhi-wen-browser/sync/ 目录里每台设备各写自己的文件 ----------

    private const val SYNC_DIR = "sync"

    private fun syncDirUrl(c: Config) = dirUrl(c) + "/" + SYNC_DIR
    private fun syncFileUrl(c: Config, name: String) = syncDirUrl(c) + "/" + name

    private fun mkcol(c: Config, url: String) {
        exec(request(c, url).method("MKCOL", null).build()).use { r ->
            // 201 新建；405 已经存在；有的服务器对已存在的文件夹回 301/302
            if (r.code !in setOf(200, 201, 204, 301, 302, 405)) throw fail("创建文件夹", r)
        }
    }

    /** 保证 zhi-wen-browser/sync/ 存在（已存在也算成功）。 */
    fun ensureSyncDir(c: Config) {
        mkcol(c, dirUrl(c))
        mkcol(c, syncDirUrl(c))
    }

    /** 列出 sync 目录里的文件名（目录还不存在返回空列表）。只用一次 PROPFIND。 */
    fun listSync(c: Config): List<String> {
        val xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?><propfind xmlns=\"DAV:\"><prop><getcontentlength/></prop></propfind>"
        val body = xml.toRequestBody("application/xml".toMediaType())
        return exec(request(c, syncDirUrl(c) + "/").method("PROPFIND", body).header("Depth", "1").build()).use { r ->
            if (r.code == 404) return@use emptyList<String>()
            if (!r.isSuccessful) throw fail("读取同步目录", r)
            val rb = r.body ?: return@use emptyList<String>()
            if (rb.contentLength() > 2 * 1024 * 1024) throw IOException("坚果云返回的目录列表太大")
            val text = rb.string()
            val names = ArrayList<String>()
            val re = Regex("<(?:[A-Za-z0-9]+:)?href>\\s*([^<]+?)\\s*</(?:[A-Za-z0-9]+:)?href>", RegexOption.IGNORE_CASE)
            for (m in re.findAll(text)) {
                val raw = m.groupValues[1]
                val path = runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
                val name = path.trimEnd('/').substringAfterLast('/')
                if (name.endsWith(".zws")) names.add(name)
            }
            names
        }
    }

    fun putSync(c: Config, name: String, bytes: ByteArray) {
        val body = bytes.toRequestBody("application/octet-stream".toMediaType())
        exec(request(c, syncFileUrl(c, name)).put(body).build()).use { r ->
            if (!r.isSuccessful) throw fail("上传", r)
        }
    }

    /** 下载 sync 目录里的一个文件，最多 limit 字节；文件不存在返回 null。 */
    fun getSync(c: Config, name: String, limit: Int): ByteArray? {
        return exec(request(c, syncFileUrl(c, name)).get().build()).use { r ->
            if (r.code == 404) return@use null
            if (!r.isSuccessful) throw fail("下载", r)
            val rb = r.body ?: return@use null
            if (rb.contentLength() > limit) throw IOException("云端同步文件超过允许的大小限制")
            val out = ByteArrayOutputStream()
            rb.byteStream().use { input ->
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw IOException("云端同步文件超过允许的大小限制")
                    out.write(buffer, 0, n)
                }
            }
            out.toByteArray()
        }
    }

    private fun modifiedText(header: String?): String? = header?.let {
        runCatching {
            val date = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(it)!!
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(date)
        }.getOrNull()
    }
}
