package com.example.multiaccount

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * 历史记录：按账号分开保存（和账号隔离的初衷一致），最新的在最前面，同一账号下相同网址只留一条。
 * 一共最多保留 MAX 条，超出的丢掉最旧的。
 *
 * 存在 SQLite（history.db）里。列表读进内存后，每次记录只改内存并记下是哪一条；
 * Activity 退到后台时（saveIfDirty）只把变化的那几条写进数据库。
 *
 * SharedPreferences `history` 的 `list`（旧版的存储格式）现在只是“待导入”入口：
 * 旧版升级和备份恢复都写在这里，下次创建 History 时整份导入数据库，成功后删掉。
 */
class History(context: Context) {

    class Entry(val envId: String, val url: String, var title: String, var time: Long, var visits: Int = 1)

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val list = ArrayList<Entry>()
    private val index = HashMap<String, Entry>()
    /** 上次写盘后新增 / 改过的记录。 */
    private val changed = LinkedHashMap<String, Entry>()
    /** 上次写盘后删掉的记录。 */
    private val removed = HashMap<String, Entry>()
    /** 导入数据库失败时为 true：这次继续按旧方式整份写 SharedPreferences，下次启动再导入。 */
    private var legacyMode = false

    private fun keyOf(envId: String, url: String) = envId + "\u0000" + url

    private fun reindex() {
        index.clear()
        for (e in list) index.getOrPut(keyOf(e.envId, e.url)) { e }
    }

    private val pendingRecordsLock = Any()
    private val pendingRecords = ArrayList<Entry>()

    @Volatile
    private var loaded = false

    /** 只读状态；联想可在历史尚未加载时跳过它，避免输入事件同步触发数据库读取。 */
    val isLoaded: Boolean
        get() = loaded

    /** 首次读取由 BrowserActivity 的空闲调度任务执行；网页完成回调不等待这次读取。 */
    private fun ensureLoaded() {
        if (loaded) return
        // 读库前等排队中的写入落盘（必须在锁外等：写入线程也要拿锁）
        drain()
        synchronized(this) {
            if (loaded) return
            val pending = prefs.getString(KEY, null)
            val imported = pending?.let { parse(it) }
            if (imported != null) {
                list.addAll(imported)
                reindex()
                legacyMode = !importAll(imported)
            } else {
                list.addAll(readDatabase(app))
                reindex()
            }
            // 加载期间到达的网页完成事件按发生顺序合并，避免丢失或覆盖新记录。
            synchronized(pendingRecordsLock) {
                for (entry in pendingRecords) applyRecord(entry)
                pendingRecords.clear()
                loaded = true
            }
        }
    }

    /** 由浏览器低优先级调度任务调用；不在构造 History 时抢占冷启动资源。 */
    fun preload() {
        ensureLoaded()
    }

