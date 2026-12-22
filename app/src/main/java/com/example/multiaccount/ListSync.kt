package com.example.multiaccount

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 书签 / 历史在多台设备之间同步（走坚果云，由用户点列表页的同步按钮触发，没有任何后台工作）。
 *
 * 每台设备在云端 zhi-wen-browser/sync/ 里只写自己的文件（bm-<设备>.zws = 书签和文件夹，hist-<设备>.zws = 历史），
 * 从不改别人的。文件里是一批“记录”：每条记录有 key、修改时间 mt、是否已删除；合并规则只有一条：
 * 同一个 key 谁的 mt 大听谁的，一样大时“已删除”优先，再一样大保留本机的。所以顺序无关、重复合并结果不变。
 *
 * 删除靠“上次同步时的样子”（meta，存在 sync_state，不进备份）：同步时拿现在的列表和 meta 对比，
 * 少了的记成已删除（保留 30 天），改了标题 / 文件夹的刷新 mt。不用改书签 / 历史本身的存储格式。
 *
 * 排序：同步当前书签排序模式，以及书签 / 文件夹的手动位置 ot 和上次打开时间 opened。
 * 这些字段变化会刷新记录修改时间；合并时同一记录按修改时间解决冲突，随后把云端位置和排序模式应用到本机。
 * 自动排序不会清除 ot，切回手动排序仍能恢复手动位置。
 *
 * 加密：文件是 gzip 后用 AES-256-GCM 加密，密钥由坚果云应用密码加固定盐 PBKDF2 得到（几台设备填同一个坚果云账号和
 * 应用密码就行，不用另外输口令）。换了应用密码后，别的设备用旧密码写的文件解不开，会跳过并提示，各设备同步一次就恢复。
 */
object ListSync {
    const val K_BM = 0
    const val K_FOLDER = 1
    const val K_HIST = 2
    const val K_SORT = 3

    private const val DEAD_KEEP_MS = 30L * 24 * 3600 * 1000
    private const val MAGIC = "ZWS1"
    private const val FILE_LIMIT = 8 * 1024 * 1024
    private const val PLAIN_LIMIT = 32 * 1024 * 1024

    /**
     * key：书签 "b:" + 网址；文件夹 "f:" + 名称；历史 "h:" + 账号名称 + "\n" + 网址。
     * owner：书签所在文件夹的名称（最外层为 null）。title：书签 / 历史的标题，文件夹的名称。
     * mt：修改时间；历史的 mt 就是最近一次访问时间。added / ot：书签和文件夹的添加时间、手动顺序时间。
     */
    class Rec(
        val key: String,
        val kind: Int,
        val mt: Long,
        val dead: Boolean,
        val title: String = "",
        val owner: String? = null,
        val added: Long = 0L,
        val ot: Long = 0L,
        val opened: Long = 0L
    )

    class Meta(val mt: Long, val fp: String, val dead: Boolean)

    class Applied {
        var added = 0
        var updated = 0
        var removed = 0
    }

    class Outcome(val merged: Map<String, Rec>, val badFiles: Int, val uploaded: Boolean)

    // ---------- 本机状态（不进备份） ----------

    class State(context: Context) {
        private val prefs = context.applicationContext.getSharedPreferences("sync_state", Context.MODE_PRIVATE)

        fun device(): String {
            prefs.getString("dev", null)?.let { if (it.isNotEmpty()) return it }
            val b = ByteArray(4)
            SecureRandom().nextBytes(b)
            val id = b.joinToString("") { "%02x".format(it) }
            prefs.edit().putString("dev", id).apply()
            return id
        }

        fun meta(history: Boolean): Map<String, Meta> {
            val text = prefs.getString(if (history) "hist_meta" else "bm_meta", null) ?: return emptyMap()
            val out = HashMap<String, Meta>()
            try {
                val root = JSONObject(text)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val a = root.getJSONArray(k)
                    out[k] = Meta(a.getLong(0), a.getString(1), a.getInt(2) == 1)
                }
            } catch (e: Exception) {
                out.clear()
            }
            return out
        }

        fun saveMeta(history: Boolean, meta: Map<String, Meta>) {
            val root = JSONObject()
            for ((k, m) in meta) root.put(k, JSONArray().put(m.mt).put(m.fp).put(if (m.dead) 1 else 0))
            prefs.edit().putString(if (history) "hist_meta" else "bm_meta", root.toString()).apply()
        }

