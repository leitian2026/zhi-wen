package com.example.multiaccount

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject

/** 起始页上的一个快捷方式（名称 + 网址）。所有账号共用一份；只是名称和网址，不含任何登录信息。 */
class Shortcut(var name: String, var url: String) {
    /** 网站图标（只在内存里，文件由 Favicons 管理）；没有就显示首字母方块。 */
    var icon: Bitmap? = null
    /** 正在拉取图标，避免重复发请求。 */
    var fetching = false
}

/** 快捷方式列表，存在 SharedPreferences 里（一个 JSON 字符串）。只在用户添加 / 编辑 / 删除时写。 */
class ShortcutStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("shortcuts", Context.MODE_PRIVATE)

    /** 从没保存过（或数据损坏）时返回默认列表。 */
    fun load(): MutableList<Shortcut> {
        val text = prefs.getString(KEY, null) ?: return defaults()
        return try {
            val arr = JSONArray(text)
            val list = ArrayList<Shortcut>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(Shortcut(o.getString("name"), o.getString("url")))
            }
            list
        } catch (e: Exception) {
            defaults()
        }
    }

    fun save(list: List<Shortcut>) {
        val arr = JSONArray()
        for (s in list) {
            val o = JSONObject()
            o.put("name", s.name)
            o.put("url", s.url)
            arr.put(o)
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private fun defaults(): MutableList<Shortcut> = arrayListOf(
        Shortcut("meta", "https://www.meta.ai"),
        Shortcut("豆包", "https://www.doubao.com"),
        Shortcut("gemini", "https://gemini.google.com"),
        Shortcut("GPT", "https://chatgpt.com"),
        Shortcut("X", "https://x.com"),
        Shortcut("油管", "https://www.youtube.com"),
        Shortcut("claude", "https://claude.ai"),
        Shortcut("grok", "https://grok.com")
    )

    companion object {
        private const val KEY = "list"
    }
}
