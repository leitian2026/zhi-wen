package com.example.multiaccount

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 一个标签。`session` 为空表示这个标签现在没有在内存里运行：
 * 要么是还没有打开过网页的新标签，要么是后台太多被回收了（网址还在，点到时重新加载）。
 */
class Tab(val id: String, val envId: String, url: String?) {
    /** 要写盘的字段（url / title / desktop / noJs / pinned）值变了就置 true；TabStore 保存或读出后清掉。 */
    var changed = false
    var url: String? = url
        set(value) {
            if (field != value) {
                field = value
                trackingPermission = null
                trackingProtectionExcluded = false
                changed = true
            }
        }
    private var hostSource: String? = null
    private var hostValue: String? = null
    /** 当前网址的域名（解析不出时是整条网址）。网址没变就直接用上次解析的结果。 */
    val host: String?
        get() {
            val u = url ?: return null
            if (u != hostSource) {
                hostSource = u
                hostValue = Uri.parse(u).host ?: u
            }
            return hostValue
        }
    var session: GeckoSession? = null
    /** 会话最近一次没掉的原因，只给诊断日志用。不保存。 */
    var lostReason: String? = null
    /** 页面正在播放媒体（MediaSession 的播放 / 暂停事件）。只在内存里。 */
    var mediaPlaying = false
    /** 网页正在用的设备（“摄像头”“麦克风”），只在内存里；仅当 [recordingSession] 还是当前会话时有效。 */
    var recording: String? = null
    var recordingSession: GeckoSession? = null
    /** 上次切走 / 退后台 / 回前台时正在播放、因而保活：之后短暂暂停（换下一集）不算停。只在内存里。 */
    var mediaHeld = false
    /** 当前页面的跟踪防护权限对象，携带账号 contextId；仅用于用户主动管理本站例外。 */
    var trackingPermission: ContentPermission? = null
    var trackingProtectionExcluded: Boolean = false
    /** 最近一次 GeckoView 会话快照；只在导航/滚动/表单状态变化回调时替换。 */
    /** 只有快照本身变化时才重新序列化；普通标签字段变化不触碰大快照。 */
    @Volatile
    var sessionStateDirty = false
        set(value) {
            field = value
            // 快照在内存里换过 / 作废过：磁盘上那份不再可信，不能再读回来
            if (value) stateOnDisk = false
        }
    /** 磁盘上有这个标签的快照文件、内存里还没读。用到这个标签时才读。 */
    @Volatile
    var stateOnDisk = false
    @Volatile
    var sessionStateVersion = 0L
        private set
    @Volatile
    var sessionState: GeckoSession.SessionState? = null
        set(value) {
            synchronized(this) {
                if (field !== value) {
                    field = value
                    sessionStateVersion++
                    sessionStateDirty = true
                    changed = true
                    sessionStateJson = null
                }
            }
        }
    /** 磁盘中的序列化快照延迟到标签真正打开时才解析，避免冷启动解析所有后台标签。 */
    @Volatile
    var sessionStateJson: String? = null
    /** 正在恢复快照；避免恢复动作本身触发的首次导航清掉快照。 */
    var restoringSessionState = false
    /** 复用停放会话打开新网址、新网页还没提交：先不接扩展角标回调，免得收到上一页的数字。不持久化。 */
    var holdExtensionActions = false
    /** 停放时网页没加载完或是错误页：从起始页后退回来要重新加载，不能直接接回。不持久化。 */
    var parkedNeedsLoad = false
    var canGoBack = false
    var canGoForward = false
    var loading = false
    /**
     * 从起始页打开网页时：记录新页面有没有画出来，只用于缩略图截取。
     * painted 默认 true，从起始页打开网页后到首绘前为 false（这期间不截缩略图）；started 表示这次加载已经真正开始（不是初始的空白页）。都不保存。
     */
    var painted = true
    /** 已经决定要加载、但会话还没真正开始加载的网址（点击后先让界面反应，下一帧再创建会话）。不保存。 */
    var pendingUri: String? = null
    /** 后台加载被停止后，切回标签时重新导航到保存的网址。不持久化。 */
    var reloadOnSelect = false
    /** 加载中被切到后台：放行它这一次加载，加载结束即清掉。不持久化。 */
    var finishInBackground = false
    /** 当前错误页是网络原因：网络变化后可自动重载一次。不持久化。 */
    var retryOnNetwork = false
    /** 出错时已验证可用的网络（断网时为空）；只有换到别的可用网络才重载。不持久化。 */
    var retryBaseline: android.net.Network? = null
    /** 内容进程退出后已经自动重载过一次；用户再次操作前不再自动重载。不持久化。 */
    var autoReloaded = false
    var started = false
    var progress = 0
    /** 网页标题（GeckoView 回调给的），没有时界面显示域名。 */
    var title: String? = null
        set(value) {
            if (field != value) {
                field = value
                changed = true
            }
        }
    /** 当前显示的是 HTTPS-only / 危险网站拦截页：不写历史、不显示耗时。只在内存里。 */
    var blockedPage = false

