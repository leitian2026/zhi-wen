package com.example.multiaccount

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 最近关闭的网页标签。只保存可恢复的标签信息，不保存会话或网站登录数据。 */
data class ClosedTab(
    val id: String,
    val envId: String,
    val url: String,
    val title: String?,
    val desktop: Boolean,
    val closedAt: Long,
    val noJs: Boolean = false
)

/** 最近关闭记录，最新的排在最前，最多保留 20 条。 */
class ClosedTabStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("closed_tabs", Context.MODE_PRIVATE)

    fun load(): List<ClosedTab> {
        val text = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val array = JSONArray(text)
            val result = ArrayList<ClosedTab>()
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val url = item.optString("url", "")
                val envId = item.optString("env", "")
                if (url.isBlank() || envId.isBlank()) continue
                result.add(
                    ClosedTab(
                        item.optString("id", UUID.randomUUID().toString()),
                        envId,
                        url,
                        item.optString("title", "").ifBlank { null },
                        item.optBoolean("desktop", false),
                        item.optLong("closedAt", 0L),
                        item.optBoolean("noJs", false)
                    )
                )
            }
            result.sortedByDescending { it.closedAt }.take(MAX_ITEMS)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun add(tab: Tab) {
        val url = tab.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
        val items = load().toMutableList()
        items.add(
            0,
            ClosedTab(UUID.randomUUID().toString(), tab.envId, url, tab.title, tab.desktop, System.currentTimeMillis(), tab.noJs)
        )
        save(items.take(MAX_ITEMS))
    }

    fun remove(id: String) {
        save(load().filterNot { it.id == id })
    }

    /** 删除指定账号的所有最近关闭记录。 */
    fun removeEnvs(envIds: Collection<String>) {
        if (envIds.isEmpty()) return
        val ids = envIds.toHashSet()
        save(load().filterNot { it.envId in ids })
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private fun save(items: List<ClosedTab>) {
        val array = JSONArray()
        for (item in items.take(MAX_ITEMS)) {
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("env", item.envId)
                    .put("url", item.url)
                    .put("title", item.title ?: "")
                    .put("desktop", item.desktop)
                    .put("noJs", item.noJs)
                    .put("closedAt", item.closedAt)
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "items"
        const val MAX_ITEMS = 20
    }
}
