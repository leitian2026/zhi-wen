package com.example.multiaccount

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 历史记录：按账号分开保存（和账号隔离的初衷一致），最新的在最前面，同一账号下相同网址只留一条。
 * 一共最多保留 MAX 条，超出的丢掉最旧的。
 *
 * 列表读进内存后，每次记录只在内存里改一下并标记“有变化”；真正写盘只在 Activity 退到后台时（saveIfDirty）做一次。
 */
class History(context: Context) {

    class Entry(val envId: String, val url: String, var title: String, var time: Long)

    private val prefs =
        context.applicationContext.getSharedPreferences("history", Context.MODE_PRIVATE)
    private val list = ArrayList<Entry>()
    private var dirty = false

    init {
        val text = prefs.getString(KEY, null)
        if (text != null) {
            try {
                val arr = JSONArray(text)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(Entry(o.getString("env"), o.getString("url"), o.optString("title", ""), o.optLong("time", 0L)))
                }
            } catch (e: Exception) {
                list.clear()
            }
        }
    }

    /** 全部记录（最新在前），只读。 */
    fun all(): List<Entry> = list

    /** 一次页面加载完成：放到最前面；已有同账号同网址的记录就挪到最前并刷新标题和时间。 */
    fun record(envId: String, url: String, title: String?) {
        val t = title?.takeIf { it.isNotBlank() }
        val i = list.indexOfFirst { it.envId == envId && it.url == url }
        val entry: Entry
        if (i >= 0) {
            entry = list[i]
            if (t != null) entry.title = t
            entry.time = System.currentTimeMillis()
            if (i > 0) {
                list.removeAt(i)
                list.add(0, entry)
            }
        } else {
            list.add(0, Entry(envId, url, t ?: "", System.currentTimeMillis()))
            while (list.size > MAX) list.removeAt(list.size - 1)
        }
        dirty = true
    }

    fun remove(entry: Entry) {
        if (list.remove(entry)) dirty = true
    }

    /** 清空一个账号的历史。 */
    fun clear(envId: String) {
        if (list.removeAll { it.envId == envId }) dirty = true
    }

    /** 账号被删除时，连带删掉它的历史。 */
    fun removeEnvs(ids: Collection<String>) {
        if (list.removeAll { it.envId in ids }) dirty = true
    }

    /** 同步合并后整份换掉（调用方保证已按时间从新到旧排好、不超过 MAX）；立刻写盘一次。 */
    fun replaceAll(entries: List<Entry>) {
        list.clear()
        list.addAll(entries)
        dirty = true
        saveIfDirty()
    }

    fun saveIfDirty() {
        if (!dirty) return
        dirty = false
        val arr = JSONArray()
        for (e in list) {
            val o = JSONObject()
            o.put("env", e.envId)
            o.put("url", e.url)
            o.put("title", e.title)
            o.put("time", e.time)
            arr.put(o)
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    companion object {
        private const val KEY = "list"
        const val MAX = 500
    }
}
