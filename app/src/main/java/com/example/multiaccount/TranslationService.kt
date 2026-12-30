package com.example.multiaccount

import android.util.LruCache
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

/**
 * 网页整页翻译使用的免费接口。调用方必须在一次性后台线程执行。
 * 每批最多 20 段；缓存命中不联网。Google /translate_a/t 使用免密钥批量接口，
 * Microsoft 使用 Edge 浏览器的免密钥 translatetext 接口。
 */
object TranslationService {
    private const val GOOGLE = "google"
    private const val MICROSOFT = "microsoft"
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36 EdgA/124.0.0.0"

    // 按字符数限制（键 + 译文），只在内存里
    private val cache = object : LruCache<String, String>(2_000_000) {
        override fun sizeOf(key: String, value: String): Int = key.length + value.length
    }
    // 多标签同时翻译时最多允许两个接口请求并行，避免挤占当前网页的网络资源。
    private val requestSlots = Semaphore(2, true)
    private val activeCalls = ConcurrentHashMap<Thread, Call>()
    private val client by lazy {
        AppNet.client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            // 单个请求总时长上限，慢网络下不会一直挂着
            .callTimeout(20, TimeUnit.SECONDS)
            .followSslRedirects(true)
            .build()
    }

    /** 释放内存里的译文缓存。 */
    fun clearCache() {
        synchronized(cache) { cache.evictAll() }
    }

    /** 关闭某个标签正在执行的翻译 HTTP 请求；请求取消后工作线程会走正常异常清理路径。 */
    fun cancel(thread: Thread) {
        activeCalls.remove(thread)?.cancel()
        thread.interrupt()
    }

    fun translateBatch(engine: String, target: String, texts: List<String>): List<String> {
        require(texts.isNotEmpty() && texts.size <= 20) { "翻译批次大小无效" }
        require(texts.all { it.isNotBlank() && it.length <= 3000 }) { "文本长度无效" }
        val provider = if (engine == MICROSOFT) MICROSOFT else GOOGLE
        val lang = target.takeIf { it.matches(Regex("[a-zA-Z-]{2,12}")) } ?: "zh-CN"
        val output = arrayOfNulls<String>(texts.size)
        val missing = ArrayList<String>()
        val missingIndexes = ArrayList<Int>()
        for (i in texts.indices) {
            val key = provider + "|" + lang + "|" + texts[i]
            val cached = synchronized(cache) { cache.get(key) }
            if (cached != null) output[i] = cached
            else {
                missing.add(texts[i])
                missingIndexes.add(i)
            }
        }
        if (missing.isNotEmpty()) {
            if (!requestSlots.tryAcquire(30, TimeUnit.SECONDS)) {
                throw IllegalStateException("翻译请求排队超时")
            }
            try {
                val translated = if (provider == MICROSOFT) {
                    translateMicrosoft(missing, lang)
                } else {
                    translateGoogle(missing, lang)
                }
                if (translated.size != missing.size) throw IllegalStateException("翻译结果数量不匹配")
                for (i in translated.indices) {
                    val value = translated[i]
                    output[missingIndexes[i]] = value
                    synchronized(cache) {
                        cache.put(provider + "|" + lang + "|" + missing[i], value)
                    }
                }
            } finally {
                requestSlots.release()
            }
        }
        return output.map { it ?: throw IllegalStateException("翻译结果为空") }
    }

    private fun translateMicrosoft(texts: List<String>, target: String): List<String> {
        val lang = when (target) {
            "zh", "zh-CN" -> "zh-Hans"
            "zh-TW" -> "zh-Hant"
            else -> target
        }
        val url = "https://edge.microsoft.com/translate/translatetext?to=" +
            URLEncoder.encode(lang, "UTF-8") + "&isEnterpriseClient=false"
        val escaped = texts.map {
            it.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        }
        val body = JSONArray(escaped).toString()
        val response = request(url, "POST", body, "application/json; charset=UTF-8")
        val array = JSONArray(response)
        if (array.length() != texts.size) throw IllegalStateException("微软返回段落数量不匹配")
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val translations = array.getJSONObject(i).getJSONArray("translations")
            if (translations.length() == 0) throw IllegalStateException("微软没有返回译文")
            val value = translations.getJSONObject(0).getString("text")
            result.add(
                value.replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
            )
        }
        return result
    }

    private fun translateGoogle(texts: List<String>, target: String): List<String> {
        val query = buildString {
            append("client=dict-chrome-ex&sl=auto&tl=")
            append(URLEncoder.encode(target, "UTF-8"))
            for (text in texts) {
                append("&q=")
                append(URLEncoder.encode(text, "UTF-8"))
            }
        }
        val response = request(
            "https://translate.googleapis.com/translate_a/t?$query",
            "GET", null, null
        )
        val root = JSONArray(response)
        val values = ArrayList<String>()
        collectStrings(root, values)
        val result = when {
            values.size == texts.size -> values
            values.size == texts.size * 2 -> values.filterIndexed { index, _ -> index % 2 == 0 }
            else -> throw IllegalStateException("谷歌返回段落数量不匹配")
        }
        if (result.size != texts.size || result.any { it.isEmpty() }) {
            throw IllegalStateException("谷歌没有返回完整译文")
        }
        return result
    }

    private fun collectStrings(value: Any?, output: MutableList<String>) {
        when (value) {
            is JSONArray -> for (i in 0 until value.length()) collectStrings(value.opt(i), output)
            is JSONObject -> {
                val translated = value.optString("trans", "")
                if (translated.isNotEmpty()) output.add(translated)
                else {
                    val text = value.optString("text", "")
                    if (text.isNotEmpty()) output.add(text)
                }
            }
            is String -> output.add(value)
        }
    }

    private fun request(
        address: String,
        method: String,
        body: String?,
        contentType: String?
    ): String {
        val builder = Request.Builder().url(address)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
        if (method == "POST") {
            builder.post((body ?: "").toByteArray(Charsets.UTF_8).toRequestBody(contentType?.toMediaType()))
        }
        val call = client.newCall(builder.build())
        val worker = Thread.currentThread()
        activeCalls[worker] = call
        try {
            // 读完后只关响应体，连接留在连接池里给下一批用
            call.execute().use { response ->
                val text = response.body?.byteStream()?.let { input ->
                    BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                        val out = StringBuilder()
                        val buffer = CharArray(4096)
                        var count: Int
                        while (reader.read(buffer).also { count = it } >= 0) {
                            if (out.length + count > 1_500_000) throw IllegalStateException("翻译响应过大")
                            out.append(buffer, 0, count)
                        }
                        out.toString()
                    }
                } ?: ""
                if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
                return text
            }
        } finally {
            activeCalls.remove(worker, call)
        }
    }
}
