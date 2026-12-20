package com.example.multiaccount

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 一个书签（标题 + 网址）。所有账号共用一份；只是标题和网址，不含任何登录信息。
 * folder 是所在文件夹的 id（null = 最外层）；added 是添加时间，opened 是上次从书签页点开的时间（0 = 没点开过 / 旧数据）。
 */
class Bookmark(
    var title: String,
    var url: String,
    var folder: String? = null,
    val added: Long = 0L,
    var opened: Long = 0L
)

/** 书签文件夹，只有一层（文件夹里不再套文件夹）。 */
class BookmarkFolder(val id: String, var name: String, val added: Long, var opened: Long = 0L) {
    companion object {
        fun newId(): String = UUID.randomUUID().toString().take(8)
    }
}

class BookmarkData(val items: MutableList<Bookmark>, val folders: MutableList<BookmarkFolder>)

/**
 * 书签和文件夹，存在 SharedPreferences 里（新格式：一个 JSON 对象，键 "data"；列表顺序 = 手动顺序，新添加的在最前）。
 * 只在用户添加 / 编辑 / 移动 / 删除 / 从书签页点开时写。
 *
 * 旧格式（键 "list"：只有标题和网址的 JSON 数组）读取时自动兼容：旧书签都在最外层，没有添加时间和打开时间；
 * 第一次保存后就写成新格式，旧键保留不动。
 */
class BookmarkStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("bookmarks", Context.MODE_PRIVATE)

    fun load(): BookmarkData {
        val items = ArrayList<Bookmark>()
        val folders = ArrayList<BookmarkFolder>()
        val text = prefs.getString(KEY_DATA, null)
        var done = false
        if (text != null) {
            try {
                val root = JSONObject(text)
                val fa = root.optJSONArray("folders")
                if (fa != null) {
                    for (i in 0 until fa.length()) {
                        val o = fa.getJSONObject(i)
                        folders.add(
                            BookmarkFolder(
                                o.getString("id"), o.optString("name", ""),
                                o.optLong("added", 0L), o.optLong("opened", 0L)
                            )
                        )
                    }
                }
                val ia = root.optJSONArray("items")
                if (ia != null) {
                    for (i in 0 until ia.length()) {
                        val o = ia.getJSONObject(i)
                        val folder = if (o.has("folder") && !o.isNull("folder")) o.getString("folder") else null
                        items.add(
                            Bookmark(
                                o.optString("title", ""), o.getString("url"), folder,
                                o.optLong("added", 0L), o.optLong("opened", 0L)
                            )
                        )
                    }
                }
                done = true
            } catch (e: Exception) {
                items.clear()
                folders.clear()
            }
        }
        if (!done) {
            val old = prefs.getString(KEY_OLD, null)
            if (old != null) {
                try {
                    val arr = JSONArray(old)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        items.add(Bookmark(o.optString("title", ""), o.getString("url")))
                    }
                } catch (e: Exception) {
                    items.clear()
                }
            }
        }
        // 书签指向一个不存在的文件夹时放回最外层，免得它在界面里消失
        val ids = HashSet<String>()
        for (f in folders) ids.add(f.id)
        for (b in items) {
            val f = b.folder
            if (f != null && f !in ids) b.folder = null
        }
        return BookmarkData(items, folders)
    }

    fun save(items: List<Bookmark>, folders: List<BookmarkFolder>) {
        val ia = JSONArray()
        for (b in items) {
            val o = JSONObject()
            o.put("title", b.title)
            o.put("url", b.url)
            if (b.folder != null) o.put("folder", b.folder)
            o.put("added", b.added)
            o.put("opened", b.opened)
            ia.put(o)
        }
        val fa = JSONArray()
        for (f in folders) {
            val o = JSONObject()
            o.put("id", f.id)
            o.put("name", f.name)
            o.put("added", f.added)
            o.put("opened", f.opened)
            fa.put(o)
        }
        val root = JSONObject()
        root.put("items", ia)
        root.put("folders", fa)
        prefs.edit().putString(KEY_DATA, root.toString()).apply()
    }

    private companion object {
        const val KEY_OLD = "list"
        const val KEY_DATA = "data"
    }
}