        /** 从备份恢复后调用：本机数据被整份换掉，之前记的同步状态作废。 */
        fun clearMeta() {
            prefs.edit().remove("bm_meta").remove("hist_meta").remove("bm_up").remove("hist_up").apply()
        }

        fun lastUpload(history: Boolean): String =
            prefs.getString(if (history) "hist_up" else "bm_up", null) ?: ""

        fun saveUpload(history: Boolean, hash: String) {
            prefs.edit().putString(if (history) "hist_up" else "bm_up", hash).apply()
        }
    }

    // ---------- key 的拆解 ----------

    private fun kindOf(key: String): Int = when (key[0]) {
        'b' -> K_BM
        'f' -> K_FOLDER
        's' -> K_SORT
        else -> K_HIST
    }

    private fun validKey(key: String): Boolean =
        key.length > 2 && key[1] == ':' && (key[0] == 'b' || key[0] == 'f' || key[0] == 's' || (key[0] == 'h' && key.indexOf('\n') > 2))

    /** 书签的网址 / 历史的网址 / 文件夹的名称。 */
    fun nameOf(key: String): String = when (key[0]) {
        'h' -> key.substring(key.indexOf('\n') + 1)
        'f' -> if (key.indexOf('\n') >= 0) key.substringAfterLast('\n') else key.substring(2)
        else -> key.substring(2)
    }

    /** 历史记录里的账号名称。 */
    private fun envOf(key: String): String = key.substring(2, key.indexOf('\n'))

    private fun fpOf(title: String, owner: String?): String = (title + "\u0001" + (owner ?: "")).hashCode().toString()

    private fun folderPath(id: String?, folders: List<BookmarkFolder>): String? {
        if (id == null) return null
        val byId = folders.associateBy { it.id }
        val parts = ArrayList<String>()
        val seen = HashSet<String>()
        var f = byId[id]
        while (f != null && seen.add(f.id)) {
            parts.add(f.name)
            f = f.parentId?.let { byId[it] }
        }
        return parts.asReversed().joinToString("\n").takeIf { parts.isNotEmpty() }
    }

    /** 一次建立 ID → 路径索引，避免同步应用时每条记录都重新扫描文件夹列表。 */
    private fun buildFolderPathIndex(folders: List<BookmarkFolder>): HashMap<String, String> {
        val byId = HashMap<String, BookmarkFolder>(folders.size)
        for (folder in folders) byId[folder.id] = folder
        val paths = HashMap<String, String>(folders.size)
        fun resolve(id: String, visiting: MutableSet<String>): String? {
            paths[id]?.let { return it }
            val folder = byId[id] ?: return null
            if (!visiting.add(id)) return null
            val parent = folder.parentId?.let { resolve(it, visiting) }
            visiting.remove(id)
            val path = if (folder.parentId == null || parent != null) {
                if (parent == null) folder.name else "$" + "{parent}\\n" + "$" + "{folder.name}"
            } else return null
            paths[id] = path
            return path
        }
        for (folder in folders) resolve(folder.id, HashSet())
        return paths
    }

    // ---------- 本机记录：现在的列表 + 上次同步时的样子 ----------

    private fun stamp(m: Meta?, fp: String, base: Long, now: Long): Long = when {
        m == null -> base
        m.dead -> maxOf(base, m.mt + 1)
        m.fp != fp -> maxOf(now, m.mt + 1)
        else -> m.mt
    }

    private fun addDeleted(out: MutableList<Rec>, seen: Set<String>, meta: Map<String, Meta>, now: Long, skip: (Meta) -> Boolean) {
        for ((key, m) in meta) {
            if (key in seen || key.length < 3) continue
            if (m.dead) {
                if (now - m.mt <= DEAD_KEEP_MS) out.add(deletedRec(key, m.mt))
            } else if (!skip(m)) {
                out.add(deletedRec(key, maxOf(now, m.mt + 1)))
            }
        }
    }

    private fun deletedRec(key: String, mt: Long): Rec {
        val kind = kindOf(key)
        val parent = if (kind == K_FOLDER) {
            key.substring(2).substringBeforeLast('\n', "").takeIf { it.isNotEmpty() }
        } else null
        return Rec(key, kind, mt, true, if (kind == K_FOLDER) nameOf(key) else "", parent)
    }

    fun bookmarkRecords(items: List<Bookmark>, folders: List<BookmarkFolder>, meta: Map<String, Meta>, now: Long, sort: Int, sortChangedAt: Long): List<Rec> {
        val out = ArrayList<Rec>()
        val seen = HashSet<String>()
        val pathById = HashMap<String, String>()
        for (f in folders) {
            val parentPath = f.parentId?.let { pathById[it] }
            val key = if (parentPath == null) "f:" + f.name else "f:" + parentPath + "\n" + f.name
            if (!seen.add(key)) continue
            pathById[f.id] = if (parentPath == null) f.name else "$parentPath\n${f.name}"
            val fp = (parentPath ?: "") + "\u0001" + f.ot + "\u0001" + f.opened
            // 旧格式没有 added；用稳定的低基准初始化，不能把升级后的首次同步伪装成刚编辑。
            val mt = stamp(meta[key], fp, if (f.added > 0) f.added else 1L, now)
            out.add(Rec(key, K_FOLDER, mt, false, f.name, parentPath, f.added, f.ot, f.opened))
        }
        for (b in items) {
            val key = "b:" + b.url
            if (!seen.add(key)) continue
            val owner = b.folder?.let { pathById[it] }
            // 最近打开时间是独立的活动字段，不应把它伪装成内容编辑时间；
            // 否则设备 B 只打开书签就可能用旧标题覆盖设备 A 的改名。
            val fp = fpOf(b.title, owner) + "\u0001" + b.ot
            val previous = meta[key]
            // 兼容上一版把 opened 也放进 fingerprint 的格式；迁移时沿用原 mt，
            // 不把所有已有书签一次性标成“刚修改”。
            val legacyPrefix = fp + "\u0001"
            val hasLegacyOpenedField = previous != null && !previous.dead &&
                previous.fp.startsWith(legacyPrefix) &&
                previous.fp.substring(legacyPrefix.length).toLongOrNull() != null
            val mt = if (hasLegacyOpenedField) previous!!.mt
                else stamp(previous, fp, if (b.added > 0) b.added else 1L, now)
            out.add(Rec(key, K_BM, mt, false, b.title, owner, b.added, b.ot, b.opened))
        }
        val sortKey = "s:bookmark-sort"
        seen.add(sortKey)
        val sortValue = sort.toString()
        val sortMt = meta[sortKey]?.let { stamp(it, sortValue, now, now) } ?: maxOf(sortChangedAt, 1L)
        out.add(Rec(sortKey, K_SORT, sortMt, false, sortValue))
        addDeleted(out, seen, meta, now) { false }
        return out
    }

    /**
     * envName：账号 id → 账号名称。历史靠账号名称对应（各设备的账号 id 是随机的）。
     * 因为总数超过 max 条时最旧的会被挤掉，这些“挤掉”的不能当成用户删除：比本机现有最旧一条还旧的，不记删除。
     */
    fun historyRecords(entries: List<History.Entry>, envName: Map<String, String>, meta: Map<String, Meta>, now: Long, max: Int): List<Rec> {
        val out = ArrayList<Rec>()
        val seen = HashSet<String>()
        var oldest = Long.MAX_VALUE
        for (e in entries) {
            val name = envName[e.envId] ?: continue
            val key = "h:" + name + "\n" + e.url
            if (e.time < oldest) oldest = e.time
            if (!seen.add(key)) continue
            out.add(Rec(key, K_HIST, maxOf(e.time, 1L), false, e.title))
        }
        val full = entries.size >= max
        addDeleted(out, seen, meta, now) { m -> full && m.mt <= oldest }
        return out
    }

    // ---------- 合并 ----------

    fun merge(local: List<Rec>, remotes: List<List<Rec>>, now: Long): LinkedHashMap<String, Rec> {
        val out = LinkedHashMap<String, Rec>()
        fun put(r: Rec) {
            if (r.dead && now - r.mt > DEAD_KEEP_MS) return
            val c = out[r.key]
            if (c == null) {
                out[r.key] = r
                return
            }
            val winner = when {
                r.mt > c.mt -> r
                r.mt < c.mt -> c
                r.dead && !c.dead -> r
                c.dead && !r.dead -> c
                r.kind == K_SORT && !r.dead && !c.dead && r.title > c.title -> r
                else -> c
            }
            // opened 是独立的单调活动时间：保留最新值，但不让“仅打开”覆盖标题/归属字段。
            out[r.key] = if (!winner.dead && winner.kind == K_BM) {
                Rec(winner.key, winner.kind, winner.mt, false, winner.title, winner.owner,
                    winner.added, winner.ot, maxOf(c.opened, r.opened))
            } else winner
        }
        for (r in local) put(r)
        for (list in remotes) for (r in list) put(r)
        return out
    }

    // ---------- 文件：JSON → gzip → AES-GCM ----------

    private fun toJson(recs: Collection<Rec>): String {
        val arr = JSONArray()
        for (r in recs.sortedBy { it.key }) {
            val o = JSONObject()
            o.put("k", r.key)
            o.put("m", r.mt)
            if (r.dead) {
                o.put("x", 1)
                // 子文件夹删除墓碑必须携带父路径；否则另一台设备无法区分根目录同名文件夹。
                if (r.kind == K_FOLDER && r.owner != null) o.put("o", r.owner)
            } else {
                if (r.title.isNotEmpty()) o.put("t", r.title)
                if (r.owner != null) o.put("o", r.owner)
                if (r.added != 0L) o.put("a", r.added)
                if (r.ot != 0L) o.put("p", r.ot)
                if (r.opened != 0L) o.put("u", r.opened)
            }
            arr.put(o)
        }
        return JSONObject().put("v", 1).put("r", arr).toString()
    }

    private fun fromJson(text: String): List<Rec>? = try {
        val root = JSONObject(text)
        if (root.optInt("v", 0) != 1) {
            null
        } else {
            val arr = root.getJSONArray("r")
            val out = ArrayList<Rec>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val key = o.getString("k")
                if (!validKey(key)) continue
                out.add(
                    Rec(
                        key, kindOf(key), o.getLong("m"), o.optInt("x", 0) == 1,
                        o.optString("t", ""),
                        if (o.has("o") && !o.isNull("o")) o.getString("o")
                        else if (kindOf(key) == K_FOLDER && o.optInt("x", 0) == 1)
                            key.substring(2).substringBeforeLast('\n', "").takeIf { it.isNotEmpty() }
                        else null,
                        o.optLong("a", 0L), o.optLong("p", 0L), o.optLong("u", 0L)
                    )
                )
            }
            out
        }
    } catch (e: Exception) {
        null
    }

    private fun deriveKey(pass: String): SecretKey {
        val spec = PBEKeySpec(pass.toCharArray(), "zhi-wen-browser-sync-v1".toByteArray(Charsets.UTF_8), 100_000, 256)
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }

    private fun seal(json: String, key: SecretKey): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key)
        return MAGIC.toByteArray(Charsets.US_ASCII) + c.iv + c.doFinal(bos.toByteArray())
    }

    private fun readLimited(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > PLAIN_LIMIT) throw IOException("too large")
            out.write(buffer, 0, n)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** 解不开（密钥不对、文件损坏、格式不认识）返回 null。 */
    private fun unseal(data: ByteArray, key: SecretKey): List<Rec>? = try {
        if (data.size < 4 + 12 + 16 || String(data, 0, 4, Charsets.US_ASCII) != MAGIC) {
            null
        } else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 4, 12))
            val gz = c.doFinal(data, 16, data.size - 16)
            fromJson(GZIPInputStream(ByteArrayInputStream(gz)).use { readLimited(it) })
        }
    } catch (e: Exception) {
        null
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    // ---------- 联网：只在用户点同步按钮时、在后台线程里调用 ----------

    /**
     * 列一次目录 → 下载别的设备的文件并解开 → 和本机记录合并 → 合并结果变了才上传自己的文件。
     * knownEnvs：历史同步时本机有的账号名称，别的账号的历史记录跳过（不自动建账号）；书签同步传 null。
     */
    fun run(
        cfg: CloudSync.Config, state: State, history: Boolean, local: List<Rec>, now: Long, knownEnvs: Set<String>?
    ): Outcome {
        val key = deriveKey(cfg.pass)
        val prefix = if (history) "hist-" else "bm-"
        val self = state.device()
        val selfName = "$prefix$self.zws"

        CloudSync.ensureSyncDir(cfg)
        val names = CloudSync.listSync(cfg)
        val remotes = ArrayList<List<Rec>>()
        var bad = 0
        for (n in names) {
            if (!n.startsWith(prefix) || n == selfName) continue
            val bytes = CloudSync.getSync(cfg, n, FILE_LIMIT) ?: continue
            val recs = unseal(bytes, key)
            if (recs == null) bad++ else remotes.add(recs)
        }

        val merged = merge(local, remotes, now)
        if (history && knownEnvs != null) {
            merged.values.removeAll { !it.dead && envOf(it.key) !in knownEnvs }
        }

        val json = toJson(merged.values)
        val hash = sha256(json)
        var uploaded = false
        if (hash != state.lastUpload(history) || selfName !in names) {
            CloudSync.putSync(cfg, selfName, seal(json, key))
            state.saveUpload(history, hash)
            uploaded = true
        }
        return Outcome(merged, bad, uploaded)
    }

    // ---------- 把合并结果放回本机（主线程） ----------

    private val byOtDesc = compareByDescending<Rec> { it.ot }.thenBy { it.key }

    /** 本机已有的书签 / 文件夹位置不动，只更新标题和所在文件夹、删除被删的；云端新来的按 ot 插到对应位置。 */
    fun applyBookmarks(
        merged: Map<String, Rec>, local: List<Rec>,
        items: MutableList<Bookmark>, folders: MutableList<BookmarkFolder>, now: Long
    ): Applied {
        val a = Applied()
        val localByKey = HashMap<String, Rec>()
        for (r in local) localByKey[r.key] = r

        val folderRecords = merged.values.filter { it.kind == K_FOLDER }
        val folderPaths = buildFolderPathIndex(folders)
        val foldersByPath = HashMap<String, BookmarkFolder>(folders.size)
        for (folder in folders) folderPaths[folder.id]?.let { foldersByPath[it] = folder }
        // 先按路径深度删除；索引查找为 O(1)，不再对每条墓碑扫描整份文件夹列表。
        for (r in folderRecords.filter { it.dead }.sortedByDescending { (it.owner?.count { ch -> ch == '\n' } ?: -1) }) {
            if (localByKey[r.key] === r) continue
            val name = r.title.ifBlank { nameOf(r.key) }
            val path = if (r.owner == null) name else r.owner + "\n" + name
            val f = foldersByPath.remove(path)
            if (f != null) {
                folders.remove(f)
                a.removed++
            }
        }
        // 新建 / 更新父文件夹优先；子文件夹只有在父级确实存在时才应用，绝不降级到根目录。
        for (r in folderRecords.filter { !it.dead }.sortedWith(
            compareBy<Rec> { (it.owner?.count { ch -> ch == '\n' } ?: -1) + 1 }.thenByDescending { it.ot }.thenBy { it.key }
        )) {
            if (localByKey[r.key] === r) continue
            val name = r.title.ifBlank { nameOf(r.key) }
            val parent = r.owner
            val parentFolder = parent?.let { foldersByPath[it] }
            if (parent != null && parentFolder == null) continue
            val parentId = parentFolder?.id
            val path = if (parent == null) name else parent + "\n" + name
            val f = foldersByPath[path]
            if (f == null) {
                val ot = r.ot.coerceIn(1L, maxOf(now, 1L))
                val idx = folders.indexOfFirst { it.parentId == parentId && it.ot < ot }.let { if (it < 0) folders.size else it }
                val added = BookmarkFolder(BookmarkFolder.newId(), name, r.added, r.opened, ot, parentId)
                folders.add(idx, added)
                foldersByPath[path] = added
                a.added++
            } else {
                f.ot = r.ot.coerceAtLeast(1L)
                f.opened = maxOf(f.opened, r.opened)
            }
        }

        val itemsByUrl = HashMap<String, Bookmark>(items.size)
        for (item in items) itemsByUrl.putIfAbsent(item.url, item)
        for (r in merged.values.filter { it.kind == K_BM }.sortedWith(byOtDesc)) {
            if (localByKey[r.key] === r) continue
            val url = nameOf(r.key)
            val b = itemsByUrl[url]
            if (r.dead) {
                if (b != null) {
                    items.remove(b)
                    itemsByUrl.remove(url)
                    a.removed++
                }
                continue
            }
            val fid = r.owner?.let { path -> foldersByPath[path]?.id }
            if (b == null) {
                val ot = r.ot.coerceIn(1L, maxOf(now, 1L))
                val idx = items.indexOfFirst { it.ot < ot }.let { if (it < 0) items.size else it }
                val added = Bookmark(r.title, url, fid, r.added, r.opened, ot)
                items.add(idx, added)
                itemsByUrl[url] = added
                a.added++
            } else if (b.title != r.title || b.folder != fid || b.ot != r.ot || b.opened != r.opened) {
                b.title = r.title
                b.folder = fid
                b.ot = r.ot.coerceAtLeast(1L)
                b.opened = r.opened
                a.updated++
            }
        }

        // 文件夹被删掉后，里面还活着的书签放回最外层
        items.sortWith(compareByDescending<Bookmark> { it.ot }.thenBy { it.url })
        folders.sortWith(compareByDescending<BookmarkFolder> { it.ot }.thenBy { it.name })
        val ids = HashSet<String>()
        for (f in folders) ids.add(f.id)
        for (b in items) {
            val f = b.folder
            if (f != null && f !in ids) b.folder = null
        }
        return a
    }

    /** 合并结果放回本机之后，记下“这次同步时的样子”，下次对比用。 */
    fun finishBookmarks(state: State, merged: Map<String, Rec>, items: List<Bookmark>, folders: List<BookmarkFolder>) {
        val pathById = HashMap<String, String>()
        val folderKeys = HashSet<String>()
        for (f in folders) {
            val parent = f.parentId?.let { pathById[it] }
            pathById[f.id] = if (parent == null) f.name else "$parent\n${f.name}"
            folderKeys.add(if (parent == null) "f:" + f.name else "f:" + parent + "\n" + f.name)
        }
        val itemByUrl = HashMap<String, Bookmark>(items.size)
        for (b in items) itemByUrl.putIfAbsent(b.url, b)
        val folderByPath = HashMap<String, BookmarkFolder>(folders.size)
        for (folder in folders) {
            val parent = folder.parentId?.let { pathById[it] }
            val path = if (parent == null) folder.name else parent + "\n" + folder.name
            pathById[folder.id] = path
            folderByPath[path] = folder
        }
        val meta = HashMap<String, Meta>()
        for (r in merged.values) {
            if (r.dead) {
                meta[r.key] = Meta(r.mt, "", true)
            } else if (r.kind == K_SORT) {
                meta[r.key] = Meta(r.mt, r.title, false)
            } else if (r.kind == K_FOLDER) {
                if (r.key in folderKeys) {
                    val folderName = r.title.ifBlank { nameOf(r.key) }
                    val path = if (r.owner == null) folderName else r.owner + "\n" + folderName
                    val folder = folderByPath[path]
                    if (folder != null) meta[r.key] = Meta(r.mt, (r.owner ?: "") + "\u0001" + folder.ot + "\u0001" + folder.opened, false)
                }
            } else {
                val b = itemByUrl[nameOf(r.key)] ?: continue
                meta[r.key] = Meta(r.mt, fpOf(b.title, b.folder?.let { pathById[it] }) + "\u0001" + b.ot, false)
            }
        }
        state.saveMeta(false, meta)
    }

    /** 历史：按时间从新到旧合并，超过 max 条丢掉最旧的；返回新的整份列表，同时统计变化。 */
    fun applyHistory(
        merged: Map<String, Rec>, local: List<Rec>, entries: List<History.Entry>,
        envIdByName: Map<String, String>, max: Int, applied: Applied
    ): List<History.Entry> {
        val localByKey = HashMap<String, Rec>()
        for (r in local) localByKey[r.key] = r
        val existing = HashMap<String, History.Entry>()
        for (e in entries) existing.putIfAbsent(e.envId + "\n" + e.url, e)

        val result = ArrayList<History.Entry>()
        val kept = HashSet<String>()
        for (r in merged.values) {
            if (r.kind != K_HIST || r.dead) continue
            val envId = envIdByName[envOf(r.key)] ?: continue
            val url = nameOf(r.key)
            val old = existing[envId + "\n" + url]
            if (old != null && localByKey[r.key] === r) {
                result.add(old)
            } else {
                result.add(History.Entry(envId, url, r.title.ifBlank { old?.title ?: "" }, r.mt))
                if (old == null) applied.added++ else applied.updated++
            }
            kept.add(envId + "\n" + url)
        }
        result.sortByDescending { it.time }
        while (result.size > max) result.removeAt(result.size - 1)
        for (k in existing.keys) if (k !in kept) applied.removed++
        return result
    }

    fun finishHistory(state: State, merged: Map<String, Rec>, finalEntries: List<History.Entry>, envNameById: Map<String, String>) {
        val meta = HashMap<String, Meta>()
        for (r in merged.values) if (r.dead) meta[r.key] = Meta(r.mt, "", true)
        for (e in finalEntries) {
            val name = envNameById[e.envId] ?: continue
            meta["h:" + name + "\n" + e.url] = Meta(maxOf(e.time, 1L), "", false)
        }
        state.saveMeta(true, meta)
    }
}