    /** 当前标签正在显示 DoH 失败页；独立于网页标题，随标签状态保存。 */
    var dohErrorPage: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                changed = true
            }
        }
    /** 最近使用的先后顺序（递增序号，不是时间），回收后台会话时选最小的。 */
    var lastUsed = 0L
    /** “重新下载”开的标签带着原记录的来源网页；只在内存里。 */
    var downloadSource: String? = null

    /** 由哪个标签打开的（target=_blank / window.open）。关掉这个标签时优先回到它。随标签列表保存。 */
    var openerId: String? = null
        set(value) {
            if (field != value) {
                field = value
                changed = true
            }
        }
    /** [openerId] 是重启后读回来的：这种标签不算“下载用的空白页”（[hadContent] 不保存，会误判）。 */
    var openerRestored = false
    /** 网页用 window.open 要来的新会话，还在等 Gecko 把它打开；打开后再挂到 GeckoView 上。不保存。 */
    var awaitingOpen = false
    /** 切换页用的缩略图：最近一次在这个标签里打开切换页时截的。这里是内存副本，磁盘上另存一份（[TabStore.saveThumb]）。 */
    var thumb: Bitmap? = null
    /** 因切换桌面 / 手机版自动刷新过的网站和时间，只用来防循环。不保存。 */
    val siteModeReloads = HashMap<String, Long>(2)
    /** 会话当前用的是桌面版（桌面 UA + 桌面视口）。有网址时以 SiteMode 里该网站的选择为准；随标签列表保存。 */
    var desktop = false
        set(value) {
            if (field != value) {
                field = value
                changed = true
            }
        }
    /** 这个标签禁用了 JavaScript。会话重建时照此设置；随标签列表保存。 */
    var noJs = false
        set(value) {
            if (field != value) {
                field = value
                changed = true
            }
        }
    /** 锁定标签：禁止通过标签条、切换页或网页 window.close() 关闭；随标签状态保存。 */
    var pinned = false
        set(value) {
            if (field != value) {
                field = value
                changed = true
            }
        }
    /** 这个标签里画出过网页内容（onFirstContentfulPaint 来过）。网页新开的标签只触发了下载、从没画过内容时，是“空白页”。不保存。 */
    var hadContent = false
    /**
     * 点了“起始页”：url 为 null（界面显示起始页），这里记着离开的网页的网址，
     * 后退（箭头 / 手势）回到它：会话还停着（[parked]）就直接接回，否则用快照恢复或重新加载。随标签列表保存。
     */
    var homeFrom: String? = null
        set(value) {
            if (field != value) {
                field = value
                changed = true
            }
        }
    var homeTitle: String? = null
        set(value) {
            if (field != value) {
                field = value
                changed = true
            }
        }
    /** 起始页是按返回键从标签第一个页面退回来的：这时再按返回键退出应用，不再回到网页（否则永远退不出去）。随标签列表保存。 */
    var homeViaBack = false
        set(value) {
            if (field != value) {
                field = value
                changed = true
            }
        }
    /**
     * 停在起始页时留着的会话（不活跃、不挂在 GeckoView 上）。这期间 [session] 为 null，
     * 所以它的回调都会被忽略。接回或关闭后置 null。不保存。
     */
    var parked: GeckoSession? = null
    /** 停放前当前网页的跟踪防护权限（url 置空时会被清掉），直接接回时还原。 */
    var parkedPermission: ContentPermission? = null
    var parkedExcluded = false
    /** 重用停放会话打开新网址：新网页画出来之前用白层盖住旧网页。只在内存里。 */
    var coverStale = false
    /** 现在显示的是起始页，并且有可以后退回去的网页。 */
    val atHome: Boolean get() = url == null && homeFrom != null
}

