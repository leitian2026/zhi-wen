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
    var opened: Long = 0L,
    var ot: Long = 0L,
    var isNew: Boolean = false
)

/** 书签文件夹。parentId 为 null 时位于根目录；非 null 时嵌套在对应文件夹中。 */
class BookmarkFolder(
    val id: String, var name: String, val added: Long,
    var opened: Long = 0L, var ot: Long = 0L, var parentId: String? = null
) {
    companion object {
        fun newId(): String = UUID.randomUUID().toString().take(8)
    }
}

class BookmarkData(val items: MutableList<Bookmark>, val folders: MutableList<BookmarkFolder>)

/**
 * 书签和文件夹，存在 SharedPreferences 里（新格式：一个 JSON 对象，键 "data"；列表顺序 = 手动顺序，新添加的在最前）。
 * 只在用户添加 / 编辑 / 移动 / 删除 / 从书签页点开时写。
 *
 * ot 是“手动顺序时间”（毫秒）：列表顺序永远是 ot 从大到小（新添加的在最前），多台设备同步书签时按它排位置。
 * 读取和保存时 fixOt 都会按列表顺序重新对齐 ot（旧数据没有 ot 时用添加时间补，保持原来的顺序不变），
 * 所以上移 / 下移、添加、导入这些地方不用各自去改 ot。
 *
 * 旧格式（键 "list"：只有标题和网址的 JSON 数组）读取时自动兼容：旧书签都在最外层，没有添加时间和打开时间；
 * 第一次保存后就写成新格式，旧键保留不动。
 */
class BookmarkStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("bookmarks", Context.MODE_PRIVATE)

    data class Snapshot(val currentText: String?, val legacyText: String?)

    /** 分离偏好读取与 JSON 解析，允许浏览器调度器在两阶段之间让出执行权。 */
    fun readSnapshot(): Snapshot = Snapshot(
        prefs.getString(KEY_DATA, null),
        prefs.getString(KEY_OLD, null)
    )

    fun load(): BookmarkData = parse(readSnapshot())

    fun parse(snapshot: Snapshot): BookmarkData {
        val items = ArrayList<Bookmark>()
        val folders = ArrayList<BookmarkFolder>()
        val text = snapshot.currentText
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
                                o.optLong("added", 0L), o.optLong("opened", 0L), o.optLong("ot", 0L),
                                if (o.has("parentId") && !o.isNull("parentId")) o.getString("parentId") else null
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
                                o.optLong("added", 0L), o.optLong("opened", 0L), o.optLong("ot", 0L), o.optBoolean("isNew", false)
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
            val old = snapshot.legacyText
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
        // 清理无效父目录引用；旧格式没有 parentId，自动作为根目录读取。
        val ids = folders.mapTo(HashSet()) { it.id }
        for (f in folders) if (f.parentId != null && (f.parentId !in ids || f.parentId == f.id)) f.parentId = null
        // 书签指向一个不存在的文件夹时放回最外层，免得它在界面里消失
        for (b in items) {
            val f = b.folder
            if (f != null && f !in ids) b.folder = null
        }
        fixOt(items, { it.added }, { it.ot }, { b, v -> b.ot = v })
        fixOt(folders, { it.added }, { it.ot }, { f, v -> f.ot = v })
        return BookmarkData(items, folders)
    }

    fun save(items: List<Bookmark>, folders: List<BookmarkFolder>) {
        fixOt(items, { it.added }, { it.ot }, { b, v -> b.ot = v })
        fixOt(folders, { it.added }, { it.ot }, { f, v -> f.ot = v })
        val ia = JSONArray()
        for (b in items) {
            val o = JSONObject()
            o.put("title", b.title)
            o.put("url", b.url)
            if (b.folder != null) o.put("folder", b.folder)
            o.put("added", b.added)
            o.put("opened", b.opened)
            o.put("ot", b.ot)
            o.put("isNew", b.isNew)
            ia.put(o)
        }
        val fa = JSONArray()
        for (f in folders) {
            val o = JSONObject()
            o.put("id", f.id)
            o.put("name", f.name)
            o.put("added", f.added)
            o.put("opened", f.opened)
            o.put("ot", f.ot)
            if (f.parentId != null) o.put("parentId", f.parentId)
            fa.put(o)
        }
        val root = JSONObject()
        root.put("items", ia)
        root.put("folders", fa)
        val encoded = root.toString()
        // 同步前会调用 save 来对齐 ot；若规范化后的内容与磁盘完全一致，不做无效写入。
        if (prefs.getString(KEY_DATA, null) != encoded) {
            prefs.edit().putString(KEY_DATA, encoded).apply()
        }
    }

    /**
     * 让 ot 和列表顺序一致：缺 ot 的先用添加时间补上，所有值从大到小排好依次分给列表里的每个位置
     * （每个位置拿到的值只和位置有关，所以上下移动 = 两条交换 ot），再把相等的错开 1 毫秒（最小 1）。
     * 只在读取和保存时做一次，O(n log n)。
     */
    private fun <T> fixOt(list: List<T>, added: (T) -> Long, get: (T) -> Long, set: (T, Long) -> Unit) {
        if (list.isEmpty()) return
        val vals = LongArray(list.size) { i ->
            val o = get(list[i])
            if (o > 0L) o else maxOf(added(list[i]), 1L)
        }
        vals.sortDescending()
        for (i in 1 until vals.size) {
            if (vals[i] >= vals[i - 1]) vals[i] = maxOf(vals[i - 1] - 1L, 1L)
        }
        for (i in list.indices) set(list[i], vals[i])
    }

    private companion object {
        const val KEY_OLD = "list"
        const val KEY_DATA = "data"
    }
}