    /** 旧格式 JSON → 记录（去掉重复、最多 MAX 条）；内容损坏返回 null。 */
    private fun parse(text: String): List<Entry>? = try {
        val arr = JSONArray(text)
        val seen = HashSet<String>()
        val result = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            if (result.size >= MAX) break
            val o = arr.getJSONObject(i)
            val e = Entry(o.getString("env"), o.getString("url"), o.optString("title", ""), o.optLong("time", 0L), o.optInt("visits", 1))
            if (seen.add(keyOf(e.envId, e.url))) result.add(e)
        }
        result
    } catch (e: Exception) {
        null
    }

    /** 用这份记录整份替换数据库内容（只在升级 / 恢复备份后做一次）。 */
    private fun importAll(entries: List<Entry>): Boolean = try {
        val db = database(app).writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE, null, null)
            // 倒着写：同一时间的记录，排在前面的 rowid 更大，读出来顺序不变
            for (i in entries.indices.reversed()) write(db, entries[i])
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        prefs.edit().remove(KEY).commit()
        true
    } catch (e: Exception) {
        false
    }

    /** 全部记录（最新在前），只读。 */
    fun all(): List<Entry> {
        ensureLoaded()
        return list
    }

    /** 网页问“这些链接访问过没有”：只查这个账号；历史还没读进内存时返回 null，不为此读数据库。 */
    fun visited(envId: String, urls: Array<out String>): BooleanArray? {
        if (!loaded) return null
        synchronized(this) {
            return BooleanArray(urls.size) { index.containsKey(keyOf(envId, urls[it])) }
        }
    }

    /** 一次页面加载完成：首次读取尚未结束时只排队，不让网页完成回调等待磁盘操作。 */
    fun record(envId: String, url: String, title: String?) {
        val entry = Entry(envId, url, title?.takeIf { it.isNotBlank() } ?: "", System.currentTimeMillis())
        synchronized(pendingRecordsLock) {
            if (!loaded) {
                pendingRecords.add(entry)
                return
            }
        }
        synchronized(this) {
            applyRecord(entry)
        }
    }

    /** 只改已有记录的标题；没有这条记录时什么都不做。 */
    fun updateTitle(envId: String, url: String, title: String) {
        synchronized(pendingRecordsLock) {
            if (!loaded) {
                for (e in pendingRecords) if (e.envId == envId && e.url == url) e.title = title
                return
            }
        }
        synchronized(this) {
            val entry = index[keyOf(envId, url)] ?: return
            if (entry.title == title) return
            entry.title = title
            markChanged(entry)
        }
    }

    /** 调用方持有 this 锁；按记录发生时间更新内存列表和待写集合。 */
    private fun applyRecord(entry: Entry) {
        val key = keyOf(entry.envId, entry.url)
        var current = index[key]
        if (current != null) {
            if (entry.title.isNotBlank()) current.title = entry.title
            current.time = entry.time
            // 连续刷新同一页不重复计数
            if (list.firstOrNull() !== current) current.visits++
            if (list.firstOrNull() !== current) {
                list.remove(current)
                list.add(0, current)
            }
        } else {
            current = entry
            list.add(0, current)
            index[key] = current
        }
        markChanged(current)
        while (list.size > MAX) forget(list.removeAt(list.size - 1))
    }

    fun remove(entry: Entry) {
        ensureLoaded()
        synchronized(this) {
            if (list.remove(entry)) forget(entry)
        }
        // 删除是用户主动操作：立即写盘，不能等退到后台（进程先被杀的话删掉的记录会回来）
        saveIfDirty()
    }

    private fun markChanged(entry: Entry) {
        val key = keyOf(entry.envId, entry.url)
        removed.remove(key)
        changed[key] = entry
    }

    private fun forget(entry: Entry) {
        val key = keyOf(entry.envId, entry.url)
        if (index[key] === entry) index.remove(key)
        changed.remove(key)
        removed[key] = entry
    }

    private fun removeWhere(match: (Entry) -> Boolean) {
        ensureLoaded()
        synchronized(this) {
            val iterator = list.iterator()
            while (iterator.hasNext()) {
                val e = iterator.next()
                if (match(e)) {
                    iterator.remove()
                    forget(e)
                }
            }
        }
        // 清空历史 / 删除账号：立即写盘
        saveIfDirty()
    }

    /** 清空一个账号的历史。 */
    fun clear(envId: String) = removeWhere { it.envId == envId }

    /** 账号被删除时，连带删掉它的历史。 */
    fun removeEnvs(ids: Collection<String>) = removeWhere { it.envId in ids }

    /** 同步合并后换成这份列表（调用方保证已按时间从新到旧排好、不超过 MAX）；只写有差别的记录。 */
    fun replaceAll(entries: List<Entry>) {
        ensureLoaded()
        synchronized(this) {
            val old = HashMap(index)
            list.clear()
            list.addAll(entries)
            reindex()
            for ((key, e) in index) {
                val before = old.remove(key)
                // 访问次数只记在本机，同步合并不能把它清掉
                if (before != null && before.visits > e.visits) e.visits = before.visits
                if (before == null || before.title != e.title || before.time != e.time) markChanged(e)
            }
            for (e in old.values) forget(e)
        }
        saveIfDirty()
    }

    /** 有待写的改动时交给写库线程；不在调用线程做磁盘事务。 */
    fun saveIfDirty() {
        val hasPendingRecords = synchronized(pendingRecordsLock) { pendingRecords.isNotEmpty() }
        if (!hasPendingRecords) {
            synchronized(this) {
                if (changed.isEmpty() && removed.isEmpty()) return
            }
        }
        writer.execute { runCatching { flush() } }
    }

    /**
     * 只在写库线程跑：先在锁内取得不可变数据副本，再在锁外执行磁盘事务。
     * 保存期间新到达的 record / 删除操作不会被旧快照的 clear() 误清掉。
     */
    private fun flush() {
        // 退出前确保加载期间排队的记录也被合并并写盘。
        ensureLoaded()

        val changedSnapshot: List<Entry>
        val removedSnapshot: List<Entry>
        val legacySnapshot: String?
        synchronized(this) {
            if (changed.isEmpty() && removed.isEmpty()) return
            changedSnapshot = changed.values.map { Entry(it.envId, it.url, it.title, it.time, it.visits) }
            removedSnapshot = removed.values.map { Entry(it.envId, it.url, it.title, it.time, it.visits) }
            legacySnapshot = if (legacyMode) toJson(list.map {
                Entry(it.envId, it.url, it.title, it.time, it.visits)
            }) else null
        }

        try {
            if (legacySnapshot != null) {
                prefs.edit().putString(KEY, legacySnapshot).apply()
            } else {
                val db = database(app).writableDatabase
                db.beginTransaction()
                try {
                    for (e in removedSnapshot) {
                        db.delete(TABLE, "env=? AND url=?", arrayOf(e.envId, e.url))
                    }
                    for (e in changedSnapshot) write(db, e)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            // 只清除与本次成功写入完全一致的版本；并发期间更新过的记录继续保留待写。
            synchronized(this) {
                for (saved in changedSnapshot) {
                    val key = keyOf(saved.envId, saved.url)
                    val current = changed[key]
                    if (current != null && current.title == saved.title && current.time == saved.time) {
                        changed.remove(key)
                    }
                }
                for (saved in removedSnapshot) {
                    val key = keyOf(saved.envId, saved.url)
                    val current = removed[key]
                    if (current != null && current.title == saved.title && current.time == saved.time) {
                        removed.remove(key)
                    }
                }
            }
        } catch (e: Exception) {
            // 写失败：快照对应的改动仍留在集合中，下次退到后台时重试。
        }
    }

    private class Helper(context: Context) : SQLiteOpenHelper(context, DB, null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE $TABLE(env TEXT NOT NULL,url TEXT NOT NULL,title TEXT NOT NULL," +
                    "time INTEGER NOT NULL,visits INTEGER NOT NULL DEFAULT 1,PRIMARY KEY(env,url))"
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) db.execSQL("ALTER TABLE $TABLE ADD COLUMN visits INTEGER NOT NULL DEFAULT 1")
        }
    }

    companion object {
        private const val PREFS = "history"
        private const val KEY = "list"
        private const val DB = "history.db"
        private const val TABLE = "history"
        const val MAX = 500

        @Volatile
        private var helper: Helper? = null

        @Volatile
        private var writerThread: Thread? = null
        private val writer = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "history-write").also { writerThread = it }
        }

        /** 等排队中的写入做完；写库线程自己调用时直接返回。 */
        private fun drain() {
            if (Thread.currentThread() === writerThread) return
            runCatching { writer.submit(Runnable { }).get() }
        }

        private fun database(context: Context): SQLiteOpenHelper = helper ?: synchronized(this) {
            helper ?: Helper(context.applicationContext).also { helper = it }
        }

        private fun write(db: SQLiteDatabase, e: Entry) {
            val values = ContentValues(4)
            values.put("env", e.envId)
            values.put("url", e.url)
            values.put("title", e.title)
            values.put("time", e.time)
            values.put("visits", e.visits)
            db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }

        private fun readDatabase(context: Context): List<Entry> {
            val result = ArrayList<Entry>()
            try {
                database(context).readableDatabase.query(
                    TABLE, arrayOf("env", "url", "title", "time", "visits"), null, null, null, null,
                    "time DESC, rowid DESC", MAX.toString()
                ).use {
                    while (it.moveToNext()) result.add(Entry(it.getString(0), it.getString(1), it.getString(2), it.getLong(3), it.getInt(4)))
                }
            } catch (e: Exception) {
                result.clear()
            }
            return result
        }

        private fun toJson(entries: List<Entry>): String {
            val arr = JSONArray()
            for (e in entries) {
                val o = JSONObject()
                o.put("env", e.envId)
                o.put("url", e.url)
                o.put("title", e.title)
                o.put("time", e.time)
                o.put("visits", e.visits)
                arr.put(o)
            }
            return arr.toString()
        }

        /** 备份用：当前全部历史（旧格式 JSON）。还有没导入的内容时以它为准。读数据库失败会抛异常，备份随之中止。 */
        fun exportJson(context: Context): String {
            val app = context.applicationContext
            drain()
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { return it }
            val result = ArrayList<Entry>()
            database(app).readableDatabase.query(
                TABLE, arrayOf("env", "url", "title", "time", "visits"), null, null, null, null,
                "time DESC, rowid DESC"
            ).use {
                while (it.moveToNext()) result.add(Entry(it.getString(0), it.getString(1), it.getString(2), it.getLong(3), it.getInt(4)))
            }
            return toJson(result)
        }
    }
}