/**
 * 标签列表：轻量字段是 SharedPreferences `tabs` 里的一个 JSON（键 `state`）；每个标签的会话快照单独存一个文件
 * （`filesDir/tab_sessions/<标签 id>`），用到哪个标签才读哪个，保存时只写变化了的。
 * 旧版存在偏好里的快照（`session_<标签 id>` 键或 JSON 内的 `sessionState`）读到时搬进文件。
 * 正常只在 Activity 退到后台时写一次。
 */
class TabStore(context: Context) {

    class Saved(val tabs: List<Tab>, val currentId: String?)

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val dir = snapshotDir(app)
    private val thumbDir = File(app.filesDir, THUMB_DIR)
    /** 上次读出 / 写入时的标签顺序和当前标签；null = 还没有。 */
    private var savedIds: List<String>? = null
    private var savedCurrent = ""
    /** 每次保存加一：迟到的后台保存结果不能覆盖更新的记录。 */
    private var saveGeneration = 0
    private val pendingStateVersions = ConcurrentHashMap<String, Long>()
    /** 读到的是旧格式（快照在 JSON 里）：下次保存时即使没有变化也改写一次。 */
    private var legacyFormat = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private data class SaveSnapshot(
        val tab: Tab,
        val id: String,
        val envId: String,
        val url: String?,
        val title: String?,
        val desktop: Boolean,
        val noJs: Boolean,
        val pinned: Boolean,
        val dohErrorPage: Boolean,
        val homeFrom: String?,
        val homeTitle: String?,
        val homeViaBack: Boolean,
        val openerId: String?,
        val stateDirty: Boolean,
        val state: GeckoSession.SessionState?,
        val stateVersion: Long,
        val cachedStateJson: String?
    )

    /** 读一个标签的快照文件（只有几十到几百 KB）；没有或读不出返回 null。 */
    fun readSnapshot(id: String): String? {
        val file = snapshotFile(dir, id) ?: return null
        return readFile(file)
    }

    /** 诊断模式用：快照文件数和总字节数。 */
    fun snapshotStats(): Pair<Int, Long> {
        val files = dir.listFiles() ?: return 0 to 0L
        return files.size to files.sumOf { it.length() }
    }

    /** Gecko SessionState 是不可变快照；JSON 转换放到低优先级线程，旧版本结果会被丢弃。 */
    fun serializeSessionStateAsync(tab: Tab, done: () -> Unit) {
        val snapshot = synchronized(tab) {
            val state = tab.sessionState
            if (state == null || !tab.sessionStateDirty) {
                null
            } else {
                val version = tab.sessionStateVersion
                pendingStateVersions[tab.id] = version
                state to version
            }
        }
        // 排队期间快照可能已被清掉或保存过：也要回调，否则调度器一直占着运行槽
        if (snapshot == null) {
            done()
            return
        }
        stateIo.execute {
            try {
                val (state, version) = snapshot
                if (pendingStateVersions[tab.id] == version) {
                    val json = runCatching { state.toString() }.getOrNull()
                    if (json != null) {
                        synchronized(tab) {
                            if (pendingStateVersions[tab.id] == version &&
                                tab.sessionState === state && tab.sessionStateVersion == version
                            ) {
                                tab.sessionStateJson = json
                            }
                        }
                    }
                    pendingStateVersions.remove(tab.id, version)
                }
            } finally {
                done()
            }
        }
    }

