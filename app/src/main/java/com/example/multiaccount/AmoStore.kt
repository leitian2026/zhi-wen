package com.example.multiaccount

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import okhttp3.Request
import java.net.URL
import java.net.URLEncoder

/** Mozilla Add-ons (AMO) 公共目录。仅由扩展管理页的用户操作调用。 */
data class AmoAddon(
    val slug: String,
    val guid: String,
    val name: String,
    val summary: String,
    val description: String,
    val version: String,
    val rating: Double,
    val users: Int,
    val pageUrl: String,
    val downloadUrl: String?,
    val iconUrl: String?
)

object AmoStore {
    const val PAGE_SIZE = 20
    private const val API = "https://addons.mozilla.org/api/v5"
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MAX_ICON_BYTES = 512 * 1024

    private val iconClient by lazy {
        AppNet.client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }
    private val apiClient by lazy {
        AppNet.client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }

    /** 空关键词浏览 Mozilla 推荐扩展；非空关键词按相关度搜索 Android 扩展。 */
    fun search(query: String, page: Int): List<AmoAddon> {
        val wantsAdGuard = query.filter { it.isLetterOrDigit() }
            .contains("adguard", ignoreCase = true)
        val params = buildString {
            append("app=android&type=extension&page_size=$PAGE_SIZE&page=$page&lang=zh-CN")
            if (query.isBlank()) {
                append("&promoted=recommended&sort=users")
            } else {
                append("&q=").append(encode(query.take(100)))
            }
        }
        val json = try {
            request("$API/addons/search/?$params")
        } catch (error: Exception) {
            if (wantsAdGuard) {
                val direct = runCatching { detail("adguard-adblocker") }
                    .getOrNull()
                    ?.takeIf { it.guid.isNotBlank() }
                if (direct != null) return listOf(direct)
            }
            throw error
        }
        val results = json.optJSONArray("results") ?: JSONArray()
        val found = buildList {
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val addon = parseAddon(item)
                if (addon.slug.isNotBlank() && addon.guid.isNotBlank() &&
                    addon.name.isNotBlank() && !addon.name.equals("null", ignoreCase = true)
                ) add(addon)
            }
        }
        if (!wantsAdGuard || found.any { it.slug == "adguard-adblocker" }) return found

