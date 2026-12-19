package com.example.multiaccount

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 一个独立的登录环境。id 同时用作 GeckoView 的存储隔离 ID（contextId），创建后不可改。 */
data class Env(val id: String, val name: String, val lastUrl: String?)

/** 环境列表，存在 SharedPreferences 里（一个 JSON 字符串）。每次操作只在用户点击时读写一次。 */
class EnvStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("envs", Context.MODE_PRIVATE)

    fun load(): List<Env> {
        val text = prefs.getString(KEY, null) ?: return emptyList()
        val result = ArrayList<Env>()
        try {
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url", "")
                result.add(Env(o.getString("id"), o.getString("name"), url.ifEmpty { null }))
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return result
    }

    fun add(name: String): Env {
        val env = Env(UUID.randomUUID().toString().replace("-", ""), name, null)
        save(load() + env)
        return env
    }

    fun rename(id: String, name: String) {
        save(load().map { if (it.id == id) it.copy(name = name) else it })
    }

    fun updateUrl(id: String, url: String?) {
        save(load().map { if (it.id == id) it.copy(lastUrl = url) else it })
    }

    fun remove(id: String) {
        save(load().filter { it.id != id })
    }

    private fun save(list: List<Env>) {
        val arr = JSONArray()
        for (e in list) {
            val o = JSONObject()
            o.put("id", e.id)
            o.put("name", e.name)
            o.put("url", e.lastUrl ?: "")
            arr.put(o)
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "list"
    }
}