    /** 缩略图写盘。[copy] 是专门给写盘用的副本，写完在这里释放。和快照读写同一个线程，保证“先写后删”的顺序。 */
    fun saveThumb(id: String, copy: Bitmap) {
        stateIo.execute {
            try {
                val file = snapshotFile(thumbDir, id)
                if (file != null) {
                    thumbDir.mkdirs()
                    val atomic = AtomicFile(file)
                    val out = atomic.startWrite()
                    var ok = false
                    try {
                        ok = copy.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    } finally {
                        if (ok) atomic.finishWrite(out) else atomic.failWrite(out)
                    }
                }
            } catch (_: Exception) {
                // 写不进去就只在内存里用
            } finally {
                copy.recycle()
            }
        }
    }

    /** 后台读一张缩略图，结果回到主线程；没有文件或解码失败给 null。 */
    fun loadThumb(id: String, done: (Bitmap?) -> Unit) {
        stateIo.execute {
            val bitmap = runCatching {
                snapshotFile(thumbDir, id)?.let {
                    val bytes = AtomicFile(it).readFully()
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }.getOrNull()
            mainHandler.post { done(bitmap) }
        }
    }

    fun deleteThumb(id: String) {
        stateIo.execute {
            runCatching { snapshotFile(thumbDir, id)?.let { AtomicFile(it).delete() } }
        }
    }

    /** 启动恢复标签后清一次：删掉已经不存在的标签留下的缩略图。 */
    fun pruneThumbs(liveIds: Set<String>) {
        stateIo.execute {
            runCatching {
                thumbDir.listFiles()?.forEach {
                    if (it.name.removeSuffix(".bak").removeSuffix(".new") !in liveIds) it.delete()
                }
            }
        }
    }

    /** 只预读预解析一个最可能被切回的后台标签；由浏览器低优先级调度器调用。 */
    fun preloadSessionState(tab: Tab, isCancelled: () -> Boolean = { false }, done: () -> Unit) {
        var cached: String? = null
        var fromDisk = false
        synchronized(tab) {
            if (tab.session == null && tab.sessionState == null) {
                cached = tab.sessionStateJson
                fromDisk = cached == null && tab.stateOnDisk
            }
        }
        val memory = cached
        val disk = fromDisk
        if (memory == null && !disk) {
            done()
            return
        }
        stateIo.execute {
            val text = memory ?: readSnapshot(tab.id)
            val restored = text?.let { runCatching { GeckoSession.SessionState.fromString(it) }.getOrNull() }
            synchronized(tab) {
                if (!isCancelled() && restored != null && tab.session == null &&
                    tab.sessionState == null && tab.sessionStateJson == memory &&
                    (memory != null || tab.stateOnDisk)
                ) {
                    val wasDirty = tab.sessionStateDirty
                    tab.sessionState = restored
                    // 这是从已有内容建立内存缓存，不代表快照内容发生变化。
                    tab.sessionStateJson = text
                    tab.sessionStateDirty = wasDirty
                }
            }
            done()
        }
    }

    /** 从没保存过（第一次升级到多标签版本）返回 null。 */
    fun load(): Saved? {
        val text = prefs.getString(KEY, null) ?: return null
        return try {
            val root = JSONObject(text)
            val arr = root.getJSONArray("tabs")
            val list = ArrayList<Tab>()
            var legacy = false
            val onDisk = HashSet<String>()
            dir.list()?.forEach { if (!it.endsWith(".new")) onDisk.add(it.removeSuffix(".bak")) }
            val migrated = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url", "")
                val tab = Tab(o.getString("id"), o.getString("env"), url.ifEmpty { null })
                tab.title = o.optString("title", "").ifEmpty { null }
                tab.desktop = o.optBoolean("desktop", false)
                tab.noJs = o.optBoolean("noJs", false)
                tab.pinned = o.optBoolean("pinned", false)
                tab.dohErrorPage = o.optBoolean("dohErrorPage", false)
                // 停在起始页的标签：离开的网页，后退可以回去
                if (url.isEmpty()) {
                    tab.homeFrom = o.optString("homeFrom", "").ifEmpty { null }
                    tab.homeTitle = o.optString("homeTitle", "").ifEmpty { null }
                    tab.homeViaBack = o.optBoolean("homeViaBack", false)
                }
                tab.openerId = o.optString("opener", "").ifEmpty { null }
                tab.openerRestored = tab.openerId != null
                if (o.has("sessionState")) legacy = true
                val old = if (o.has("sessionState")) {
                    o.optString("sessionState", "")
                } else {
                    prefs.getString(SESSION_PREFIX + tab.id, null)
                }
                tab.sessionStateDirty = false
                if (old.isNullOrEmpty()) {
                    tab.stateOnDisk = tab.id in onDisk
                } else if (runCatching { writeSnapshot(dir, tab.id, old) }.isSuccess) {
                    // 旧格式只搬这一次
                    tab.stateOnDisk = true
                    migrated.add(SESSION_PREFIX + tab.id)
                } else {
                    tab.sessionStateJson = old
                    tab.sessionStateDirty = true
                }
                tab.changed = false
                list.add(tab)
            }
            if (migrated.isNotEmpty()) {
                val editor = prefs.edit()
                for (key in migrated) editor.remove(key)
                editor.apply()
            }
            val currentId = root.optString("current", "")
            savedIds = list.map { it.id }
            savedCurrent = currentId
            legacyFormat = legacy
            Saved(list, currentId.ifEmpty { null })
        } catch (e: Exception) {
            null
        }
    }

