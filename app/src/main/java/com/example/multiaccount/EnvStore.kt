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
data class Env(
    val id: String,
    val name: String,
    val lastUrl: String?,
    val color: Int = 0,
    /** 历史同步用的固定标识：第一次同步时定下（一般等于当时的名称），之后改名不变；null = 还没定。 */
    val syncKey: String? = null
)

/** 待清理账号的网站数据，以及用户额外勾选的历史 / 最近关闭 / 下载记录清理范围。 */
data class PendingAccountWipe(
    val id: String,
    val clearHistory: Boolean,
    val clearRecentlyClosed: Boolean,
    val clearDownloads: Boolean
)

/** 账号列表，存在 SharedPreferences 里（一个 JSON 字符串）。每次操作只在用户点击时读写一次。 */
class EnvStore(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("envs", Context.MODE_PRIVATE)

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
                val syncKey = o.optString("sync", "").ifEmpty { null }
                result.add(Env(o.getString("id"), o.getString("name"), url.ifEmpty { null }, color, syncKey))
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
        var list = load()
        // 同步过历史、但这个账号还没定标识（旧版本同步的）：改名前先按旧名称定下来
        if (ListSync.State(app).meta(true).isNotEmpty() && list.any { it.id == id && it.syncKey == null }) {
            list = assignSyncKeys()
        }
        save(list.map { if (it.id == id) it.copy(name = name) else it })
    }

    /**
     * 给还没有同步标识的账号定下标识并保存。标识一般就是当时的名称（和旧版云端文件兼容）；
     * 名称已被别的账号占用时加上本机账号 id，宁可不和别的设备对应，也不把两个账号的历史混在一起。
     */
    fun assignSyncKeys(): List<Env> {
        val list = load()
        if (list.all { it.syncKey != null }) return list
        val used = list.mapNotNullTo(HashSet()) { it.syncKey }
        used.addAll(prefs.getStringSet(KEY_RETIRED, null) ?: emptySet())
        val result = list.map { env ->
            if (env.syncKey != null) env else {
                val key = if (env.name in used) env.name + "\u0002" + env.id else env.name
                used.add(key)
                env.copy(syncKey = key)
            }
        }
        save(result)
        return result
    }

    fun updateUrl(id: String, url: String?) {
        save(load().map { if (it.id == id) it.copy(lastUrl = url) else it })
    }

    /**
     * 从列表里删掉账号，并记下“它的网站数据还没清”。
     * 清数据必须在这个账号的所有会话关闭之后做（官方文档要求），由 BrowserActivity 负责。
     */
    fun remove(id: String) {
        val list = load()
        list.firstOrNull { it.id == id }?.let { env ->
            // 同步过历史的标识记为停用：以后同名的新账号不能把旧账号的历史从别的设备拉回来
            val key = env.syncKey ?: env.name.takeIf { ListSync.State(app).meta(true).isNotEmpty() }
            if (key != null) {
                val retired = HashSet<String>(prefs.getStringSet(KEY_RETIRED, null) ?: emptySet())
                retired.add(key)
                prefs.edit().putStringSet(KEY_RETIRED, retired).apply()
            }
        }
        save(list.filter { it.id != id })
        val pending = HashSet<String>(prefs.getStringSet(KEY_PENDING, null) ?: emptySet())
        pending.add(id)
        prefs.edit().putStringSet(KEY_PENDING, pending).apply()
    }

    /** 读取待清理账号，但先不删除记录；调用方完成清理后再确认，避免中途异常丢失请求。 */
    fun pendingClear(): List<String> =
        (prefs.getStringSet(KEY_PENDING, null) ?: emptySet()).toList()

    /** 只确认已完成的账号，其他账号继续保留待清理状态。 */
    fun completePendingClear(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val pending = HashSet<String>(prefs.getStringSet(KEY_PENDING, null) ?: emptySet())
        if (pending.removeAll(ids.toSet())) {
            if (pending.isEmpty()) prefs.edit().remove(KEY_PENDING).apply()
            else prefs.edit().putStringSet(KEY_PENDING, pending).apply()
        }
    }

    /**
     * 记下“这个账号的网站数据要清掉，但账号保留”。和 remove 一样，真正清数据由 BrowserActivity
     * 在关闭该账号所有会话之后做。
     */
    fun requestWipe(id: String, clearHistory: Boolean = false, clearRecentlyClosed: Boolean = false, clearDownloads: Boolean = false) {
        val pending = HashSet<String>(prefs.getStringSet(KEY_WIPE, null) ?: emptySet())
        val history = HashSet<String>(prefs.getStringSet(KEY_WIPE_HISTORY, null) ?: emptySet())
        val closed = HashSet<String>(prefs.getStringSet(KEY_WIPE_CLOSED, null) ?: emptySet())
        val downloads = HashSet<String>(prefs.getStringSet(KEY_WIPE_DOWNLOADS, null) ?: emptySet())
        pending.add(id)
        if (clearDownloads) downloads.add(id) else downloads.remove(id)
        if (clearHistory) history.add(id) else history.remove(id)
        if (clearRecentlyClosed) closed.add(id) else closed.remove(id)
        prefs.edit()
            .putStringSet(KEY_WIPE, pending)
            .putStringSet(KEY_WIPE_HISTORY, history)
            .putStringSet(KEY_WIPE_CLOSED, closed)
            .putStringSet(KEY_WIPE_DOWNLOADS, downloads)
            .apply()
    }

    /** 读取网站数据清理请求但暂不确认；成功处理后再逐项移除，异常时保留以便下次启动重试。 */
    fun pendingWipes(): List<PendingAccountWipe> {
        val ids = prefs.getStringSet(KEY_WIPE, null) ?: emptySet()
        val history = prefs.getStringSet(KEY_WIPE_HISTORY, null) ?: emptySet()
        val closed = prefs.getStringSet(KEY_WIPE_CLOSED, null) ?: emptySet()
        val downloads = prefs.getStringSet(KEY_WIPE_DOWNLOADS, null) ?: emptySet()
        return ids.map { PendingAccountWipe(it, it in history, it in closed, it in downloads) }
    }

    /** 只确认已完成的账号清理请求，不影响其他待处理账号。 */
    fun completePendingWipes(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val completed = ids.toSet()
        val pending = HashSet(prefs.getStringSet(KEY_WIPE, null) ?: emptySet())
        val history = HashSet(prefs.getStringSet(KEY_WIPE_HISTORY, null) ?: emptySet())
        val closed = HashSet(prefs.getStringSet(KEY_WIPE_CLOSED, null) ?: emptySet())
        val downloads = HashSet(prefs.getStringSet(KEY_WIPE_DOWNLOADS, null) ?: emptySet())
        val changed = pending.removeAll(completed) or history.removeAll(completed) or
            closed.removeAll(completed) or downloads.removeAll(completed)
        if (!changed) return
        prefs.edit().apply {
            if (pending.isEmpty()) remove(KEY_WIPE) else putStringSet(KEY_WIPE, pending)
            if (history.isEmpty()) remove(KEY_WIPE_HISTORY) else putStringSet(KEY_WIPE_HISTORY, history)
            if (closed.isEmpty()) remove(KEY_WIPE_CLOSED) else putStringSet(KEY_WIPE_CLOSED, closed)
            if (downloads.isEmpty()) remove(KEY_WIPE_DOWNLOADS) else putStringSet(KEY_WIPE_DOWNLOADS, downloads)
        }.apply()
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
            if (e.syncKey != null) o.put("sync", e.syncKey)
            arr.put(o)
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "list"
        const val KEY_PENDING = "pending_clear"
        const val KEY_RETIRED = "retired_sync_keys"
        const val KEY_WIPE = "pending_wipe"
        const val KEY_WIPE_HISTORY = "pending_wipe_history"
        const val KEY_WIPE_CLOSED = "pending_wipe_closed"
        const val KEY_WIPE_DOWNLOADS = "pending_wipe_downloads"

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