        // AdGuard AdBlocker is listed as Android-compatible on AMO. Resolve its canonical slug
        // when the search index omits it, while preserving any other matching results.
        val adGuard = runCatching { detail("adguard-adblocker") }
            .getOrNull()
            ?.takeIf { it.guid.isNotBlank() }
        return if (adGuard == null) found else listOf(adGuard) + found
    }

    /** 详情接口返回完整版本文件信息；只在用户点开某个扩展详情时请求。 */
    fun detail(slug: String): AmoAddon {
        val json = request("$API/addons/addon/${encodePath(slug)}/?app=android&lang=zh-CN")
        val addon = parseAddon(json)
        val version = json.optJSONObject("current_version")
        val files = version?.optJSONArray("files")
        var rawUrl: String? = null
        if (files != null) {
            for (i in 0 until files.length()) {
                val file = files.optJSONObject(i) ?: continue
                val candidate = jsonString(file, "url").takeIf { it.isNotBlank() } ?: continue
                rawUrl = candidate
                break
            }
        }
        if (rawUrl.isNullOrBlank()) {
            rawUrl = version?.optJSONObject("file")?.let { jsonString(it, "url") }?.takeIf { it.isNotBlank() }
        }
        val installUrl = rawUrl?.let { safeXpiUrl(it) }
        return addon.copy(
            description = localized(json.opt("description")).ifBlank { addon.summary },
            version = version?.let { jsonString(it, "version") }.orEmpty().ifBlank { addon.version },
            pageUrl = jsonString(json, "url").takeIf { it.startsWith("https://addons.mozilla.org/") }
                ?: "https://addons.mozilla.org/android/addon/${addon.slug}/",
            downloadUrl = installUrl
        )
    }

    private fun parseAddon(json: JSONObject): AmoAddon {
        val slug = jsonString(json, "slug")
        val name = localized(json.opt("name")).ifBlank { slug }
        val summary = localized(json.opt("summary"))
        val ratings = json.optJSONObject("ratings")
        val version = json.optJSONObject("current_version")?.let { jsonString(it, "version") }.orEmpty()
        val icons = json.optJSONObject("icons")
        val iconUrl = icons?.let { jsonString(it, "64") }?.takeIf { it.isNotBlank() }
            ?: icons?.let { jsonString(it, "128") }?.takeIf { it.isNotBlank() }
            ?: jsonString(json, "icon_url").takeIf { it.isNotBlank() }
        return AmoAddon(
            slug = slug,
            guid = jsonString(json, "guid"),
            name = name,
            summary = summary,
            description = "",
            version = version,
            rating = ratings?.optDouble("average", 0.0) ?: 0.0,
            users = json.optInt("average_daily_users", 0),
            pageUrl = jsonString(json, "url").takeIf { it.startsWith("https://addons.mozilla.org/") }
                ?: "https://addons.mozilla.org/android/addon/$slug/",
            downloadUrl = null,
            iconUrl = iconUrl
        )
    }

    /**
     * 只在扩展商店页面展示结果时调用；图标按 slug 缓存在应用缓存目录。
     * 仅访问 AMO 提供的 HTTPS 图标地址，单图最多读取 512 KiB。
     */
    fun loadIcon(context: Context, addon: AmoAddon): Bitmap? {
        val iconUrl = addon.iconUrl ?: return null
        val cacheDir = File(context.cacheDir, "amo-icons")
        val cacheFile = File(cacheDir, "${addon.slug.hashCode().toUInt().toString(16)}.png")
        if (cacheFile.isFile) {
            BitmapFactory.decodeFile(cacheFile.absolutePath)?.let { return it }
            cacheFile.delete()
        }
        return try {
            val source = URL(iconUrl)
            require(source.protocol == "https" &&
                source.host.equals("addons.mozilla.org", ignoreCase = true)) {
                "不允许访问非 Mozilla 扩展图标地址"
            }
            val request = Request.Builder().url(source)
                .header("User-Agent", "MultiAccountBrowser/0.8.0")
                .header("Accept", "image/avif,image/webp,image/png,image/jpeg,*/*;q=0.8")
                .build()
            iconClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bytes = (response.body ?: return null).byteStream().use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_ICON_BYTES) throw IOException("扩展图标过大")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                val scale = minOf(1f, 96f / maxOf(decoded.width, decoded.height))
                val bitmap = if (scale < 1f) Bitmap.createScaledBitmap(
                    decoded,
                    maxOf(1, (decoded.width * scale).toInt()),
                    maxOf(1, (decoded.height * scale).toInt()),
                    true
                ) else decoded
                cacheDir.mkdirs()
                FileOutputStream(cacheFile).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap
            }
        } catch (_: Exception) {
            null
        }
    }

    /** JSON null、空字符串和字面量 "null" 都不能作为扩展元数据展示。 */
    private fun cleanText(value: Any?): String {
        val text = (value as? String)?.trim().orEmpty()
        return text.takeUnless { it.isBlank() || it.equals("null", ignoreCase = true) }.orEmpty()
    }

    private fun jsonString(json: JSONObject, key: String): String = cleanText(json.opt(key))

    private fun localized(value: Any?): String {
        cleanText(value).takeIf { it.isNotBlank() }?.let { return it }
        if (value !is JSONObject) return ""
        for (key in arrayOf("zh-CN", "zh-TW", "zh", "en-US")) {
            cleanText(value.opt(key)).takeIf { it.isNotBlank() }?.let { return it }
        }
        val keys = value.keys()
        while (keys.hasNext()) {
            cleanText(value.opt(keys.next())).takeIf { it.isNotBlank() }?.let { return it }
        }
        return ""
    }

    private fun safeXpiUrl(value: String): String? {
        return try {
            val url = URL(URL(API), value)
            if (url.protocol == "https" && url.host.equals("addons.mozilla.org", ignoreCase = true) &&
                (url.path.contains("/downloads/file/") || url.path.endsWith(".xpi", ignoreCase = true))
            ) url.toString() else null
        } catch (_: Exception) {
            null
        }
    }

    private fun request(address: String): JSONObject {
        val url = URL(address)
        require(url.protocol == "https" && url.host.equals("addons.mozilla.org", ignoreCase = true)) {
            "不允许访问非 Mozilla 扩展商店地址"
        }
        val request = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
            .header("User-Agent", "MultiAccountBrowser/0.8.0")
            .build()
        apiClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Mozilla 扩展商店返回 HTTP ${response.code}")
            val body = response.body ?: throw IOException("扩展商店返回了空内容")
            val bytes = body.byteStream().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_RESPONSE_BYTES) throw IOException("扩展商店响应过大")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
    private fun encodePath(value: String): String = encode(value).replace("+", "%20")
}
