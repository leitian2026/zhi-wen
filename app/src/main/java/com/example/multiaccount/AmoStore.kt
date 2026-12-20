package com.example.multiaccount

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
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
    val downloadUrl: String?
)

object AmoStore {
    const val PAGE_SIZE = 20
    private const val API = "https://addons.mozilla.org/api/v5"
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

    /** 空关键词浏览 Mozilla 推荐扩展；非空关键词按相关度搜索 Android 扩展。 */
    fun search(query: String, page: Int): List<AmoAddon> {
        val params = buildString {
            append("app=android&type=extension&page_size=$PAGE_SIZE&page=$page&lang=zh-CN")
            if (query.isBlank()) {
                append("&promoted=recommended&sort=users")
            } else {
                append("&q=").append(encode(query.take(100)))
            }
        }
        val json = request("$API/addons/search/?$params")
        val results = json.optJSONArray("results") ?: JSONArray()
        val found = buildList {
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val addon = parseAddon(item)
                if (addon.slug.isNotBlank() && addon.guid.isNotBlank()) add(addon)
            }
        }
        if (query.isBlank() || !query.contains("adguard", ignoreCase = true) ||
            found.any { it.slug == "adguard-adblocker" }
        ) return found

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
                val candidate = file.optString("url").takeIf { it.isNotBlank() } ?: continue
                rawUrl = candidate
                break
            }
        }
        if (rawUrl.isNullOrBlank()) {
            rawUrl = version?.optJSONObject("file")?.optString("url")?.takeIf { it.isNotBlank() }
        }
        val installUrl = rawUrl?.let { safeXpiUrl(it) }
        return addon.copy(
            description = localized(json.opt("description")).ifBlank { addon.summary },
            version = version?.optString("version")?.takeIf { it.isNotBlank() } ?: addon.version,
            pageUrl = json.optString("url").takeIf { it.startsWith("https://addons.mozilla.org/") }
                ?: "https://addons.mozilla.org/android/addon/${addon.slug}/",
            downloadUrl = installUrl
        )
    }

    private fun parseAddon(json: JSONObject): AmoAddon {
        val slug = json.optString("slug")
        val name = localized(json.opt("name")).ifBlank { slug }
        val summary = localized(json.opt("summary"))
        val ratings = json.optJSONObject("ratings")
        val version = json.optJSONObject("current_version")?.optString("version").orEmpty()
        return AmoAddon(
            slug = slug,
            guid = json.optString("guid"),
            name = name,
            summary = summary,
            description = "",
            version = version,
            rating = ratings?.optDouble("average", 0.0) ?: 0.0,
            users = json.optInt("average_daily_users", 0),
            pageUrl = json.optString("url").takeIf { it.startsWith("https://addons.mozilla.org/") }
                ?: "https://addons.mozilla.org/android/addon/$slug/",
            downloadUrl = null
        )
    }

    private fun localized(value: Any?): String {
        if (value is String) return value
        if (value !is JSONObject) return ""
        for (key in arrayOf("zh-CN", "zh-TW", "zh", "en-US")) {
            val text = value.optString(key).takeIf { it.isNotBlank() }
            if (text != null) return text
        }
        val keys = value.keys()
        while (keys.hasNext()) {
            val text = value.optString(keys.next()).takeIf { it.isNotBlank() }
            if (text != null) return text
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
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
            setRequestProperty("User-Agent", "MultiAccountBrowser/0.8.0")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("Mozilla 扩展商店返回 HTTP $code")
            val bytes = connection.inputStream.use { input ->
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
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
    private fun encodePath(value: String): String = encode(value).replace("+", "%20")
}