    private fun unchanged(tabs: List<Tab>, currentId: String): Boolean {
        val ids = savedIds ?: return false
        return !legacyFormat && currentId == savedCurrent && ids.size == tabs.size &&
            tabs.indices.all { !tabs[it].changed && !tabs[it].sessionStateDirty && tabs[it].id == ids[it] }
    }

    private fun capture(tabs: List<Tab>): List<SaveSnapshot> = tabs.map { tab ->
        synchronized(tab) {
            SaveSnapshot(
                tab = tab,
                id = tab.id,
                envId = tab.envId,
                url = tab.url,
                title = tab.title,
                desktop = tab.desktop,
                noJs = tab.noJs,
                pinned = tab.pinned,
                dohErrorPage = tab.dohErrorPage,
                homeFrom = tab.homeFrom,
                homeTitle = tab.homeTitle,
                homeViaBack = tab.homeViaBack,
                openerId = tab.openerId,
                stateDirty = tab.sessionStateDirty,
                state = tab.sessionState,
                stateVersion = tab.sessionStateVersion,
                // 这里只取现成缓存；脏快照的序列化放在写盘那一步
                cachedStateJson = tab.sessionStateJson
            )
        }
    }

    private class Written(val states: Map<String, String?>, val ok: Set<String>)

    /**
     * 先写变化了的快照文件，再提交标签列表，最后删掉已不存在标签的文件。
     * 没变化的标签不读不写。返回 null = 标签列表提交失败。
     */
    private fun persist(snapshots: List<SaveSnapshot>, currentId: String): Written? = synchronized(writeLock) {
        val arr = JSONArray()
        val states = HashMap<String, String?>()
        val ok = HashSet<String>()
        for (snapshot in snapshots) {
            val o = JSONObject()
            o.put("id", snapshot.id)
            o.put("env", snapshot.envId)
            o.put("url", snapshot.url?.takeUnless { it.startsWith("about:") } ?: "")
            o.put("title", snapshot.title ?: "")
            o.put("desktop", snapshot.desktop)
            o.put("noJs", snapshot.noJs)
            o.put("pinned", snapshot.pinned)
            o.put("dohErrorPage", snapshot.dohErrorPage)
            if (snapshot.homeFrom != null) {
                o.put("homeFrom", snapshot.homeFrom)
                o.put("homeTitle", snapshot.homeTitle ?: "")
                o.put("homeViaBack", snapshot.homeViaBack)
            }
            if (snapshot.openerId != null) o.put("opener", snapshot.openerId)
            arr.put(o)
            if (!snapshot.stateDirty) continue
            val json = snapshot.cachedStateJson
                ?: snapshot.state?.let { runCatching { it.toString() }.getOrNull() }
            val value = json?.takeIf { it.isNotEmpty() }
            val done = runCatching {
                if (value != null) writeSnapshot(dir, snapshot.id, value) else deleteSnapshot(dir, snapshot.id)
            }.isSuccess
            states[snapshot.id] = value
            // 有快照却没能序列化：保持待保存
            if (done && (value != null || snapshot.state == null)) ok.add(snapshot.id)
        }
        val root = JSONObject()
        root.put("tabs", arr)
        root.put("current", currentId)
        val index = root.toString()

        val live = snapshots.mapTo(HashSet()) { it.id }
        val editor = prefs.edit()
        var dirty = false
        if (prefs.getString(KEY, null) != index) {
            editor.putString(KEY, index)
            dirty = true
        }
        for (key in prefs.all.keys) {
            if (!key.startsWith(SESSION_PREFIX)) continue
            val id = key.removePrefix(SESSION_PREFIX)
            if (id !in live || id in ok) {
                editor.remove(key)
                dirty = true
            }
        }
        if (dirty && !editor.commit()) return@synchronized null
        dir.listFiles()?.forEach {
            if (it.name.removeSuffix(".bak").removeSuffix(".new") !in live) it.delete()
        }
        Written(states, ok)
    }

