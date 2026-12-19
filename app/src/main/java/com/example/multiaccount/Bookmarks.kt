package com.example.multiaccount

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 一个书签（标题 + 网址）。所有账号共用一份；只是标题和网址，不含任何登录信息。 */
class Bookmark(val title: String, val url: String)

/** 书签列表，存在 SharedPreferences 里（一个 JSON 字符串，最新添加的在最前）。只在用户添加 / 删除时写。 */
class BookmarkStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("bookmarks", Context.MODE_PRIVATE)

    fun load(): MutableList<Bookmark> {
        val text = prefs.getString(KEY, null) ?: return ArrayList()
        return try {
            val arr = JSONArray(text)
            val list = ArrayList<Bookmark>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(Bookmark(o.optString("title", ""), o.getString("url")))
            }
            list
        } catch (e: Exception) {
            ArrayList()
        }
    }

    fun save(list: List<Bookmark>) {
        val arr = JSONArray()
        for (b in list) {
            val o = JSONObject()
            o.put("title", b.title)
            o.put("url", b.url)
            arr.put(o)
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "list"
    }
}
