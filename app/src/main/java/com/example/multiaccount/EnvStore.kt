package com.example.multiaccount

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 一个独立的登录账号（内部仍叫 Env）。id 同时用作 GeckoView 的存储隔离 ID（contextId），创建后不可改。
 * color 是账号颜色，0 表示还没分配（读取时会自动补上并保存一次）。
 */
data class Env(val id: String, val name: String, val lastUrl: String?, val color: Int = 0)

/** 待清理账号的网站数据，以及用户额外勾选的历史 / 最近关闭记录清理范围。 */
data class PendingAccountWipe(
    val id: String,
    val clearHistory: Boolean,
    val clearRecentlyClosed: Boolean
)

/** 账号列表，存在 SharedPreferences 里（一个 JSON 字符串）。每次操作只在用户点击时读写一次。 */
class EnvStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("envs", Context.MODE_PRIVATE)

    fun load(): List<Env> {
        val text = prefs.getString(KEY, null) ?: return emptyList()
        val result = ArrayList<Env>()
        var missingColor = false
        try {
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url", "")
                val color = o.optInt("color", 0)
                if (color == 0) missingColor = true
                result.add(Env(o.getString("id"), o.getString("name"), url.ifEmpty { null }, color))
            }
        } catch (e: Exception) {
            return emptyList()
        }
        if (!missingColor) return result

        // 旧版本的账号没有颜色：只在升级后的第一次读取时补上并保存
        val used = HashSet<Int>()
        for (e in result) if (e.color != 0) used.add(e.color)
        val fixed = ArrayList<Env>()
        for (e in result) {
            if (e.color == 0) {
                val c = pickColor(used, fixed.size)
                used.add(c)
                fixed.add(e.copy(color = c))
            } else {
                fixed.add(e)
            }
        }
        save(fixed)
        return fixed
    }

    fun add(name: String): Env {
        val list = load()
        val color = pickColor(list.map { it.color }.toSet(), list.size)
        val env = Env(UUID.randomUUID().toString().replace("-", ""), name, null, color)
        save(list + env)
        return env
    }

    fun rename(id: String, name: String) {
        save(load().map { if (it.id == id) it.copy(name = name) else it })
    }

    fun updateUrl(id: String, url: String?) {
        save(load().map { if (it.id == id) it.copy(lastUrl = url) else it })
    }

    /**
     * 从列表里删掉账号，并记下“它的网站数据还没清”。
     * 清数据必须在这个账号的所有会话关闭之后做（官方文档要求），由 BrowserActivity 负责。
     */
    fun remove(id: String) {
        save(load().filter { it.id != id })
        val pending = HashSet<String>(prefs.getStringSet(KEY_PENDING, null) ?: emptySet())
        pending.add(id)
        prefs.edit().putStringSet(KEY_PENDING, pending).apply()
    }

    /** 取出所有“已删除但数据还没清”的账号 id，并清空记录。 */
    fun takePendingClear(): List<String> {
        val set = prefs.getStringSet(KEY_PENDING, null) ?: return emptyList()
        if (set.isEmpty()) return emptyList()
        val ids = ArrayList<String>(set)
        prefs.edit().remove(KEY_PENDING).apply()
        return ids
    }

    /**
     * 记下“这个账号的网站数据要清掉，但账号保留”。和 remove 一样，真正清数据由 BrowserActivity
     * 在关闭该账号所有会话之后做。
     */
    fun requestWipe(id: String, clearHistory: Boolean = false, clearRecentlyClosed: Boolean = false) {
        val pending = HashSet<String>(prefs.getStringSet(KEY_WIPE, null) ?: emptySet())
        val history = HashSet<String>(prefs.getStringSet(KEY_WIPE_HISTORY, null) ?: emptySet())
        val closed = HashSet<String>(prefs.getStringSet(KEY_WIPE_CLOSED, null) ?: emptySet())
        pending.add(id)
        if (clearHistory) history.add(id) else history.remove(id)
        if (clearRecentlyClosed) closed.add(id) else closed.remove(id)
        prefs.edit()
            .putStringSet(KEY_WIPE, pending)
            .putStringSet(KEY_WIPE_HISTORY, history)
            .putStringSet(KEY_WIPE_CLOSED, closed)
            .apply()
    }

    /** 取出网站数据清理请求及可选范围，并清空待处理记录。 */
    fun takePendingWipe(): List<PendingAccountWipe> {
        val ids = prefs.getStringSet(KEY_WIPE, null) ?: emptySet()
        if (ids.isEmpty()) return emptyList()
        val history = prefs.getStringSet(KEY_WIPE_HISTORY, null) ?: emptySet()
        val closed = prefs.getStringSet(KEY_WIPE_CLOSED, null) ?: emptySet()
        val result = ids.map { PendingAccountWipe(it, it in history, it in closed) }
        prefs.edit()
            .remove(KEY_WIPE)
            .remove(KEY_WIPE_HISTORY)
            .remove(KEY_WIPE_CLOSED)
            .apply()
        return result
    }

    private fun pickColor(used: Set<Int>, count: Int): Int =
        PALETTE.firstOrNull { it !in used } ?: PALETTE[count % PALETTE.size]

    private fun save(list: List<Env>) {
        val arr = JSONArray()
        for (e in list) {
            val o = JSONObject()
            o.put("id", e.id)
            o.put("name", e.name)
            o.put("url", e.lastUrl ?: "")
            o.put("color", e.color)
            arr.put(o)
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "list"
        const val KEY_PENDING = "pending_clear"
        const val KEY_WIPE = "pending_wipe"
        const val KEY_WIPE_HISTORY = "pending_wipe_history"
        const val KEY_WIPE_CLOSED = "pending_wipe_closed"

        val PALETTE = listOf(
            Color.rgb(35, 105, 190),
            Color.rgb(34, 150, 94),
            Color.rgb(226, 125, 35),
            Color.rgb(142, 84, 200),
            Color.rgb(205, 66, 72),
            Color.rgb(0, 148, 160),
            Color.rgb(212, 76, 148),
            Color.rgb(125, 96, 64)
        )
    }
}