    /** 在主线程清掉确实没再变化过的标记。 */
    private fun markSaved(snapshots: List<SaveSnapshot>, currentId: String, written: Written) {
        legacyFormat = false
        savedIds = snapshots.map { it.id }
        savedCurrent = currentId
        for (snapshot in snapshots) {
            val tab = snapshot.tab
            synchronized(tab) {
                if (tab.url == snapshot.url &&
                    tab.title == snapshot.title &&
                    tab.desktop == snapshot.desktop &&
                    tab.noJs == snapshot.noJs &&
                    tab.pinned == snapshot.pinned &&
                    tab.dohErrorPage == snapshot.dohErrorPage &&
                    tab.homeFrom == snapshot.homeFrom &&
                    tab.homeTitle == snapshot.homeTitle &&
                    tab.homeViaBack == snapshot.homeViaBack &&
                    tab.openerId == snapshot.openerId
                ) {
                    tab.changed = false
                }
                if (snapshot.stateDirty && snapshot.id in written.ok &&
                    tab.sessionStateVersion == snapshot.stateVersion &&
                    tab.sessionState === snapshot.state
                ) {
                    tab.sessionStateDirty = false
                    if (tab.sessionStateJson == null) tab.sessionStateJson = written.states[snapshot.id]
                }
            }
        }
    }

    /**
     * 在主线程只捕获轻量标签字段和不可变 SessionState 引用；
     * JSON 组装、SessionState 序列化及写盘全部在低优先级单线程执行。
     * 完成后回主线程按版本核对，只有未发生变化的字段才清除 dirty 标记。
     */
    fun saveAsync(tabs: List<Tab>, current: Tab?, done: () -> Unit = {}) {
        val currentId = current?.id ?: ""
        if (unchanged(tabs, currentId)) {
            done()
            return
        }
        val snapshots = capture(tabs)
        val generation = ++saveGeneration
        try {
            stateIo.execute {
                val written = runCatching { persist(snapshots, currentId) }.getOrNull()
                mainHandler.post {
                    if (written != null && generation == saveGeneration) markSaved(snapshots, currentId, written)
                    done()
                }
            }
        } catch (_: Exception) {
            done()
        }
    }

    /** 界面销毁时调用。 */
    fun saveBlocking(tabs: List<Tab>, current: Tab?) = save(tabs, current)

    /**
     * 内存压力或账号数据清理时需要立即持久化的同步兜底。
     * 先等排队中的后台保存写完（免得旧结果后写覆盖新结果）。普通退后台保存仍使用 saveAsync。
     */
    fun save(tabs: List<Tab>, current: Tab?) {
        drain()
        val currentId = current?.id ?: ""
        if (unchanged(tabs, currentId)) return
        val snapshots = capture(tabs)
        saveGeneration++
        // 失败时保留 dirty 标记，下次正常保存时重试。
        val written = runCatching { persist(snapshots, currentId) }.getOrNull() ?: return
        markSaved(snapshots, currentId, written)
    }

    companion object {
        private const val PREFS = "tabs"
        private const val KEY = "state"
        private const val SESSION_PREFIX = "session_"
        private const val SNAPSHOT_DIR = "tab_sessions"
        private const val THUMB_DIR = "tab_thumbs"
        private val SAFE_ID = Regex("[A-Za-z0-9_-]+")
        private val writeLock = Any()
        private val stateIo = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "tab-state-io").apply { priority = Thread.MIN_PRIORITY }
        }

        private fun drain() {
            runCatching { stateIo.submit(Runnable { }).get() }
        }

        private fun snapshotDir(context: Context) = File(context.applicationContext.filesDir, SNAPSHOT_DIR)

        private fun snapshotFile(dir: File, id: String): File? =
            if (SAFE_ID.matches(id)) File(dir, id) else null

        private fun readFile(file: File): String? =
            runCatching { String(AtomicFile(file).readFully(), Charsets.UTF_8) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }

        private fun writeSnapshot(dir: File, id: String, text: String) {
            val file = snapshotFile(dir, id) ?: throw IOException("bad tab id")
            dir.mkdirs()
            val atomic = AtomicFile(file)
            val out = atomic.startWrite()
            try {
                out.write(text.toByteArray(Charsets.UTF_8))
                atomic.finishWrite(out)
            } catch (e: IOException) {
                atomic.failWrite(out)
                throw e
            }
        }

        private fun deleteSnapshot(dir: File, id: String) {
            val file = snapshotFile(dir, id) ?: return
            AtomicFile(file).delete()
            File(dir, "$id.new").delete()
            if (file.exists()) throw IOException("delete failed")
        }

        /** 备份用：全部快照，键名和旧版偏好里一致（`session_<标签 id>`），备份格式不变。 */
        fun exportSnapshots(context: Context): Map<String, String> {
            drain()
            val result = HashMap<String, String>()
            val dir = snapshotDir(context)
            for (file in dir.listFiles() ?: return result) {
                if (file.name.endsWith(".new")) continue
                val id = file.name.removeSuffix(".bak")
                val text = readFile(File(dir, id)) ?: continue
                result[SESSION_PREFIX + id] = text
            }
            return result
        }

        /** 恢复备份成功后调用：旧快照全部作废，备份里的快照下次读标签时从偏好搬进文件。 */
        fun clearSnapshots(context: Context) {
            drain()
            synchronized(writeLock) { snapshotDir(context).deleteRecursively() }
            // 恢复备份后标签整批换掉，旧缩略图一起作废
            File(context.applicationContext.filesDir, THUMB_DIR).deleteRecursively()
        }

        fun newId(): String = UUID.randomUUID().toString().replace("-", "")
    }
}
