package com.example.multiaccount

import android.annotation.TargetApi
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.ActivityNotFoundException
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.util.LruCache
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Looper
import android.net.NetworkCapabilities
import android.net.Network
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.graphics.Outline
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.ViewOutlineProvider
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.Toast
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PictureInPictureController
import org.mozilla.geckoview.PageExtractionController
import org.mozilla.geckoview.Image
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.WebRequestError
import org.mozilla.gecko.util.ImageResource
import org.json.JSONArray
import org.json.JSONObject
import java.text.Collator
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap
import java.lang.ref.WeakReference

/**
 * 主界面（启动入口），手机布局，多标签。
 *
 * - 一个标签属于一个账号（Env）。会话的 contextId = 账号 id，同账号的多个标签共享登录状态。
 * - 只有当前标签挂在唯一的 GeckoView 上；默认其他标签 inactive，开启后台媒体播放后会保持 active。
 * - 后台最多保留 MAX_BACKGROUND 个还活着的会话，超过的按“最久没用”关闭；再点到它时用保存的网址重新加载。
 * - 还没打开过网页的新标签不创建会话。
 * 所有更新都由用户点击或 GeckoView 回调触发；没有定时器，没有后台工作。
 *
 * 布局：顶部「账号名(带颜色) + 地址栏」，中间网页 / 起始页，底部「后退 前进 新建标签 标签数 菜单」。
 * 点标签数进入全屏的标签切换页（卡片列表，可关闭 / 新建）。
 */
class BrowserActivity : Activity() {

    private data class PendingAndroidPermissionRequest(
        val session: GeckoSession,
        val origin: String,
        val permissions: List<String>,
        val callback: GeckoSession.PermissionDelegate.Callback
    )

    private lateinit var envStore: EnvStore
    private lateinit var tabStore: TabStore
    private lateinit var closedTabStore: ClosedTabStore
    private lateinit var prompts: Prompts
    /** 切换页列表的数据；只在打开切换页期间非空。 */
    private val switcherItems = ArrayList<Tab>()
    private var switcherPosition = 0
    private var switcherOffset = 0
    /** 磁盘上没有缩略图的标签、正在读缩略图的标签（按标签 id）。 */
    private val thumbMissing = HashSet<String>()
    private val thumbLoading = HashSet<String>()

    private lateinit var geckoView: GeckoView
    private lateinit var pageFrame: FrameLayout
    private lateinit var urlInput: EditText
    /** 地址栏获得焦点时显示的复制 / 编辑快捷操作。 */
    private lateinit var urlActionsBar: LinearLayout
    private var urlActionsPopup: PopupWindow? = null
    /** 地址框右端的书签星星：0 = 没有网页（灰），1 = 未收藏，2 = 已收藏；-1 = 还没画过。 */
    private lateinit var starButton: ImageView
    /** 只在自己的 GitHub 仓库页面显示的“上传到此仓库”按钮。 */
    private lateinit var repoUploadButton: ImageView
    /** 地址栏左侧的跟踪防护入口；弹层只在用户点击时创建。 */
    private lateinit var trackingShieldButton: ImageView
    private var trackingPopup: PopupWindow? = null
    private val temporaryLocationPermissions = HashMap<String, GeckoSession.PermissionDelegate.ContentPermission>()
    private val sitePermissionDialogs = HashSet<AlertDialog>()
    /** 勾了“记住”但系统定位权限还没给：系统授权成功后才转为长期保存。 */
    private var locationKeyAwaitingSystem: String? = null
    private var pendingAndroidPermissionRequest: PendingAndroidPermissionRequest? = null
    private val sitePermissionRequestCode = 4862
    /** 地址框里网址右侧的页面加载耗时（手机、平板共用）；pageTimeShown 是当前实际显示的文字，null = 不显示。 */
    private lateinit var pageTimeText: TextView
    private var pageTimeShown: String? = null
    /** 地址框里给耗时文字固定预留的宽度（像素）。 */
    private var pageTimeWidth = 0
    /** 地址框左侧的“不安全”标记：只在显示 http:// 网页且没在输入时出现。 */
    private lateinit var insecureText: TextView
    private lateinit var recordingText: TextView
    private var pageShotBusy = false
    private var insecureWidth = 0
    /** 界面上已经显示的标签数、账号名（含颜色）：没变就不重设。 */
    private var shownTabCount = -1
    /** 有一次后台会话回收在等当前网页加载完。 */
    private var trimPending = false
    /** 网页已经打开成功、但还没拉图标的快捷方式：回到起始页时才拉。 */
    private val iconsWanted = LinkedHashMap<Shortcut, View>()
    private var shownChipKey: String? = null
    private lateinit var refreshButton: ImageView
    /** 诊断模式开启时常驻显示在地址栏工具栏，手机和平板都可见。 */
    private lateinit var diagnosticStatus: FrameLayout
    private var starState = -1
    /** 盾牌当前画的颜色和说明；没变就不重画。 */
    private var shieldColor: Int? = null
    private var shieldDescription: String? = null
    private lateinit var chip: TextView
    private lateinit var backButton: ImageView
    private lateinit var forwardButton: ImageView
    private lateinit var progressBar: View
    /** 页面加载耗时按标签保存；仅由导航事件回调更新。 */
    private val pageLoadStartedAt = HashMap<String, Long>()
    private val pageLoadDurations = HashMap<String, Long>()
    /** 进度条已经排好延迟淡入、还没显示出来。 */
    private var progressStage = 0 // 0=隐藏，1=连接中浅色，2=加载中实色
    /** 长按菜单的锚点：1px 的透明小方块，移到手指按下的位置，菜单挂在它上面。 */
    private lateinit var menuAnchor: View
    /** 最近一次手指按下的屏幕坐标（只在 ACTION_DOWN 时记两个数），长按菜单用它定位。 */
    private var lastDownX = -1f
    private var lastDownY = -1f

    /** 最近一次按下的窗口内坐标，以及这次触摸是否被系统接管（返回手势）。用来区分上 / 下半屏返回。 */
    private var downWindowX = 0f
    private var downWindowY = 0f
    /** 最近一次按下事件的时间（uptimeMillis），只给返回手势诊断用。 */
    private var downEventAt = 0L
    private var touchTakenOver = false
    /** Android 14 起：正在执行的这次返回是不是从下半屏边缘滑出的（按返回事件的起点判断）。 */
    private var backFromLowerEdge = false
    private lateinit var startPage: View
    private lateinit var startPageContent: LinearLayout
    private lateinit var startTitle: TextView
    private lateinit var startSubtitle: TextView
    /** 起始页文字现在的样式，见 START_TEXT_*。 */
    private var startTextStyle = START_TEXT_PLAIN
    private lateinit var emptyPage: View
    private lateinit var bottomBar: LinearLayout
    private val tabCountTexts = ArrayList<TextView>()
    /** 直接压在起始页壁纸上的图标按钮（工具栏、底栏、标签条的“＋”）。 */
    private val barIcons = ArrayList<ImageView>()
    /** 上面这些图标现在的着色；null = 原来的深色。 */
    private var barIconColor: Int? = null
    /** 标签条现在是不是按“铺着壁纸”画的。 */
    private var stripOnImage = false
    private val tabMenuItems = ArrayList<Tab>()
    private var tabMenuPopup: PopupWindow? = null
    private var tabMenuAnchor: View? = null
    private var tabMenuList: ListView? = null
    private var tabMenuTop: TextView? = null
    private var tabMenuBottom: TextView? = null
    private var tabMenuMaxHeight = 0
    private var tabMenuVisible = 0
    private lateinit var switcher: View
    private lateinit var downloadBarView: View
    private lateinit var switcherTitle: TextView
    private lateinit var switcherList: ListView
    private lateinit var switcherEmpty: TextView
    private lateinit var switcherAddTabButton: View
    private lateinit var phoneAddTabButton: View
    private lateinit var phoneChipCell: FrameLayout
    private lateinit var phoneRefreshButton: ImageView
    private var accountPickerPopup: PopupWindow? = null

    // 页内查找条、地址栏联想、书签 / 历史页（都由用户操作触发，没有后台工作）
    private lateinit var findBar: LinearLayout
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView
    private lateinit var suggestBox: LinearLayout
    private lateinit var suggestScroll: ScrollView
    /** 看网页时输入网址，盖在网页上接“点空白处退出”。 */
    private lateinit var suggestScrim: View
    /** 地址栏输入时的“×”，占用星标的位置。 */
    private lateinit var cancelEditButton: ImageView
    private val suggestRows = ArrayList<SuggestRow>()
    private lateinit var listPage: FrameLayout
    private lateinit var listScrim: View
    private lateinit var listPanel: LinearLayout
    private lateinit var listTabs: View
    private lateinit var listBack: View
    private lateinit var listStarIcon: ImageView
    private lateinit var listStarLine: View
    private lateinit var listHistIcon: ImageView
    private lateinit var listHistLine: View
    private lateinit var listTitle: TextView
    private lateinit var listSort: ImageView
    private lateinit var listSync: ImageView
    private var listSyncing = false
    private lateinit var listAddFolder: ImageView
    private lateinit var listHistBar: View
    private lateinit var listAccount: TextView
    private lateinit var listView: ListView
    private lateinit var listEmpty: TextView
    private lateinit var listAdapter: PageListAdapter
    private val listRows = ArrayList<ListRow>()
    // ListView 的稳定 ID 按数据对象身份分配，排序 / 重建行时不会跟着 position 改变。
    private val listStableIds = java.util.IdentityHashMap<Any, Long>()
    private var nextListStableId = 1L
    private var listMode = LIST_NONE
    private var listEnvId: String? = null
    private lateinit var bookmarkStore: BookmarkStore
    private val bookmarks = ArrayList<Bookmark>()
    private var bookmarkUrlCache: HashSet<String>? = null
    /** 只改了“上次打开时间 / 新标记”、还没写盘；退到后台时一起写。 */
    private var bookmarksDirty = false
    private val bookmarkFolders = ArrayList<BookmarkFolder>()
    /** 书签页当前打开的文件夹 id；null = 最外层。 */
    private var listFolder: String? = null
    private var bookmarkSort = SORT_OPENED
    private var historySort = HSORT_NEWEST
    private val collator: Collator by lazy(LazyThreadSafetyMode.NONE) { Collator.getInstance(Locale.CHINA) }
    private lateinit var history: History

    // 书签 / 历史页的网站图标：解码后的小图放在内存里（最多 ICON_CACHE 个；关页保留，内存紧张或恢复备份时清空）；
    // 没有图标的网站排队，一次只拉一个，只拉还在屏幕上的行（见 queueIcon / pumpIcons）
    private val iconCache = LruCache<String, Bitmap>(ICON_CACHE)
    private val iconQueue = ArrayDeque<String>()
    private val iconQueued = HashSet<String>()
    /** 本次打开列表页期间确认过没有图标文件的网站，滚动时不再反复查磁盘。 */
    private val iconMissing = HashSet<String>()
    /** 正在后台读图标文件的网站。 */
    private val iconReading = HashSet<String>()
    private var iconFetching: String? = null
    private var listIconFetchControl: Favicons.FetchControl? = null
    private var iconPumpPosted = false
    /** 菜单里的“下载”页（见 DownloadsPage.kt）；网页文字选中后的选项条（见 SelectionBar.kt）。 */
    private lateinit var downloadsPage: DownloadsPage
    /** 下载页和书签/历史面板不参与首屏；首次绘制后构建，用户提前打开时按需构建。 */
    private var secondaryPagesBuilt = false
    private lateinit var selectionBar: SelectionBar

    // 平板布局（屏幕宽度 >= TABLET_DP）：顶部标签条 + 单行工具栏，不显示底栏
    private lateinit var rootFrame: FrameLayout
    private lateinit var topBar: LinearLayout
    private lateinit var tabStrip: LinearLayout
    private lateinit var browserLayout: AutoHideLayout
    private var multiTouch = false
    private lateinit var tabsScroll: HorizontalScrollView
    // 标签条两端的“藏着几个标签”
    private lateinit var stripLeftCount: TextView
    private lateinit var stripRightCount: TextView
    private var stripCountPosted = false
    private lateinit var downloadBar: LinearLayout
    private lateinit var downloadBarText: TextView
    private val hideDownloadBarTask = Runnable { downloadBar.visibility = View.GONE }
    private lateinit var tabsRow: LinearLayout
    private lateinit var addTabButton: View
    private lateinit var tabletBack: ImageView
    private lateinit var tabletForward: ImageView
    private lateinit var tabletHome: ImageView
    /** 只在平板布局下显示的工具栏按钮。 */
    private val tabletOnly = ArrayList<View>()
    private val tabViews = HashMap<String, StripTab>()
    /** 标签条的视图只在第一次进入平板布局时才创建。 */
    private var stripBuilt = false
    private var tablet = false
    /** 当前网页是否请求了全屏；只隐藏浏览器工具栏，不改变标签或会话状态。 */
    private var webFullScreen = false
    private var fullScreenSession: GeckoSession? = null
    private var savedSystemUiVisibility: Int? = null
    private var savedSystemBarsBehavior: Int? = null

    // 起始页快捷方式（所有账号共用一份；点开时用的是当前标签自己的账号会话）
    private lateinit var shortcutStore: ShortcutStore
    private lateinit var startSearchView: View
    private lateinit var shortcutGrid: GridLayout
    private val shortcuts = ArrayList<Shortcut>()
    private var shortcutsLoaded = false
    private var bookmarkPreloadStarted = false
    /** 冷启动时先恢复标签元数据；等 GeckoView 与必要委托创建好，就在剩余界面构建前启动首个网页。 */
    private var startupTabsPrepared = false
    private var startupTabToLoad: Tab? = null
    /** 从外部链接冷启动、还在等用户选账号：这期间不加载上次的网页。 */
    private var externalChoicePending = false
    private var creatingExternalAccount = false

    // WebExtensions：仅在启动 / 从设置页返回时读取列表，Action 更新由 Gecko 回调驱动。
    private lateinit var extensionController: WebExtensionController
    private var translationExtension: WebExtension? = null
    private val translationPorts = HashMap<String, WebExtension.Port>()
    /** 一批翻译任务：thread 只在任务占着线程期间非空，取消时不会误伤线程池里的下一个任务。 */
    private class TranslationJob {
        var thread: Thread? = null
        var cancelled = false
    }
    /** 每个标签正在执行的翻译任务；页面关闭 / 恢复原文时主动断开其 HTTP 连接。 */
    private val translationWorkers = ConcurrentHashMap<String, MutableSet<TranslationJob>>()
    private val translationExecutor = Executors.newFixedThreadPool(2)
    private var youtubeChatExtension: WebExtension? = null
    private val youtubeChatPorts = HashMap<String, WebExtension.Port>()
    private val youtubeChatPending = HashMap<String, JSONObject>()
    /** 同一标签只保留最新的聊天启用回调，避免重复点击造成多次发送 / 过早停用。 */
    private val youtubeChatInFlightTabs = HashSet<String>()
    /** 点快捷方式后等网页加载完再拉图标（按标签 id）；换了别的加载或关掉会话就作废。 */
    private val iconAfterLoad = HashMap<String, () -> Unit>()
    /** 图标网络请求串行执行；只在所有标签都不加载网页时启动。 */
    private var iconFetchInFlight = false
    private var iconFetchControl: Favicons.FetchControl? = null
    private var iconFetchCurrent: Pair<Shortcut, View>? = null
    /** 扩展列表只在网页加载空闲时枚举，避免与主页面争用启动资源。 */
    private var extensionsLoadPending = false
    /** 仅调度浏览器自有的非必要后台任务；网页加载链路不经过此对象。 */
    private val backgroundTaskScheduler = BackgroundTaskScheduler()
    /** 下载最多两个并行，其余任务排队，避免多个大文件同时抢占网页网络与 I/O。 */
    /** 书签 JSON 延迟解析；用户主动打开书签或修改书签时会确保数据已加载。 */
    private var bookmarkDataLoaded = false
    /** 两个内置扩展各自的定向注入：脚本只注入到用户点击的那个标签。 */
    private val translationInjector = BuiltinInjector(TRANSLATION_NATIVE_APP)
    private val youtubeChatInjector = BuiltinInjector(YOUTUBE_CHAT_NATIVE_APP)
    /** 用户点击“翻译”后等待内容脚本连通的单次命令；显示“译”按钮本身不启用扩展。 */
    private val translationPendingCommands = HashMap<String, JSONObject>()
    private var translationRequested = false
    private var youtubeChatRequested = false
    /** 内置扩展正在停用（回调还没回来）。期间的启用请求先排队，停用完成后再启用。 */
    private var translationDisabling = false
    private var youtubeChatDisabling = false
    private var translationEnsuring = false
    private var youtubeChatEnsuring = false
    private val translationActivationWaiters = ArrayList<BuiltinActivationWaiter>()
    private val youtubeChatActivationWaiters = LinkedHashMap<String, BuiltinActivationWaiter>()
    /** 当前标签已展开直播下方实时聊天的标签 ID。 */
    private val youtubeChatExpandedTabs = HashSet<String>()
    /** 翻译按钮：哪些标签打开了它；每个标签的翻译状态（1 翻译中，2 已翻译，没有 = 未翻译）；网页声明的语言。换页面 / 会话关闭时清掉。 */
    private val translateBarTabs = HashSet<String>()
    private val translateState = HashMap<String, Int>()
    private val translateSourceLang = HashMap<String, String>()
    // 每轮翻译的编号（按标签）；网页回报的编号对不上就丢弃。只在主线程读写
    private val translateGen = HashMap<String, Int>()
    private var nextTranslateGen = 0
    /** 地址框里星标左边的“译”按钮；translateIconState 是它当前画的样子（-1 = 还没画过）。 */
    private lateinit var translateButton: TextView
    private var translateIconState = -1
    private lateinit var extensionActionBar: HorizontalScrollView
    private lateinit var extensionActionRow: LinearLayout
    private val installedExtensions = LinkedHashMap<String, WebExtension>()
    /** installedExtensions 按名字排好序的结果；列表只在 loadInstalledExtensions 里变，那里清掉它。 */
    private var sortedExtensionsCache: List<WebExtension>? = null
    private class ExtensionActions(var browser: WebExtension.Action? = null, var page: WebExtension.Action? = null)
    private val extensionDefaults = HashMap<String, ExtensionActions>()
    private val extensionSessionActions = HashMap<GeckoSession, HashMap<String, ExtensionActions>>()
    private val extensionIconCache = LruCache<Any, Bitmap>(24)
    /** GeckoView 没有公开图标地址：按类型找 Image 里存图标集合的字段（不按名字，混淆后也能找到）。 */
    private val imageCollectionField: java.lang.reflect.Field? by lazy {
        val field = runCatching {
            Image::class.java.declaredFields
                .firstOrNull { it.type == ImageResource.Collection::class.java }
                ?.apply { isAccessible = true }
        }.getOrNull()
        if (field == null && diagOn) diagEvent("扩展图标缓存：读不到图标地址，退回按对象缓存")
        field
    }
    private val extensionActionAnchors = HashMap<String, View>()
    /** 按扩展 ID + Action 类型复用按钮，避免页面加载期间 Action 回调触发整排重建而闪烁。 */
    private val extensionActionViews = LinkedHashMap<String, FrameLayout>()
    // 用户主动刷新期间，扩展可能短暂回报空角标；保留原数字直到刷新结束。
    private val refreshingTabs = HashSet<String>()
    /** 已发出刷新、内核还没回报开始加载的标签 → 发出时间；期间忽略连点。 */
    private val reloadSentAt = HashMap<String, Long>()
    private var extensionPopup: PopupWindow? = null
    /** 扩展进程被 GeckoView 禁用后的单次人工恢复提示。 */
    private var extensionProcessRecoveryDialog: AlertDialog? = null
    private var extensionPopupSession: GeckoSession? = null
    private var extensionPopupId: String? = null
    private var extensionPopupAnchor: View? = null
    private var extensionPopupView: GeckoView? = null
    /** 诊断模式（设置里的开关）；onCreate / onStart 读一次，不在每次点击时读盘。 */
    private var diagOn = false
    /** 视频诊断扩展，只在诊断模式下启用。 */
    private val videoDiag = VideoDiag(
        sessions = { tabs.mapNotNull { t -> t.session?.let { t.id to it } } },
        onLine = { diagEvent(it) }
    )
    /** 诊断模式开着时记录的关键事件（只在主线程读写，最多 DIAG_EVENT_MAX 条，进程结束就没了）。 */
    private val diagEvents = ArrayList<String>()
    private val diagScrolls = ArrayList<String>() // 单独存放，免得挤掉关键事件
    /** 只在诊断模式下，对用户实际纵向滑动做短时帧与滚动响应采样。 */
    private val scrollPerfDiag = ScrollPerfDiag(
        activity = this,
        pageScrollPosition = { if (::browserLayout.isInitialized) browserLayout.pageScrollPosition() else null },
        onLine = { diagScroll(it) }
    )
    private val diagEventTime = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    /** 每次导航从用户点击开始的单调时钟基准；只在诊断模式下记录。 */
    private val diagLoadStarted = HashMap<String, Long>()
    private val diagProgressLogged = HashSet<String>()
    /** 已经生成、正等用户在系统“保存到”界面选位置的日志全文。 */
    private var pendingDiagText: String? = null
    private var needExtensionRefresh = false
    // 被用户“收进主菜单”的扩展 id；只在 loadInstalledExtensions 时从本地设置读一次
    private var extensionHidden: Set<String> = emptySet()
    // 收进主菜单的扩展动作：打开菜单时由 collectExtensionMenuActions 收集
    private val extensionMenuActions = ArrayList<Pair<WebExtension, WebExtension.Action>>()

    private class BuiltinActivationWaiter(
        val onReady: () -> Unit,
        val onFailure: (() -> Unit)?
    )
    private class StripTab(val root: View, val label: TextView, val close: ImageView)
    private class TileViews(val badge: TextView, val label: TextView)
    private class SuggestRow(val root: LinearLayout, val title: TextView, val url: TextView, val fill: TextView) {
        var data: Suggestion? = null
        var drawn: String? = null
    }

    /** 联想框里的一行。[item] 为空是“搜索 / 打开”行；[tabId] 不为空表示点了切换到已打开的标签。 */
    private class Suggestion(
        val title: String, val sub: String, val url: String,
        val item: AddressSuggest.Item?, val tabId: String?,
        /** 这一行代表整个网站（长按删整个域名的历史）。 */
        val wholeSite: Boolean = false
    )
    /** 书签 / 历史页里的一行；kind 见 ROW_*，ref 是对应的 Bookmark / BookmarkFolder / History.Entry（分组标题没有）。 */
    private class ListRow(val kind: Int, val title: String, val url: String = "", val ref: Any? = null, val count: Int = 0) {
        val host: String by lazy(LazyThreadSafetyMode.NONE) { Uri.parse(url).host ?: url }
        val site: String? by lazy(LazyThreadSafetyMode.NONE) { if (url.isEmpty()) null else Favicons.site(url) }
    }
    private class ListHolder(
        val root: View, val badge: View, val pic: ImageView, val letter: TextView,
        val title: TextView, val newBadge: TextView, val sub: TextView, val action: View,
        val light: Drawable, val dark: Drawable, val folderIcon: Drawable
    ) {
        /** 这一行当前显示的网站（图标拉到后按它找到要刷新的行）。 */
        var site: String? = null
    }

    private var envs: Map<String, Env> = emptyMap()
    private val tabs = ArrayList<Tab>()
    private var current: Tab? = null
    private var seq = 0L
    /** 去过设置页：回来时要重新读账号列表（可能改名、新建、删除）。 */
    private var needEnvRefresh = false
    /** 其他应用传来、还没处理的链接（onCreate / onNewIntent 记下，界面可见时在 onStart / onNewIntent 里弹账号选择）。 */
    private var pendingExternalUrl: String? = null
    private var isStarted = false
    /** 退到后台的时刻和之后还能补存快照的次数（0 = 不补存）。只在内存里。 */
    private var stoppedAt = 0L
    private var lateStateSaves = 0
    private var geckoActivityResultDelegate: GeckoActivityResultDelegate? = null

    private val extensionActionDelegate = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            val state = if (session == null) extensionDefaults.getOrPut(extension.id) { ExtensionActions() }
            else extensionSessionActions.getOrPut(session) { HashMap() }.getOrPut(extension.id) { ExtensionActions() }
            state.browser = action
            if (session == null || session === current?.session) refreshExtensionAction(extension)
        }

        override fun onPageAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            val state = if (session == null) extensionDefaults.getOrPut(extension.id) { ExtensionActions() }
            else extensionSessionActions.getOrPut(session) { HashMap() }.getOrPut(extension.id) { ExtensionActions() }
            state.page = action
            if (session == null || session === current?.session) refreshExtensionAction(extension)
        }

        override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? {
            if (diagOn) diagEvent("收到弹窗请求(toggle) ${extension.id}")
            return toggleExtensionPopup(extension, false)
        }

        override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? {
            if (diagOn) diagEvent("收到弹窗请求(open) ${extension.id}")
            return toggleExtensionPopup(extension, true)
        }
    }

    private val extensionTabDelegate = object : WebExtension.TabDelegate {
        override fun onNewTab(source: WebExtension, createDetails: WebExtension.CreateTabDetails): GeckoResult<GeckoSession>? {
            val envId = current?.envId ?: envs.keys.firstOrNull() ?: return GeckoResult.fromValue(null)
            val tab = Tab(TabStore.newId(), envId, createDetails.url)
            tab.awaitingOpen = true
            val session = newSession(tab)
            tab.session = session
            tabs.add(tab)
            if (stripBuilt) addStripTab(tab)
            envs[envId]?.let {
                Toast.makeText(this@BrowserActivity, "扩展在账号“${it.name}”里打开了页面", Toast.LENGTH_SHORT).show()
            }
            if (createDetails.active == true || current == null) {
                hideSwitcher()
                selectTab(tab)
            } else {
                session.setActive(holdsMedia(tab) && isStarted)
                updateTabCount()
            }
            return GeckoResult.fromValue(session)
        }

        override fun onOpenOptionsPage(source: WebExtension) {
            val url = source.metaData.optionsPageUrl
            val envId = current?.envId ?: envs.keys.firstOrNull()
            if (url.isNullOrBlank() || envId == null) {
                Toast.makeText(this@BrowserActivity, "这个扩展没有可用的设置页面", Toast.LENGTH_SHORT).show()
            } else openTab(envId, url)
        }
    }

    /** 保留原网址的本地错误页（DoH / 无法连接）。 */
    private fun isKeptUrlErrorPage(url: String) =
        url.startsWith(DOH_ERROR_PAGE) || url.startsWith(NET_ERROR_PAGE)

    /** 需要显示“无法连接”页的内核错误码；返回页面用的原因标识，其他错误返回 null。 */
    private fun netErrorReason(code: Int): String? = when (code) {
        WebRequestError.ERROR_OFFLINE -> "offline"
        WebRequestError.ERROR_UNKNOWN_HOST -> "dns"
        WebRequestError.ERROR_NET_TIMEOUT -> "timeout"
        WebRequestError.ERROR_CONNECTION_REFUSED -> "refused"
        WebRequestError.ERROR_NET_RESET, WebRequestError.ERROR_NET_INTERRUPT -> "reset"
        WebRequestError.ERROR_PROXY_CONNECTION_REFUSED, WebRequestError.ERROR_UNKNOWN_PROXY_HOST -> "proxy"
        WebRequestError.ERROR_SECURITY_BAD_CERT -> "cert"
        WebRequestError.ERROR_SECURITY_SSL -> "ssl"
        else -> null
    }

    private fun isLocalErrorPage(url: String) =
        isKeptUrlErrorPage(url) || url == HTTPS_ONLY_ERROR_PAGE || url == SAFE_BROWSING_ERROR_PAGE

    // ---------- 网络恢复后重载错误页 ----------

    private var networkRetryCallback: ConnectivityManager.NetworkCallback? = null

    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }

    private fun armNetworkRetry(tab: Tab) {
        tab.retryOnNetwork = true
        tab.retryBaseline = connectivity.activeNetwork?.takeIf {
            connectivity.getNetworkCapabilities(it)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }
    }

    /** 只有前台正显示网络错误页时才监听网络，其他时候注销。 */
    private fun syncNetworkRetry() {
        val tab = current
        val need = isStarted && tab != null && tab.retryOnNetwork && tab.dohErrorPage
        val registered = networkRetryCallback
        if (need && registered == null) {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (networkRetryCallback === this) {
                        onRetryNetwork(network, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                    }
                }

                override fun onLost(network: Network) {
                    if (networkRetryCallback === this) onRetryNetwork(network, false)
                }
            }
            if (runCatching {
                    connectivity.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
                }.isSuccess
            ) networkRetryCallback = callback
        } else if (!need && registered != null) {
            networkRetryCallback = null
            runCatching { connectivity.unregisterNetworkCallback(registered) }
        }
    }

    private fun onRetryNetwork(network: Network, usable: Boolean) {
        val tab = current ?: return
        if (!tab.retryOnNetwork || !tab.dohErrorPage) return
        if (!usable) {
            // 原来的网络断过，之后它重新可用也算恢复
            if (tab.retryBaseline == network) tab.retryBaseline = null
            return
        }
        if (tab.loading || tab.retryBaseline == network) return
        val url = tab.url ?: return
        // load() 会清掉标记并注销监听；再失败时以新网络为基准，不会原地循环
        load(tab, url)
    }

    /** 仅诊断模式使用：记录网页滚动位置。 */
    private val diagScrollDelegate = object : GeckoSession.ScrollDelegate {
        override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
            if (::geckoView.isInitialized && geckoView.session === session) {
                browserLayout.pageScrolled(scrollY)
                scrollPerfDiag.onWebScrollChanged(scrollY)
            }
        }
    }

    /** 已访问链接变色：按账号查历史。记录历史仍走 recordHistory，这里不写任何东西。 */
    private inner class VisitedDelegate(private val tab: Tab) : GeckoSession.HistoryDelegate {
        override fun onVisited(
            session: GeckoSession,
            url: String,
            lastVisitedURL: String?,
            flags: Int
        ): GeckoResult<Boolean>? {
            val visited = (flags and GeckoSession.HistoryDelegate.VISIT_TOP_LEVEL) != 0 &&
                (flags and GeckoSession.HistoryDelegate.VISIT_UNRECOVERABLE_ERROR) == 0 &&
                (url.startsWith("http://") || url.startsWith("https://"))
            return GeckoResult.fromValue(visited)
        }

        override fun getVisited(session: GeckoSession, urls: Array<out String>): GeckoResult<BooleanArray>? {
            val result = history.visited(tab.envId, urls) ?: return null
            return GeckoResult.fromValue(result)
        }
    }

    /** 网页权限委托：系统权限只在网页实际请求时申请，站点决定由用户逐次确认。 */
    private inner class SitePermissionDelegate(private val tab: Tab) : GeckoSession.PermissionDelegate {
        override fun onAndroidPermissionsRequest(
            session: GeckoSession,
            permissions: Array<out String>?,
            callback: GeckoSession.PermissionDelegate.Callback
        ) {
            handleAndroidSitePermissionRequest(tab, session, permissions, callback)
        }

        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission
        ): GeckoResult<Int>? {
            if (perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ||
                perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE) {
                return GeckoResult.fromValue(
                    if (BrowserPrefs.blockAutoplay(this@BrowserActivity)) {
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                    } else {
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                    }
                )
            }
            if (perm.permission == GeckoSession.PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS ||
                perm.permission == GeckoSession.PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS) {
                return showLocalAccessRequest(tab, session, perm)
            }
            if (perm.permission == GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS ||
                perm.permission == GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS ||
                perm.permission == GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE) {
                return showLocalAccessRequest(tab, session, perm)
            }
            if (perm.permission != GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION) {
                return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT)
            }
            return showLocationPermissionRequest(tab, session, perm)
        }

        override fun onMediaPermissionRequest(
            session: GeckoSession,
            uri: String,
            video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            callback: GeckoSession.PermissionDelegate.MediaCallback
        ) {
            showMediaPermissionRequest(tab, session, uri, video, audio, callback)
        }
    }

    /** 全屏的是横向视频时转横屏；竖向视频和非视频全屏不动。 */
    private inner class FullScreenVideoDelegate(private val tab: Tab) : MediaSession.Delegate {
        override fun onFullscreen(
            session: GeckoSession,
            mediaSession: MediaSession,
            enabled: Boolean,
            meta: MediaSession.ElementMetadata?
        ) {
            if (tab.session !== session || tab !== current) return
            requestedOrientation =
                if (enabled && meta != null && meta.width > meta.height) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
        }

        // 只记状态：是否保活在切标签 / 退后台 / 回前台时决定，播放列表换集的短暂暂停不会被立刻停掉
        override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
            if (tab.session === session) setMediaPlaying(tab, true)
        }

        override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
            if (tab.session === session) setMediaPlaying(tab, false)
        }

        override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
            if (tab.session === session) setMediaPlaying(tab, false)
        }

        override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
            if (tab.session === session) setMediaPlaying(tab, false)
        }
    }

    private inner class NavDelegate(private val tab: Tab) : GeckoSession.NavigationDelegate {
        // 只有非网页协议才处理；普通网址返回 null，内核照常加载
        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest
        ): GeckoResult<AllowOrDeny>? {
            if (!isExternalUri(request.uri)) {
                // 主页面跳到另一种模式的网站：请求发出前换好。开新窗口不动当前会话；
                // 服务器重定向留给 onLocationChange（那里有防来回跳的限制）
                if (tab.session === session && !request.isRedirect &&
                    request.target != GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW
                ) {
                    syncSiteMode(tab, session, request.uri)
                }
                return null
            }
            if (tab.session === session) {
                uncoverStale(tab)
                releaseExtensionActions(tab)
            }
            askOpenExternal(tab, session, request.uri, request.hasUserGesture)
            return GeckoResult.fromValue(AllowOrDeny.DENY)
        }

        override fun onSubframeLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest
        ): GeckoResult<AllowOrDeny>? {
            if (!isExternalUri(request.uri)) return null
            // 内嵌框架只认用户点击，免得广告框架自己弹
            if (request.hasUserGesture) askOpenExternal(tab, session, request.uri, true)
            return GeckoResult.fromValue(AllowOrDeny.DENY)
        }

        override fun onLoadError(
            session: GeckoSession,
            uri: String?,
            error: WebRequestError
        ): GeckoResult<String>? {
            if (tab.session !== session) return null
            if (error.code == WebRequestError.ERROR_HTTPS_ONLY) {
                if (!uri.isNullOrBlank()) {
                    tab.url = uri
                    tab.title = "HTTPS-only 模式"
                    tab.blockedPage = true
                    updateStripLabel(tab)
                    if (tab === current) updateLocation(tab, true)
                }
                return GeckoResult.fromValue(HTTPS_ONLY_ERROR_PAGE)
            }
            // 内核安全浏览拦下的钓鱼 / 恶意网站：显示本地中文提示页
            if (error.code == WebRequestError.ERROR_SAFEBROWSING_PHISHING_URI ||
                error.code == WebRequestError.ERROR_SAFEBROWSING_MALWARE_URI ||
                error.code == WebRequestError.ERROR_SAFEBROWSING_UNWANTED_URI ||
                error.code == WebRequestError.ERROR_SAFEBROWSING_HARMFUL_URI) {
                if (!uri.isNullOrBlank()) {
                    tab.url = uri
                    tab.title = "已拦截危险网站"
                    tab.blockedPage = true
                    updateStripLabel(tab)
                    if (tab === current) updateLocation(tab, true)
                }
                return GeckoResult.fromValue(SAFE_BROWSING_ERROR_PAGE)
            }
            // 仅在强制 DoH 开启时，把主页面域名解析失败转换为 DoH 错误页。
            if (BrowserPrefs.dohEnabled(this@BrowserActivity) &&
                error.code == WebRequestError.ERROR_UNKNOWN_HOST &&
                !uri.isNullOrBlank() &&
                (Uri.parse(uri).scheme == "http" || Uri.parse(uri).scheme == "https") &&
                !Uri.parse(uri).host.isNullOrBlank()
            ) {
                tab.url = uri
                tab.dohErrorPage = true
                armNetworkRetry(tab)
                tab.title = "安全 DNS"
                updateStripLabel(tab)
                if (tab === current) updateLocation(tab, true)
                val errorPage = DOH_ERROR_PAGE + "?server=" +
                    Uri.encode(BrowserPrefs.dohServer(this@BrowserActivity)) +
                    "&url=" + Uri.encode(uri)
                return GeckoResult.fromValue(errorPage)
            }
            // 断网、超时、连接被拒、证书 / TLS 错误等：本地“无法连接”页，不提供跳过按钮；不自动重试。
            // 这个回调只来自主页面（内核的 LoadURIDelegate 不进子框架）。
            val reason = netErrorReason(error.code)
            if (reason != null && !uri.isNullOrBlank() &&
                (uri.startsWith("http://") || uri.startsWith("https://"))
            ) {
                tab.url = uri
                // 和 DoH 错误页共用标记：保留原网址、刷新重新请求原网址、不写历史
                tab.dohErrorPage = true
                // 证书 / TLS 错误换网络也不该自动重试
                if (reason != "cert" && reason != "ssl") armNetworkRetry(tab) else tab.retryOnNetwork = false
                tab.title = "无法连接"
                updateStripLabel(tab)
                if (tab === current) updateLocation(tab, true)
                return GeckoResult.fromValue(
                    NET_ERROR_PAGE + "?reason=" + reason + "&url=" + Uri.encode(uri)
                )
            }
            return null
        }

        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean
        ) {
            if (tab.session !== session) return
            sessionOpened(tab, session)
            // started 为 true 说明新网页已经开始：这次地址变化是它提交了，内核已清掉上一页的角标
            if (tab.started && url != BLANK) releaseExtensionActions(tab)
            if (url == HTTPS_ONLY_ERROR_PAGE || (url != null && isKeptUrlErrorPage(url))) {
                if (tab === current) updateLocation(tab, false)
                return
            }
            // 本地网络错误页在新标签中没有历史记录时，返回会导航到 about:blank。
            if (url == BLANK && tab.dohErrorPage && tab.started && tab === current) {
                goHome(viaBack = true)
                return
            }
            // HTTPS-only 错误页在新标签中没有历史记录时，会把自身导航到 about:blank；
            // 将这次明确的“返回”交给浏览器起始页路径，避免只显示空白页且地址栏仍停留在 HTTP 网址。
            if (url == BLANK && tab.title == "HTTPS-only 模式" && tab === current) {
                goHome(viaBack = true)
                return
            }
            val old = tab.url
            val next = if (url == null || url == BLANK) null else url
            // 会话刚打开时 Gecko 会先报一个空白页：那不是用户要看的页面，
            // 已经有网址时别把网址和标题清掉，否则地址栏和标签文字会闪一下；
            // 直播聊天的状态也一样：空白页不算换了页面，不清状态、不停用聊天扩展
            if (next == null && old != null) return
            if (old != next) {
                if (diagOn && (tab.id in youtubeChatExpandedTabs || youtubeChatPending.containsKey(tab.id) || youtubeChatPorts.containsKey(tab.id))) {
                    diagEvent("直播聊天：网址变化，清除聊天状态 标签=${tab.id.take(8)} ${old?.let { hostOf(it) }}→${next?.let { hostOf(it) }}")
                }
                youtubeChatExpandedTabs.remove(tab.id)
                youtubeChatPending.remove(tab.id)
                youtubeChatActivationWaiters.remove(tab.id)
                youtubeChatInFlightTabs.remove(tab.id)
                youtubeChatInjector.cancel(tab.id)
                maybeDisableYoutubeChatExtension()
            }
            val oldTitle = tab.title
            // 弹框只会为当前标签弹出：后台标签跳转不能把它关掉
            if (old != next && tab === current) cancelSitePermissionDialogs()
            // 临时定位许可随当前页面导航失效，避免离开页面后被同账号的其他标签继承。
            SiteMediaPermissionStore.originOf(old)?.let { previousOrigin ->
                resetTemporaryLocationPermission(tab.envId, previousOrigin)
            }
            SiteMediaPermissionStore.originOf(next)?.let { nextOrigin ->
                resetTemporaryLocationPermission(tab.envId, nextOrigin)
            }
            // 换了站点，旧标题作废；同站内跳转保留旧标题，等新标题回调；网址没变就不用解析网址
            val oldHost = if (old != next) tab.host else null
            tab.url = next
            // 后退 / 前进 / 重定向到了另一种模式的网站：换设置并刷新一次
            if (old != next && next != null && syncSiteMode(tab, session, next)) {
                reloadForSiteMode(tab, session, next)
            }
            tab.trackingPermission = perms.firstOrNull {
                it.permission == GeckoSession.PermissionDelegate.PERMISSION_TRACKING
            }
            tab.trackingProtectionExcluded = tab.trackingPermission?.value ==
                GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
            if (tab === current) updateTrackingShield()
            if (old == null || next == null || (old != next && oldHost != tab.host)) tab.title = null
            // 单页应用切路由只改网址、不触发整页加载：在这里记历史
            if (old != next && next != null && tab.started && !tab.loading && !tab.dohErrorPage && !tab.blockedPage) {
                recordHistory(tab)
            }
            // 标签文字只由标题和网址决定，两者都没变就不重算
            if (old != next || oldTitle != tab.title) updateStripLabel(tab)
            if (tab === current) updateLocation(tab, old != next)
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            if (tab.session !== session) return
            tab.canGoBack = canGoBack
            if (tab === current) setBackEnabled(navBackEnabled(tab))
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            if (tab.session !== session) return
            tab.canGoForward = canGoForward
            if (tab === current) setForwardEnabled(navForwardEnabled(tab))
        }

        // target="_blank" / window.open：在同一个账号下开新标签，并把新会话交给网页（window.opener 可用）。
        // 只响应当前标签（后台页面不能自己弹标签），其他情况返回 null，网页的开窗请求失败。
        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            if (tab !== current || tab.session !== session) return null
            return GeckoResult.fromValue(openWindowTab(tab, uri))
        }
    }

    private inner class ContentDel(private val tab: Tab) : GeckoSession.ContentDelegate {
        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            if (tab.session !== session || tab !== current) return
            if (fullScreen &&
                BrowserPrefs.blockAutoplay(this@BrowserActivity) &&
                BrowserPrefs.strictAutoplay(this@BrowserActivity) &&
                !tab.mediaPlaying
            ) {
                // 严格模式下，视频尚未进入播放状态时不接受伴随首次播放触发的全屏请求。
                // 视频开始播放后，用户再点播放器全屏按钮仍走原有全屏流程。
                session.exitFullScreen()
                return
            }
            // 全屏切换不会再触发首帧，盖层撤不掉；只改内核底色
            session.compositorController.setClearColor(Color.WHITE)
            setWebFullScreen(session, fullScreen)
        }

        override fun onContextMenu(
            session: GeckoSession,
            screenX: Int,
            screenY: Int,
            element: GeckoSession.ContentDelegate.ContextElement
        ) {
            if (tab.session !== session || tab !== current) return
            showContextMenu(tab, screenX, screenY, element)
        }

        // 网页要下载文件：整个响应交给应用保存
        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            if (tab.session !== session) {
                try { response.body?.close() } catch (e: Exception) { }
                return
            }
            uncoverStale(tab)
            releaseExtensionActions(tab)
            handleDownload(tab, response)
        }

        // 网页自己 window.close()：关掉这个标签（下一帧再做，不在回调里直接关会话）
        override fun onCloseRequest(session: GeckoSession) {
            if (tab.session !== session) return
            geckoView.post { if (tabs.contains(tab)) closeTabFromStrip(tab) }
        }

        override fun onCrash(session: GeckoSession) {
            handleContentProcessDeath(tab, session, "crash")
        }

        override fun onKill(session: GeckoSession) {
            handleContentProcessDeath(tab, session, "kill")
        }

        override fun onFirstComposite(session: GeckoSession) {
            // 只用于诊断：合成器启动 / 重启后的第一帧，画面可能还是空白
            if (tab.session !== session) return
            diagLoadEvent(tab, "首次合成画面")
        }

        override fun onFirstContentfulPaint(session: GeckoSession) {
            if (tab.session !== session) return
            diagLoadEvent(tab, "首次内容绘制 FCP")
            // 新网页开始加载之后的首次内容绘制：可以露出网页了
            if (tab.started) uncoverStale(tab)
            tab.hadContent = true
            if (tab.started) markPainted(tab)
            requestBookmarkPreloadAfterFirstPaint()
            requestSessionStatePreload()
        }

        override fun onTitleChange(session: GeckoSession, title: String?) {
            if (tab.session !== session || tab.dohErrorPage) return
            val t = title?.takeIf { it.isNotBlank() }
            if (t == tab.title) return
            tab.title = t
            updateStripLabel(tab)
            // 加载完成后才到的标题：只改这一条历史，不改访问时间
            val url = tab.url
            if (t != null && url != null && tab.started && !tab.loading && !tab.blockedPage) {
                history.updateTitle(tab.envId, url, t)
                invalidateSuggestionCache()
            }
        }
    }

    private inner class ProgDelegate(private val tab: Tab) : GeckoSession.ProgressDelegate {
        override fun onSessionStateChange(session: GeckoSession, sessionState: GeckoSession.SessionState) {
            // 停放的会话晚到的快照也收下：重启后从起始页后退要靠它
            if (tab.session !== session && tab.parked !== session) return
            tab.sessionState = sessionState
            tab.sessionStateJson = null
            tab.sessionStateDirty = true
            tab.restoringSessionState = false
            // 仅标记待保存；避免在高频滚动回调中序列化大状态或同步写盘。
            tab.changed = true
            if (tab === current) saveLateSessionState()
        }

        override fun onPageStart(session: GeckoSession, url: String) {
            if (tab.session !== session) return
            reloadSentAt.remove(tab.id)
            sessionOpened(tab, session)
            if (tab !== current && !holdsMedia(tab) && !tab.finishInBackground &&
                !PictureInPictureHost.isSource(session) && !isLocalErrorPage(url)
            ) {
                // 后台标签发生了新导航，旧页面快照不再对应当前网址。
                tab.sessionState = null
                tab.sessionStateJson = null
                tab.sessionStateDirty = true
                tab.restoringSessionState = false
                tab.changed = true
                // 拦住由网页 / 扩展在后台触发的新导航；保存目标网址，切回时再加载。
                if (url.isNotBlank() && url != BLANK) {
                    tab.url = url
                    updateStripLabel(tab)
                }
                tab.reloadOnSelect = true
                diagLoadStarted.remove(tab.id)
                diagProgressLogged.remove(tab.id)
                discardSession(tab)
                return
            }
            // 会话刚打开时的空白页不算一次加载：不显示进度条，也不当成“开始”。
            // 若这是恢复快照时产生的空白回调，不消费恢复标记。
            if (url == BLANK) {
                if (!tab.restoringSessionState) {
                    tab.sessionState = null
                    tab.sessionStateJson = null
                    tab.sessionStateDirty = true
                    tab.changed = true
                }
                return
            }
            if (!isKeptUrlErrorPage(url)) {
                tab.dohErrorPage = false
                tab.retryOnNetwork = false
            }
            if (url != HTTPS_ONLY_ERROR_PAGE && url != SAFE_BROWSING_ERROR_PAGE) tab.blockedPage = false
            // 当前会话开始新的真实导航时，取消尚未完成的文件选择复制。
            prompts.cancelPendingFile(session)
            // 快照恢复触发的首次真实导航保留状态；之后的新导航清除旧快照。
            if (tab.restoringSessionState) {
                tab.restoringSessionState = false
            } else {
                tab.sessionState = null
                tab.sessionStateJson = null
                tab.sessionStateDirty = true
                tab.changed = true
            }
            diagLoadEvent(tab, "Gecko onPageStart")
            // 当前标签开始打开新页面时把工具栏放出来
            if (tab === current) browserLayout.show()
            // 任一标签正在导航时都暂停非必要后台任务；当前标签的网页请求始终由 Gecko 自己处理。
            backgroundTaskScheduler.setForegroundLoading(true)
            pauseIconFetchForPageLoad()
            pauseListIconFetchForPageLoad()
            releaseBuiltInsForNewPage(tab)
            tab.started = true
            tab.loading = true
            tab.progress = PROGRESS_MIN
            if (!pageLoadStartedAt.containsKey(tab.id)) {
                pageLoadStartedAt[tab.id] = android.os.SystemClock.elapsedRealtime()
                pageLoadDurations.remove(tab.id)
            }
            if (tab === current) {
                updatePageTime(tab)
                updateRefreshButton(tab)
                showLoadingProgress()
            }
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            if (tab.session !== session) return
            sessionOpened(tab, session)
            if (!tab.started) return
            // 只记录首次进度和关键进度点，避免诊断日志被高频回调刷满。
            if (diagOn) {
                if (progress > 0 && diagProgressLogged.add(tab.id)) diagLoadEvent(tab, "首次收到页面进度")
                if (tab.progress < 10 && progress >= 10) diagLoadEvent(tab, "页面进度达到 10%")
                if (tab.progress < 50 && progress >= 50) diagLoadEvent(tab, "页面进度达到 50%")
            }
            // 不逐帧推进视觉进度；到达一半时只确认进入实色加载状态。
            val p = maxOf(progress, tab.progress)
            if (p != tab.progress) tab.progress = p
            if (tab === current && progress >= 50 && progressStage != 2) showLoadingProgress()
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            if (tab.session !== session) return
            sessionOpened(tab, session)
            // 还没有真正开始过加载（只是空白页的结束）：忽略
            if (!tab.started) {
                refreshingTabs.remove(tab.id)
                return
            }
            refreshingTabs.remove(tab.id)
            uncoverStale(tab)
            releaseExtensionActions(tab)
            if (diagOn) {
                diagLoadEvent(tab, "Gecko onPageStop success=$success")
                diagLoadStarted.remove(tab.id)
                diagProgressLogged.remove(tab.id)
            }
            tab.loading = false
            tab.finishInBackground = false
            tab.progress = 100
            // 停止、失败和本地错误页不算加载成功：不显示耗时，不写历史
            val loaded = success && !tab.dohErrorPage && !tab.blockedPage
            pageLoadStartedAt.remove(tab.id)?.let { started ->
                if (loaded) {
                    pageLoadDurations[tab.id] = (android.os.SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
                }
            }
            if (loaded) recordHistory(tab)
            val iconJob = iconAfterLoad.remove(tab.id)
            if (success) iconJob?.invoke()
            if (tab === current) updatePageTime(tab)
            if (tab.started) markPainted(tab)
            if (tab === current) {
                updateRefreshButton(tab)
                finishProgress()
            }
            if (trimPending && current?.loading != true) {
                trimPending = false
                trimBackground()
            }
            runDeferredBackgroundWorkIfIdle()
            syncNetworkRetry()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) registerBackCallback()
        val startupFrom = android.os.SystemClock.elapsedRealtime()
        // 标签偏好文件由系统在后台线程读入：最先发起，和内核启动重叠
        tabStore = TabStore(this)
        // 先启动 Gecko 内核：它的启动在自己的线程里进行，下面读存储、搭界面的时间正好和它重叠
        Gecko.runtime(this)
        // 后台播放 / 画中画会让别的账号保持活跃，这时不自动填充密码
        PasswordVault.otherAccountActive = { accountId ->
            tabs.any { t ->
                val s = t.session
                t.envId != accountId && s != null && (holdsMedia(t) || PictureInPictureHost.isSource(s))
            }
        }
        // 内核启动时已经读过同一份偏好，这里只是取内存里的值
        diagOn = BrowserPrefs.diagnostics(this)
        if (diagOn && startupTimed) {
            diagEvent("界面新建（进程还在）：${if (savedInstanceState != null) "系统重建" else "重新打开"}")
        }
        if (diagOn && !startupTimed) {
            diagEvent("启动：进程启动到 onCreate ${startupFrom - android.os.Process.getStartElapsedRealtime()}ms")
        }
        startupTimed = true
        diagStartup("内核启动调用返回", startupFrom)
        envStore = EnvStore(this)
        closedTabStore = ClosedTabStore(this)
        prompts = Prompts(this)
        shortcutStore = ShortcutStore(this)
        bookmarkStore = BookmarkStore(this)
        // 书签 JSON 解析延后到网页加载空闲时；设置值本身很小，仍在启动时读取。
        bookmarkSort = BrowserPrefs.bookmarkSort(this)
        historySort = BrowserPrefs.historySort(this)
        history = History(this)

        // 标签和账号数据先准备好；首个 GeckoSession 会在 buildUi 创建 GeckoView 后立即启动，
        // 不再等底部栏、标签切换页、书签/历史面板和下载面板全部构建完。
        envs = envStore.load().associateBy { it.id }
        diagStartup("存储对象和账号读取完成", startupFrom)
        prepareStartupTabs(savedInstanceState == null, intent)
        diagStartup("标签恢复完成", startupFrom)
        setContentView(buildUi())
        diagStartup("主界面创建完成", startupFrom)
        Ui.darkSystemBarIcons(window)

        BrowserExtensions.setProcessStateListener {
            if (isStarted) showExtensionProcessRecoveryPrompt()
        }
        extensionController = BrowserExtensions.controller(this)
        // 安装 / 更新可能在扩展页关掉、浏览器已经回到前台后才完成
        ExtensionsActivity.lateChangeListener = {
            if (isStarted && ExtensionsActivity.consumeChanged()) requestInstalledExtensionsLoad()
        }
        geckoActivityResultDelegate = GeckoActivityResultDelegate(this)
        Gecko.runtime(this).setActivityDelegate(geckoActivityResultDelegate)
        updateDiagnosticStatus()
        videoDiag.sync(this, diagOn, extensionController)
        // 扩展在 GeckoRuntime 启动时已经由内核加载；list() 只用于取得对象并绑定应用委托。
        // 不让扩展列表 / 内置扩展停用回调挡住首个网页会话。内置扩展没有静态网页脚本，
        // 翻译和 YouTube 聊天仍只会在用户主动操作后启用并定向注入。
        diagStartup("扩展控制器和委托设置完成", startupFrom)
        initializeTabs(savedInstanceState == null, intent)
        diagStartup("首个标签初始化调用返回", startupFrom)
        requestDeferredUi()
        requestIdleDataPreloads()
        if (BrowserPrefs.builtinMayBeEnabled(this) || BrowserPrefs.userExtensionsMayBeEnabled(this)) {
            requestInstalledExtensionsLoad()
        }
        // 启动后停在起始页：先把网页进程启动好；有网页要加载时不做，避免影响打开网页
        if (current?.url == null) {
            window.decorView.post { if (!isDestroyed && current?.url == null) Gecko.runtime(this).warmUp() }
        }
    }

    /** 网页导航空闲后才执行数据预热；书签读取与界面应用分成两个可让出调度权的阶段。 */
    private fun requestIdleDataPreloads() {
        // 历史已经读进内存：不再开线程，只让联想缓存重新生成（它可能是读取完成前建的）。
        if (history.isLoaded) {
            invalidateSuggestionCache()
            return
        }
        // 历史仍在低优先级空闲任务中读取；地址栏联想在它完成前只显示书签。
        backgroundTaskScheduler.enqueueCancellable(
            "history-preload",
            BackgroundTaskScheduler.Priority.MAINTENANCE
        ) { control, done ->
            Thread {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                try {
                    history.preload()
                } catch (_: Exception) { }
                runOnUiThread {
                    if (!control.isCancelled() && !isDestroyed) {
                        invalidateSuggestionCache()
                        if (::urlInput.isInitialized && urlInput.hasFocus()) updateSuggestions()
                    }
                    done()
                    if (control.isCancelled() && isStarted) requestIdleDataPreloads()
                }
            }.start()
        }
    }

    /**
     * 首次网页内容绘制后再读取书签。读取、解析、应用拆成独立阶段；
     * 网页导航若在阶段之间开始，后续阶段留在调度队列中，导航空闲后再继续。
     */
    private fun requestBookmarkPreloadAfterFirstPaint() {
        if (bookmarkPreloadStarted || bookmarkDataLoaded || isDestroyed) return
        bookmarkPreloadStarted = true
        var snapshot: BookmarkStore.Snapshot? = null
        var data: BookmarkData? = null
        backgroundTaskScheduler.enqueueCancellableSteps(
            "bookmark-preload",
            BackgroundTaskScheduler.Priority.MAINTENANCE,
            listOf(
                { control, done ->
                    Thread {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                        snapshot = if (control.isCancelled()) null else try { bookmarkStore.readSnapshot() } catch (_: Exception) { null }
                        runOnUiThread {
                            done()
                            if (control.isCancelled() && isStarted && !bookmarkDataLoaded) {
                                bookmarkPreloadStarted = false
                                requestBookmarkPreloadAfterFirstPaint()
                            }
                        }
                    }.start()
                },
                { control, done ->
                    Thread {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                        data = if (control.isCancelled()) null else try { snapshot?.let { bookmarkStore.parse(it) } } catch (_: Exception) { null }
                        runOnUiThread {
                            done()
                            if (control.isCancelled() && isStarted && !bookmarkDataLoaded) {
                                bookmarkPreloadStarted = false
                                requestBookmarkPreloadAfterFirstPaint()
                            }
                        }
                    }.start()
                },
                { control, done ->
                    if (control.isCancelled() || isDestroyed || bookmarkDataLoaded) {
                        done()
                        if (control.isCancelled() && isStarted && !bookmarkDataLoaded) {
                            bookmarkPreloadStarted = false
                            requestBookmarkPreloadAfterFirstPaint()
                        }
                    } else {
                        val loaded = data
                        if (loaded == null) {
                            bookmarkPreloadStarted = false
                        } else {
                            bookmarks.clear()
                            bookmarks.addAll(loaded.items)
                            invalidateSuggestionCache()
                            bookmarkFolders.clear()
                            bookmarkFolders.addAll(loaded.folders)
                            bookmarkUrlCache = null
                            bookmarkDataLoaded = true
                            updateStar()
                            if (::urlInput.isInitialized && urlInput.hasFocus()) updateSuggestions()
                            if (::listPage.isInitialized && listPage.visibility == View.VISIBLE && listMode == LIST_BOOKMARKS) showCurrentList()
                        }
                        done()
                    }
                }
            )
        )
    }

    /** 首次内容绘制后，空闲时只预解析最近使用的一个后台标签快照。 */
    private var sessionStatePreloadRequested = false

    private fun requestSessionStatePreload() {
        if (sessionStatePreloadRequested || isDestroyed) return
        val tab = tabs.asSequence()
            .filter { it !== current && it.session == null && it.sessionState == null && (it.stateOnDisk || !it.sessionStateJson.isNullOrEmpty()) }
            .maxByOrNull { it.lastUsed } ?: return
        sessionStatePreloadRequested = true
        backgroundTaskScheduler.enqueueCancellable(
            "session-state-preload",
            BackgroundTaskScheduler.Priority.MAINTENANCE
        ) { control, done ->
            tabStore.preloadSessionState(tab, { control.isCancelled() }) {
                runOnUiThread {
                    if (control.isCancelled()) sessionStatePreloadRequested = false
                    done()
                    if (control.isCancelled() && isStarted) requestSessionStatePreload()
                }
            }
        }
    }

    /** 书签操作由用户主动触发时确保数据完整；正常网页加载期间不会调用。 */
    private fun ensureBookmarkDataLoaded() {
        if (bookmarkDataLoaded) return
        val data = bookmarkStore.load()
        bookmarks.clear()
        bookmarks.addAll(data.items)
        invalidateSuggestionCache()
        bookmarkFolders.clear()
        bookmarkFolders.addAll(data.folders)
        bookmarkUrlCache = null
        bookmarkDataLoaded = true
        updateStar()
    }

    /** 冷启动先恢复标签元数据，不触碰尚未创建的界面控件。 */
    private fun prepareStartupTabs(isFreshLaunch: Boolean, launchIntent: Intent?) {
        val requestedEnvId = launchIntent?.getStringExtra(EXTRA_ID)
        if (isFreshLaunch) pendingExternalUrl = externalUrlOf(launchIntent)
        val first = restoreTabs()
        clearDeletedData()
        val requestedTab = requestedEnvId?.let { id -> tabs.firstOrNull { it.envId == id } }
        val selected = when {
            requestedTab != null -> requestedTab
            requestedEnvId != null && envs.containsKey(requestedEnvId) -> {
                val env = envs.getValue(requestedEnvId)
                Tab(TabStore.newId(), env.id, env.lastUrl ?: startUrl()).also {
                    tabs.add(it)
                    it.lastUsed = ++seq
                }
            }
            else -> first
        }
        current = selected
        externalChoicePending = isFreshLaunch && pendingExternalUrl != null && envs.isNotEmpty()
        startupTabToLoad = if (externalChoicePending) null
            else selected?.takeIf { it.url != null && it.session == null }
        startupTabsPrepared = true
    }

    /** GeckoView 和 SelectionBar 已就绪；在继续构建其余界面前先启动恢复网页。 */
    private fun startPreparedStartupTab() {
        val tab = startupTabToLoad ?: return
        startupTabToLoad = null
        if (tab !== current) return
        val targetUrl = tab.url ?: return
        tab.reloadOnSelect = false
        val hasSessionState = prepareSavedSessionState(tab)
        tab.loading = true
        tab.started = false
        tab.progress = PROGRESS_MIN
        backgroundTaskScheduler.setForegroundLoading(true)
        pageLoadStartedAt[tab.id] = android.os.SystemClock.elapsedRealtime()
        val session = createSession(tab)
        attach(session)
        if (!hasSessionState) {
            session.loadUri(targetUrl)
        }
    }

    /** 延迟解析当前标签的快照；后台标签的快照字符串不在冷启动时逐个反序列化。 */
    private fun prepareSavedSessionState(tab: Tab): Boolean {
        if (tab.sessionState == null) {
            // 冷启动 / 切到还没读过的标签：这时才读它这一个快照文件
            val savedJson = tab.sessionStateJson
                ?: if (tab.stateOnDisk) tabStore.readSnapshot(tab.id) else null
            // 没有可读的快照时不动“待保存”标记，否则刚清掉的旧快照会从保存缓存里写回去。
            if (savedJson != null) {
                val restored = runCatching { GeckoSession.SessionState.fromString(savedJson) }.getOrNull()
                val wasDirty = tab.sessionStateDirty
                tab.sessionState = restored
                // 解析成功只是延迟恢复，不必重写；损坏的快照标记为待清除。
                tab.sessionStateDirty = wasDirty || restored == null
                if (restored == null) tab.changed = true
            }
        }
        tab.sessionStateJson = null
        // 快照当前页和标签网址对不上说明快照是旧的：丢弃，改按网址加载
        val state = tab.sessionState
        val url = tab.url
        if (state != null && url != null) {
            val entry = runCatching { state[state.currentIndex].uri }.getOrNull()
            if (entry != url) {
                if (diagOn) diagEvent("丢弃过期快照 ${tab.id.take(8)}：快照 ${entry?.let { hostOf(it) } ?: "读不到"}，标签 ${hostOf(url)}")
                tab.sessionState = null
                tab.sessionStateDirty = true
                tab.changed = true
            }
        }
        return tab.sessionState != null
    }

    /** 恢复标签并立即创建当前会话；扩展列表与内置扩展状态在后台回调中补齐。 */
    private fun initializeTabs(isFreshLaunch: Boolean, launchIntent: Intent?) {
        val requestedEnvId = launchIntent?.getStringExtra(EXTRA_ID)
        if (isFreshLaunch && !startupTabsPrepared) pendingExternalUrl = externalUrlOf(launchIntent)
        val first = if (startupTabsPrepared) current else restoreTabs()
        startupTabsPrepared = false
        applyLayoutMode()
        val requestedTab = requestedEnvId?.let { id -> tabs.firstOrNull { it.envId == id } }
        when {
            requestedTab != null -> selectTab(requestedTab)
            requestedEnvId != null && envs.containsKey(requestedEnvId) -> {
                val env = envs.getValue(requestedEnvId)
                openTab(env.id, env.lastUrl ?: startUrl())
            }
            first != null -> selectTab(first)
            else -> {
                updateChrome()
                if (pendingExternalUrl == null) newTab()
            }
        }
        // 扩展列表回调可能晚于 Activity.onStart；这种情况下补处理冷启动外部链接。
        if (isStarted && pendingExternalUrl != null) handleExternalUrl()
    }

    /** 别的应用要打开链接（本浏览器已在运行，singleTask 把新 intent 送到这里）。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingExternalUrl = externalUrlOf(intent) ?: return
        // 界面已经可见（没经过 onStart）就现在处理；否则等 onStart
        if (isStarted) handleExternalUrl()
    }

    /** 只接受 http / https 的 VIEW 意图，其他一律忽略。 */
    private fun externalUrlOf(intent: Intent?): String? {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return null
        val data = intent.data ?: return null
        val scheme = data.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        return data.toString()
    }

    /** 弹“用哪个账号打开”，选好后在该账号下新开一个标签。取消就什么都不做。 */
    private fun handleExternalUrl() {
        val url = pendingExternalUrl ?: return
        pendingExternalUrl = null
        // 盖在网页上的面板先收起来，免得新标签被挡住
        hideSwitcher()
        if (::listPage.isInitialized && listPage.visibility == View.VISIBLE) closeList()
        hideDownloadsPage()
        hideSuggestions()
        val list = envs.values.toList()
        if (list.isEmpty()) {
            createAccountAndOpen(url)
            return
        }
        val labels = Array<CharSequence>(list.size + 1) { i ->
            if (i < list.size) coloredName(list[i]) else "＋ 新建账号"
        }
        AlertDialog.Builder(this)
            .setTitle("用哪个账号打开 ${hostOf(url)}")
            .setItems(labels) { _, which ->
                if (which < list.size) {
                    externalChoicePending = false
                    openTab(list[which].id, url)
                } else {
                    createAccountAndOpen(url)
                }
            }
            .setNegativeButton("取消", null)
            .setOnDismissListener {
                // 选“新建账号”时还要等起名框的结果，由起名框关闭时处理
                if (!creatingExternalAccount) resumeAfterExternalChoice()
            }
            .show()
    }

    /** 用户取消了外部链接：补上启动时暂缓的网页。 */
    private fun resumeAfterExternalChoice() {
        if (!externalChoicePending || isDestroyed) return
        externalChoicePending = false
        current?.takeIf { it.session == null && it.url != null }?.let { selectTab(it) }
        syncBackgroundTaskScheduler()
    }

    override fun onStart() {
        super.onStart()
        isStarted = true
        lateStateSaves = 0
        // 26：只在本界面退过后台时记一行，区分回来时是哪一种恢复
        if (diagOn && stoppedAt != 0L) diagResume()
        showExtensionProcessRecoveryPrompt()
        // 退后台时缩略图已从内存释放：切换页还开着的话，重建可见卡片把图读回来
        if (::switcher.isInitialized && switcher.visibility == View.VISIBLE) switcherAdapter.notifyDataSetChanged()
        // 先恢复当前标签和生命周期状态；非必要任务暂不派发，避免抢占网页恢复资源。
        // 仅在浏览器重新进入前台时恢复当前账号的凭据范围。
        PasswordVault.activeAccountId = current?.envId
        // 从设置页回来：诊断开关变了就同步网页控制台输出（立即生效，不用重启）
        val diag = BrowserPrefs.diagnostics(this)
        if (diag != diagOn) {
            diagOn = diag
            for (tab in tabs) tab.session?.setScrollDelegate(if (diag) diagScrollDelegate else null)
            Gecko.runtime(this).settings.setConsoleOutputEnabled(diag)
            videoDiag.sync(this, diag, extensionController)
        }
        updateDiagnosticStatus()
        // 设置页里可能换了背景图；跨天回到起始页也在这里取当天的图
        syncStartBackground()
        if (::browserLayout.isInitialized) {
            browserLayout.mode = BrowserPrefs.autoHideBars(this)
            browserLayout.show()
        }
        // 设置页可修改全局跟踪防护；返回前台时同步刷新地址栏盾牌状态。
        updateTrackingShield()
        if (consumeRestoreRefresh()) {
            reloadAfterRestore()
        } else if (needEnvRefresh) {
            // 只有从设置 / 扩展管理页返回时才重新读取可能被外部修改的共享数据；
            // 普通前后台切换不重复解析整份书签 JSON。
            needEnvRefresh = false
            val latestBookmarks = bookmarkStore.load()
            bookmarks.clear()
            bookmarks.addAll(latestBookmarks.items)
            invalidateSuggestionCache()
            bookmarkUrlCache = null
            bookmarkFolders.clear()
            bookmarkFolders.addAll(latestBookmarks.folders)
            bookmarkDataLoaded = true
            if (::listPage.isInitialized && listPage.visibility == View.VISIBLE && listMode == LIST_BOOKMARKS) showCurrentList()
            reconcileEnvs()
        }
        // 扩展页里真的改过扩展才重读；上次排队时被退后台取消的也在这里补上
        if (ExtensionsActivity.consumeChanged()) needExtensionRefresh = true
        if (needExtensionRefresh || extensionsLoadPending) {
            needExtensionRefresh = false
            requestInstalledExtensionsLoad()
        }
        current?.takeIf { it.session == null && it.url != null }?.let {
            it.autoReloaded = false
            selectTab(it)
        }
        syncSessionActivity()
        trimBackground()
        if (pendingExternalUrl != null) handleExternalUrl()
        // 先同步导航状态，再开放低优先级队列；若当前网页正在加载，调度器仍会继续阻止后台任务。
        syncBackgroundTaskScheduler()
        backgroundTaskScheduler.setAppInForeground(true)
        requestIdleDataPreloads()
        if (!bookmarkDataLoaded && current?.hadContent == true) {
            bookmarkPreloadStarted = false
            requestBookmarkPreloadAfterFirstPaint()
        }
        sessionStatePreloadRequested = false
        requestSessionStatePreload()
        syncNetworkRetry()
    }

    override fun onStop() {
        hideTabMenu()
        backgroundPopup?.dismiss()
        scrollPerfDiag.release()
        isStarted = false
        // 回前台时画面重建前，SurfaceView 挖空处会透出别的应用：先盖纯色，内核画出首帧后自动撤掉
        if (::geckoView.isInitialized && geckoView.session != null) {
            geckoView.coverUntilFirstPaint(if (webFullScreen) Color.BLACK else Color.WHITE)
        }
        extensionProcessRecoveryDialog?.dismiss()
        extensionProcessRecoveryDialog = null
        backgroundTaskScheduler.setAppInForeground(false)
        // 退后台后取消非必要图标请求；队列任务暂停，回前台后再继续。
        pauseIconFetchForPageLoad()
        pauseListIconFetchForPageLoad()
        backgroundTaskScheduler.cancel("history-preload")
        backgroundTaskScheduler.cancel("bookmark-preload")
        backgroundTaskScheduler.cancel("session-state-preload")
        backgroundTaskScheduler.cancel("extensions-refresh")
        if (!bookmarkDataLoaded) bookmarkPreloadStarted = false
        sessionStatePreloadRequested = false
        extensionPopup?.dismiss()
        syncSessionActivity()
        syncNetworkRetry()
        // 页面离开前台后不再允许异步登录回调读写任何账号的密码。
        PasswordVault.activeAccountId = null
        tabStore.saveAsync(tabs, current)
        history.saveIfDirty()
        if (bookmarksDirty) saveBookmarks()
        stoppedAt = android.os.SystemClock.elapsedRealtime()
        lateStateSaves = MAX_LATE_STATE_SAVES
        super.onStop()
        // 离开界面时收掉下载提示条，不在后台留任务
        if (::downloadBar.isInitialized) hideDownloadBar()
    }

    /**
     * 内核分批回报页面状态，退后台保存之后才到的那几批在这里补存，免得进程被杀后恢复到旧位置。
     * 由快照回调触发，没有定时器；只在退后台后的短时间内、最多补存 MAX_LATE_STATE_SAVES 次。
     * 备份恢复刚写入标签列表时不能存，否则会用旧标签覆盖它。
     */
    private fun saveLateSessionState() {
        if (lateStateSaves <= 0 || restoreRefreshPending) return
        if (android.os.SystemClock.elapsedRealtime() - stoppedAt > LATE_STATE_WINDOW_MS) {
            lateStateSaves = 0
            return
        }
        lateStateSaves--
        tabStore.saveAsync(tabs, current)
    }

    /**
     * 只在系统明确报告内存压力时回收额外资源，不做定时检查。
     * 缩略图不是浏览状态的一部分，可以随时丢弃；后台会话仅在未启用后台媒体时回收，
     * 避免为了省内存擅自中断用户正在播放的媒体。
     */
    override fun onTrimMemory(level: Int) {
        // 起始页没在显示时放掉背景图，下次显示起始页再解码
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && startBgApplied == null) {
            startBgBitmap = null
            startBgShown = null
            startBgKey = ""
        }
        super.onTrimMemory(level)
        if (diagOn) diagEvent("内存回调 onTrimMemory level=$level，存活会话 ${tabs.count { it.session != null }}/标签 ${tabs.size}")
        // 列表图标的内存缓存：只是切到别的应用时留着，系统报内存紧张或进程进了后台列表才清
        if (level != TRIM_MEMORY_UI_HIDDEN && level >= TRIM_MEMORY_RUNNING_LOW) {
            iconCache.evictAll()
            TranslationService.clearCache()
        }
        // 进入后台即可释放纯显示用途的缩略图；保留会话与快照，避免回来重建当前网页。
        if (level == TRIM_MEMORY_UI_HIDDEN || level == TRIM_MEMORY_BACKGROUND) {
            for (tab in tabs) releaseTabThumb(tab)
            // 即使系统只报告进入后台，也确保非当前会话不超过既定保留上限；
            // 不关闭当前标签，也不改变后台媒体开关的行为。
            trimBackground(MAX_BACKGROUND_HIDDEN)
            return
        }
        if (level < TRIM_MEMORY_RUNNING_LOW) return
        for (tab in tabs) releaseTabThumb(tab)
        for (tab in tabs) {
            // 内存紧张：停放的会话先关
            dropParked(tab)
            if (tab !== current && tab.session != null && !holdsMedia(tab) &&
                !PictureInPictureHost.isSource(tab.session!!)
            ) discardSession(tab)
        }
        // 系统确实报告内存压力时，先把最近的会话快照落盘，避免进程随后被杀而丢失恢复点。
        tabStore.save(tabs, current)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (diagOn) diagEvent("内存回调 onLowMemory，存活会话 ${tabs.count { it.session != null }}/标签 ${tabs.size}")
    }

    private fun releaseTabThumb(tab: Tab) {
        val bitmap = tab.thumb
        tab.thumb = null
        thumbViewFor(tab)?.setImageDrawable(null)
        if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (geckoActivityResultDelegate?.onActivityResult(requestCode, resultCode, data) == true) return
        if (prompts.onFileResult(requestCode, resultCode, data)) return
        if (requestCode == DownloadsPage.REQ_SAVE_AS) {
            if (::downloadsPage.isInitialized) downloadsPage.onSaveAsResult(resultCode, data)
            return
        }
        if (requestCode == REQ_PAGE_SHOT) {
            writePageShot(resultCode, data)
            return
        }
        if (requestCode == REQ_DIAG_EXPORT) {
            writeDiagnosticFile(resultCode, data)
            return
        }
        if (requestCode == REQ_WALLPAPER) {
            // 壁纸中心里点了地点：在当前标签里搜索
            val query = data?.getStringExtra(WallpaperActivity.EXTRA_QUERY)
            val tab = current
            if (resultCode == RESULT_OK && query != null && tab != null) load(tab, BrowserPrefs.searchUrl(this, query))
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        if (requestCode == sitePermissionRequestCode) {
            val pending = pendingAndroidPermissionRequest
            pendingAndroidPermissionRequest = null
            if (pending != null) {
                val locationRequested = pending.permissions.any {
                    it == Manifest.permission.ACCESS_COARSE_LOCATION || it == Manifest.permission.ACCESS_FINE_LOCATION
                }
                val mediaRequested = pending.permissions.any {
                    it == Manifest.permission.CAMERA || it == Manifest.permission.RECORD_AUDIO
                }
                val locationGranted = locationRequested &&
                    (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                val mediaGranted = mediaRequested && pending.permissions.any {
                    (it == Manifest.permission.CAMERA || it == Manifest.permission.RECORD_AUDIO) &&
                        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
                }
                // Gecko 的后续媒体/内容回调会再按每种权限检查；Android 层允许部分授权继续。
                val granted = locationGranted || mediaGranted
                if (locationRequested) {
                    val key = locationKeyAwaitingSystem
                    locationKeyAwaitingSystem = null
                    // 系统授权成功才保留“记住”的决定；失败则仍按临时记录，离开页面时撤销
                    if (locationGranted && key != null) forgetTemporaryLocation(key)
                }
                if (granted && isSitePermissionRequestActive(pending.session) &&
                    SiteMediaPermissionStore.originOf(current?.url) == pending.origin) pending.callback.grant()
                else pending.callback.reject()
            }
            return
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (diagOn) scrollPerfDiag.onTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            lastDownX = ev.rawX
            lastDownY = ev.rawY
            downWindowX = ev.x
            downWindowY = ev.y
            downEventAt = ev.eventTime
            touchTakenOver = false
            multiTouch = false
        } else if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            multiTouch = true // 双指缩放不算滑动
        } else if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            touchTakenOver = true
        }
        if (!::browserLayout.isInitialized) return super.dispatchTouchEvent(ev)
        // 工具栏跟手滚动：要在分发给网页之前移动
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            browserLayout.log = if (diagOn) ::diagScroll else null
            browserLayout.touchStart(ev.rawX, ev.rawY) // 每次按下都调用，顺带清掉上一个手势的状态
        } else if (ev.actionMasked == MotionEvent.ACTION_MOVE && !multiTouch &&
            browserLayout.mode != AutoHideLayout.OFF && !overlayOpen()
        ) {
            browserLayout.touchMove(ev.rawX, ev.rawY)
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            browserLayout.touchEnd(ev.rawY, multiTouch || ev.actionMasked == MotionEvent.ACTION_CANCEL)
        }
        val shift = browserLayout.pageShift()
        if (shift == 0f) return super.dispatchTouchEvent(ev)
        val copy = MotionEvent.obtain(ev)
        copy.offsetLocation(0f, shift)
        val handled = super.dispatchTouchEvent(copy)
        copy.recycle()
        return handled
    }

    override fun onDestroy() {
        // 界面要重建时，新界面马上会读标签列表：这里同步存完。主动退出（isFinishing）不需要。
        if (!isFinishing && !restoreRefreshPending) tabStore.saveBlocking(tabs, current)
        lateStateSaves = 0
        scrollPerfDiag.release()
        PasswordVault.otherAccountActive = null
        BrowserExtensions.setProcessStateListener(null)
        ExtensionsActivity.lateChangeListener = null
        extensionProcessRecoveryDialog?.dismiss()
        extensionProcessRecoveryDialog = null
        translationWorkers.keys.toList().forEach { cancelTranslationRequests(it) }
        translationExecutor.shutdown()
        prompts.cancelPendingFile()
        hideDownloadsPage()
        accountPickerPopup?.dismiss()
        accountPickerPopup = null
        extensionPopup?.dismiss()
        pendingAndroidPermissionRequest?.callback?.reject()
        pendingAndroidPermissionRequest = null
        cancelSitePermissionDialogs()
        clearTemporaryLocationPermissions()
        for (port in translationPorts.values) try { port.disconnect() } catch (_: Exception) { }
        translationPorts.clear()
        for (port in youtubeChatPorts.values) try { port.disconnect() } catch (_: Exception) { }
        youtubeChatPorts.clear()
        youtubeChatPending.clear()
        translationInjector.release()
        youtubeChatInjector.release()
        videoDiag.release()
        for (extension in installedExtensions.values) {
            extension.setActionDelegate(null)
            extension.setTabDelegate(null)
            for (tab in tabs) tab.session?.webExtensionController?.setActionDelegate(extension, null)
        }
        for (t in tabs) {
            t.session?.let { PictureInPictureHost.closeForSource(it) }
            t.session?.close()
            t.session = null
            t.parked?.close()
            t.parked = null
        }
        super.onDestroy()
    }

    /** 旋转 / 折叠屏展开 / 分屏改变宽度时，按宽度在手机布局和平板布局之间切换（只切换显示，不重建界面）。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hideTabMenu()
        backgroundPopup?.dismiss()
        applyLayoutMode()
        if (::downloadsPage.isInitialized && downloadsPage.isShowing) downloadsPage.relayout()
        if (::listPage.isInitialized && listPage.visibility == View.VISIBLE) listPage.post { layoutListPanel() }
    }

    /**
     * 这次返回是不是从窗口下半部分的左右边缘滑出来的。读一次就作废。
     * Android 14 起用系统返回事件给的起点（见 [registerBackCallback]）；更旧的系统按触摸记录判断：
     * 三键导航没有左右手势区域（insets 为 0），系统没把这次触摸交给应用时也判为否，都按普通返回处理。
     */
    private fun takeLowerEdgeSwipe(): Boolean {
        if (diagOn) diagBackGesture()
        val takenOver = touchTakenOver
        touchTakenOver = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val lower = backFromLowerEdge
            backFromLowerEdge = false
            return lower
        }
        if (!takenOver || multiTouch || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val root = window.decorView
        @Suppress("DEPRECATION")
        val edges = root.rootWindowInsets?.systemGestureInsets ?: return false
        val fromLeft = edges.left > 0 && downWindowX <= edges.left
        val fromRight = edges.right > 0 && downWindowX >= root.width - edges.right
        return (fromLeft || fromRight) && downWindowY > root.height / 2f
    }

    /** 诊断模式：每次返回记一行下半屏手势的判断依据（要在 [takeLowerEdgeSwipe] 清标记之前调用）。 */
    private fun diagBackGesture() {
        val root = window.decorView
        val edges = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            root.rootWindowInsets?.systemGestureInsets
        } else {
            null
        }
        // 距上次按下很久 = 这次手势的触摸没有交给应用，坐标是之前某次点击的
        val age = if (downEventAt == 0L) -1L else android.os.SystemClock.uptimeMillis() - downEventAt
        diagEvent(
            "返回手势：收到取消=$touchTakenOver，多指=$multiTouch，距按下=${age}ms，" +
                "按下=(${downWindowX.toInt()},${downWindowY.toInt()})，窗口=${root.width}x${root.height}，" +
                "边缘宽 左=${edges?.left} 右=${edges?.right}，SDK=${Build.VERSION.SDK_INT}，" +
                "有网页=${current?.url != null}，可后退=${current?.canGoBack}"
        )
    }

    /**
     * Android 14 起清单里给本界面开了新返回机制，系统不再调用 [onBackPressed]，这里接过来照旧处理。
     * 上下半屏按返回事件的起点高度区分：有些系统（如小米手势）不把这次触摸交给应用，只能靠它。
     * 返回键、没收到开始事件、起点不在左右边缘时都按普通返回。
     */
    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerBackCallback() {
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            object : OnBackAnimationCallback {
                private var started = false
                private var fromLowerEdge = false

                override fun onBackStarted(backEvent: BackEvent) {
                    started = true
                    val fromSide = backEvent.swipeEdge == BackEvent.EDGE_LEFT ||
                        backEvent.swipeEdge == BackEvent.EDGE_RIGHT
                    fromLowerEdge = fromSide && backEvent.touchY > window.decorView.height / 2f
                    if (diagOn) diagEvent(
                        "返回事件开始：x=${backEvent.touchX}，y=${backEvent.touchY}，边=${backEvent.swipeEdge}，" +
                            "窗口=${window.decorView.width}x${window.decorView.height}"
                    )
                }

                override fun onBackCancelled() {
                    started = false
                    fromLowerEdge = false
                    if (diagOn) diagEvent("返回事件取消")
                }

                override fun onBackInvoked() {
                    if (diagOn) diagEvent("返回事件执行：之前收到开始事件=$started，下半屏=$fromLowerEdge")
                    backFromLowerEdge = fromLowerEdge
                    started = false
                    fromLowerEdge = false
                    @Suppress("DEPRECATION")
                    onBackPressed()
                }
            }
        )
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        val lowerSwipe = takeLowerEdgeSwipe()
        if (webFullScreen) {
            exitWebFullScreen()
            return
        }
        if (accountPickerPopup?.isShowing == true) {
            accountPickerPopup?.dismiss()
            accountPickerPopup = null
            return
        }
        if (extensionPopup?.isShowing == true) {
            extensionPopup?.dismiss()
            return
        }
        if (::downloadsPage.isInitialized && downloadsPage.isShowing) {
            // 先退出多选 / 搜索，再按一次才关下载页
            if (!downloadsPage.handleBack()) downloadsPage.hide()
            return
        }
        if (::listPage.isInitialized && listPage.visibility == View.VISIBLE) {
            listBackAction()
            return
        }
        if (switcherShowing()) {
            closeSwitcher()
            return
        }
        // 地址栏还在编辑：返回只退出编辑，不动网页
        if (endUrlEdit()) return
        if (findBarShowing()) {
            closeFind()
            return
        }
        val tab = current
        val s = tab?.session
        if (lowerSwipe) {
            // 下半屏手势：网页直接回起始页（之后普通返回可回到这个网页）；已经在起始页则退到后台
            if (tab?.url != null) {
                goHome()
                fadeInStartPage()
            } else if (!moveTaskToBack(true)) super.onBackPressed()
            return
        }
        if (tab != null && tab.atHome && !tab.homeViaBack) {
            // 点主页进的起始页：返回回到离开的网页
            restoreFromHome(tab)
        } else if (tab != null && tab.url != null && s != null && tab.canGoBack) {
            s.goBack()
        } else if (tab != null && tab.url != null) {
            // 这个标签的第一个页面：返回到它的起始页，不直接退出应用
            goHome(viaBack = true)
        } else if (!moveTaskToBack(true)) {
            // 只退到后台，不销毁界面：其他标签的会话保留
            super.onBackPressed()
        }
    }

    // ───────────────────────── 标签：恢复、切换、新建、关闭 ─────────────────────────

    /** 读出上次保存的标签，返回应该显示的那一个。第一次升级时，用旧版每个账号最后访问的网址生成标签。 */
    private fun restoreTabs(): Tab? {
        val readFrom = android.os.SystemClock.elapsedRealtime()
        val saved = tabStore.load()
        if (diagOn) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - readFrom
            val (files, bytes) = tabStore.snapshotStats()
            diagEvent("标签读取解析 ${elapsed}ms，" +
                "共 ${saved?.tabs?.size ?: 0} 个，快照文件 $files 个合计 $bytes 字节")
        }
        var wantedId: String? = null
        if (saved != null) {
            for (t in saved.tabs) if (envs.containsKey(t.envId)) tabs.add(t)
            wantedId = saved.currentId
        } else {
            for (env in envs.values) {
                val url = env.lastUrl ?: continue
                tabs.add(Tab(TabStore.newId(), env.id, url))
            }
        }
        for (t in tabs) t.lastUsed = ++seq
        tabStore.pruneThumbs(tabs.mapTo(HashSet()) { it.id })
        return tabs.firstOrNull { it.id == wantedId } ?: tabs.lastOrNull()
    }

    /** 让 tab 成为当前标签。上一个当前标签暂停；必要时（回收过的标签）重新创建会话并加载。
     * [captureLeaving]：离开当前标签前补截缩略图；从标签列表里点选时传 false（展开列表时已经截过）。 */
    private fun selectTab(tab: Tab, captureLeaving: Boolean = true) {
        PasswordVault.activeAccountId = tab.envId
        val prev = current
        // 必须赶在画面换掉之前请求截图
        if (captureLeaving && prev !== tab) captureThumb(prev)
        // 换标签时撤掉还没自动撤的白色遮盖，免得盖住别的标签
        if (prev !== tab) geckoView.coverUntilFirstPaint(Color.TRANSPARENT)
        if (prev != null && prev !== tab) {
            cancelSitePermissionDialogs()
            SiteMediaPermissionStore.originOf(prev.url)?.let { previousOrigin ->
                resetTemporaryLocationPermission(prev.envId, previousOrigin)
            }
            if (webFullScreen && fullScreenSession === prev.session) exitWebFullScreen()
            val keepBg = BrowserPrefs.keepBackgroundMedia(this)
            val prevIsPipSource = prev.session?.let { PictureInPictureHost.isSource(it) } == true
            prev.mediaHeld = keepBg && prev.mediaPlaying
            // 加载中的标签切走后继续加载（仍受后台会话上限约束），不再关闭会话重载
            prev.finishInBackground = prev.session != null && prev.loading
            // 先声明“摘下后保持活跃”，否则后面 attach() 里 releaseSession() 会把它强制设成不活跃（页面变隐藏、视频暂停）
            // 画中画来源始终保持活跃，否则小窗里的视频会跟着暂停
            val prevActive = prevIsPipSource || (prev.mediaHeld && isStarted)
            prev.session?.let { holdActive(it, prevActive) }
            prev.session?.setActive(prevActive)
            prev.session?.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
            if (diagOn) {
                diagEvent("切走标签 ${prev.id.take(8)}：后台媒体开关=$keepBg，isStarted=$isStarted，旧会话${if (prev.session != null) "有" else "无"}")
                try {
                    translationPorts[prev.id]?.postMessage(JSONObject().put("type", "diagMedia"))
                } catch (_: Exception) { }
            }
            prev.session?.let {
                deactivateSessionExtensionActions(it)
                if (installedExtensions.isNotEmpty()) extensionController.setTabActive(it, false)
            }
            if (extensionPopup?.isShowing == true) extensionPopup?.dismiss()
        }
        current = tab
        tab.finishInBackground = false
        tab.lastUsed = ++seq
        // 它马上要显示了：取消“保持活跃”标记，attach() 会让它活跃；之后再被摘下时按开关重新声明
        // 画中画来源的标记留着：退后台时视图销毁画面也不能把它停用
        tab.session?.let { if (!PictureInPictureHost.isSource(it)) clearHold(it) }

        val url = tab.url
        var s = tab.session
        if (s == null && url != null && !externalChoicePending) {
            tab.loading = true
            // 先于 session.open/loadUri 通知调度器，避免首个网页启动前的后台任务抢跑。
            backgroundTaskScheduler.setForegroundLoading(true)
            tab.progress = PROGRESS_MIN
            // 如果用户在 load() 的帧回调执行前切回这个标签，直接消费待加载地址。
            // 随后到达的旧帧回调会因 pendingUri 已清空而退出，避免重复创建 / 重复加载。
            val pending = tab.pendingUri
            tab.pendingUri = null
            val targetUrl = if (tab.reloadOnSelect) url else pending ?: url
            tab.reloadOnSelect = false
            val hasSessionState = prepareSavedSessionState(tab)
            s = createSession(tab)
            attach(s)
            // 新会话画出首帧前盖白色（上面的透明色会让底色变黑）
            geckoView.coverUntilFirstPaint(Color.WHITE)
            if (!hasSessionState) {
                // 切回旧标签时直接恢复网址，不做紧挨 loadUri、没有提前量的预连接。
                s.loadUri(targetUrl)
            }
        } else if (s != null && !tab.awaitingOpen) {
            attach(s)
            if (tab.reloadOnSelect && url != null) {
                tab.reloadOnSelect = false
                load(tab, url)
            }
        }
        // 切换标签或取消旧导航后重新按真实标签状态同步，避免调度器残留“正在加载”。
        syncBackgroundTaskScheduler()
        if (s != null && !tab.awaitingOpen) {
            activateSessionExtensionActions(s)
            if (installedExtensions.isNotEmpty()) extensionController.setTabActive(s, true)
        }
        if (diagOn) diagEvent("selectTab：会话${if (s != null) "有" else "无"}，awaitingOpen=${tab.awaitingOpen}")
        if (prev != null && prev !== tab) styleStripTab(prev)
        styleStripTab(tab)
        scrollStripTo(tab)
        updateChrome()
        // 这个标签正在加载：回收旧会话等加载完（onPageStop）再做
        if (tab.loading) trimPending = true else trimBackground()
        syncNetworkRetry()
    }

    private fun openTab(envId: String, url: String?) {
        val tab = Tab(TabStore.newId(), envId, url)
        tabs.add(tab)
        if (stripBuilt) addStripTab(tab)
        hideSwitcher()
        selectTab(tab)
    }

    /** 只在标签切换页里调用。关闭的是当前标签时，等离开切换页再决定显示哪一个。 */
    private fun closeTab(tab: Tab) {
        if (tab.pinned) {
            Toast.makeText(this, "标签已锁定，请先解除锁定", Toast.LENGTH_SHORT).show()
            return
        }
        rememberClosedTab(tab)
        if (tab === current) current = null
        discardSession(tab)
        tabs.remove(tab)
        forgetTabState(tab)
        removeStripTab(tab)
        releaseTabThumb(tab)
        removeSwitcherCard(tab)
        updateTabCount()
    }

    /** 标签从列表里移除后，删掉按标签 id 记的加载耗时和刷新状态。 */
    private fun forgetTabState(tab: Tab) {
        pageLoadStartedAt.remove(tab.id)
        pageLoadDurations.remove(tab.id)
        refreshingTabs.remove(tab.id)
        reloadSentAt.remove(tab.id)
        diagLoadStarted.remove(tab.id)
        diagProgressLogged.remove(tab.id)
        thumbMissing.remove(tab.id)
        tabStore.deleteThumb(tab.id)
    }

    /** 用户关闭网页标签时记录可恢复信息；起始页和内部页面不进入列表。 */
    private fun rememberClosedTab(tab: Tab) {
        if (envs.containsKey(tab.envId)) closedTabStore.add(tab)
    }

    /** 从最近关闭列表恢复：使用原账号重新打开网址（桌面 / 手机版按网站记住的选择）。 */
    private fun restoreClosedTab(item: ClosedTab) {
        if (!envs.containsKey(item.envId)) {
            closedTabStore.remove(item.id)
            return
        }
        closedTabStore.remove(item.id)
        val tab = Tab(TabStore.newId(), item.envId, item.url)
        tab.title = item.title
        tab.desktop = item.desktop
        tab.noJs = item.noJs
        tabs.add(tab)
        if (stripBuilt) addStripTab(tab)
        hideSwitcher()
        selectTab(tab)
    }

    private fun showRecentlyClosed() {
        val items = closedTabStore.load().filter { envs.containsKey(it.envId) }
        if (items.isEmpty()) {
            Toast.makeText(this, "没有最近关闭的标签页", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = items.map { item ->
            val account = envs[item.envId]?.name ?: "已删除账号"
            val title = item.title?.takeIf { it.isNotBlank() } ?: hostOf(item.url)
            "$title\n$account · ${hostOf(item.url)}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("最近关闭的标签页")
            .setItems(labels) { _, which -> items.getOrNull(which)?.let { restoreClosedTab(it) } }
            .setNeutralButton("清空记录") { _, _ -> closedTabStore.clear() }
            .setNegativeButton("关闭", null)
            .show()
    }
    /**
     * 内容进程崩溃或被系统终止后，原 GeckoSession 已关闭且不可复用。
     * 稳定页面保留最后一份快照；正在导航时丢弃旧快照并按目标网址重载。
     */
    private fun handleContentProcessDeath(tab: Tab, session: GeckoSession, reason: String) {
        if (tab.session !== session) return
        if (fullScreenSession === session) setWebFullScreen(session, false)
        val wasLoading = tab.loading || tab.pendingUri != null
        if (wasLoading) {
            tab.sessionState = null
            tab.sessionStateJson = null
            tab.sessionStateDirty = true
            tab.changed = true
        }
        tab.restoringSessionState = false
        reloadSentAt.remove(tab.id)
        PictureInPictureHost.closeForSource(session)
        prompts.releaseUploads(tab.id)
        tab.pendingUri = null
        tab.session = null
        uncoverStale(tab)
        updateRecordingBadge()
        tab.lostReason = "网页进程退出（$reason）"
        tab.mediaPlaying = false
        tab.mediaHeld = false
        tab.awaitingOpen = false
        tab.loading = false
        tab.started = false
        tab.progress = 0
        tab.reloadOnSelect = tab.url != null
        updatePageTime(tab)
        updateStripLabel(tab)

        extensionSessionActions.remove(session)
        translationInjector.cancel(tab.id)
        youtubeChatInjector.cancel(tab.id)
        translationPorts.remove(tab.id)?.let { try { it.disconnect() } catch (_: Exception) { } }
        youtubeChatPorts.remove(tab.id)?.let { try { it.disconnect() } catch (_: Exception) { } }
        translationPendingCommands.remove(tab.id)
        val hadChat = tab.id in youtubeChatExpandedTabs || youtubeChatPending.containsKey(tab.id) ||
            tab.id in youtubeChatInFlightTabs || youtubeChatActivationWaiters.containsKey(tab.id)
        val hadTranslate = tab.id in translateBarTabs || tab.id in translateState
        youtubeChatPending.remove(tab.id)
        youtubeChatActivationWaiters.remove(tab.id)
        youtubeChatInFlightTabs.remove(tab.id)
        youtubeChatExpandedTabs.remove(tab.id)
        resetTranslateState(tab.id)
        // 这个标签用过聊天 / 翻译：没有别的标签在用就马上停用扩展
        if (hadChat) maybeDisableYoutubeChatExtension()
        if (hadTranslate) maybeDisableTranslationExtension()

        if (geckoView.session === session) {
            selectionBar.hide()
            geckoView.releaseSession()
        }
        syncBackgroundTaskScheduler()
        if (diagOn) diagEvent("Gecko 内容进程 $reason：标签 ${tab.id.take(8)}，${if (wasLoading) "丢弃旧快照并重载" else "保留最近快照"}")
        if (tab === current) {
            updateRefreshButton(tab)
            hideProgress()
            // 前台只自动重载一次，避免必崩网页无限重载；之后等用户点刷新或重新导航。
            if (isStarted && tab.url != null && !tab.autoReloaded) {
                tab.autoReloaded = true
                selectTab(tab)
            } else {
                updateChrome()
                if (isStarted && tab.url != null) {
                    Toast.makeText(this, "网页进程再次退出，点刷新重试", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** 建一个会话并装好各种回调，但不打开。 */
    @Suppress("UnsafeOptInUsageError")
    private fun newSession(tab: Tab): GeckoSession {
        // 有网址就按该网站记住的模式；还没有网址（网页开的空白窗口）保持继承来的值
        SiteMode.siteOf(tab.url)?.let { tab.desktop = SiteMode.isDesktop(this, it) }
        val settings = GeckoSessionSettings.Builder()
            .contextId(tab.envId)
            .userAgentMode(
                if (tab.desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            )
            .viewportMode(
                if (tab.desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
            )
            // 标签切到后台并 setActive(false) 后，暂停该页媒体；后台媒体播放开关通过保持 session active 来保留播放。
            .suspendMediaWhenInactive(true)
            .build()
        tab.mediaPlaying = false
        tab.mediaHeld = false
        updateStripLabel(tab)
        val s = GeckoSession(settings)
        if (tab.noJs) s.settings.setAllowJavascript(false)
        s.setNavigationDelegate(NavDelegate(tab))
        s.setPermissionDelegate(SitePermissionDelegate(tab))
        s.setHistoryDelegate(VisitedDelegate(tab))
        s.setProgressDelegate(ProgDelegate(tab))
        // 启用 GeckoView 的 ContentBlocking 模块；否则 getLog(session) 对应的 RequestLog 消息处理器不会注册。
        // Delegate 回调保持默认空实现，报告仍只在用户主动点击时读取。
        s.setContentBlockingDelegate(object : ContentBlocking.Delegate {})
        s.setContentDelegate(ContentDel(tab))
        // 滚动位置只给工具栏诊断日志用：设了它内核滚动时就持续回传，所以诊断关着时不设
        if (diagOn) s.setScrollDelegate(diagScrollDelegate)
        s.setMediaSessionDelegate(FullScreenVideoDelegate(tab))
        s.setMediaDelegate(object : GeckoSession.MediaDelegate {
            override fun onRecordingStatusChanged(
                session: GeckoSession,
                devices: Array<GeckoSession.MediaDelegate.RecordingDevice>
            ) {
                if (tab.session !== session) return
                tab.recording = devices
                    .filter { it.status == GeckoSession.MediaDelegate.RecordingDevice.Status.RECORDING }
                    .map {
                        if (it.type == GeckoSession.MediaDelegate.RecordingDevice.Type.CAMERA) "摄像头" else "麦克风"
                    }
                    .distinct()
                    .joinToString("+")
                    .ifEmpty { null }
                tab.recordingSession = session
                updateRecordingBadge()
            }
        })
        // 自己的选项条；不设的话 GeckoView 会用系统浮动工具栏，在这台设备上长按文字没有任何选项
        s.setSelectionActionDelegate(selectionBar)
        s.setPictureInPictureDelegate(object : PictureInPictureController.SessionPictureInPicture.Delegate {
            override fun onEnterPictureInPicture(session: GeckoSession, placementToken: String) {
                openPictureInPicture(tab, session, placementToken)
            }
            override fun onExitPictureInPicture(session: GeckoSession) {
                PictureInPictureHost.closeFromGecko(session)
            }
        })
        s.setPromptDelegate(prompts.delegate(
            { tab.url?.let { hostOf(it) } ?: "网页提示" },
            { tab === current && tab.session === it },
            { tab.envId },
            tab.id
        ))
        videoDiag.bind(tab.id, s)
        return s
    }

    private fun createSession(tab: Tab): GeckoSession {
        diagLoadEvent(tab, "开始创建 GeckoSession")
        val s = newSession(tab)
        tab.session = s
        tab.lostReason = null
        tab.started = false // 新会话：等它真正开始加载网页后再算
        tab.holdExtensionActions = false // 新会话里没有上一页的角标
        diagLoadEvent(tab, "开始获取 GeckoRuntime")
        val runtime = Gecko.runtime(this)
        diagLoadEvent(tab, "GeckoRuntime 已就绪，开始 session.open")
        s.open(runtime)
        // 必须在 open 后恢复；Gecko 快照包含后退历史、滚动位置、缩放和表单数据。
        val savedState = tab.sessionState
        if (savedState != null) {
            tab.restoringSessionState = true
            s.restoreState(savedState)
        } else {
            tab.restoringSessionState = false
        }
        diagLoadEvent(tab, "session.open 已返回")
        return s
    }

    /**
     * 网页（target=_blank / window.open）要开新窗口：新标签 + 一个没打开过的新会话交给 Gecko（Gecko 自己负责打开它）。
     * 会话真正打开之后（第一个回调来了，见 sessionOpened）才挂到 GeckoView 上。
     */
    private fun openWindowTab(opener: Tab, uri: String): GeckoSession {
        val shown = uri.takeIf { it.isNotBlank() && !it.startsWith("about:") }
        val tab = Tab(TabStore.newId(), opener.envId, shown)
        tab.openerId = opener.id
        tab.desktop = opener.desktop
        tab.noJs = opener.noJs
        tab.awaitingOpen = true
        val s = newSession(tab)
        tab.session = s
        tabs.add(tab)
        if (stripBuilt) addStripTab(tab)
        hideSwitcher()
        selectTab(tab)
        return s
    }

    /** 新窗口会话已经由 Gecko 打开（有回调来了）：如果它是当前标签，现在挂到 GeckoView 上。 */
    private fun sessionOpened(tab: Tab, session: GeckoSession) {
        // 本进程第一次收到网页事件：内核已经起来了（内核没有单独的“启动完成”回调）
        if (!engineResponded) {
            engineResponded = true
            updatePageTime(current)
        }
        if (!tab.awaitingOpen) return
        tab.awaitingOpen = false
        if (tab === current && tab.session === session) {
            attach(session)
            // 下载用的空白页永远不会画首帧，白色保留到换标签
            geckoView.coverUntilFirstPaint(Color.WHITE)
            activateSessionExtensionActions(session)
            if (installedExtensions.isNotEmpty()) extensionController.setTabActive(session, true)
            if (tab.reloadOnSelect && tab.url != null) {
                tab.reloadOnSelect = false
                load(tab, tab.url!!)
            }
        }
    }

    /** 在后台打开链接：只加一个标签，不切换过去、不创建会话（点到它时才加载）。 */
    private fun openBackgroundTab(envId: String, url: String) {
        val tab = Tab(TabStore.newId(), envId, url)
        tab.lastUsed = ++seq
        tabs.add(tab)
        if (stripBuilt) addStripTab(tab)
        updateTabCount()
        Toast.makeText(this, "已在后台打开", Toast.LENGTH_SHORT).show()
    }

    // ───────────────────────── 下载 ─────────────────────────

    private fun handleDownload(tab: Tab, response: WebResponse) {
        val name = Downloads.filenameOf(response)
        if (response.skipConfirmation == true || !BrowserPrefs.askDownload(this)) {
            beginDownload(tab, response, name)
            return
        }
        DownloadDialogs.confirm(
            this, name, Downloads.exists(applicationContext, name),
            onDownload = { finalName, dontAsk ->
                if (dontAsk) BrowserPrefs.setAskDownload(this, false)
                beginDownload(tab, response, finalName)
            },
            onCancel = {
                closeQuietly(response)
                if (isBlankDownloadTab(tab)) closeTabLater(tab, false)
            }
        )
    }

    /** 网页（target=_blank / window.open）新开的、从没画出过内容的标签：它只是为了触发下载而存在的空白页。 */
    private fun isBlankDownloadTab(tab: Tab) = tab.openerId != null && !tab.openerRestored && !tab.hadContent && tabs.contains(tab)

    /** 开始下载；如果触发下载的是空白页标签，把它关掉（会话留到下载结束再关，免得中断正在读的数据流）。 */
    private fun beginDownload(tab: Tab, response: WebResponse, name: String) {
        confirmMetered(
            Downloads.totalSizeOf(response),
            onOk = { runDownload(tab, response, name) },
            onCancel = {
                closeQuietly(response)
                if (isBlankDownloadTab(tab)) closeTabLater(tab, false)
            }
        )
    }

    /** 按流量计费的网络上下载大文件先问一次；大小未知时不问。只在开始下载时判断。 */
    private fun confirmMetered(size: Long, onOk: () -> Unit, onCancel: () -> Unit) {
        val metered = size > METERED_WARN_BYTES &&
            getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered
        if (!metered) {
            onOk()
            return
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("当前网络按流量计费")
            .setMessage("文件大小 ${android.text.format.Formatter.formatFileSize(this, size)}，继续下载？")
            .setPositiveButton("下载") { _, _ -> onOk() }
            .setNegativeButton("取消") { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .show()
    }

    private fun runDownload(tab: Tab, response: WebResponse, name: String) {
        askNotificationOnce()
        if (isBlankDownloadTab(tab)) {
            val s = tab.session
            // 空白下载页自己没有网页：来源是打开它的那个标签
            val page = tab.downloadSource ?: tabs.firstOrNull { it.id == tab.openerId }?.url
            startDownload(response, name, s, tab.envId, envs[tab.envId]?.name, page)
            closeTabLater(tab, s != null)
        } else {
            startDownload(response, name, null, tab.envId, envs[tab.envId]?.name, tab.url)
        }
    }

    /** 下一帧再关标签（不在 GeckoView 的回调里直接动会话）。keepSession：先不 close 它的会话。 */
    private fun closeTabLater(tab: Tab, keepSession: Boolean) {
        geckoView.post { if (tabs.contains(tab)) closeTabFromStrip(tab, keepSession, false) }
    }

    private fun closeQuietly(response: WebResponse) {
        try { response.body?.close() } catch (e: Exception) { }
    }

    /**
     * 开始下载：在 DownloadCenter 里加一条记录（菜单的“下载”页显示进度条和百分比），
     * 一个后台线程读 body 写文件；进度只在百分比变化时（最多 100 次）post 到主线程更新那一条记录。
     * 没有通知，没有定时器，没有前台服务。
     */
    private fun startDownload(
        response: WebResponse,
        name: String,
        closeWhenDone: GeckoSession?,
        envId: String,
        envName: String?,
        pageUrl: String?
    ) {
        val app = applicationContext
        val item = DownloadCenter.begin(
            app, name, Downloads.mimeFor(response, name), Downloads.totalSizeOf(response), envId, envName, response.uri, pageUrl
        )
        showDownloadBar("开始下载：$name")
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        DownloadCenter.executor.execute {
            val saved = Downloads.save(app, response, name, { item.cancelled }, { item.awaitResume() }) { done, _ ->
                DownloadCenter.progress(item, done)
            }
            DownloadCenter.finish(app, item, saved)
            main.post {
                // 空白页标签早已关掉，它的会话留到现在才关
                try { closeWhenDone?.close() } catch (e: Exception) { }
                // 结束提示也用浏览器自己的提示条（不再用系统 Toast）；界面不在前台时不弹，结果在下载页里看
                if ((!item.cancelled || saved != null) && isStarted && ::downloadBar.isInitialized) {
                    showDownloadBar(if (saved != null) "下载完成：$name" else "下载失败：$name")
                }
            }
        }
    }

    /** 把会话显示到唯一的 GeckoView 上并设为 active。 */
    private fun attach(s: GeckoSession) {
        if (geckoView.session !== s) {
            selectionBar.hide()
            geckoView.releaseSession()?.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
            geckoView.setSession(s)
            browserLayout.sessionChanged()
        }
        // 告诉内核当前标签最重要，退后台后尽量晚回收
        s.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        s.setActive(true)
    }

    /** 关闭一个标签的会话（标签本身和网址保留）。如果它还挂在 GeckoView 上，先摘下来。 */
    private fun discardSession(tab: Tab) {
        tab.holdExtensionActions = false
        dropParked(tab)
        uncoverStale(tab)
        tab.session?.let { PictureInPictureHost.closeForSource(it) }
        SiteMediaPermissionStore.originOf(tab.url)?.let { origin ->
            resetTemporaryLocationPermission(tab.envId, origin)
        }
        // 关闭会话也代表这条导航已被终止；不能等待永远不会到来的 onPageStop。
        tab.pendingUri = null
        tab.loading = false
        updatePageTime(tab)
        tab.finishInBackground = false
        reloadSentAt.remove(tab.id)
        syncBackgroundTaskScheduler()
        prompts.releaseUploads(tab.id)
        translationInjector.cancel(tab.id)
        youtubeChatInjector.cancel(tab.id)
        translationPorts.remove(tab.id)?.let { try { it.disconnect() } catch (_: Exception) { } }
        translationPendingCommands.remove(tab.id)
        youtubeChatPorts.remove(tab.id)?.let { try { it.disconnect() } catch (_: Exception) { } }
        val hadChat = tab.id in youtubeChatExpandedTabs || youtubeChatPending.containsKey(tab.id) ||
            tab.id in youtubeChatInFlightTabs || youtubeChatActivationWaiters.containsKey(tab.id)
        val hadTranslate = tab.id in translateBarTabs || tab.id in translateState
        youtubeChatPending.remove(tab.id)
        youtubeChatActivationWaiters.remove(tab.id)
        youtubeChatInFlightTabs.remove(tab.id)
        youtubeChatExpandedTabs.remove(tab.id)
        resetTranslateState(tab.id)
        iconAfterLoad.remove(tab.id)
        // 这个标签用过聊天 / 翻译：没有别的标签在用就马上停用扩展，不等下一个网页
        if (hadChat) maybeDisableYoutubeChatExtension()
        if (hadTranslate) maybeDisableTranslationExtension()
        tab.homeFrom = null
        tab.homeTitle = null
        tab.homeViaBack = false
        val s = tab.session ?: return
        tab.lostReason = "被应用关闭或回收"
        if (fullScreenSession === s) setWebFullScreen(s, false)
        extensionSessionActions.remove(s)
        tab.session = null
        updateRecordingBadge()
        tab.mediaPlaying = false
        tab.mediaHeld = false
        updateStripLabel(tab)
        tab.awaitingOpen = false
        tab.canGoBack = false
        tab.canGoForward = false
        tab.progress = 0
        if (geckoView.session === s) {
            selectionBar.hide()
            geckoView.releaseSession()
        }
        s.close()
        updateRecordingBadge()
    }

    private fun syncBackgroundTaskScheduler() {
        backgroundTaskScheduler.setForegroundLoading(externalChoicePending || tabs.any { it.loading })
    }

    /** 后台媒体开关开着、且这个标签正在播放（或已因播放被保活）。先看内存标记，多数标签不用读偏好。 */
    private fun holdsMedia(tab: Tab): Boolean =
        (tab.mediaPlaying || tab.mediaHeld) && BrowserPrefs.keepBackgroundMedia(this)

    /** 同步会话活跃状态；后台媒体开关开启时，只有正在播放媒体的标签在后台保持 active。 */
    private fun syncSessionActivity() {
        val keepBackground = BrowserPrefs.keepBackgroundMedia(this)
        for (tab in tabs) {
            val session = tab.session ?: continue
            val pipActive = PictureInPictureHost.isSource(session)
            val keep = keepBackground && tab.mediaPlaying
            tab.mediaHeld = keep
            if (tab !== current) holdActive(session, keep || pipActive)
            session.setActive((isStarted && tab === current) || keep || pipActive)
        }
    }

    /**
     * GeckoView 的 releaseSession() 会把被摘下的会话强制设成不活跃（页面隐藏，视频暂停）。
     * hold=true：声明摘下后保持活跃（setKeepActive，实验性 API）；hold=false：取消声明，
     * 如果 GeckoView 之前因此跳过过停用，现在补一次停用。只在切标签 / 回前台 / 退后台时调用。
     */
    @Suppress("UnsafeOptInUsageError")
    private fun holdActive(session: GeckoSession, hold: Boolean) {
        val skipped = session.sessionPictureInPicture.setKeepActive(hold)
        if (!hold && skipped) session.setActive(false)
    }

    /** 取消“保持活跃”声明；不补停用（调用者随后会让它活跃）。 */
    @Suppress("UnsafeOptInUsageError")
    private fun clearHold(session: GeckoSession) {
        session.sessionPictureInPicture.setKeepActive(false)
    }

    private val pipListener = object : PictureInPictureHost.Listener {
        override fun onPipExpand(source: GeckoSession) {
            val tab = tabs.firstOrNull { it.session === source } ?: return
            hideSwitcher()
            if (::listPage.isInitialized && listPage.visibility == View.VISIBLE) closeList()
            hideDownloadsPage()
            hideSuggestions()
            if (tab !== current) selectTab(tab)
        }

        /** 按“当前标签且在前台，或开了后台播放”恢复来源会话的活跃状态。 */
        override fun onPipClosed(source: GeckoSession) {
            clearHold(source)
            val tab = tabs.firstOrNull { it.session === source } ?: return
            source.setActive((isStarted && tab === current) || holdsMedia(tab))
        }
    }

    /** 用户主动触发内核正文提取；提取期间不注入脚本，也不改变原网页会话。 */
    @Suppress("UnsafeOptInUsageError")
    private fun extractCurrentPage(openReader: Boolean) {
        val tab = current ?: return
        val session = tab.session ?: return
        val sourceUrl = tab.url ?: return
        if (!sourceUrl.startsWith("http://") && !sourceUrl.startsWith("https://")) {
            Toast.makeText(this, "当前页面不支持正文提取", Toast.LENGTH_SHORT).show()
            return
        }
        val sourceTitle = tab.title.orEmpty()
        val extractor = PageExtractionController.SessionPageExtractor(session)
        Toast.makeText(this, if (openReader) "正在整理文章…" else "正在提取正文…", Toast.LENGTH_SHORT).show()

        fun deliver(text: String, filter: Int, wordCount: Int) {
            runOnUiThread {
                if (isFinishing || current !== tab || tab.session !== session || tab.url != sourceUrl) {
                    Toast.makeText(this, "网页已切换或发生变化，提取结果已取消", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val content = text.trim()
                if (content.isBlank()) {
                    Toast.makeText(this, "没有提取到可阅读的正文", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                if (openReader) {
                    // 正文不能放进 Intent：超长网页会超过 Binder 传输上限而闪退
                    ReaderActivity.open(this, sourceTitle, sourceUrl, content, filter, wordCount)
                } else {
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    try {
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(sourceTitle.ifBlank { "网页正文" }, content))
                        Toast.makeText(this, "正文已复制（${content.length} 字符）", Toast.LENGTH_SHORT).show()
                    } catch (_: RuntimeException) {
                        // 超过系统剪贴板的传输上限
                        Toast.makeText(this, "正文太长（${content.length} 字符），无法复制", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        // readerable 为 null 表示页面信息读取失败，无法判断是否过滤过
        fun extract(readerable: Boolean?, wordCount: Int) {
            val filtered = when (readerable) {
                true -> ReaderActivity.FILTER_READER
                false -> ReaderActivity.FILTER_MAYBE_FULL
                null -> ReaderActivity.FILTER_UNKNOWN
            }
            fun fallback() {
                extractor.getPageContent(PageExtractionController.ContentParams(false, true)).accept(
                    { text -> deliver(text.orEmpty(), ReaderActivity.FILTER_FULL, wordCount) },
                    { error -> runOnUiThread { Toast.makeText(this, "正文提取失败：${error?.message ?: "页面暂不可读取"}", Toast.LENGTH_LONG).show() } }
                )
            }
            extractor.getPageContent(PageExtractionController.ContentParams(true, true)).accept(
                { content ->
                    if (!content.isNullOrBlank()) deliver(content, filtered, wordCount) else fallback()
                },
                { _ -> fallback() }
            )
        }

        extractor.getPageMetadata().accept(
            { metadata -> extract(metadata?.let { it.isReaderable == true }, metadata?.wordCount ?: -1) },
            { _ -> extract(null, -1) }
        )
    }

    private var pipLaunchReceived = false

    @Suppress("UnsafeOptInUsageError")
    private fun requestPictureInPicture() {
        val tab = current ?: return
        val session = tab.session ?: run {
            Toast.makeText(this, "当前网页还没有可播放的视频", Toast.LENGTH_SHORT).show()
            return
        }
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "此设备不支持系统画中画", Toast.LENGTH_SHORT).show()
            return
        }
        if (PictureInPictureHost.hasActiveWindow()) {
            Toast.makeText(this, "已有画中画窗口正在播放", Toast.LENGTH_SHORT).show()
            return
        }
        pipLaunchReceived = false
        session.sessionPictureInPicture.request().accept(
            { _ ->
                // 没有可用视频时内核也按成功返回，只是从不回调开窗
                runOnUiThread {
                    if (!pipLaunchReceived && !isDestroyed) {
                        Toast.makeText(this, "没有可以画中画播放的视频，请先播放视频", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            { error ->
                runOnUiThread {
                    Toast.makeText(this, "无法开启画中画：${error?.message ?: "当前没有可用视频"}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    @Suppress("UnsafeOptInUsageError")
    private fun openPictureInPicture(tab: Tab, session: GeckoSession, token: String) {
        pipLaunchReceived = true
        if (token.isBlank() || tab.session !== session || !tabs.contains(tab)) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            session.sessionPictureInPicture.exit()
            Toast.makeText(this, "此设备不支持系统画中画", Toast.LENGTH_SHORT).show()
            return
        }
        if (PictureInPictureHost.hasActiveWindow()) {
            session.sessionPictureInPicture.exit()
            Toast.makeText(this, "已有画中画窗口正在播放，请先关闭它", Toast.LENGTH_SHORT).show()
            return
        }
        var clone: GeckoSession? = null
        try {
            session.sessionPictureInPicture.setKeepActive(true)
            session.setActive(true)
            // placement token 只在当前请求处理期间有效，必须在 delegate 回调返回前创建并 open 克隆会话。
            // 账号必须和来源会话一致，复制视频才能落在同一个账号的内容进程里
            clone = GeckoSession(GeckoSessionSettings.Builder()
                .contextId(tab.envId)
                .pictureInPictureToken(token)
                .build())
            clone.open(Gecko.runtime(this))
            PictureInPictureHost.prepare(session, clone, pipListener)
            startActivity(Intent(this, PictureInPictureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (error: Exception) {
            clone?.let { runCatching { it.close() } }
            PictureInPictureHost.cancelPrepare(session)
            session.sessionPictureInPicture.setKeepActive(false)
            session.setActive((isStarted && tab === current) || holdsMedia(tab))
            Toast.makeText(this, "无法开启画中画：${error.message ?: "启动失败"}", Toast.LENGTH_SHORT).show()
        }
    }

    /** 普通后台最多保留 limit 个会话；固定标签和因播放媒体而保活的标签不回收，也不占名额。 */
    private fun trimBackground(limit: Int = MAX_BACKGROUND) {
        while (true) {
            val live = tabs.filter {
                (it.session != null || it.parked != null) && it !== current && !it.pinned &&
                    !holdsMedia(it) && it.session?.let { s -> PictureInPictureHost.isSource(s) } != true
            }
            if (live.size <= limit) return
            val victim = live.minByOrNull { it.lastUsed } ?: return
            // 停在起始页的标签只关停放的会话，保留“后退回去”的记录
            if (victim.session == null) dropParked(victim) else discardSession(victim)
        }
    }

    /** 恢复覆盖了磁盘数据后，丢弃旧会话与内存快照，再从持久化存储完整重载。 */
    private fun reloadAfterRestore() {
        needEnvRefresh = false
        // 备份里带着“收进主菜单”的扩展设置：要重读一次扩展按钮
        needExtensionRefresh = true
        // 书签 / 历史被备份整份换掉了，“上次同步时的样子”作废：不清的话，备份里没有的条目会被当成用户删除而同步出去
        ListSync.State(this).clearMeta()
        bookmarksDirty = false
        if (::listPage.isInitialized && listPage.visibility == View.VISIBLE) closeList()
        hideSwitcher()
        hideDownloadsPage()
        hideSuggestions()
        iconCache.evictAll()
        for (tab in tabs.toList()) {
            discardSession(tab)
            forgetTabState(tab)
            releaseTabThumb(tab)
            removeStripTab(tab)
        }
        tabs.clear()
        current = null
        envs = envStore.load().associateBy { it.id }

        shortcuts.clear()
        shortcuts.addAll(shortcutStore.load())
        shortcutsLoaded = true
        if (::shortcutGrid.isInitialized) {
            shortcutGrid.removeAllViews()
            if (startPageShowing()) ensureStartPageContent()
        }

        bookmarks.clear()
        bookmarkFolders.clear()
        val data = bookmarkStore.load()
        bookmarks.addAll(data.items)
        invalidateSuggestionCache()
        bookmarkUrlCache = null
        bookmarkFolders.addAll(data.folders)
        bookmarkSort = BrowserPrefs.bookmarkSort(this)
        historySort = BrowserPrefs.historySort(this)
        history = History(this)
        invalidateSuggestionCache()

        val first = restoreTabs()
        if (first != null) selectTab(first) else newTab()
        updateChrome()
    }

    /** 去设置页回来：账号可能被改名 / 删除。删除的账号先关掉它的所有会话，再清它的网站数据。 */
    private fun reconcileEnvs() {
        envs = envStore.load().associateBy { it.id }
        val gone = tabs.filter { !envs.containsKey(it.envId) }
        var currentGone = false
        for (t in gone) {
            if (t === current) currentGone = true
            discardSession(t)
            tabs.remove(t)
            forgetTabState(t)
            releaseTabThumb(t)
            removeSwitcherCard(t)
            removeStripTab(t)
        }
        clearDeletedData()
        if (currentGone) {
            current = null
            val next = tabs.maxByOrNull { it.lastUsed }
            if (next != null) selectTab(next) else updateChrome()
        } else {
            updateChrome()
        }
        // 删除账号时同步写回剩余标签，已删除账号的会话快照不再留在磁盘。
        tabStore.save(tabs, current)
    }

    /**
     * 清掉已删除账号的网站数据，以及用户要求“清除网站数据”的账号的网站数据。
     * 必须在这些账号的会话都关闭之后清（官方文档要求）。
     */
    private fun clearDeletedData() {
        val ids = envStore.pendingClear()
        if (ids.isNotEmpty()) {
            val completed = ArrayList<String>()
            val storage = Gecko.runtime(this).storageController
            for (id in ids) {
                try {
                    storage.clearDataForSessionContext(id)
                    SiteMediaPermissionStore.removeAccount(this, id)
                    PasswordVault.removeAccount(this, id)
                    history.removeEnvs(listOf(id))
                    suggestPins.removeEnv(id)
                    closedTabStore.removeEnvs(listOf(id))
                    DownloadCenter.removeEnv(applicationContext, id)
                    completed.add(id)
                } catch (_: Exception) {
                    // 保留失败账号的请求，下次启动继续清理；不影响其他账号。
                }
            }
            envStore.completePendingClear(completed)
        }
        wipePendingData()
    }

    /**
     * 只清网站数据、账号和标签保留：先关掉这些账号所有标签的会话（标签和网址保留），再清数据；
     * 当前标签属于它的话，清完后重新加载。历史 / 最近关闭记录按用户勾选项处理。
     * 只有某个账号的清理步骤全部完成后才确认该请求，异常时留待下次启动重试。
     */
    private fun wipePendingData() {
        val pending = envStore.pendingWipes()
        if (pending.isEmpty()) return
        var reloadCurrent = false
        var tabsChanged = false
        var siteDataCleared = false
        val completed = ArrayList<String>()
        val storage = Gecko.runtime(this).storageController
        for (request in pending) {
            val id = request.id
            if (!envs.containsKey(id)) {
                // 账号已删除；删除账号的清理流程负责网站数据和关联记录。
                completed.add(id)
                continue
            }
            try {
                for (t in tabs) {
                    if (t.envId != id) continue
                    if (t === current && t.url != null) reloadCurrent = true
                    // 缩略图是网页画面，清网站数据时一起删
                    releaseTabThumb(t)
                    thumbMissing.remove(t.id)
                    tabStore.deleteThumb(t.id)
                    // 清网站数据也必须清掉磁盘和内存里的 Gecko 快照，避免恢复历史、表单内容。
                    t.sessionState = null
                    t.sessionStateJson = null
                    t.sessionStateDirty = true
                    t.restoringSessionState = false
                    t.changed = true
                    t.pendingUri = null
                    if (t.session != null || t.parked != null || t.loading) discardSession(t)
                    t.reloadOnSelect = t.url != null
                    tabsChanged = true
                }
                storage.clearDataForSessionContext(id)
                siteDataCleared = true
                SiteMediaPermissionStore.removeAccount(this, id)
                if (request.clearHistory) history.removeEnvs(listOf(id))
                if (request.clearRecentlyClosed) closedTabStore.removeEnvs(listOf(id))
                if (request.clearDownloads) DownloadCenter.removeEnv(applicationContext, id)
                completed.add(id)
            } catch (_: Exception) {
                // 失败账号保留请求；其他账号仍可独立完成。
            }
        }
        envStore.completePendingWipes(completed)
        // 按账号清除只匹配不带网站分区的缓存，网页缓存会留下；内核没有按账号清分区缓存的接口，只能整个清掉。
        // 要在重新加载当前页之前发出。失败不重试。
        if (siteDataCleared) {
            storage.clearData(org.mozilla.geckoview.StorageController.ClearFlags.ALL_CACHES).accept(
                { _ -> },
                { error ->
                    android.util.Log.w("BrowserActivity", "清除缓存失败", error)
                    Toast.makeText(this, "缓存清除失败", Toast.LENGTH_SHORT).show()
                }
            )
        }
        val names = completed.mapNotNull { envs[it]?.name }.joinToString("、")
        if (names.isNotEmpty()) Toast.makeText(this, "已清除“$names”的网站数据", Toast.LENGTH_SHORT).show()
        // 启动阶段界面还没建好：不在这里加载，交给后面正常的启动流程
        if (reloadCurrent && ::geckoView.isInitialized) current?.let { selectTab(it) }
        // 快照清理立即持久化，避免应用意外退出后旧状态再次出现。
        if (tabsChanged) tabStore.save(tabs, current)
    }

    /** 新建标签：先选账号。没有账号时直接让用户起名新建。 */
    private fun newTab(anchor: View? = null) {
        val list = envs.values.toList()
        if (list.isEmpty()) {
            createAccountAndOpen()
            return
        }
        val target = anchor ?: if (tablet) addTabButton else phoneAddTabButton
        showAccountPicker(target, list)
    }

    /** 从新建标签的加号旁原地展开账号选择面板，不使用屏幕中央的系统对话框。 */
    private fun showAccountPicker(anchor: View, accounts: List<Env>) {
        accountPickerPopup?.dismiss()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 14).apply { setStroke(dp(1), DIVIDER) }
            setPadding(0, dp(6), 0, dp(6))
        }
        fun addRow(label: String, color: Int?, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(16), 0, dp(18), 0)
                background = rowRipple()
                isClickable = true
                setOnClickListener {
                    accountPickerPopup?.dismiss()
                    action()
                }
            }
            if (color != null) {
                row.addView(View(this).apply { background = Ui.dot(context, color, 9) },
                    LinearLayout.LayoutParams(dp(9), dp(9)).apply { rightMargin = dp(12) })
            } else {
                row.addView(ImageView(this).apply {
                    setImageDrawable(Icon(Icon.Kind.ADD, BLUE, dp(20)))
                    scaleType = ImageView.ScaleType.CENTER
                }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) })
            }
            row.addView(TextView(this).apply {
                text = label
                textSize = 15f
                typeface = if (color == null) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (color == null) BLUE else INK)
                gravity = Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ImageView(this).apply {
                setImageDrawable(Icon(Icon.Kind.FORWARD, MUTED, dp(16)))
                scaleType = ImageView.ScaleType.CENTER
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
            content.addView(row, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        for (env in accounts) addRow(env.name, env.color) { openTab(env.id, startUrl()) }
        if (accounts.isNotEmpty()) content.addView(View(this).apply { setBackgroundColor(DIVIDER) },
            LinearLayout.LayoutParams(MATCH, dp(1)).apply { topMargin = dp(4); bottomMargin = dp(4) })
        addRow("新建账号", null) { createAccountAndOpen() }

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = accounts.size > 6
            addView(content, ViewGroup.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val maxHeight = minOf(dp(360), (resources.displayMetrics.heightPixels * 0.55f).toInt())
        val width = minOf(dp(280), resources.displayMetrics.widthPixels - dp(32))
        val popup = PopupWindow(scroll, width, minOf(maxHeight, ViewGroup.LayoutParams.WRAP_CONTENT), true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = dp(12).toFloat()
            setOnDismissListener { if (accountPickerPopup === this) accountPickerPopup = null }
        }
        accountPickerPopup = popup
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST)
        )
        popup.height = minOf(scroll.measuredHeight, maxHeight)
        popup.showAsDropDown(anchor, 0, dp(4), Gravity.START)
    }

    private fun createAccountAndOpen(url: String? = startUrl()) {
        creatingExternalAccount = externalChoicePending
        Ui.promptName(this, "新建账号", "账号 ${envs.size + 1}", onDismiss = {
            creatingExternalAccount = false
            resumeAfterExternalChoice()
        }) { name ->
            val env = envStore.add(name)
            envs = envs + (env.id to env)
            externalChoicePending = false
            openTab(env.id, url)
        }
    }

    /** 新标签的起始网址：设置里选了“搜索引擎首页”就加载首页，否则显示起始页（不创建会话）。 */
    private fun startUrl(): String? =
        if (BrowserPrefs.openHome(this)) BrowserPrefs.homeUrl(this) else null

    private fun coloredName(env: Env): CharSequence {
        val text = SpannableString("●  ${env.name}")
        text.setSpan(ForegroundColorSpan(env.color), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }

    // ───────────────────────── 标签切换页 ─────────────────────────

    private fun showSwitcher() {
        endUrlEdit()
        ensureSwitcher()
        switcherTitle.text = "标签页 · ${tabs.size}"
        switcherItems.clear()
        switcherItems.addAll(tabs)
        switcherEmpty.visibility = if (tabs.isEmpty()) View.VISIBLE else View.GONE
        switcherList.adapter = switcherAdapter
        switcherList.setSelectionFromTop(switcherPosition, switcherOffset)
        // 只给当前标签截一张图（打开切换页时一次）；其他标签用它们上次被截的图
        captureThumb(current)
        switcher.visibility = View.VISIBLE
    }

    /** 截当前标签的画面，缩小后存在内存里，截好后只更新这一张卡片的图。失败就算了。 */
    private fun captureThumb(tab: Tab?) {
        // 正在加载时不截，不和打开网页抢资源
        if (tab == null || tab !== current || tab.url == null || !tab.painted || tab.loading) return
        val s = tab.session ?: return
        if (geckoView.session !== s || startPageShowing()) return
        try {
            geckoView.capturePixels().accept(
                GeckoResult.Consumer<Bitmap> { bmp ->
                    if (bmp == null) return@Consumer
                    if (tabs.contains(tab) && bmp.width > 0 && bmp.height > 0) {
                        val w = THUMB_W
                        val h = maxOf(1, bmp.height * w / bmp.width)
                        val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
                        // 整屏原图不等系统回收，缩完立即释放（尺寸相同时返回的就是原图，不能释放）
                        if (scaled !== bmp) bmp.recycle()
                        val previous = tab.thumb
                        tab.thumb = scaled
                        if (previous != null && previous !== scaled && !previous.isRecycled) previous.recycle()
                        thumbViewFor(tab)?.setImageBitmap(scaled)
                        thumbMissing.remove(tab.id)
                        // 给写盘线程一份副本：内存里的这张随时可能因退后台被释放
                        scaled.copy(Bitmap.Config.ARGB_8888, false)?.let { tabStore.saveThumb(tab.id, it) }
                    } else {
                        bmp.recycle()
                    }
                },
                GeckoResult.Consumer<Throwable> { }
            )
        } catch (e: Exception) {
            // 截图不可用时不显示缩略图
        }
    }

    /** 卡片可见而内存里没有缩略图时，从磁盘读这一张。没有文件的标签记下来，不反复读。 */
    private fun loadThumb(tab: Tab) {
        if (tab.id in thumbMissing || !thumbLoading.add(tab.id)) return
        tabStore.loadThumb(tab.id) { bmp ->
            thumbLoading.remove(tab.id)
            if (bmp == null) {
                if (tab.thumb == null) thumbMissing.add(tab.id)
            } else if (!isDestroyed && tabMenuPopup != null &&
                tabs.contains(tab) && tab.thumb == null
            ) {
                tab.thumb = bmp
                thumbViewFor(tab)?.setImageBitmap(bmp)
            } else {
                bmp.recycle()
            }
        }
    }

    /** 不选标签直接离开切换页。如果当前标签在里面被关掉了，显示最近用过的那个。 */
    private fun closeSwitcher() {
        hideSwitcher()
        if (current == null) {
            val next = tabs.maxByOrNull { it.lastUsed }
            if (next != null) selectTab(next) else updateChrome()
        }
    }

    private val switcherAdapter = object : BaseAdapter() {
        override fun getCount(): Int = switcherItems.size
        override fun getItem(position: Int): Any = switcherItems[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            tabCard(switcherItems[position])
    }

    /** 正在屏幕上的那张卡片的缩略图；没显示返回 null。 */
    private fun thumbViewFor(tab: Tab): ImageView? {
        val list = tabMenuList ?: return null
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i).tag as? TabMenuRow ?: continue
            if (row.tab === tab) return row.thumb
        }
        return null
    }

    /** 标签被移除后，从打开着的切换页里去掉它。 */
    private fun removeSwitcherCard(tab: Tab) {
        if (!switcherItems.remove(tab)) return
        switcherAdapter.notifyDataSetChanged()
        switcherTitle.text = "标签页 · ${tabs.size}"
        switcherEmpty.visibility = if (tabs.isEmpty()) View.VISIBLE else View.GONE
    }

    /** 切换页卡片账号名后面的状态；建卡片时读一次。 */
    private fun tabStateSuffix(tab: Tab): String {
        if (tab.url == null) return ""
        val out = StringBuilder()
        if (tab.mediaPlaying) out.append(" · ♪ 播放中")
        if (tab.session == null) out.append(" · 未加载")
        if (isDesktopShown(tab)) out.append(" · 桌面版")
        if (tab.noJs) out.append(" · 禁用 JS")
        return out.toString()
    }

    private fun tabCard(tab: Tab): View {
        val env = envs[tab.envId]
        val color = env?.color ?: BLUE
        val isCurrent = tab === current
        val url = tab.url

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(6), dp(10))
            background = rounded(Ui.tint(color, 0.10f), 12).apply {
                if (isCurrent) setStroke(dp(2), color) else setStroke(dp(1), Ui.tint(color, 0.35f))
            }
            setOnClickListener {
                selectTab(tab)
                hideSwitcher()
            }
            setOnLongClickListener {
                tab.pinned = !tab.pinned
                updateStripLock(tab)
                Toast.makeText(this@BrowserActivity, if (tab.pinned) "标签已锁定" else "已解除标签锁定", Toast.LENGTH_SHORT).show()
                // 只重建看得见的那几张
                switcherAdapter.notifyDataSetChanged()
                true
            }
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Ui.tint(color, 0.18f), 8)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(8).toFloat())
                }
            }
            clipToOutline = true
            // 停在起始页（url 为空）只显示账号色底块，不显示旧截图
            if (url != null) {
                val cached = tab.thumb
                if (cached != null) setImageBitmap(cached) else loadThumb(tab)
            }
        }
        card.tag = tab
        card.addView(thumb, LinearLayout.LayoutParams(dp(56), dp(76)).apply { rightMargin = dp(12) })
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(TextView(this).apply {
            text = (env?.name ?: "") + tabStateSuffix(tab)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            compoundDrawablePadding = dp(6)
            setCompoundDrawablesWithIntrinsicBounds(Ui.dot(context, color, 8), null, null, null)
            gravity = Gravity.CENTER_VERTICAL
        })
        info.addView(TextView(this).apply {
            text = (if (tab.pinned) "🔒 " else "") + (tab.title ?: if (url != null) hostOf(url) else "新标签页")
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        })
        if (url != null) {
            info.addView(TextView(this).apply {
                text = url
                textSize = 12f
                setTextColor(MUTED)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        card.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(
            iconButton(Icon.Kind.CLOSE, "关闭标签") { closeTab(tab) },
            LinearLayout.LayoutParams(dp(44), dp(44))
        )
        return card
    }

    private fun emptyHint() = TextView(this).apply {
        text = "没有标签页，点右上角＋新建"
        textSize = 14f
        setTextColor(MUTED)
        gravity = Gravity.CENTER
        setPadding(0, dp(48), 0, 0)
    }

    private fun hostOf(url: String): String = Uri.parse(url).host ?: url

    /** 识别手机版 YouTube 视频页，并生成官方 Live Chat 页面地址。 */
    private fun youtubeLiveChatUrl(url: String): String? {
        val uri = try { Uri.parse(url) } catch (_: Exception) { return null }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host != "youtube.com" && host != "www.youtube.com" && host != "m.youtube.com") return null
        val videoId = when {
            uri.path == "/watch" -> uri.getQueryParameter("v")
            uri.pathSegments.size >= 2 && uri.pathSegments[0] == "live" -> uri.pathSegments[1]
            else -> null
        }?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{6,}")) } ?: return null
        return Uri.parse("https://www.youtube.com/live_chat")
            .buildUpon()
            .appendQueryParameter("is_popout", "1")
            .appendQueryParameter("v", videoId)
            .build()
            .toString()
    }

    /** 在当前 YouTube 直播页内展开 / 收起实时聊天；聊天由页面脚本插入播放器之后。 */
    private fun toggleYoutubeLiveChatBelow(tab: Tab) {
        val pageUrl = tab.url ?: run {
            if (diagOn) diagEvent("直播聊天：点击但标签没有网址 标签=${tab.id.take(8)}")
            return
        }
        val chatUrl = youtubeLiveChatUrl(pageUrl) ?: run {
            if (diagOn) diagEvent("直播聊天：点击但网址不是可识别的直播页 标签=${tab.id.take(8)} host=${hostOf(pageUrl)}")
            return
        }
        val videoId = Uri.parse(chatUrl).getQueryParameter("v") ?: return
        // 展开还是收起由网页脚本按页面上有没有聊天面板决定（toggle=true）；
        // expanded 只是 App 的记录，给没有 toggle 标记的旧脚本用
        val alreadyPending = youtubeChatPending.containsKey(tab.id)
        val effectiveExpanded = youtubeChatPending[tab.id]?.optBoolean("expanded")
            ?: if (tab.id in youtubeChatInFlightTabs) tab.id !in youtubeChatExpandedTabs
            else tab.id in youtubeChatExpandedTabs
        val expanded = !effectiveExpanded
        val message = JSONObject().put("type", "youtubeChatToggle").put("toggle", true)
            .put("expanded", expanded).put("videoId", videoId)
        youtubeChatPending[tab.id] = message
        // 已有命令正在执行 / 等待启用或页面连接时，只更新最新目标，等当前流程交付。
        if (tab.id in youtubeChatInFlightTabs || tab.id in youtubeChatActivationWaiters ||
            (alreadyPending && youtubeChatExtension?.metaData?.enabled == true &&
                !youtubeChatPorts.containsKey(tab.id))) return
        if (diagOn) {
            diagEvent("直播聊天：点击 标签=${tab.id.take(8)} 记录已展开=${!expanded} 已连上页面=${youtubeChatPorts.containsKey(tab.id)} 扩展启用=${youtubeChatExtension?.metaData?.enabled}")
        }
        ensureYoutubeChatExtension(tab.id, onFailure = {
            youtubeChatPending.remove(tab.id)
        }) {
            val pending = youtubeChatPending.remove(tab.id) ?: return@ensureYoutubeChatExtension
            youtubeChatPorts[tab.id]?.let { port ->
                try {
                    port.postMessage(pending)
                    youtubeChatInFlightTabs.add(tab.id)
                    if (diagOn) diagEvent("直播聊天：命令已发送 标签=${tab.id.take(8)}")
                } catch (_: Exception) {
                    youtubeChatPending[tab.id] = pending
                    Toast.makeText(this, "无法控制直播实时聊天", Toast.LENGTH_SHORT).show()
                }
            } ?: run {
                youtubeChatPending[tab.id] = pending
                if (diagOn) diagEvent("直播聊天：扩展就绪，注入当前标签 标签=${tab.id.take(8)}")
                injectYoutubeChat(tab)
            }
        }
    }

    /** 把聊天入口脚本注入这个标签；脚本连上后由 onConnect 发送挂起的命令。 */
    private fun injectYoutubeChat(tab: Tab) {
        val session = tab.session
        if (session == null) {
            youtubeChatPending.remove(tab.id)
            return
        }
        youtubeChatExtension?.let {
            session.webExtensionController.setMessageDelegate(it, youtubeChatMessageDelegate(tab), YOUTUBE_CHAT_NATIVE_APP)
        }
        youtubeChatInjector.inject(tab.id, session) { reason ->
            youtubeChatPending.remove(tab.id)
            if (diagOn) diagEvent("直播聊天：注入失败 标签=${tab.id.take(8)} $reason")
            if (tab === current) Toast.makeText(this, "无法展开直播实时聊天：$reason", Toast.LENGTH_LONG).show()
            maybeDisableYoutubeChatExtension()
        }
    }

    // ───────────────────────── 界面刷新（只更新用到的那一块） ─────────────────────────

    /** 切换标签 / 没有标签时，把顶栏、页面区、底栏按钮整体对到当前标签。 */
    /** 按当前标签显示 / 撤掉盖旧网页的白层；第一次用到时才创建。 */
    private fun syncStaleCover() {
        if (current?.coverStale != true) {
            staleCover?.visibility = View.GONE
            return
        }
        val cover = staleCover ?: View(this).apply {
            setBackgroundColor(Color.WHITE)
            // 挡住触摸，免得点到下面看不见的旧网页
            isClickable = true
        }.also {
            staleCover = it
            pageFrame.addView(it, pageFrame.indexOfChild(geckoView) + 1, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        cover.visibility = View.VISIBLE
    }

    private fun uncoverStale(tab: Tab) {
        if (!tab.coverStale) return
        tab.coverStale = false
        if (tab === current) syncStaleCover()
    }

    private fun updateChrome() {
        closeFind()
        syncStaleCover()
        updateTabCount()
        updateTranslateBar()
        val tab = current
        if (tab == null) {
            updatePageTime(null)
            updateRefreshButton(null)
            renderExtensionActions()
            chip.visibility = View.GONE
            urlInput.isEnabled = false
            urlInput.hint = "先新建标签"
            urlInput.setText("")
            updateUrlPadding(false)
            updateStar()
            updateRepoUploadButton(null)
            updateTrackingShield()
            if (::startPage.isInitialized) startPage.visibility = View.GONE
            syncStartBackground()
            emptyPage.visibility = View.VISIBLE
            setBackEnabled(false)
            setForwardEnabled(false)
            hideProgress()
            return
        }
        val env = envs[tab.envId]
        updatePageTime(tab)
        if (env != null) {
            bindChip(env)
        }
        chip.visibility = View.VISIBLE
        urlInput.isEnabled = true
        urlInput.hint = "搜索或输入网址"
        emptyPage.visibility = View.GONE
        if (urlInput.hasFocus()) releaseUrlFocus()
        updateLocation(tab)
        updateTrackingShield()
        updateRefreshButton(tab)
        renderExtensionActions()
        setBackEnabled(navBackEnabled(tab))
        setForwardEnabled(navForwardEnabled(tab))
        if (tab.loading) {
            cancelProgressAnim()
            progressBar.animate().cancel()
            progressBar.setBackgroundColor(if (tab.started) BLUE else PROGRESS_CONNECTING)
            progressBar.alpha = 1f
            progressBar.visibility = View.VISIBLE
            progressStage = if (tab.started) 2 else 1
        } else {
            hideProgress()
        }
    }

    /** 地址框里网址右侧显示当前标签的页面加载耗时；只在加载结束、切换标签、网址变化、地址栏焦点变化时由事件调用。 */
    private fun updatePageTime(tab: Tab?) {
        if (!::pageTimeText.isInitialized) return
        if (tab != null && tab !== current) return
        val duration = tab?.let { pageLoadDurations[it.id] }
        val value = when {
            tab == null || tab.url == null -> null
            tab.dohErrorPage || tab.blockedPage -> "加载失败"
            tab.loading && !engineResponded -> "内核加载中"
            tab.loading && !tab.started -> "网页连接中"
            tab.loading -> "网页加载中"
            duration != null -> formatPageDuration(duration)
            else -> null
        }
        applyPageTime(value)
    }

    /** 输入网址时不显示耗时。宽度固定预留，这里只改文字和可见性，不让地址框重新排版；文字没变不动。 */
    private fun applyPageTime(value: String?) {
        // 手机地址框窄：显示“译”按钮时不显示耗时
        val v = if (urlInput.hasFocus() || (!tablet && translateButtonShown())) null else value
        if (v == pageTimeShown) return
        pageTimeShown = v
        if (v == null) {
            pageTimeText.visibility = View.INVISIBLE
        } else {
            pageTimeText.text = v
            pageTimeText.visibility = View.VISIBLE
        }
    }

    /** 地址框右侧留白：平时给星星和耗时留位置；输入网址时耗时不显示，只给星星留。只在焦点变化时改。 */
    private fun updateUrlPadding(focused: Boolean) {
        val shown = translateButtonShown()
        val translateWidth = if (shown) dp(36) else 0
        val timeWidth = if (shown && !tablet) 0 else pageTimeWidth + dp(6)
        val right = if (focused) dp(44) else dp(44) + translateWidth + timeWidth
        val insecure = !focused && current?.url?.startsWith("http://", true) == true
        val visibility = if (insecure) View.VISIBLE else View.GONE
        if (insecureText.visibility != visibility) insecureText.visibility = visibility
        val left = if (insecure) dp(44) + insecureWidth + dp(4) else dp(44)
        if (urlInput.paddingLeft != left || urlInput.paddingRight != right) {
            urlInput.setPadding(left, 0, right, 0)
        }
    }

    /**
     * 地址栏显示用：去掉 http(s) 协议头，并去掉域名前的“用户名@”部分，
     * 免得 https://google.com@evil.com 看起来像 google.com。Tab.url 保持完整。
     */
    private fun displayUrl(url: String): String {
        val scheme = Regex("^https?://", RegexOption.IGNORE_CASE).find(url) ?: return url
        val rest = url.substring(scheme.value.length)
        val end = rest.indexOfAny(charArrayOf('/', '?', '#', '\\')).let { if (it < 0) rest.length else it }
        val at = rest.lastIndexOf('@', end - 1)
        return if (at >= 0) rest.substring(at + 1) else rest
    }

    /** 3.325秒：秒 + 三位小数，手机平板一样；100 秒以上只显示整秒，保证放得进固定宽度。 */
    private fun formatPageDuration(durationMs: Long): String {
        val ms = durationMs.coerceAtLeast(0L)
        if (ms >= 100_000L) return "${ms / 1000}秒"
        return "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}秒"
    }

    // ───────────────────────── 三状态细线（仅事件回调更新，无连续进度动画） ─────────────────────────

    private fun cancelProgressAnim() {
        progressBar.animate().cancel()
    }

    /** load() 发起导航：整条浅色细线立即出现，表示正在连接。 */
    private fun showConnectingProgress() {
        cancelProgressAnim()
        progressBar.setBackgroundColor(PROGRESS_CONNECTING)
        progressBar.alpha = 1f
        progressBar.visibility = View.VISIBLE
        progressStage = 1
    }

    /** onPageStart / 进度到一半：整条线变为实色，不做填充或逐帧推进。 */
    private fun showLoadingProgress() {
        if (progressStage == 2 && progressBar.visibility == View.VISIBLE) return
        cancelProgressAnim()
        progressBar.setBackgroundColor(BLUE)
        progressBar.alpha = 1f
        progressBar.visibility = View.VISIBLE
        progressStage = 2
    }

    /** 加载结束后只做一次淡出；没有中间动画或延迟任务。 */
    private fun finishProgress() {
        if (progressBar.visibility != View.VISIBLE) {
            progressStage = 0
            return
        }
        cancelProgressAnim()
        progressBar.animate().alpha(0f).setDuration(180).withEndAction {
            progressBar.visibility = View.GONE
            progressBar.alpha = 1f
            progressStage = 0
        }.start()
    }

    private fun hideProgress() {
        cancelProgressAnim()
        progressBar.alpha = 1f
        progressBar.visibility = View.GONE
        progressStage = 0
    }

    /** 诊断模式状态只在开启时显示；不增加计时器或后台任务。 */
    private fun updateDiagnosticStatus() {
        if (!::diagnosticStatus.isInitialized) return
        diagnosticStatus.visibility = if (diagOn) View.VISIBLE else View.GONE
    }

    /** 网址变化：起始页 / 网页切换，地址栏文字。输入中不动地址栏。 */
    private fun updateLocation(tab: Tab, urlChanged: Boolean = true) {
        val blank = tab.url == null
        if (blank) ensureStartPageContent()
        if (::startPage.isInitialized) {
            startPage.animate().cancel()
            startPage.alpha = 1f
            startPage.visibility = if (blank) View.VISIBLE else View.GONE
        }
        syncStartBackground()
        // GeckoView 始终保持可见（起始页是不透明的，会盖住它）：SurfaceView 反复显示 / 隐藏会露出一帧黑色
        if (!urlInput.hasFocus()) {
            // 地址栏展示时隐藏 HTTP(S) 协议头，给网址和右侧页面耗时留出空间；Tab.url 始终保留完整地址。
            val text = displayUrl(tab.url ?: "")
            if (!TextUtils.equals(urlInput.text, text)) urlInput.setText(text)
        }
        updateUrlPadding(urlInput.hasFocus())
        // 网址没变（重复的位置回调）时星星不会变：书签增删都会自己调 updateStar
        if (urlChanged) updateStar()
        updateRepoUploadButton(tab.url)
        updatePageTime(tab)
        updateTrackingShield()
        if (blank && iconsWanted.isNotEmpty()) fetchWantedIcons()
    }

    /** 网址是自己仓库的页面时返回“用户名/仓库名”，否则返回 null。 */
    private fun ownRepo(url: String?): String? =
        url?.let { OWN_REPO_PAGE.matchEntire(it) }?.groupValues?.get(1)

    private fun updateRepoUploadButton(url: String?) {
        if (!::repoUploadButton.isInitialized) return
        val wanted = if (ownRepo(url) != null) View.VISIBLE else View.GONE
        if (repoUploadButton.visibility != wanted) repoUploadButton.visibility = wanted
    }

    /** 用当前账号新开标签打开上传工具，并指定当前仓库（工具的 Token 按账号保存）。 */
    private fun openRepoUploader() {
        val tab = current ?: return
        val repo = ownRepo(tab.url) ?: return
        openTab(tab.envId, "$REPO_UPLOADER_URL?repo=$repo")
    }

    /** 刷新 / 停止按钮跟随当前标签的实际加载状态。 */
    private fun updateRefreshButton(tab: Tab?) {
        val loading = tab?.loading == true
        updatePhoneRefreshButton(loading)
        if (!::refreshButton.isInitialized) return
        if (refreshButton.tag == loading) return
        refreshButton.tag = loading
        refreshButton.setImageDrawable(Icon(
            if (loading) Icon.Kind.CLOSE else Icon.Kind.REFRESH, ICON, dp(24)
        ))
        refreshButton.contentDescription = if (loading) "停止加载" else "刷新"
    }

    /** 手机底栏的刷新 / 停止按钮，和平板工具栏那个同一套状态；状态没变就不重画。 */
    private fun updatePhoneRefreshButton(loading: Boolean) {
        if (!::phoneRefreshButton.isInitialized) return
        if (phoneRefreshButton.tag == loading) return
        phoneRefreshButton.tag = loading
        phoneRefreshButton.setImageDrawable(Icon(
            if (loading) Icon.Kind.CLOSE else Icon.Kind.REFRESH, ICON, dp(24)
        ))
        phoneRefreshButton.contentDescription = if (loading) "停止加载" else "刷新"
    }

    /** 加载中点击停止；空闲时点击刷新。pendingUri 也可在会话真正开始前取消。 */
    private fun stopOrReload(tab: Tab) {
        if (!tab.loading) {
            // DoH 错误页的 tab.url 保留原始目标地址；刷新必须重新请求目标，而不是刷新本地错误页。
            if (tab.dohErrorPage) {
                tab.url?.let { load(tab, it) }
                return
            }
            // 显示起始页时下面的会话是停着的网页：刷新不动它
            if (tab.url == null) return
            val session = tab.session
            if (session == null) {
                // 进程退出后没有会话：用户点刷新时重建
                tab.autoReloaded = false
                selectTab(tab)
                return
            }
            val now = android.os.SystemClock.elapsedRealtime()
            val sent = reloadSentAt[tab.id]
            // 时间上限是兜底：刷新被离开页面确认框等拦下、没有任何回调时，按钮不会一直点不动
            if (sent != null && now - sent < RELOAD_REPEAT_MS) return
            reloadSentAt[tab.id] = now
            refreshingTabs.add(tab.id)
            // 同一网站在别的标签切换过模式：刷新时跟上
            if (tab.url?.let { syncSiteMode(tab, session, it) } == true) {
                session.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
            } else {
                session.reload()
            }
            return
        }
        uncoverStale(tab)
        releaseExtensionActions(tab)
        tab.pendingUri = null
        tab.session?.stop()
        tab.loading = false
        updatePageTime(tab)
        pageLoadStartedAt.remove(tab.id)
        syncBackgroundTaskScheduler()
        tab.progress = 0
        if (tab === current) {
            updateRefreshButton(tab)
            finishProgress()
        }
    }

    /** 按当前标签的网址决定星星的样子：没有网页灰色，未收藏空心，已收藏黄色实心。状态没变就不重画。 */
    /** 书签网址索引：书签变化时作废，下次用到时建一次。 */
    private fun isBookmarked(url: String): Boolean {
        // 书签尚未加载时不能把空列表缓存成“没有收藏”。
        if (!bookmarkDataLoaded) return false
        return (bookmarkUrlCache ?: bookmarks.mapTo(HashSet<String>()) { it.url }.also { bookmarkUrlCache = it })
            .contains(url)
    }

    private fun updateStar() {
        val url = current?.url
        setStarState(
            when {
                url == null -> 0
                isBookmarked(url) -> 2
                else -> 1
            }
        )
    }

    private fun setStarState(state: Int) {
        if (!::starButton.isInitialized || state == starState) return
        starState = state
        starButton.setImageDrawable(
            when (state) {
                0 -> Icon(Icon.Kind.STAR, MUTED, dp(22))
                1 -> Icon(Icon.Kind.STAR, ICON, dp(22))
                else -> Icon(Icon.Kind.STAR_FILLED, STAR_ON, dp(22))
            }
        )
    }

    /** 记下这个标签的新页面已经画出内容；没画出之前不截缩略图。 */
    private fun markPainted(tab: Tab) {
        tab.painted = true
    }

    private fun updateTabCount() {
        val n = tabs.size
        // 展开着时冒出了新标签（扩展 / 后台打开）：列表已过时，收起
        if (tabMenuPopup != null && n > tabMenuItems.size) hideTabMenu()
        if (n == shownTabCount) return
        shownTabCount = n
        val text = if (n > 99) "99+" else n.toString()
        val size = if (n > 99) 14f else if (n > 9) 19f else 20f
        for (t in tabCountTexts) {
            t.text = text
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
        }
    }

    /** 左上角账号名的显示：默认名“账号 N”只显示数字，自己起的名字最多 4 个字，超出加省略号（账号名本身不变）。 */
    private fun chipName(name: String): String {
        val m = DEFAULT_ENV_NAME.matchEntire(name.trim())
        if (m != null) return m.groupValues[1]
        return if (name.length > 4) name.take(4) + "…" else name
    }

    /** 左上角账号名和起始页大标题；账号名和颜色都没变就什么都不做。 */
    private fun bindChip(env: Env) {
        val key = env.name + "\u0000" + env.color
        if (key == shownChipKey) return
        shownChipKey = key
        if (::startTitle.isInitialized) {
            startTitle.text = env.name
            startTitle.setTextColor(env.color)
        }
        val label = chipName(env.name)
        chip.text = label
        chip.contentDescription = "${env.name}，新建标签"
        // 默认编号账号（“账号3”）：账号色实心圆 + 白色数字，圆的直径 20dp，
        // 点按范围仍是 36dp；改过名的账号仍是“圆点 + 名称”的胶囊
        val circle = DEFAULT_ENV_NAME.matches(env.name.trim())
        chip.setTextColor(if (circle) Color.WHITE else env.color)
        // 圆圈里的数字用 dp：系统字体调大时也不会超出圆
        chip.setTextSize(if (circle) TypedValue.COMPLEX_UNIT_DIP else TypedValue.COMPLEX_UNIT_SP, if (circle) 12.2f else 13f)
        chip.includeFontPadding = !circle
        chip.minWidth = dp(if (circle) 36 else 40)
        chip.maxWidth = dp(if (circle) 36 else 120)
        chip.gravity = if (circle) Gravity.CENTER else Gravity.CENTER_VERTICAL
        chip.setCompoundDrawablesWithIntrinsicBounds(if (circle) null else Ui.dot(this, env.color, 8), null, null, null)
        chip.background = if (circle) InsetDrawable(Ui.dot(this, env.color, 20), dp(8))
            else rounded(Ui.tint(env.color, 0.14f), 18)
        // 放在换背景之后：InsetDrawable 会改控件内边距
        chip.setPadding(if (circle) 0 else dp(10), 0, if (circle) 0 else dp(12), 0)
    }

    private fun setBackEnabled(enabled: Boolean) {
        setNavEnabled(backButton, enabled)
        setNavEnabled(tabletBack, enabled)
    }

    private fun setForwardEnabled(enabled: Boolean) {
        setNavEnabled(forwardButton, enabled)
        setNavEnabled(tabletForward, enabled)
    }

    private fun setNavEnabled(button: View, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.35f
    }

    // ───────────────────────── 构建界面 ─────────────────────────

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        rootFrame = root
        Ui.applyInsets(root)

        val browser = AutoHideLayout(this).apply { orientation = LinearLayout.VERTICAL }
        browserLayout = browser
        progressBar = View(this).apply {
            visibility = View.GONE
            setBackgroundColor(PROGRESS_CONNECTING)
        }

        // 先只创建发出网页请求所必需的页面容器和 GeckoView。
        pageFrame = FrameLayout(this).apply { isFocusableInTouchMode = true }
        geckoView = GeckoView(this).apply {
            setBackgroundColor(Color.WHITE)
        }
        pageFrame.addView(geckoView, FrameLayout.LayoutParams(MATCH, MATCH))
        browser.addView(pageFrame, LinearLayout.LayoutParams(MATCH, 0, 1f))
        browser.bind(pageFrame, geckoView) { canAutoHideBars() }

        // 会话创建需要选项条委托；先装好委托，立即发出冷启动网页请求。
        selectionBar = SelectionBar(
            this, pageFrame,
            isShown = { s -> geckoView.session === s },
            touchX = { lastDownX },
            touchY = { lastDownY },
            onSearch = { text -> current?.let { openTab(it.envId, BrowserPrefs.searchUrl(this, text)) } },
            onShare = { text -> shareText(text) },
            onCopied = { if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show() }
        )
        startPreparedStartupTab()

        // 网页请求已经发出，再创建不参与请求的工具栏和起始页。
        browser.addView(buildTabStrip(), 0, LinearLayout.LayoutParams(MATCH, dp(STRIP_H)))
        browser.addView(buildTopBar(), 1, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        // 首个网页请求发出时地址框还没建好：建好后补一次状态
        updatePageTime(current)
        buildUrlActionsBar()

        emptyPage = buildEmptyPage()
        pageFrame.addView(emptyPage, FrameLayout.LayoutParams(MATCH, MATCH))
        pageFrame.addView(progressBar, FrameLayout.LayoutParams(MATCH, dp(1), Gravity.TOP))
        browser.addView(buildBottomBar(), LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(browser, FrameLayout.LayoutParams(MATCH, MATCH))
        downloadBarView = buildDownloadBar()
        root.addView(
            downloadBarView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { setMargins(dp(12), 0, dp(12), dp(DOWNLOAD_BAR_BOTTOM_DP)) }
        )

        // 联想框不在这里创建（见 requestDeferredUi）；起始页、切换页、查找栏、书签/历史面板和下载页第一次用到时才创建。
        return root
    }

    /** 起始页第一次要显示时才创建；插在空白页下面，层级和启动时就创建一样。 */
    private fun ensureStartPage() {
        if (::startPage.isInitialized) return
        startPage = buildStartPage()
        pageFrame.addView(startPage, pageFrame.indexOfChild(emptyPage), FrameLayout.LayoutParams(MATCH, MATCH))
        setViewWidth(startSearchView, if (tablet) dp(520) else MATCH)
        // 账号名可能早就绑定过了（bindChip 不会重跑），这里补上大标题
        current?.let { envs[it.envId] }?.let {
            startTitle.text = it.name
            startTitle.setTextColor(it.color)
        }
    }

    private var staleCover: View? = null

    private fun startPageShowing(): Boolean = ::startPage.isInitialized && startPage.visibility == View.VISIBLE

    /** 切换页第一次打开时才创建；紧跟在下载提示条上面、书签 / 下载页下面。 */
    private fun ensureSwitcher() {
        if (::switcher.isInitialized) return
        switcher = buildSwitcher()
        rootFrame.addView(switcher, rootFrame.indexOfChild(downloadBarView) + 1, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun switcherShowing(): Boolean = ::switcher.isInitialized && switcher.visibility == View.VISIBLE

    private fun hideSwitcher() {
        hideTabMenu()
        if (!::switcher.isInitialized) return
        switcher.visibility = View.GONE
        // 卡片下次打开时会重建，关页后不留着；只记住滚动位置
        if (switcherList.adapter != null) {
            switcherPosition = switcherList.firstVisiblePosition
            switcherOffset = (switcherList.getChildAt(0)?.top ?: switcherList.paddingTop) - switcherList.paddingTop
            switcherList.adapter = null
            switcherItems.clear()
        }
    }

    /** 页内查找栏第一次使用时才创建；盖在进度线上面、联想框下面。 */
    private fun ensureFindBar() {
        if (::findBar.isInitialized) return
        val bar = buildFindBar()
        pageFrame.addView(
            bar, pageFrame.indexOfChild(progressBar) + 1,
            FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )
    }

    private fun findBarShowing(): Boolean = ::findBar.isInitialized && findBar.visibility == View.VISIBLE

    /** 只有正在看网页时才允许收起工具栏。 */
    private fun canAutoHideBars(): Boolean =
        !webFullScreen && geckoView.session != null &&
            !startPageShowing() &&
            ::emptyPage.isInitialized && emptyPage.visibility != View.VISIBLE &&
            !findBarShowing() &&
            ::urlInput.isInitialized && !urlInput.hasFocus()

    /** 切换页、书签 / 历史、下载页盖在网页上时，里面的滑动不算。 */
    private fun overlayOpen(): Boolean =
        switcherShowing() ||
            (::listPage.isInitialized && listPage.visibility == View.VISIBLE) ||
            (::downloadsPage.isInitialized && downloadsPage.view.visibility == View.VISIBLE)

    /**
     * 不参与首屏的界面等网页加载完再创建，不和网页抢主线程；没有网页要加载时在首帧之后创建。
     * 加载中用户主动打开时，由各调用点当场创建。
     */
    private fun requestDeferredUi() {
        backgroundTaskScheduler.enqueueCancellable(
            "deferred-ui",
            BackgroundTaskScheduler.Priority.VISIBLE_PAGE_ICON
        ) { control, done ->
            rootFrame.post {
                val loading = tabs.any { it.loading }
                if (loading) syncBackgroundTaskScheduler()
                done()
                if (isDestroyed) return@post
                if (loading || control.isCancelled()) {
                    requestDeferredUi()
                } else {
                    ensureDeferredChrome()
                }
            }
        }
    }

    /** 首屏不需要的联想行和长按菜单锚点延后创建；用户提前操作时由调用点按需创建。 */
    private var deferredChromeBuilt = false

    private fun ensureDeferredChrome() {
        if (deferredChromeBuilt || isDestroyed) return
        deferredChromeBuilt = true
        suggestScrim = View(this).apply {
            visibility = View.GONE
            isSoundEffectsEnabled = false
            setOnClickListener { endUrlEdit() }
        }
        pageFrame.addView(suggestScrim, FrameLayout.LayoutParams(MATCH, MATCH))
        pageFrame.addView(
            buildSuggestBox(),
            FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )
        menuAnchor = View(this)
        pageFrame.addView(menuAnchor, FrameLayout.LayoutParams(1, 1))
    }

    private fun ensureSecondaryPages() {
        if (secondaryPagesBuilt || isDestroyed) return
        secondaryPagesBuilt = true
        rootFrame.addView(buildListPage(), FrameLayout.LayoutParams(MATCH, MATCH))
        downloadsPage = DownloadsPage(
            this,
            anchor = { pageFrame },
            onBookmarks = { showList(LIST_BOOKMARKS) },
            onHistory = { showList(LIST_HISTORY) },
            onRedownload = { redownload(it) },
            onOpenSource = { openDownloadSource(it) },
            onDownloadLink = { downloadFromLink(it) }
        )
        rootFrame.addView(downloadsPage.view, FrameLayout.LayoutParams(MATCH, MATCH))
        downloadsPage.setPageLoading(backgroundTaskScheduler.isForegroundLoading)
        backgroundTaskScheduler.onForegroundLoadingChanged = { downloadsPage.setPageLoading(it) }
    }

    private fun showDownloads() {
        ensureSecondaryPages()
        downloadsPage.show()
    }

    /** 下载页“重新下载”：用原账号新开标签打开下载网址。只触发下载、没有画出内容时，这个标签会自动关掉。 */
    private fun redownload(item: DownloadItem) {
        val url = item.url ?: return
        val envId = item.envId?.takeIf { envs.containsKey(it) }
        if (envId == null) {
            Toast.makeText(this, "原账号已不存在，请复制下载链接后手动打开", Toast.LENGTH_LONG).show()
            return
        }
        val openerId = current?.id
        hideDownloadsPage()
        openTab(envId, url)
        current?.openerId = openerId
        current?.downloadSource = item.pageUrl
    }

    /** 下载页“打开来源网页”：用原账号新开标签；原账号已删时不换账号打开。 */
    private fun openDownloadSource(item: DownloadItem) {
        val url = item.pageUrl ?: return
        val envId = item.envId?.takeIf { envs.containsKey(it) }
        if (envId == null) {
            Toast.makeText(this, "原账号已不存在，无法打开来源网页", Toast.LENGTH_LONG).show()
            return
        }
        hideDownloadsPage()
        openTab(envId, url)
    }

    private fun hideDownloadsPage() {
        if (::downloadsPage.isInitialized) downloadsPage.hide()
    }

    // ───────────────────────── 开始下载提示条 ─────────────────────────

    /** 下载的开始 / 完成 / 失败提示都用这一条（不用系统 Toast，系统 Toast 点不了）：点它打开下载页。 */
    private fun buildDownloadBar(): View {
        downloadBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = rounded(Color.WHITE, 12).apply { setStroke(dp(1), DIVIDER) }
            elevation = dp(6).toFloat()
            visibility = View.GONE
            isClickable = true
            setOnClickListener {
                hideDownloadBar()
                showDownloads()
            }
        }
        downloadBarText = TextView(this).apply {
            textSize = 14f
            setTextColor(INK)
            maxLines = 1
            maxWidth = dp(240)
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        downloadBar.addView(downloadBarText)
        downloadBar.addView(TextView(this).apply {
            text = "查看 ›"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(BLUE)
            setPadding(dp(12), 0, 0, 0)
        })
        return downloadBar
    }

    /**
     * 显示约 4 秒后消失：每次只排一个一次性任务，新提示会重新计时。text 是完整文案（开始 / 完成 / 失败）。
     * 位置：条的底边距屏幕底部 DOWNLOAD_BAR_BOTTOM_DP（系统 Toast 的位置）；根视图已经让开了系统栏，
     * 所以边距要减去根视图底部的 padding。同时提到最上层，切换页 / 书签历史页 / 下载页打开时也看得见。
     */
    private fun showDownloadBar(text: String) {
        downloadBar.removeCallbacks(hideDownloadBarTask)
        downloadBarText.text = text
        val lp = downloadBar.layoutParams as FrameLayout.LayoutParams
        val parentBottom = (downloadBar.parent as? View)?.paddingBottom ?: 0
        val margin = maxOf(dp(16), dp(DOWNLOAD_BAR_BOTTOM_DP) - parentBottom)
        if (lp.bottomMargin != margin) {
            lp.bottomMargin = margin
            downloadBar.layoutParams = lp
        }
        downloadBar.bringToFront()
        downloadBar.visibility = View.VISIBLE
        downloadBar.postDelayed(hideDownloadBarTask, DOWNLOAD_BAR_MS)
    }

    private fun hideDownloadBar() {
        downloadBar.removeCallbacks(hideDownloadBarTask)
        downloadBar.visibility = View.GONE
    }

    private fun buildTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setBackgroundColor(Color.WHITE)
        }
        topBar = bar
        // 左侧：当前标签的账号名 + 颜色，同时登录多个账号时一眼看出是哪个
        chip = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(120)
            minWidth = dp(40)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(12), 0)
            compoundDrawablePadding = dp(5)
            visibility = View.GONE
            // 点一下：用当前标签的账号新开一个标签
            setOnClickListener { current?.let { openTab(it.envId, startUrl()) } }
        }

        // 平板：后退 前进（手机上隐藏，手机用底栏）
        tabletBack = iconButton(Icon.Kind.BACK, "后退") { goBack() }
        tabletForward = iconButton(Icon.Kind.FORWARD, "前进") { goForward() }
        barIcons.add(tabletBack)
        barIcons.add(tabletForward)
        setNavEnabled(tabletBack, false)
        setNavEnabled(tabletForward, false)
        for (b in listOf(tabletBack, tabletForward)) {
            bar.addView(b, LinearLayout.LayoutParams(dp(36), dp(36)))
            b.visibility = View.GONE
            tabletOnly.add(b)
        }

        urlInput = EditText(this).apply {
            // 关掉键盘的单词联想：它的“正在组词”状态会和地址补全打架
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO
            hint = "搜索或输入网址"
            setTextColor(INK)
            setHintTextColor(MUTED)
            textSize = 14f
            setSingleLine(true)
            setSelectAllOnFocus(true)
            setPadding(dp(16), 0, dp(44), 0) // 右边留给星星；耗时的预留宽度在下面补上
            background = rounded(FIELD, 20)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    loadFromInput()
                    true
                } else false
            }
            // 手机：输入网址时收起底栏，让出空间；失去焦点后恢复。平板没有底栏。
            setOnFocusChangeListener { _, hasFocus ->
                bottomBar.visibility = if (hasFocus || tablet) View.GONE else View.VISIBLE
                typedText = ""
                inlineText = null
                urlEdited = false
                // 起始页没有可复制的网址，不弹“复制 / 编辑”，位置留给常用网站
                if (hasFocus && current?.url != null) showUrlActionsPopup() else hideUrlActionsPopup()
                if (hasFocus) {
                    if (current?.url == null) updateSuggestions()
                } else hideSuggestions()
                updateUrlPadding(hasFocus)
                showUrlEditControls(hasFocus)
                updatePageTime(current)
                updateTranslateBar()
            }
            // 联想：只在用户输入文字时，用内存里的书签和历史筛一遍；地址栏被程序改写时不会触发（没有焦点）
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    // 程序给地址框赋值（导航时）没有焦点：不用转字符串、不用算建议，只确保建议框收起
                    if (!urlInput.hasFocus()) {
                        hideSuggestions()
                        return
                    }
                    if (applyingInline || s == null) return
                    // 开始打字就收起“复制 / 编辑”浮条，免得挡住第一条结果
                    hideUrlActionsPopup()
                    urlEdited = true
                    val text = s.toString()
                    // 只在用户往后追加字符时补全；删除时不补，否则删不掉
                    val grew = text.length > typedText.length && text.startsWith(typedText, true)
                    typedText = text
                    inlineText = null
                    updateSuggestions(grew && BaseInputConnection.getComposingSpanStart(s) < 0 &&
                        urlInput.selectionStart == text.length)
                }
            })
        }
        // 地址框右端叠一个书签星星（手机和平板共用同一个地址框）
        starButton = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "书签"
            background = ripple(22)
            setOnClickListener { toggleBookmark() }
        }
        // 页面加载耗时：叠在地址框里、星星左边；不拦截触摸，点它等于点地址框
        pageTimeText = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, urlInput.textSize)
            setTextColor(Color.BLACK)
            maxLines = 1
            gravity = Gravity.END
            includeFontPadding = false
            visibility = View.INVISIBLE
        }
        pageTimeWidth = (maxOf(pageTimeText.paint.measureText("88.888秒"), pageTimeText.paint.measureText("网页加载中")) + 0.5f).toInt() + 1
        insecureText = TextView(this).apply {
            text = "不安全"
            textSize = 11f
            setTextColor(Color.rgb(200, 40, 40))
            maxLines = 1
            includeFontPadding = false
            visibility = View.GONE
        }
        insecureWidth = (insecureText.paint.measureText("不安全") + 0.5f).toInt() + 1
        updateUrlPadding(false)
        val urlBox = FrameLayout(this)
        urlBox.addView(urlInput, FrameLayout.LayoutParams(MATCH, MATCH))
        urlBox.addView(insecureText, FrameLayout.LayoutParams(insecureWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            marginStart = dp(42)
        })
        trackingShieldButton = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "网站跟踪防护"
            background = ripple(22)
            setOnClickListener { showCurrentTrackingPopup(this) }
        }
        urlBox.addView(trackingShieldButton, FrameLayout.LayoutParams(dp(40), dp(36), Gravity.START or Gravity.CENTER_VERTICAL))
        urlBox.addView(pageTimeText, FrameLayout.LayoutParams(pageTimeWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(44)
        })
        urlBox.addView(starButton, FrameLayout.LayoutParams(dp(40), dp(36), Gravity.END or Gravity.CENTER_VERTICAL))
        cancelEditButton = ImageView(this).apply {
            setImageDrawable(Icon(Icon.Kind.CLOSE, ICON, dp(18)))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "取消输入"
            background = ripple(22)
            visibility = View.GONE
            setOnClickListener { endUrlEdit() }
        }
        urlBox.addView(cancelEditButton, FrameLayout.LayoutParams(dp(40), dp(36), Gravity.END or Gravity.CENTER_VERTICAL))
        // “译”按钮：菜单里点了“翻译”才显示。点按翻译 / 显示原文，长按选语言或关闭
        translateButton = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
            visibility = View.GONE
            setOnClickListener { onTranslateButton() }
            setOnLongClickListener { showTranslateMenu(); true }
        }
        urlBox.addView(translateButton, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(40)
        })
        // 网页正在用摄像头 / 麦克风时才显示
        recordingText = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.rgb(200, 40, 40))
            maxLines = 1
            visibility = View.GONE
        }
        bar.addView(recordingText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(6)
            gravity = Gravity.CENTER_VERTICAL
        })
        bar.addView(urlBox, LinearLayout.LayoutParams(0, dp(36), 1f).apply { leftMargin = dp(8) })
        repoUploadButton = iconButton(Icon.Kind.UPLOAD, "上传到此仓库") { openRepoUploader() }
        repoUploadButton.visibility = View.GONE
        bar.addView(repoUploadButton, LinearLayout.LayoutParams(dp(36), dp(36)))
        // 平板：主页在地址栏和账号按钮之间（手机上隐藏）
        tabletHome = iconButton(Icon.Kind.HOME, "主页") { goHome() }
        barIcons.add(tabletHome)
        bar.addView(tabletHome, LinearLayout.LayoutParams(dp(36), dp(36)))
        tabletHome.visibility = View.GONE
        tabletOnly.add(tabletHome)
        bar.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))

        // 刷新按钮与扩展图标共用同一行；扩展徽标由 WebExtension 的 badgeText 实时提供。
        refreshButton = iconButton(Icon.Kind.REFRESH, "刷新") { current?.let { stopOrReload(it) } }
        barIcons.add(refreshButton)
        bar.addView(refreshButton, LinearLayout.LayoutParams(dp(36), dp(36)))
        refreshButton.visibility = View.GONE
        tabletOnly.add(refreshButton)

        // 诊断状态紧跟刷新按钮；不依赖设置页，浏览网页时也始终可见。
        diagnosticStatus = FrameLayout(this).apply {
            contentDescription = "诊断模式已开启，正在记录"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            visibility = View.GONE
        }
        val diagnosticIcon = ImageView(this).apply {
            setImageDrawable(Icon(Icon.Kind.DIAGNOSTIC, Color.rgb(34, 145, 92), dp(22)))
            scaleType = ImageView.ScaleType.CENTER
        }
        diagnosticStatus.addView(diagnosticIcon, FrameLayout.LayoutParams(MATCH, MATCH))
        diagnosticStatus.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(34, 170, 95))
                setStroke(dp(1), Color.WHITE)
            }
        }, FrameLayout.LayoutParams(dp(9), dp(9), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(5)
            rightMargin = dp(7)
        })
        bar.addView(diagnosticStatus, LinearLayout.LayoutParams(dp(34), dp(36)).apply {
            leftMargin = dp(1)
        })

        extensionActionBar = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
        }
        extensionActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), 0)
            clipChildren = false
            clipToPadding = false
        }
        extensionActionBar.addView(extensionActionRow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)
        ))
        bar.addView(extensionActionBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)
        ).apply { leftMargin = dp(2) })

        val count = tabCountButton()
        val menu = iconButton(Icon.Kind.MORE, "菜单") {}
        menu.setOnClickListener { showBrowserMenu(it) }
        barIcons.add(menu)
        for (v in listOf(count, menu)) {
            // 平板工具栏的按钮格子统一 36dp，之间不加边距
            bar.addView(v, LinearLayout.LayoutParams(dp(36), dp(36)))
            v.visibility = View.GONE
            tabletOnly.add(v)
        }
        return bar
    }

    /** 地址栏快捷功能面板：由 PopupWindow 悬浮在网页上方，不参与页面布局。 */
    private fun buildUrlActionsBar(): View {
        urlActionsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        fun action(label: String, onClick: () -> Unit): View =
            TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(INK)
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(12), 0)
                background = rowRipple()
                isClickable = true
                isFocusable = false
                minHeight = dp(40)
                setOnClickListener { onClick() }
            }
        urlActionsBar.addView(
            action("复制") {
                val value = current?.url ?: urlInput.text.toString()
                hideUrlActionsPopup()
                if (value.isNotBlank()) {
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("网页地址", value))
                    Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        urlActionsBar.addView(
            action("编辑") {
                hideUrlActionsPopup()
                urlInput.requestFocus()
                urlInput.setSelection(0, urlInput.text.length)
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(urlInput, InputMethodManager.SHOW_IMPLICIT)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return urlActionsBar
    }

    /** 展开在地址栏下方；PopupWindow 覆盖网页内容，不改变 GeckoView 的尺寸或位置。 */
    private fun showUrlActionsPopup() {
        if (urlActionsPopup?.isShowing == true || !::topBar.isInitialized) return
        val popup = PopupWindow(
            urlActionsBar,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        ).apply {
            setBackgroundDrawable(rounded(Color.WHITE, 10).apply { setStroke(dp(1), DIVIDER) })
            isOutsideTouchable = true
            elevation = dp(8).toFloat()
            setOnDismissListener { if (urlActionsPopup === this) urlActionsPopup = null }
        }
        urlActionsPopup = popup
        // 右边缘和地址栏右边缘对齐
        urlActionsBar.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        popup.showAsDropDown(urlInput, urlInput.width - urlActionsBar.measuredWidth, dp(4))
    }

    private fun hideUrlActionsPopup() {
        val popup = urlActionsPopup ?: return
        urlActionsPopup = null
        if (popup.isShowing) popup.dismiss()
    }

    private fun buildBottomBar(): View {
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        bottomBar.addView(View(this).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(
            MATCH, dp(1)
        ))
        backButton = iconButton(Icon.Kind.BACK, "后退") { goBack() }
        forwardButton = iconButton(Icon.Kind.FORWARD, "前进") { goForward() }
        setNavEnabled(backButton, false)
        setNavEnabled(forwardButton, false)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cell = { LinearLayout.LayoutParams(0, MATCH, 1f) }
        // 手机底栏固定顺序：后退、前进、菜单、起始页、刷新、标签页、新建标签。
        actions.addView(backButton, cell())
        actions.addView(forwardButton, cell())
        val moreButton = iconButton(Icon.Kind.MORE, "菜单") {}
        moreButton.setOnClickListener { showBrowserMenu(it) }
        actions.addView(moreButton, cell())
        val phoneHome = iconButton(Icon.Kind.HOME, "起始页") { goHome() }
        actions.addView(phoneHome, cell())
        phoneRefreshButton = iconButton(Icon.Kind.REFRESH, "刷新") { current?.let { stopOrReload(it) } }
        actions.addView(phoneRefreshButton, cell())
        actions.addView(tabCountButton(), cell())
        // 账号按钮（用当前账号新开标签）在手机上放这里；按内容定宽，改过名的账号不会被挤掉
        phoneChipCell = FrameLayout(this).apply { minimumWidth = dp(44) }
        actions.addView(phoneChipCell, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, MATCH))
        phoneAddTabButton = iconButton(Icon.Kind.ADD, "新建标签") { newTab(phoneAddTabButton) }
        actions.addView(phoneAddTabButton, cell())
        for (v in listOf(backButton, forwardButton, moreButton, phoneHome, phoneRefreshButton, phoneAddTabButton)) {
            barIcons.add(v as ImageView)
        }
        bottomBar.addView(actions, LinearLayout.LayoutParams(MATCH, dp(42)))
        return bottomBar
    }

    /** 标签数量按钮：只显示数字，点一下在按钮旁就地展开标签列表。手机底栏和平板工具栏各有一个。 */
    private fun tabCountButton(): View {
        val cell = FrameLayout(this).apply {
            contentDescription = "标签页"
            background = ripple(18)
        }
        cell.setOnClickListener { showTabMenu(cell) }
        val countText = TextView(this).apply {
            // 按钮格子是固定大小：文字按 dp 计，不随系统字体放大
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ICON)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        tabCountTexts.add(countText)
        cell.addView(countText, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        return cell
    }

    // ───────────────────────── 就地展开的标签列表 ─────────────────────────

    private class TabMenuRow(
        val card: View, val thumb: ImageView, val account: TextView,
        val label: TextView, val url: TextView, val close: View
    ) {
        var tab: Tab? = null
    }

    /** 按钮旁展开：有几个标签就几张卡片，手机最多同时露出 [TAB_MENU_MAX_PHONE] 张、平板 [TAB_MENU_MAX_TABLET] 张（屏幕放不下就更少），其余上下滑动，两端红色计数。 */
    private fun showTabMenu(anchor: View) {
        if (tabMenuPopup?.isShowing == true) return
        endUrlEdit()
        if (tabs.isEmpty()) {
            newTab(anchor)
            return
        }
        tabMenuItems.clear()
        tabMenuItems.addAll(tabs)
        tabMenuAnchor = anchor

        val list = ListView(this).apply {
            divider = null
            dividerHeight = 0
            overScrollMode = View.OVER_SCROLL_NEVER
            adapter = tabMenuAdapter
        }
        val top = tabMenuCountView(-1)
        val bottom = tabMenuCountView(1)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 14).apply { setStroke(dp(1), DIVIDER) }
            setPadding(dp(4), dp(TAB_MENU_PAD), dp(4), dp(TAB_MENU_PAD))
        }
        box.addView(top, LinearLayout.LayoutParams(MATCH, dp(TAB_MENU_COUNT_H)))
        box.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))
        box.addView(bottom, LinearLayout.LayoutParams(MATCH, dp(TAB_MENU_COUNT_H)))
        tabMenuList = list
        tabMenuTop = top
        tabMenuBottom = bottom

        val popup = PopupWindow(this).apply {
            contentView = box
            width = minOf(dp(TAB_MENU_W), resources.displayMetrics.widthPixels - dp(24))
            isFocusable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = dp(12).toFloat()
        }
        // 按钮上方或下方实际能用的高度，展开时读一次
        tabMenuMaxHeight = popup.getMaxAvailableHeight(anchor)
        popup.height = tabMenuHeight()

        val overflow = tabMenuItems.size > tabMenuVisible
        top.visibility = if (overflow) View.INVISIBLE else View.GONE
        bottom.visibility = if (overflow) View.INVISIBLE else View.GONE
        // 只在列表滚动 / 重新布局时算两端的数字
        list.setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: android.widget.AbsListView?, scrollState: Int) {}
            override fun onScroll(view: android.widget.AbsListView?, first: Int, visible: Int, total: Int) {
                updateTabMenuCounts()
            }
        })

        popup.setOnDismissListener { if (tabMenuPopup === popup) clearTabMenu() }
        tabMenuPopup = popup
        // 超过可见行数时，打开时让当前标签露出来
        val index = tabMenuItems.indexOfFirst { it === current }
        if (index >= tabMenuVisible) list.setSelection(index - tabMenuVisible + 1)
        // 只给当前标签截一张图（展开时一次）；其他标签用它们上次被截的图
        captureThumb(current)
        popup.showAsDropDown(anchor, 0, 0, Gravity.END)
    }

    /** 同时算出能完整露出几张卡片（[tabMenuVisible]）。 */
    private fun tabMenuHeight(): Int {
        val row = dp(TAB_MENU_ROW_H)
        val pad = dp(TAB_MENU_PAD) * 2
        val max = if (tablet) TAB_MENU_MAX_TABLET else TAB_MENU_MAX_PHONE
        val wanted = minOf(tabMenuItems.size, max)
        val fitsAll = tabMenuItems.size <= max && row * wanted + pad <= tabMenuMaxHeight
        val counts = if (fitsAll) 0 else dp(TAB_MENU_COUNT_H) * 2
        tabMenuVisible = if (fitsAll) wanted
            else ((tabMenuMaxHeight - pad - counts) / row).coerceIn(1, wanted)
        return row * tabMenuVisible + counts + pad
    }

    private fun tabMenuCountView(direction: Int) = TextView(this).apply {
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(STRIP_COUNT)
        gravity = Gravity.CENTER
        maxLines = 1
        includeFontPadding = false
        background = rowRipple()
        setOnClickListener { tabMenuList?.let { it.smoothScrollBy(direction * it.height, 200) } }
    }

    /** 和标签条同一规则：中心点在可见区域外算藏起来。只看首尾两行。 */
    private fun updateTabMenuCounts() {
        val list = tabMenuList ?: return
        val top = tabMenuTop ?: return
        val bottom = tabMenuBottom ?: return
        val total = tabMenuItems.size
        if (total <= tabMenuVisible) return
        val firstView = list.getChildAt(0) ?: return
        val lastView = list.getChildAt(list.childCount - 1) ?: return
        var above = list.firstVisiblePosition
        if ((firstView.top + firstView.bottom) / 2 < 0) above++
        var below = total - 1 - list.lastVisiblePosition
        if ((lastView.top + lastView.bottom) / 2 > list.height) below++
        setTabMenuCount(top, above, "▲ $above", "上面还有 $above 个标签")
        setTabMenuCount(bottom, below, "▼ $below", "下面还有 $below 个标签")
    }

    private fun setTabMenuCount(view: TextView, count: Int, label: String, description: String) {
        val visibility = if (count == 0) View.INVISIBLE else View.VISIBLE
        if (view.visibility != visibility) view.visibility = visibility
        if (count > 0 && view.text.toString() != label) {
            view.text = label
            view.contentDescription = description
        }
    }

    private val tabMenuAdapter = object : BaseAdapter() {
        override fun getCount(): Int = tabMenuItems.size
        override fun getItem(position: Int): Any = tabMenuItems[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: newTabMenuRow()
            bindTabMenuRow(view, tabMenuItems[position])
            return view
        }
    }

    private fun newTabMenuRow(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(4), 0)
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(8).toFloat())
                }
            }
            clipToOutline = true
        }
        card.addView(thumb, LinearLayout.LayoutParams(dp(56), dp(76)).apply { rightMargin = dp(12) })
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val account = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            compoundDrawablePadding = dp(6)
            gravity = Gravity.CENTER_VERTICAL
        }
        val label = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }
        val url = TextView(this).apply {
            textSize = 12f
            setTextColor(MUTED)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        info.addView(account)
        info.addView(label)
        info.addView(url)
        card.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = iconButton(Icon.Kind.CLOSE, "关闭标签") {}
        // 不抢焦点，整张卡片才能响应点按和长按
        close.isFocusable = false
        card.addView(close, LinearLayout.LayoutParams(dp(44), dp(44)))
        // 外层只留卡片之间的空隙
        val row = FrameLayout(this).apply {
            setPadding(0, dp(2), 0, dp(2))
            layoutParams = android.widget.AbsListView.LayoutParams(MATCH, dp(TAB_MENU_ROW_H))
            addView(card, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        row.tag = TabMenuRow(card, thumb, account, label, url, close)
        return row
    }

    private fun bindTabMenuRow(view: View, tab: Tab) {
        val row = view.tag as TabMenuRow
        row.tab = tab
        val env = envs[tab.envId]
        val color = env?.color ?: BLUE
        val url = tab.url
        row.card.background = rounded(Ui.tint(color, 0.10f), 12).apply {
            if (tab === this@BrowserActivity.current) setStroke(dp(2), color) else setStroke(dp(1), Ui.tint(color, 0.35f))
        }
        row.thumb.background = rounded(Ui.tint(color, 0.18f), 8)
        // 停在起始页（url 为空）不显示离开前网页的旧截图；后退回到网页后照常显示
        val cached = if (url != null) tab.thumb else null
        if (cached != null) {
            row.thumb.setImageBitmap(cached)
        } else {
            row.thumb.setImageDrawable(null)
            if (url != null) loadThumb(tab)
        }
        row.account.text = (env?.name ?: "") + tabStateSuffix(tab)
        row.account.setTextColor(color)
        row.account.setCompoundDrawablesWithIntrinsicBounds(Ui.dot(this, color, 8), null, null, null)
        row.label.text = (if (tab.pinned) "🔒 " else "") + (tab.title ?: if (url != null) hostOf(url) else "新标签页")
        row.url.text = url ?: ""
        row.url.visibility = if (url != null) View.VISIBLE else View.GONE
        row.close.visibility = if (tab.pinned) View.INVISIBLE else View.VISIBLE
        row.close.setOnClickListener { closeTabFromStrip(tab) }
        row.card.setOnClickListener {
            hideTabMenu()
            if (tab !== current) selectTab(tab, captureLeaving = false)
        }
        row.card.setOnLongClickListener {
            tab.pinned = !tab.pinned
            updateStripLock(tab)
            updateTabMenuRow(tab)
            Toast.makeText(this, if (tab.pinned) "标签已锁定" else "已解除标签锁定", Toast.LENGTH_SHORT).show()
            true
        }
    }

    /** 展开着时只重绑屏幕上的这一行；没展开什么都不做。 */
    private fun updateTabMenuRow(tab: Tab) {
        val list = tabMenuList ?: return
        val index = list.firstVisiblePosition
        for (i in 0 until list.childCount) {
            if (tabMenuItems.getOrNull(index + i) === tab) {
                bindTabMenuRow(list.getChildAt(i), tab)
                return
            }
        }
    }

    /** 标签被关掉：从展开着的列表里去掉，高度跟着收缩。 */
    private fun removeTabMenuRow(tab: Tab) {
        val popup = tabMenuPopup ?: return
        if (!tabMenuItems.remove(tab)) return
        if (tabMenuItems.isEmpty()) {
            hideTabMenu()
            return
        }
        val height = tabMenuHeight()
        if (tabMenuItems.size <= tabMenuVisible) {
            tabMenuTop?.visibility = View.GONE
            tabMenuBottom?.visibility = View.GONE
        }
        tabMenuAdapter.notifyDataSetChanged()
        val anchor = tabMenuAnchor ?: return
        popup.update(anchor, popup.width, height)
    }

    private fun hideTabMenu() {
        val popup = tabMenuPopup ?: return
        clearTabMenu()
        popup.dismiss()
    }

    private fun clearTabMenu() {
        tabMenuPopup = null
        tabMenuAnchor = null
        tabMenuList = null
        tabMenuTop = null
        tabMenuBottom = null
        tabMenuItems.clear()
    }

    private fun buildSwitcher(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
            visibility = View.GONE
            isClickable = true // 吞掉触摸，免得点穿到下面的网页
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(
            iconButton(Icon.Kind.BACK, "返回") { closeSwitcher() },
            LinearLayout.LayoutParams(dp(48), dp(48))
        )
        switcherTitle = TextView(this).apply {
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            setPadding(dp(8), 0, 0, 0)
        }
        header.addView(switcherTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        switcherAddTabButton = iconButton(Icon.Kind.ADD, "新建标签") { newTab(switcherAddTabButton) }
        header.addView(switcherAddTabButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        box.addView(header, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(View(this).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(MATCH, dp(1)))

        // ListView：只建看得见的卡片
        switcherList = ListView(this).apply {
            setPadding(dp(12), dp(12), dp(12), dp(16))
            clipToPadding = false
            selector = ColorDrawable(Color.TRANSPARENT)
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(10)
        }
        switcherEmpty = emptyHint()
        switcherEmpty.visibility = View.GONE
        val body = FrameLayout(this)
        body.addView(switcherList, FrameLayout.LayoutParams(MATCH, MATCH))
        body.addView(switcherEmpty, FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        box.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return box
    }

    private fun buildStartPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), dp(56))
        }
        startPageContent = page
        // 点起始页空白处退出地址栏输入（没在输入时 endUrlEdit 什么都不做）
        page.isSoundEffectsEnabled = false
        page.setOnClickListener { endUrlEdit() }
        startTitle = TextView(this).apply {
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            // 账号名前面放浏览器图标；宽度随内容，整行居中
            val logo = packageManager.getApplicationIcon(applicationInfo)
            logo.setBounds(0, 0, dp(30), dp(30))
            setCompoundDrawables(logo, null, null, null)
            compoundDrawablePadding = dp(10)
        }
        page.addView(startTitle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL })
        startSubtitle = TextView(this).apply {
            text = "独立账号 · 登录状态单独保存"
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        paintStartText(startSubtitle)
        paintStartShadow(startTitle)
        page.addView(startSubtitle)

        // 看起来是搜索框，点一下把焦点交给顶部地址栏，避免页面里出现第二个输入框
        val search = TextView(this).apply {
            text = "搜索或输入网址"
            textSize = 15f
            setTextColor(MUTED)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
            compoundDrawablePadding = dp(10)
            setCompoundDrawablesWithIntrinsicBounds(
                Icon(Icon.Kind.SEARCH, MUTED, dp(20)), null, null, null
            )
            background = rounded(Color.WHITE, 26).apply { setStroke(dp(1), DIVIDER) }
            setOnClickListener { focusUrl() }
        }
        startSearchView = search
        page.addView(search, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(32) })

        // 快捷方式网格延迟到起始页首次显示时创建，普通网页启动不分配网格和卡片。

        // 快捷方式多、屏幕矮（横屏）时可以滚动；手机上搜索框位置固定，平板整块居中
        return StartPageScroll(this, page, search) { tablet }.apply {
            setBackgroundColor(START_PAGE_COLOR)
            isFillViewport = true
            visibility = View.GONE
            addView(page, ViewGroup.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /** 所有标签都关掉之后显示的页面。 */
    private fun buildEmptyPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(245, 247, 250))
            setPadding(dp(24), 0, dp(24), dp(56))
            visibility = View.GONE
        }
        page.addView(TextView(this).apply {
            text = "没有打开的标签"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            gravity = Gravity.CENTER
        })
        page.addView(TextView(this).apply {
            text = "新建标签"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(BLUE, 22)
            setOnClickListener { newTab() }
        }, LinearLayout.LayoutParams(dp(160), dp(44)).apply { topMargin = dp(24) })
        return page
    }

    // ───────────────────────── 平板布局：标签条 ─────────────────────────

    private fun buildTabStrip(): View {
        tabStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setBackgroundColor(STRIP)
            visibility = View.GONE
        }
        tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(tabsRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, MATCH))
        }
        // “＋”跟在最后一个标签后面，和标签一起滚动
        addTabButton = iconButton(Icon.Kind.ADD, "新建标签") { newTab(addTabButton) }
        barIcons.add(addTabButton as ImageView)
        tabsRow.addView(
            addTabButton,
            LinearLayout.LayoutParams(dp(40), dp(STRIP_H - 4)).apply { leftMargin = dp(2) }
        )
        stripLeftCount = stripCountView(-1)
        stripRightCount = stripCountView(1)
        tabStrip.addView(stripLeftCount, LinearLayout.LayoutParams(dp(STRIP_COUNT_W), dp(STRIP_H - 4)))
        tabStrip.addView(tabsScroll, LinearLayout.LayoutParams(0, MATCH, 1f))
        tabStrip.addView(stripRightCount, LinearLayout.LayoutParams(dp(STRIP_COUNT_W), dp(STRIP_H - 4)))
        // 只在滑动、标签增删（内容宽度变化）和可见宽度变化时重新算
        tabsScroll.setOnScrollChangeListener { _, _, _, _, _ -> updateStripCounts() }
        tabsScroll.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
            if (r - l != oldR - oldL) postStripCounts()
        }
        tabsRow.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
            if (r - l != oldR - oldL) postStripCounts()
        }
        return tabStrip
    }

    /** 标签条一端的红色计数；点一下往那一侧滚一屏。direction：-1 左，1 右。 */
    private fun stripCountView(direction: Int) = TextView(this).apply {
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(STRIP_COUNT)
        gravity = Gravity.CENTER
        maxLines = 1
        visibility = View.GONE
        background = rowRipple()
        setOnClickListener { tabsScroll.smoothScrollBy(direction * tabsScroll.width, 0) }
    }

    /** 布局过程中不能改可见性，等这次布局结束后算一次；同一轮只排一次。 */
    private fun postStripCounts() {
        if (stripCountPosted) return
        stripCountPosted = true
        tabStrip.post {
            stripCountPosted = false
            updateStripCounts()
        }
    }

    /**
     * 标签等宽，按滚动位置直接算出两边各藏了几个（中心点在可见区域外算藏起来），不遍历标签。
     * 放得下时两个位置都不占；放不下时两个位置都保留，某一侧为 0 只是不显示，避免滑动时标签跳动。
     */
    private fun updateStripCounts() {
        val count = tabsRow.childCount - 1 // 最后一个是“＋”
        val overflow = count > 0 && tabsRow.width > tabStrip.width
        var left = 0
        var right = 0
        if (overflow) {
            val step = dp(TAB_W) + dp(2)
            val firstCenter = dp(2) + dp(TAB_W) / 2
            val start = tabsScroll.scrollX
            val end = start + tabsScroll.width
            left = ((start - firstCenter + step - 1) / step).coerceIn(0, count)
            val shownToEnd = if (end < firstCenter) 0 else (end - firstCenter) / step + 1
            right = count - shownToEnd.coerceIn(0, count)
        }
        val appeared = overflow && stripLeftCount.visibility == View.GONE
        setStripCount(stripLeftCount, overflow, left, "<$left", "左边还有 $left 个标签")
        setStripCount(stripRightCount, overflow, right, "$right>", "右边还有 $right 个标签")
        // 两个位置刚出现时可见区域变窄，让当前标签仍然完整露出
        if (appeared) current?.let { scrollStripTo(it) }
    }

    private fun setStripCount(view: TextView, overflow: Boolean, count: Int, label: String, description: String) {
        val visibility = when {
            !overflow -> View.GONE
            count == 0 -> View.INVISIBLE
            else -> View.VISIBLE
        }
        if (view.visibility != visibility) view.visibility = visibility
        if (count > 0 && view.text.toString() != label) {
            view.text = label
            view.contentDescription = description
        }
    }

    /** 账号名控件当前按哪种布局摆放；null = 还没摆过。 */
    private var chipPlacedWide: Boolean? = null

    /** 按屏幕宽度切换手机 / 平板布局。只改显示状态；标签条的视图第一次变宽时才创建。 */
    @Suppress("DEPRECATION")
    private fun applyLayoutMode() {
        val wide = resources.configuration.screenWidthDp >= TABLET_DP
        val moveChip = chipPlacedWide != wide
        chipPlacedWide = wide
        tablet = wide
        val vis = if (wide) View.VISIBLE else View.GONE
        // 平板把账号标识放到主页按钮之后、刷新按钮之前；手机放在底栏标签数右边。
        if (moveChip) {
            (chip.parent as? ViewGroup)?.removeView(chip)
            if (wide) {
                val chipIndex = topBar.indexOfChild(refreshButton).coerceAtLeast(0)
                topBar.addView(chip, chipIndex, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
            } else {
                phoneChipCell.addView(chip, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36), Gravity.CENTER
                ))
            }
        }
        // 扩展图标区：平板不留额外间距，手机保持 2dp
        val extensionGap = if (wide) 0 else dp(2)
        (extensionActionBar.layoutParams as LinearLayout.LayoutParams).leftMargin = extensionGap
        extensionActionRow.setPadding(extensionGap, 0, extensionGap, 0)
        extensionActionBar.requestLayout()
        tabStrip.visibility = vis
        for (v in tabletOnly) v.visibility = vis
        // 各栏和窗口底色；起始页有背景图时保持透明
        applyBarBackgrounds()
        bottomBar.visibility = if (wide || urlInput.hasFocus()) View.GONE else View.VISIBLE
        if (::startSearchView.isInitialized) setViewWidth(startSearchView, if (wide) dp(520) else MATCH)
        if (::shortcutGrid.isInitialized) setViewWidth(shortcutGrid, if (wide) dp(520) else MATCH)
        if (wide) ensureStrip()
        // 手机 / 平板对“译”按钮旁的耗时处理不同，换布局时重新排一次
        syncTranslateSlot()
        // 退出网页全屏靠这里恢复顶栏；仍在全屏时下面会再隐藏
        topBar.visibility = View.VISIBLE
        if (webFullScreen) {
            topBar.visibility = View.GONE
            tabStrip.visibility = View.GONE
            bottomBar.visibility = View.GONE
        }
    }

    // ───────────────────────── 起始页背景图 ─────────────────────────

    /** 解码好的背景图和它对应的 [StartBackground.key]。 */
    private var startBgBitmap: android.graphics.Bitmap? = null
    private var startBgKey = ""
    private var startBgDecoding = false
    /** 实际铺的图（按 [startBgBlur] 百分比模糊过；0 就是原图）和这张图是否偏暗。 */
    private var startBgShown: android.graphics.Bitmap? = null
    private var startBgBlur = 0
    private var startBgDark = false

    /** 界面现在铺着的图；null = 原来的纯色。 */
    private var startBgApplied: android.graphics.Bitmap? = null

    /**
     * 起始页显示 / 隐藏、回到前台时调用。网页上只做一次判断就返回；
     * 起始页上图和状态没变时不重设任何背景。
     */
    private fun syncStartBackground() {
        var wanted: android.graphics.Bitmap? = null
        val showing = startPageShowing()
        syncBackgroundButton(showing)
        if (showing) {
            val mode = StartBackground.mode(this)
            if (mode == StartBackground.OFF) {
                startBgBitmap = null
                startBgShown = null
                startBgKey = ""
            } else {
                if (mode == StartBackground.BING && StartBackground.claimDailyFetch(this)) fetchDailyBackground()
                decodeStartBackground(mode)
                wanted = startBgShown
            }
        }
        val changed = wanted !== startBgApplied
        startBgApplied = wanted
        // 只在起始页上换文字样式，进出网页不来回改
        if (showing) syncStartTextStyle()
        if (!changed) return
        applyBarBackgrounds()
    }

    /** 有背景图时按图片明暗选白字或黑字；样式没变就什么都不做。 */
    private fun syncStartTextStyle() {
        val style = when {
            startBgApplied == null -> START_TEXT_PLAIN
            startBgDark -> START_TEXT_WHITE
            else -> START_TEXT_BLACK
        }
        if (style == startTextStyle || !::startSubtitle.isInitialized) return
        startTextStyle = style
        paintStartShadow(startTitle)
        paintStartText(startSubtitle)
        if (!::shortcutGrid.isInitialized) return
        // 每格固定是“图标、名称”两个子控件
        for (i in 0 until shortcutGrid.childCount) {
            val item = shortcutGrid.getChildAt(i) as? ViewGroup ?: continue
            (item.getChildAt(1) as? TextView)?.let { paintStartText(it) }
        }
    }

    private fun paintStartText(view: TextView) {
        view.setTextColor(if (startTextStyle == START_TEXT_WHITE) Color.WHITE else Color.BLACK)
        paintStartShadow(view)
    }

    /** 账号名保留账号颜色，只加阴影。 */
    private fun paintStartShadow(view: TextView) {
        when (startTextStyle) {
            START_TEXT_WHITE -> view.setShadowLayer(dp(2).toFloat(), 0f, 0f, Color.argb(180, 0, 0, 0))
            START_TEXT_BLACK -> view.setShadowLayer(dp(2).toFloat(), 0f, 0f, Color.argb(210, 255, 255, 255))
            else -> view.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        }
    }

    /** 起始页右上角的背景按钮和它点开的小卡片。 */
    private var backgroundButton: View? = null
    private var backgroundPopup: PopupWindow? = null

    /** 按钮第一次显示起始页时才创建，之后只跟着起始页显示 / 隐藏。 */
    private fun syncBackgroundButton(show: Boolean) {
        if (!show) {
            backgroundButton?.visibility = View.GONE
            backgroundPopup?.dismiss()
            return
        }
        val button = backgroundButton ?: ImageView(this).apply {
            setImageDrawable(Icon(Icon.Kind.SLIDERS, INK, dp(22)))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "背景设置"
            background = rounded(Color.argb(200, 255, 255, 255), 20)
            setOnClickListener { showBackgroundPopup(it) }
            pageFrame.addView(this, pageFrame.indexOfChild(startPage) + 1,
                FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(10)
                    marginEnd = dp(10)
                })
            backgroundButton = this
        }
        button.visibility = View.VISIBLE
    }

    /** 只有背景相关的项：背景开关、固定背景图、模糊程度和“编辑背景”。 */
    private fun showBackgroundPopup(anchor: View) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(14))
            background = rounded(Color.WHITE, 16)
        }
        val pin = android.widget.Switch(this).apply {
            text = "固定背景图"
            textSize = 16f
            setTextColor(INK)
            isChecked = StartBackground.pinned(context)
            setOnCheckedChangeListener { _, checked ->
                StartBackground.setPinned(this@BrowserActivity, checked)
                // 关掉固定后，当天还没取过图就在这里取一次
                if (!checked) syncStartBackground()
            }
        }
        val blurValue = TextView(this).apply {
            textSize = 15f
            setTextColor(INK)
            gravity = Gravity.CENTER
        }
        fun stepButton(label: String, description: String) = TextView(this).apply {
            text = label
            textSize = 20f
            setTextColor(INK)
            gravity = Gravity.CENTER
            contentDescription = description
            background = rounded(START_PAGE_COLOR, 10).apply { setStroke(dp(1), DIVIDER) }
        }
        val less = stepButton("−", "减小模糊程度")
        val more = stepButton("+", "增加模糊程度")
        val blurRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = "模糊"
                textSize = 16f
                setTextColor(INK)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(less, LinearLayout.LayoutParams(dp(44), dp(38)))
            addView(blurValue, LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(more, LinearLayout.LayoutParams(dp(44), dp(38)))
        }
        val slider = android.widget.SeekBar(this).apply {
            max = StartBackground.BLUR_MAX
            contentDescription = "模糊程度"
        }
        // 背景关着时固定和模糊两项置灰；弹窗高度不变
        fun refreshRows() {
            val on = StartBackground.mode(this) != StartBackground.OFF
            val percent = StartBackground.blurPercent(this)
            blurValue.text = "$percent%"
            slider.progress = percent
            slider.isEnabled = on
            slider.alpha = if (on) 1f else 0.35f
            pin.isEnabled = on
            less.isEnabled = on && percent > 0
            more.isEnabled = on && percent < StartBackground.BLUR_MAX
            less.alpha = if (less.isEnabled) 1f else 0.35f
            more.alpha = if (more.isEnabled) 1f else 0.35f
        }
        fun setBlur(percent: Int) {
            StartBackground.setBlurPercent(this, percent)
            refreshRows()
            // 在后台生成新的模糊图，好了再换上
            syncStartBackground()
        }
        less.setOnClickListener { setBlur(StartBackground.blurPercent(this) - 1) }
        more.setOnClickListener { setBlur(StartBackground.blurPercent(this) + 1) }
        // 拖动中只改数字，松手才保存并处理一次图
        slider.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            private var dragging = false

            override fun onProgressChanged(bar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (dragging) blurValue.text = "$progress%" else setBlur(progress)
            }

            override fun onStartTrackingTouch(bar: android.widget.SeekBar) {
                dragging = true
            }

            override fun onStopTrackingTouch(bar: android.widget.SeekBar) {
                dragging = false
                setBlur(bar.progress)
            }
        })
        @Suppress("UseSwitchCompatOrMaterialCode")
        val toggle = android.widget.Switch(this).apply {
            text = "背景"
            textSize = 16f
            setTextColor(INK)
            isChecked = StartBackground.mode(context) != StartBackground.OFF
            setOnCheckedChangeListener { _, checked ->
                StartBackground.setEnabled(this@BrowserActivity, checked)
                syncStartBackground()
                refreshRows()
            }
        }
        box.addView(toggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        box.addView(pin, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        box.addView(blurRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        box.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)))
        refreshRows()
        box.addView(TextView(this).apply {
            text = "编辑背景"
            textSize = 15f
            setTextColor(INK)
            gravity = Gravity.CENTER
            background = rounded(START_PAGE_COLOR, 10).apply { setStroke(dp(1), DIVIDER) }
            setOnClickListener {
                backgroundPopup?.dismiss()
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(this@BrowserActivity, WallpaperActivity::class.java), REQ_WALLPAPER)
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(6) })
        val width = minOf(dp(260), resources.displayMetrics.widthPixels - dp(20))
        val popup = PopupWindow(box, width, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        popup.setBackgroundDrawable(rounded(Color.WHITE, 16))
        popup.elevation = dp(8).toFloat()
        popup.setOnDismissListener { backgroundPopup = null }
        backgroundPopup = popup
        popup.showAsDropDown(anchor, anchor.width - width, dp(6))
    }

    /** 当天第一次显示起始页：取一次必应图片，失败什么都不做，继续用旧图。 */
    private fun fetchDailyBackground() {
        val app = applicationContext
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val ok = runCatching { StartBackground.fetchDaily(app) }.isSuccess
            if (ok) runOnUiThread { if (!isDestroyed) syncStartBackground() }
        }.start()
    }

    /**
     * 图或模糊百分比变了才在后台处理一次；只改百分比时用内存里的原图，不重新读文件。
     * 处理期间又改了百分比，完成后由 [syncStartBackground] 再进来补做最新的一档。
     */
    private fun decodeStartBackground(mode: Int) {
        val key = StartBackground.key(this)
        val percent = StartBackground.blurPercent(this)
        val sameImage = key == startBgKey
        // 同一张图读不出来时不反复读
        if (startBgDecoding || (sameImage && (startBgBitmap == null || startBgBlur == percent))) return
        startBgDecoding = true
        val file = StartBackground.file(this, mode)
        val loaded = if (sameImage) startBgBitmap else null
        val knownDark = startBgDark
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val bitmap = loaded ?: runCatching { android.graphics.BitmapFactory.decodeFile(file.path) }.getOrNull()
            val shown = bitmap?.let { runCatching { StartBackground.blurred(it, percent) }.getOrDefault(it) }
            // 明暗只跟图有关，同一张图不重算
            val dark = if (loaded != null) knownDark
            else shown != null && runCatching { StartBackground.isDark(shown) }.getOrDefault(false)
            runOnUiThread {
                startBgDecoding = false
                if (isDestroyed) return@runOnUiThread
                startBgKey = key
                startBgBitmap = bitmap
                startBgShown = shown
                startBgBlur = percent
                startBgDark = dark
                syncStartBackground()
            }
        }.start()
    }

    /** 标签条、地址栏、底栏、窗口底和起始页的背景：有背景图时各栏透明，否则恢复原来的颜色。 */
    @Suppress("DEPRECATION")
    private fun applyBarBackgrounds() {
        val bitmap = startBgApplied
        val edge = if (tablet) STRIP else Color.WHITE
        if (bitmap != null) {
            val decor = window.decorView
            rootFrame.background = null
            window.setBackgroundDrawable(WindowImageDrawable(bitmap, decor, decor))
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            tabStrip.setBackgroundColor(Color.TRANSPARENT)
            topBar.setBackgroundColor(Color.TRANSPARENT)
            bottomBar.setBackgroundColor(Color.TRANSPARENT)
            startPage.background = WindowImageDrawable(bitmap, startPage, decor)
        } else {
            rootFrame.setBackgroundColor(edge)
            window.setBackgroundDrawable(ColorDrawable(edge))
            window.statusBarColor = edge
            window.navigationBarColor = edge
            tabStrip.setBackgroundColor(STRIP)
            topBar.setBackgroundColor(if (tablet) TOOLBAR else Color.WHITE)
            bottomBar.setBackgroundColor(Color.WHITE)
            if (::startPage.isInitialized) startPage.setBackgroundColor(START_PAGE_COLOR)
        }
        syncBarContrast()
    }

    /**
     * 压在壁纸上的图标、状态栏图标和标签条底色。只在壁纸出现 / 消失、换成明暗不同的图时改，
     * 其他时候比较一下就返回。
     */
    private fun syncBarContrast() {
        val onImage = startBgApplied != null
        val color: Int? = when {
            !onImage -> null
            startBgDark -> Color.WHITE
            else -> Color.BLACK
        }
        if (color != barIconColor) {
            barIconColor = color
            // 着色记在 ImageView 上：之后换图标（刷新 / 停止）沿用；置空即恢复原色
            for (v in barIcons) if (color == null) v.clearColorFilter() else v.setColorFilter(color)
            for (t in tabCountTexts) t.setTextColor(color ?: ICON)
            setStatusBarDarkIcons(color != Color.WHITE)
        }
        if (onImage != stripOnImage) {
            stripOnImage = onImage
            for (t in tabs) styleStripTab(t)
            for (v in listOf(stripLeftCount, stripRightCount)) v.background = stripCountBackground()
        }
    }

    /** 只改状态栏图标深浅，导航栏不动。 */
    @Suppress("DEPRECATION")
    private fun setStatusBarDarkIcons(dark: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) mask else 0, mask)
        } else {
            val decor = window.decorView
            decor.systemUiVisibility = if (dark) {
                decor.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            } else {
                decor.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            }
        }
    }

    /** 标签条两端计数的底：铺着壁纸时加一块半透明白底。 */
    private fun stripCountBackground(): Drawable =
        if (!stripOnImage) rowRipple()
        else RippleDrawable(
            ColorStateList.valueOf(Color.argb(30, 0, 0, 0)),
            rounded(STRIP_TAB_OFF_IMAGE, 8), rounded(Color.WHITE, 8)
        )

    /** GeckoView 的网页全屏回调；工具栏隐藏 / 恢复沿用当前手机或平板布局。 */
    private fun setWebFullScreen(session: GeckoSession, fullScreen: Boolean) {
        if (fullScreen) {
            if (session !== current?.session) return
            if (webFullScreen && fullScreenSession === session) return
            webFullScreen = true
            fullScreenSession = session
            if (::findBar.isInitialized && findBar.visibility == View.VISIBLE) closeFind()
            if (::selectionBar.isInitialized) selectionBar.hide()
            if (::topBar.isInitialized) {
                topBar.visibility = View.GONE
                tabStrip.visibility = View.GONE
                bottomBar.visibility = View.GONE
            }
            setSystemBarsHidden(true)
        } else {
            if (fullScreenSession !== session) return
            webFullScreen = false
            fullScreenSession = null
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            setSystemBarsHidden(false)
            if (::topBar.isInitialized) {
                applyLayoutMode()
                updateTranslateBar()
            }
        }
    }

    private fun exitWebFullScreen() {
        val session = fullScreenSession ?: return
        session.exitFullScreen()
        setWebFullScreen(session, false)
    }

    @Suppress("DEPRECATION")
    private fun setSystemBarsHidden(hidden: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController
            if (controller != null) {
                if (hidden) {
                    if (savedSystemBarsBehavior == null) savedSystemBarsBehavior = controller.systemBarsBehavior
                    controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsets.Type.systemBars())
                } else {
                    controller.show(WindowInsets.Type.systemBars())
                    savedSystemBarsBehavior?.let { controller.systemBarsBehavior = it }
                    savedSystemBarsBehavior = null
                }
            }
        } else {
            val decor = window.decorView
            val flags = View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (hidden) {
                if (savedSystemUiVisibility == null) savedSystemUiVisibility = decor.systemUiVisibility
                decor.systemUiVisibility = decor.systemUiVisibility or flags
            } else {
                savedSystemUiVisibility?.let { decor.systemUiVisibility = it }
                savedSystemUiVisibility = null
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && webFullScreen) setSystemBarsHidden(true)
    }

    private fun setViewWidth(v: View, width: Int) {
        val lp = v.layoutParams
        if (lp.width != width) {
            lp.width = width
            v.layoutParams = lp
        }
    }

    private fun ensureStrip() {
        if (stripBuilt) return
        stripBuilt = true
        for (t in tabs) addStripTab(t)
        current?.let { scrollStripTo(it) }
    }

    private fun tabLabel(tab: Tab): String =
        tab.title ?: tab.host ?: "新标签页"

    /** 在标签条末尾加一个标签（只加这一个）。 */
    private fun addStripTab(tab: Tab) {
        val color = envs[tab.envId]?.color ?: BLUE
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(2), 0)
            setOnClickListener { if (tab !== current) selectTab(tab) }
        }
        root.addView(View(this).apply { background = Ui.dot(context, color, 8) },
            LinearLayout.LayoutParams(dp(8), dp(8)))
        val labelBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(3), 0)
        }
        val label = TextView(this).apply {
            text = tabLabel(tab)
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        labelBox.addView(label, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(labelBox, LinearLayout.LayoutParams(0, MATCH, 1f))
        val close = ImageView(this).apply {
            setImageDrawable(Icon(Icon.Kind.CLOSE, ICON, dp(16)))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "关闭标签"
            background = ripple(16)
            setOnClickListener { closeTabFromStrip(tab) }
        }
        root.addView(close, LinearLayout.LayoutParams(dp(30), dp(30)))
        root.setOnLongClickListener {
            val popup = PopupMenu(this, root)
            popup.menu.add(if (tab.pinned) "解除标签锁定" else "锁定标签")
            popup.setOnMenuItemClickListener {
                tab.pinned = !tab.pinned
                updateStripLabel(tab)
                updateStripLock(tab)
                Toast.makeText(this, if (tab.pinned) "标签已锁定" else "已解除标签锁定", Toast.LENGTH_SHORT).show()
                true
            }
            popup.show()
            true
        }
        // 插在最后的“＋”前面
        tabsRow.addView(root, tabsRow.childCount - 1, LinearLayout.LayoutParams(dp(TAB_W), dp(STRIP_H - 4)).apply {
            leftMargin = dp(2)
        })
        tabViews[tab.id] = StripTab(root, label, close)
        updateStripLock(tab)
        styleStripTab(tab)
    }

    private fun removeStripTab(tab: Tab) {
        removeTabMenuRow(tab)
        val c = tabViews.remove(tab.id) ?: return
        tabsRow.removeView(c.root)
    }

    /** 播放状态变了：只改这一个标签条文字；切换页在打开时读取。 */
    private fun setMediaPlaying(tab: Tab, playing: Boolean) {
        if (tab.mediaPlaying == playing) return
        tab.mediaPlaying = playing
        updateStripLabel(tab)
    }

    /** 只更新这一个标签的文字。 */
    private fun updateStripLabel(tab: Tab) {
        updateTabMenuRow(tab)
        val c = tabViews[tab.id] ?: return
        val text = (if (tab.mediaPlaying) "♪ " else "") + (if (tab.pinned) "🔒 " else "") + tabLabel(tab)
        if (c.label.text.toString() != text) c.label.text = text
    }

    /** 锁定时隐藏关闭按钮；长按标签可解除锁定。 */
    private fun updateStripLock(tab: Tab) {
        val c = tabViews[tab.id] ?: return
        c.close.visibility = if (tab.pinned) View.GONE else View.VISIBLE
        c.close.contentDescription = if (tab.pinned) "标签已锁定" else "关闭标签"
        updateStripLabel(tab)
    }

    /** 当前标签：和工具栏同色、上面两个圆角，像连在一起；其他标签：透明。铺着壁纸时两种都垫白底，当前的更实。 */
    private fun styleStripTab(tab: Tab) {
        updateTabMenuRow(tab)
        val c = tabViews[tab.id] ?: return
        val active = tab === current
        val onImage = startBgApplied != null
        c.root.background = if (active || onImage) {
            val r = dp(10).toFloat()
            GradientDrawable().apply {
                setColor(when {
                    !onImage -> TOOLBAR
                    active -> STRIP_TAB_ON_IMAGE
                    else -> STRIP_TAB_OFF_IMAGE
                })
                setCornerRadii(floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f))
            }
        } else null
        // 文字用账号色，和前面的圆点一致
        c.label.setTextColor(envs[tab.envId]?.color ?: (if (active) INK else MUTED))
        c.label.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    /** 标签条里这个标签没完全露出来时，滚到能看见。 */
    private fun scrollStripTo(tab: Tab) {
        val c = tabViews[tab.id] ?: return
        tabsScroll.post {
            val l = c.root.left
            // 最后一个标签后面跟着“＋”，一起露出来
            val r = c.root.right + if (tabs.lastOrNull() === tab) addTabButton.width + dp(2) else 0
            val x = tabsScroll.scrollX
            val w = tabsScroll.width
            if (l < x) {
                tabsScroll.smoothScrollTo(l, 0)
            } else if (r > x + w) {
                tabsScroll.smoothScrollTo(r - w, 0)
            }
        }
    }

    /** 标签条上关闭标签：关的是当前标签就立刻切到旁边的标签，没有标签了显示空页面。 */
    private fun closeTabFromStrip(tab: Tab, keepSession: Boolean = false, rememberClosed: Boolean = true) {
        if (tab.pinned) {
            Toast.makeText(this, "标签已锁定，请先解除锁定", Toast.LENGTH_SHORT).show()
            return
        }
        if (rememberClosed) rememberClosedTab(tab)
        tab.session?.let { PictureInPictureHost.closeForSource(it) }
        val wasCurrent = tab === current
        val index = tabs.indexOf(tab)
        val opener = tabs.firstOrNull { it.id == tab.openerId }
        if (wasCurrent) current = null
        if (keepSession) {
            // 只把会话从界面上摘下来，不 close（正在下载的数据流还连着它）；close 由下载线程结束后做
            tab.pendingUri = null
            tab.loading = false
            dropParked(tab)
            val s = tab.session
            tab.session = null
            if (s != null) deactivateSessionExtensionActions(s)
            if (s != null && geckoView.session === s) {
                selectionBar.hide()
                geckoView.releaseSession()
            }
        } else {
            discardSession(tab)
        }
        tabs.remove(tab)
        forgetTabState(tab)
        syncBackgroundTaskScheduler()
        releaseTabThumb(tab)
        // 切换页开着时网页可能自己关掉标签：它的卡片一起移除，免得点到已关闭的标签
        removeSwitcherCard(tab)
        removeStripTab(tab)
        if (wasCurrent) {
            // 网页开出来的标签关掉后，优先回到打开它的那个标签
            val next = opener ?: tabs.getOrNull(minOf(index, tabs.size - 1))
            if (next != null) selectTab(next) else updateChrome()
        } else {
            updateTabCount()
        }
    }

    // ───────────────────────── 起始页快捷方式 ─────────────────────────

    /** 起始页首次显示时才读取快捷方式并解码图标；普通网页启动不创建这些卡片。 */
    private fun ensureStartPageContent() {
        // 起始页可能一直停留而没有网页首绘；显示起始页本身也应触发书签预加载。
        requestBookmarkPreloadAfterFirstPaint()
        ensureStartPage()
        if (!shortcutsLoaded) {
            shortcuts.clear()
            shortcuts.addAll(shortcutStore.load())
            shortcutsLoaded = true
        }
        if (!::shortcutGrid.isInitialized) {
            shortcutGrid = GridLayout(this).apply { columnCount = SHORTCUT_COLUMNS }
            startPageContent.addView(shortcutGrid, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(32) })
            setViewWidth(shortcutGrid, if (tablet) dp(520) else MATCH)
        }
        if (shortcutGrid.childCount == 0) {
            shortcutGrid.addView(bookmarkShortcutTile(), tileParams())
            for (sc in shortcuts) shortcutGrid.addView(shortcutTile(sc), tileParams())
            shortcutGrid.addView(addShortcutTile(), tileParams())
        }
    }

    private fun tileParams() = GridLayout.LayoutParams(
        GridLayout.spec(GridLayout.UNDEFINED),
        GridLayout.spec(GridLayout.UNDEFINED, 1f)
    ).apply { width = 0 }

    private fun tileItem(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(2), 0, dp(2), dp(16))
    }

    private fun tileLabel(): TextView = TextView(this).apply {
        textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(7), 0, 0)
        paintStartText(this)
    }

    private fun shortcutTile(sc: Shortcut): View {
        val item = tileItem()
        val badge = TextView(this).apply {
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        val label = tileLabel()
        bindTile(badge, label, sc)
        item.addView(badge, LinearLayout.LayoutParams(dp(TILE_DP), dp(TILE_DP)))
        item.addView(label, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        item.tag = TileViews(badge, label)
        badge.foreground = tileRipple()
        item.setOnClickListener {
            current?.let { tab ->
                endUrlEdit()
                diagLoadBegin(tab, "点击起始页快捷方式", sc.url)
                load(tab, sc.url)
                if (sc.icon == null) {
                    iconAfterLoad[tab.id] = { if (shortcuts.contains(sc) && sc.icon == null) iconsWanted[sc] = item }
                }
            }
        }
        item.setOnLongClickListener {
            showShortcutMenu(sc, item)
            true
        }
        return item
    }

    private fun bindTile(badge: TextView, label: TextView, sc: Shortcut) {
        showTileIcon(badge, sc)
        label.text = sc.name
        if (sc.icon != null) return
        // 图标文件在后台读，读到了只换这一格
        val url = sc.url
        Favicons.loadAsync(this, url) { bmp ->
            if (bmp != null && !isDestroyed && sc.url == url && sc.icon == null) {
                sc.icon = bmp
                showTileIcon(badge, sc)
            }
        }
    }

    private fun showTileIcon(badge: TextView, sc: Shortcut) {
        val icon = sc.icon
        if (icon != null) {
            badge.text = ""
            val frame = rounded(Color.WHITE, 14).apply { setStroke(dp(1), DIVIDER) }
            val pic = InsetDrawable(BitmapDrawable(resources, icon), dp(10))
            badge.background = LayerDrawable(arrayOf(frame, pic))
        } else {
            badge.text = sc.name.take(1).uppercase()
            badge.background = rounded(SHORTCUT_COLORS[(sc.name.hashCode() and 0x7fffffff) % SHORTCUT_COLORS.size], 14)
        }
    }

    /** 点击快捷方式打开的网页加载成功后，如果还没有图标就在后台线程拉一次；成功后只刷新这一格。失败不记录、不重试，下次点击再试。 */
    /** 起始页显示出来时，拉之前记下的图标；网页加载期间保留队列，不发起额外网络请求。 */
    private fun fetchWantedIcons() {
        if (current?.loading == true || iconFetchInFlight || !startPageShowing() || iconsWanted.isEmpty()) return
        backgroundTaskScheduler.enqueue(
            "shortcut-icon",
            BackgroundTaskScheduler.Priority.VISIBLE_PAGE_ICON
        ) { done ->
            val entry = iconsWanted.entries.firstOrNull()
            if (entry == null) {
                done()
                return@enqueue
            }
            iconsWanted.remove(entry.key)
            if (shortcuts.contains(entry.key) && entry.key.icon == null) {
                ensureIcon(entry.key, entry.value, done)
            } else {
                done()
            }
        }
    }

    private fun ensureIcon(sc: Shortcut, item: View, taskDone: () -> Unit) {
        if (sc.icon != null || sc.fetching || current?.loading == true) {
            taskDone()
            return
        }
        val url = sc.url
        sc.fetching = true
        iconFetchInFlight = true
        val control = Favicons.FetchControl()
        iconFetchControl = control
        iconFetchCurrent = sc to item
        val app = applicationContext
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val ok = Favicons.fetch(app, url, control)
            val bmp = if (ok && !control.isCancelled()) Favicons.load(app, url) else null
            runOnUiThread {
                sc.fetching = false
                iconFetchInFlight = false
                if (iconFetchControl === control) iconFetchControl = null
                if (iconFetchCurrent?.first === sc) iconFetchCurrent = null
                if (control.isCancelled() && shortcuts.contains(sc) && sc.url == url && sc.icon == null) {
                    iconsWanted[sc] = item
                }
                taskDone()
                if (bmp != null && !isDestroyed && sc.url == url && shortcuts.contains(sc)) {
                    sc.icon = bmp
                    val h = item.tag as TileViews
                    bindTile(h.badge, h.label, sc)
                } else if (bmp != null) {
                    // 拉取期间快捷方式被删或换了链接：这个文件没人用了
                    dropIconFile(url)
                }
                fetchWantedIcons()
            }
        }.start()
    }

    /** 没有别的快捷方式用同一个网址时，才删这个网址的图标文件。 */
    private fun dropIconFile(url: String) {
        if (shortcuts.none { it.url == url }) Favicons.delete(this, url)
    }

    /** 起始页快捷方式网格的固定入口：始终排在第一个，不计入用户快捷方式。 */
    private fun bookmarkShortcutTile(): View {
        val item = tileItem()
        val badge = ImageView(this).apply {
            setImageDrawable(Icon(Icon.Kind.STAR, BLUE, dp(24)))
            scaleType = ImageView.ScaleType.CENTER
            background = rounded(Color.WHITE, 14).apply { setStroke(dp(1), DIVIDER) }
            contentDescription = "书签"
        }
        val label = tileLabel().apply { text = "书签" }
        badge.foreground = tileRipple()
        item.addView(badge, LinearLayout.LayoutParams(dp(TILE_DP), dp(TILE_DP)))
        item.addView(label, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        item.setOnClickListener { showList(LIST_BOOKMARKS) }
        return item
    }

    private fun addShortcutTile(): View {
        val item = tileItem()
        val badge = ImageView(this).apply {
            setImageDrawable(Icon(Icon.Kind.ADD, ICON, dp(24)))
            scaleType = ImageView.ScaleType.CENTER
            background = rounded(Color.WHITE, 14).apply { setStroke(dp(1), DIVIDER) }
        }
        val label = tileLabel().apply { text = "添加" }
        badge.foreground = tileRipple()
        item.addView(badge, LinearLayout.LayoutParams(dp(TILE_DP), dp(TILE_DP)))
        item.addView(label, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        item.setOnClickListener {
            showShortcutDialog(null) { name, url ->
                val sc = Shortcut(name, url)
                shortcuts.add(sc)
                // 插在“添加”前面，只新增这一块
                shortcutGrid.addView(shortcutTile(sc), shortcutGrid.childCount - 1, tileParams())
                shortcutStore.save(shortcuts)
                invalidateSuggestionCache()
            }
        }
        return item
    }

    private fun showShortcutMenu(sc: Shortcut, item: View) {
        AlertDialog.Builder(this)
            .setTitle(sc.name)
            .setItems(arrayOf("编辑", "删除")) { _, which ->
                if (which == 0) {
                    showShortcutDialog(sc) { name, url ->
                        val oldUrl = sc.url
                        sc.name = name
                        sc.url = url
                        if (url != oldUrl) {
                            // 换了链接：旧图标作废，下次点击再拉新的
                            sc.icon = null
                            dropIconFile(oldUrl)
                        }
                        val h = item.tag as TileViews
                        bindTile(h.badge, h.label, sc)
                        shortcutStore.save(shortcuts)
                        invalidateSuggestionCache()
                    }
                } else {
                    shortcuts.remove(sc)
                    dropIconFile(sc.url)
                    shortcutGrid.removeView(item)
                    shortcutStore.save(shortcuts)
                    invalidateSuggestionCache()
                }
            }.show()
    }

    /** 添加 / 编辑快捷方式的对话框。网址没写协议时补 https://；名称留空时用域名。 */
    private fun showShortcutDialog(initial: Shortcut?, onOk: (String, String) -> Unit) {
        val nameInput = EditText(this).apply {
            hint = "名称"
            setSingleLine(true)
            setText(initial?.name ?: "")
        }
        val siteInput = EditText(this).apply {
            hint = "网址，例如 claude.ai"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(initial?.url ?: "")
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        box.addView(nameInput, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(siteInput, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        AlertDialog.Builder(this)
            .setTitle(if (initial == null) "添加快捷方式" else "编辑快捷方式")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val typed = siteInput.text.toString().trim()
                if (typed.isNotEmpty()) {
                    val url = if (typed.contains("://")) typed else "https://$typed"
                    val name = nameInput.text.toString().trim().ifEmpty { hostOf(url) }
                    onOk(name, url)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ───────────────────────── 用户操作 ─────────────────────────

    /** 后退按钮能不能点：网页有后退历史，或者正显示起始页（后退回到离开的网页）。 */
    private fun navBackEnabled(tab: Tab) = tab.atHome || (tab.url != null && (tab.canGoBack || tab.dohErrorPage || tab.title == "HTTPS-only 模式"))

    /** 前进按钮能不能点：显示起始页时不能前进。 */
    private fun navForwardEnabled(tab: Tab) = tab.url != null && tab.canGoForward

    private fun goBack() {
        endUrlEdit()
        val tab = current ?: return
        if (tab.atHome) {
            restoreFromHome(tab)
            return
        }
        if ((tab.dohErrorPage || tab.title == "HTTPS-only 模式") && !tab.canGoBack) {
            goHome(viaBack = true)
            return
        }
        if (tab.canGoBack) tab.session?.goBack()
    }

    private fun goForward() {
        endUrlEdit()
        val tab = current ?: return
        if (tab.url != null && tab.canGoForward) tab.session?.goForward()
    }

    /**
     * 回到起始页并关掉会话（0.24.30）：起始页上不保留会联网的网页。
     * 离开的网址记在 `Tab.homeFrom`，后退箭头保持可点，点它回到那个网页（`restoreFromHome`）。
     */
    private fun goHome(viaBack: Boolean = false) {
        val tab = current ?: return
        if (tab.url == null && (tab.session == null || tab.atHome)) return
        closeFind()
        val from = tab.url?.takeUnless { it.startsWith("about:") }
        val fromTitle = tab.title
        // 关掉会话，回起始页后这个网页不再联网；会话快照（tab.sessionState）留在内存里，后退时用它新建会话恢复。
        // 没加载完或是错误页的快照不能代表目标网页：丢掉，后退时按网址重新加载。
        if (tab.loading || tab.dohErrorPage) {
            tab.sessionState = null
            tab.sessionStateJson = null
            tab.sessionStateDirty = true
            tab.changed = true
        }
        if (tab.retryOnNetwork) {
            tab.retryOnNetwork = false
            syncNetworkRetry()
        }
        pageLoadStartedAt.remove(tab.id)
        refreshingTabs.remove(tab.id)
        discardSession(tab)
        // 关掉的加载不会再回调：补做原来在 onPageStop 里的收尾
        if (trimPending && current?.loading != true) {
            trimPending = false
            trimBackground()
        }
        runDeferredBackgroundWorkIfIdle()
        tab.dohErrorPage = false
        tab.homeFrom = from
        tab.homeTitle = if (from != null) fromTitle else null
        tab.homeViaBack = viaBack && from != null
        tab.url = null
        tab.title = null
        updateStripLabel(tab)
        // 起始页立刻不透明地盖上，不做淡入：从透明开始淡入会露出下面一帧黑色
        updateChrome()
    }

    /**
     * 下半屏手势回起始页时的过渡。只淡入起始页里的内容，底色立刻不透明地盖上：
     * 整页从透明淡入会露出下面一帧黑色。
     */
    private fun fadeInStartPage() {
        if (!startPageShowing()) return
        startPageContent.animate().cancel()
        startPageContent.alpha = 0f
        startPageContent.animate().alpha(1f).setDuration(150).start()
    }

    /** 把停放的会话交还给当前标签（不挂载）。网页进程已被系统结束时丢掉它，返回 false。 */
    private fun unpark(tab: Tab, holdActions: Boolean = false): Boolean {
        val s = tab.parked ?: return false
        if (tab.session != null || !s.isOpen) {
            dropParked(tab)
            return false
        }
        tab.parked = null
        tab.session = s
        tab.holdExtensionActions = holdActions
        activateSessionExtensionActions(s)
        if (installedExtensions.isNotEmpty()) extensionController.setTabActive(s, true)
        return true
    }

    /** 关掉停放的会话（标签、网址和“后退回去”的记录都保留）。 */
    private fun dropParked(tab: Tab) {
        val s = tab.parked ?: return
        tab.parked = null
        tab.parkedPermission = null
        prompts.releaseUploads(tab.id)
        s.close()
    }

    /** 从起始页回到离开的网页：停放的会话还在就直接接回，否则新建会话重新加载。 */
    private fun restoreFromHome(tab: Tab) {
        val url = tab.homeFrom ?: return
        val title = tab.homeTitle
        // 带 # 的网址对半截网页再 loadUri 只会页内跳转：关掉停放的会话，新建后完整加载
        if (tab.parkedNeedsLoad && url.contains('#')) dropParked(tab)
        // 需要重新加载的走下面的 load()，它仍会复用停放的会话
        if (!tab.parkedNeedsLoad && unpark(tab)) {
            // 原会话还在：直接接回，不重新加载
            tab.url = url
            tab.title = title
            tab.trackingPermission = tab.parkedPermission
            tab.trackingProtectionExcluded = tab.parkedExcluded
            tab.parkedPermission = null
            tab.homeFrom = null
            tab.homeTitle = null
            tab.homeViaBack = false
            updateStripLabel(tab)
            tab.session?.let { attach(it) }
            updateChrome()
            return
        }
        // 停放的会话不在了（浏览器重启过、或被回收）：有快照就用它恢复后退历史
        if (tab.parked == null && tab.session == null && !externalChoicePending &&
            (tab.sessionState != null || tab.sessionStateJson != null || tab.stateOnDisk)
        ) {
            tab.url = url
            tab.title = title
            tab.homeFrom = null
            tab.homeTitle = null
            tab.homeViaBack = false
            updateStripLabel(tab)
            selectTab(tab)
            return
        }
        load(tab, url)
        // load() 会清掉 homeFrom 并把标题置空：先用离开时的标题，页面加载后会被新标题回调覆盖
        tab.title = title
        updateStripLabel(tab)
    }

    /** 在当前标签里加载网址。没有会话（新标签）时才创建，并挂到 GeckoView 上。 */
    private fun load(tab: Tab, uri: String) {
        tab.autoReloaded = false
        tab.dohErrorPage = false
        tab.retryOnNetwork = false
        syncNetworkRetry()
        tab.blockedPage = false
        // 用户明确发起新导航时，旧页面快照已不再代表目标页面。
        tab.sessionState = null
        tab.sessionStateJson = null
        tab.sessionStateDirty = true
        tab.restoringSessionState = false
        tab.changed = true
        // 每次导航都以用户发起加载的时刻作为诊断零点，覆盖地址栏输入、书签和快捷方式等入口。
        diagLoadBegin(tab, "开始导航", uri)
        iconAfterLoad.remove(tab.id)
        val old = tab.url
        // 从起始页打开网页：新页面首绘前不截缩略图（见 markPainted）
        if (old == null) {
            tab.painted = false
            tab.started = false
        }
        // 先更新界面：地址栏立刻显示目标网址，起始页 / 进度条状态先变
        val oldHost = tab.host
        tab.url = uri
        if (old == null || oldHost != tab.host) tab.title = null
        // 从起始页（下面还有活着的会话）打开新网址：接在原来的历史后面
        val leftPage = tab.homeFrom
        tab.homeFrom = null
        tab.homeTitle = null
        tab.homeViaBack = false
        updateStripLabel(tab)
        if (tab === current) updateLocation(tab)
        // 从起始页打开：网页区域还留着上一个网页的画面，盖白色；内核画出新页面时自动撤掉
        if (old == null && tab === current) geckoView.coverUntilFirstPaint(Color.WHITE)
        tab.loading = true
        // load() 已经提交导航意图；不要等 Gecko onPageStart 才暂停后台任务。
        backgroundTaskScheduler.setForegroundLoading(true)
        tab.started = false
        tab.progress = PROGRESS_MIN
        pageLoadStartedAt[tab.id] = android.os.SystemClock.elapsedRealtime()
        pageLoadDurations.remove(tab.id)
        if (tab === current) {
            updatePageTime(tab)
            updateRefreshButton(tab)
            showConnectingProgress()
        }
        tab.pendingUri = uri
        // 停在起始页时留下的会话接着用；没有会话时 startLoad 里直接新建，不再等帧
        // 只有 # 后面不同是页内跳转，没有新网页可等：不盖白层，扩展回调也立即接上
        val inPage = uri.contains('#') && leftPage?.substringBefore('#') == uri.substringBefore('#')
        if (unpark(tab, holdActions = !inPage) && old == null && tab === current) {
            if (!inPage) {
                tab.coverStale = true
                syncStaleCover()
            }
        }
        startLoad(tab, uri)
    }

    private fun startLoad(tab: Tab, uri: String) {
        diagLoadEvent(tab, "进入 startLoad")
        if (!tabs.contains(tab)) {
            diagLoadEvent(tab, "startLoad 取消：标签已不存在")
            syncBackgroundTaskScheduler()
            return
        }
        if (tab.pendingUri != uri) {
            diagLoadEvent(tab, "startLoad 取消：pendingUri 已变化")
            syncBackgroundTaskScheduler()
            return // 期间又发起了新的加载，只认最后一次
        }
        if (tab !== current && !holdsMedia(tab) &&
            tab.session?.let { PictureInPictureHost.isSource(it) } != true
        ) {
            tab.pendingUri = null
            tab.reloadOnSelect = true
            diagLoadEvent(tab, "startLoad 取消：标签已在后台，切回时重新加载")
            discardSession(tab)
            return
        }
        tab.pendingUri = null
        val hadSession = tab.session != null
        val s = tab.session ?: createSession(tab)
        diagLoadEvent(tab, if (hadSession) "复用已有 GeckoSession" else "新 GeckoSession 创建完成")
        if (tab === current) {
            attach(s)
            diagLoadEvent(tab, "GeckoSession 已挂载到 GeckoView")
            // 新会话要挂上扩展动作回调，否则收不到按标签的角标数字（如广告拦截数量）
            if (!hadSession) activateSessionExtensionActions(s)
            // 从起始页第一次加载网页时才创建会话：这里也要告诉扩展“这是活动标签”，否则扩展弹窗打不开
            if (installedExtensions.isNotEmpty()) {
                extensionController.setTabActive(s, true)
                if (diagOn) diagEvent("startLoad：已把新会话设为扩展活动标签")
            }
        }
        diagLoadEvent(tab, "调用 GeckoSession.loadUri")
        s.loadUri(uri)
        diagLoadEvent(tab, "GeckoSession.loadUri 已返回")
    }

    private fun focusUrl() {
        urlInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(urlInput, 0)
    }

    /** 收起键盘，把焦点还给网页区域（地址栏不要自己抢回焦点，否则底栏会一直藏着）。 */
    private fun releaseUrlFocus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlInput.windowToken, 0)
        urlInput.clearFocus()
        if (!geckoView.requestFocus()) pageFrame.requestFocus()
    }

    /** 地址栏有焦点时退出编辑（收键盘、恢复当前网址）；返回是否做了事。 */
    private fun endUrlEdit(): Boolean {
        if (!::urlInput.isInitialized || !urlInput.hasFocus()) return false
        releaseUrlFocus()
        current?.let { updateLocation(it, false) }
        return true
    }

    private fun loadFromInput() {
        val tab = current ?: return
        val text = urlInput.text.toString().trim()
        if (text.isEmpty()) return
        // 地址栏隐藏协议头；用户未改动当前地址时沿用原协议，避免把 HTTP 页面误改为 HTTPS。
        val currentDisplayUrl = displayUrl(tab.url ?: "")
        val completed = inlineUrl.takeIf { urlInput.text.toString() == inlineText }
        val target = if (text == currentDisplayUrl) tab.url!! else completed ?: normalize(text)
        hideSuggestions()
        load(tab, target)
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlInput.windowToken, 0)
        releaseUrlFocus()
    }

    private fun normalize(input: String): String {
        return AddressSuggest.asUrl(input) ?: BrowserPrefs.searchUrl(this, input)
    }

    // ───────────────────────── 长按菜单（链接 / 图片） ─────────────────────────

    /** 把锚点移到屏幕坐标 (screenX, screenY)，菜单就在手指按下的位置展开。 */
    private fun moveMenuAnchor(screenX: Int, screenY: Int) {
        val loc = IntArray(2)
        pageFrame.getLocationOnScreen(loc)
        menuAnchor.translationX = (screenX - loc[0]).toFloat()
        menuAnchor.translationY = (screenY - loc[1]).toFloat()
    }

    private fun showContextMenu(
        tab: Tab,
        screenX: Int,
        screenY: Int,
        el: GeckoSession.ContentDelegate.ContextElement
    ) {
        ensureDeferredChrome()
        val link = el.linkUri?.takeIf { it.isNotBlank() }
        val image = if (el.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE) {
            el.srcUri?.takeIf { it.isNotBlank() }
        } else null
        if (link == null && image == null) return

        // 用自己记下的按下位置；没有记录时才退回 Gecko 给的坐标
        if (lastDownX >= 0f) moveMenuAnchor(lastDownX.toInt(), lastDownY.toInt())
        else moveMenuAnchor(screenX, screenY)
        val popup = PopupMenu(this, menuAnchor)
        val actions = ArrayList<() -> Unit>()
        fun add(title: String, action: () -> Unit) {
            popup.menu.add(0, actions.size, actions.size, title)
            actions.add(action)
        }
        if (link != null) {
            add("在新标签打开") { openTab(tab.envId, link) }
            add("在后台打开") { openBackgroundTab(tab.envId, link) }
            if (envs.size > 1) {
                // 下一帧再弹出账号列表，避免和当前菜单的关闭重叠
                add("在其他账号中打开") { menuAnchor.post { showAccountMenu(tab.envId, link) } }
            }
            add("复制链接") { copyText("链接", link) }
            add("分享链接") { shareText(link) }
            // 用当前账号新开标签打开，能下载的会进下载流程
            if (link.startsWith("http", true)) add("下载链接") { openForDownload(tab.envId, link) }
        }
        if (image != null) {
            add("在新标签打开图片") { openTab(tab.envId, image) }
            add("复制图片地址") { copyText("图片地址", image) }
            add("分享图片地址") { shareText(image) }
            if (image.startsWith("http", true)) add("保存图片") { saveImage(tab, image) }
        }
        popup.setOnMenuItemClickListener { item ->
            actions[item.itemId]()
            true
        }
        popup.show()
    }

    private fun openForDownload(envId: String, url: String) {
        val openerId = current?.id
        openTab(envId, url)
        current?.openerId = openerId
    }

    /** 保存图片：不带 Cookie 请求一次（避免拿到别的账号的数据），需要登录才能看的图片会失败。 */
    private fun saveImage(tab: Tab, url: String) {
        val envId = tab.envId
        val page = tab.url
        val builder = org.mozilla.geckoview.WebRequest.Builder(url)
        if (page != null) builder.referrer(page)
        val failed = { Toast.makeText(this, "保存图片失败", Toast.LENGTH_SHORT).show() }
        org.mozilla.geckoview.GeckoWebExecutor(Gecko.runtime(this))
            .fetch(builder.build(), org.mozilla.geckoview.GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS)
            .accept(
                GeckoResult.Consumer<WebResponse?> { response ->
                    if (response == null || response.statusCode !in 200..299 || isDestroyed) {
                        if (response != null) closeQuietly(response)
                        failed()
                    } else {
                        confirmMetered(
                            Downloads.totalSizeOf(response),
                            onOk = {
                                askNotificationOnce()
                                startDownload(response, Downloads.filenameOf(response), null, envId, envs[envId]?.name, page)
                            },
                            onCancel = { closeQuietly(response) }
                        )
                    }
                },
                GeckoResult.Consumer<Throwable?> { failed() }
            )
    }

    /** Android 13+ 第一次下载时问一次通知权限（下载中的常驻通知）；拒绝不影响下载。 */
    private fun askNotificationOnce() {
        if (Build.VERSION.SDK_INT < 33 || BrowserPrefs.notifyAsked(this)) return
        BrowserPrefs.setNotifyAsked(this)
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
    }

    /** 下载页“粘贴链接下载”：先选账号。 */
    private fun downloadFromLink(url: String) {
        val list = envs.values.toList()
        if (list.isEmpty()) return
        android.app.AlertDialog.Builder(this)
            .setTitle("用哪个账号下载")
            .setItems(list.map { it.name }.toTypedArray()) { _, i ->
                hideDownloadsPage()
                openForDownload(list[i].id, url)
            }
            .show()
    }

    /** “在其他账号中打开”：列出除当前标签账号以外的账号，选一个就在那个账号里新开标签。 */
    private fun showAccountMenu(skipEnvId: String, url: String) {
        val list = envs.values.filter { it.id != skipEnvId }
        if (list.isEmpty()) return
        val popup = PopupMenu(this, menuAnchor)
        for ((i, e) in list.withIndex()) popup.menu.add(0, i, i, e.name)
        popup.setOnMenuItemClickListener { item ->
            openTab(list[item.itemId].id, url)
            true
        }
        popup.show()
    }

    private fun copyText(label: String, text: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        // Android 13 及以上系统自己会提示已复制
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
    }

    private fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, null))
    }

    /** 仅用户点击翻译按钮时安装 / 启用翻译扩展。 */
    private fun ensureTranslationExtension(onReady: () -> Unit, onFailure: (() -> Unit)? = null) {
        translationRequested = true
        BrowserPrefs.setBuiltinMayBeEnabled(applicationContext, true)
        translationActivationWaiters.add(BuiltinActivationWaiter(onReady, onFailure))
        // 停用尚未完成或已有启用流程时，只登记请求；绝不并发调用 ensureBuiltIn / enable。
        if (translationDisabling || translationEnsuring) return
        startTranslationActivation()
    }

    private fun startTranslationActivation() {
        if (isDestroyed || translationDisabling || translationEnsuring || translationActivationWaiters.isEmpty()) return
        translationEnsuring = true
        BrowserPrefs.setBuiltinMayBeEnabled(applicationContext, true)
        // 即使扩展对象已存在也要调用 ensureBuiltIn：它会按 manifest version 更新旧安装。
        extensionController.ensureBuiltIn(TRANSLATION_EXTENSION_URI, TRANSLATION_EXTENSION_ID).accept(
            GeckoResult.Consumer<WebExtension?> { extension ->
                if (isDestroyed) return@Consumer
                if (extension == null) {
                    finishTranslationActivation(false)
                    return@Consumer
                }
                translationExtension = extension
                activateTranslationExtension(
                    extension,
                    onReady = { finishTranslationActivation(true) },
                    onFailure = { finishTranslationActivation(false) }
                )
            },
            GeckoResult.Consumer<Throwable?> { error ->
                if (!isDestroyed) Toast.makeText(this, "翻译组件加载失败：${error?.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                finishTranslationActivation(false)
            }
        )
    }

    private fun finishTranslationActivation(success: Boolean) {
        translationEnsuring = false
        val waiters = translationActivationWaiters.toList()
        translationActivationWaiters.clear()
        if (!isDestroyed) {
            for (waiter in waiters) {
                if (success) waiter.onReady() else waiter.onFailure?.invoke()
            }
            if (translationActivationWaiters.isNotEmpty()) startTranslationActivation()
        }
    }

    private fun activateTranslationExtension(extension: WebExtension, onReady: () -> Unit, onFailure: (() -> Unit)? = null) {
        // 启用前先接好后台脚本的连接；网页端的委托在注入某个标签时才设置
        translationInjector.attach(extension)
        if (extension.metaData.enabled) { onReady(); return }
        enableBuiltInExtension(
            extension,
            onEnabled = { enabled ->
                translationExtension = enabled
                onReady()
            },
            onFailed = { reason ->
                Toast.makeText(this, "无法启用翻译组件：$reason", Toast.LENGTH_LONG).show()
                onFailure?.invoke()
            }
        )
    }

    /**
     * 启用内置扩展（翻译 / 直播聊天共用）。App 停用它们用的是 APP 来源，所以先用 APP 启用；
     * 返回结果仍是停用（比如还被用户停用过）再用 USER 补一次。最多两次调用，不重试。
     */
    private fun enableBuiltInExtension(
        extension: WebExtension,
        onEnabled: (WebExtension) -> Unit,
        onFailed: (String) -> Unit
    ) {
        fun attempt(target: WebExtension, source: Int, onStillDisabled: (WebExtension) -> Unit) {
            extensionController.enable(target, source).accept(
                GeckoResult.Consumer<WebExtension?> { result ->
                    if (isDestroyed) return@Consumer
                    when {
                        result == null -> onFailed("未返回扩展信息")
                        result.metaData.enabled -> onEnabled(result)
                        else -> onStillDisabled(result)
                    }
                },
                GeckoResult.Consumer<Throwable?> { error ->
                    if (!isDestroyed) onFailed(error?.message ?: "未知错误")
                }
            )
        }
        attempt(extension, WebExtensionController.EnableSource.APP) { afterApp ->
            attempt(afterApp, WebExtensionController.EnableSource.USER) {
                onFailed("组件仍处于停用状态")
            }
        }
    }

    /** 【排查记号 81】停用翻译扩展；停用完成前到达的新请求会合并等待，不与停用并发。 */
    private fun maybeDisableTranslationExtension() {
        val extension = translationExtension ?: return
        if (translationDisabling || translationEnsuring || translationActivationWaiters.isNotEmpty() ||
            translateBarTabs.isNotEmpty() || translateState.isNotEmpty() || !extension.metaData.enabled) return
        translationDisabling = true
        extensionController.disable(extension, WebExtensionController.EnableSource.APP).accept(
            GeckoResult.Consumer<WebExtension> { disabled ->
                translationExtension = disabled
                syncBuiltinIdleFlag()
                translationPorts.values.toList().forEach { try { it.disconnect() } catch (_: Exception) { } }
                translationPorts.clear()
                translationInjector.reset()
                if (translationActivationWaiters.isEmpty()) translationPendingCommands.clear()
                translationDisabling = false
                // 停用完成后只启动一次合并后的启用流程，回调再逐个交付给原请求。
                startTranslationActivation()
            },
            GeckoResult.Consumer<Throwable?> {
                translationDisabling = false
                // 停用失败时旧连接仍可用；先把已有端口的待发命令交付，再唤醒等待者。
                for ((id, port) in translationPorts) {
                    val command = translationPendingCommands.remove(id) ?: continue
                    try { port.postMessage(command) } catch (_: Exception) { translateState.remove(id) }
                }
                if (extension.metaData.enabled) finishTranslationActivation(true)
                else startTranslationActivation()
                if (!isDestroyed) updateTranslateBar()
            }
        )
    }

    private fun ensureYoutubeChatExtension(tabId: String, onFailure: () -> Unit, onReady: () -> Unit) {
        youtubeChatRequested = true
        BrowserPrefs.setBuiltinMayBeEnabled(applicationContext, true)
        // 同一标签反复点击只更新该标签的回调；其他标签各自保留一份请求。
        youtubeChatActivationWaiters[tabId] = BuiltinActivationWaiter(onReady, onFailure)
        if (youtubeChatDisabling || youtubeChatEnsuring) return
        startYoutubeChatActivation()
    }

    private fun startYoutubeChatActivation() {
        if (isDestroyed || youtubeChatDisabling || youtubeChatEnsuring || youtubeChatActivationWaiters.isEmpty()) return
        youtubeChatEnsuring = true
        BrowserPrefs.setBuiltinMayBeEnabled(applicationContext, true)
        // 即使扩展对象已存在也调用 ensureBuiltIn，确保随 APK 更新内置扩展版本。
        extensionController.ensureBuiltIn(YOUTUBE_CHAT_EXTENSION_URI, YOUTUBE_CHAT_EXTENSION_ID).accept(
            GeckoResult.Consumer<WebExtension?> { extension ->
                if (isDestroyed) return@Consumer
                if (extension == null) {
                    finishYoutubeChatActivation(false)
                    return@Consumer
                }
                youtubeChatExtension = extension
                activateYoutubeChatExtension(
                    extension,
                    onReady = { finishYoutubeChatActivation(true) },
                    onFailure = { finishYoutubeChatActivation(false) }
                )
            },
            GeckoResult.Consumer<Throwable?> { error ->
                if (!isDestroyed) Toast.makeText(this, "直播聊天组件加载失败：${error?.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                finishYoutubeChatActivation(false)
            }
        )
    }

    private fun finishYoutubeChatActivation(success: Boolean, disableIfIdle: Boolean = true) {
        youtubeChatEnsuring = false
        val waiters = youtubeChatActivationWaiters.values.toList()
        youtubeChatActivationWaiters.clear()
        if (!isDestroyed) {
            for (waiter in waiters) {
                if (success) waiter.onReady() else waiter.onFailure?.invoke()
            }
            if (youtubeChatActivationWaiters.isNotEmpty()) startYoutubeChatActivation()
            else if (disableIfIdle && success && youtubeChatPending.isEmpty() &&
                youtubeChatInFlightTabs.isEmpty() && youtubeChatExpandedTabs.isEmpty()) {
                maybeDisableYoutubeChatExtension()
            }
        }
    }

    private fun activateYoutubeChatExtension(extension: WebExtension, onReady: () -> Unit, onFailure: () -> Unit) {
        youtubeChatInjector.attach(extension)
        if (extension.metaData.enabled) { onReady(); return }
        enableBuiltInExtension(
            extension,
            onEnabled = { enabled ->
                youtubeChatExtension = enabled
                if (diagOn) diagEvent("直播聊天：启用成功")
                onReady()
            },
            onFailed = { reason ->
                if (diagOn) diagEvent("直播聊天：启用失败 $reason")
                Toast.makeText(this, "无法启用直播聊天组件：$reason", Toast.LENGTH_LONG).show()
                onFailure()
            }
        )
    }

    /** 【排查记号 82】停用直播聊天扩展；停用完成前到达的新请求会合并等待，不与停用并发。 */
    private fun maybeDisableYoutubeChatExtension() {
        val extension = youtubeChatExtension ?: return
        if (youtubeChatDisabling || youtubeChatEnsuring || youtubeChatActivationWaiters.isNotEmpty() ||
            youtubeChatExpandedTabs.isNotEmpty() || youtubeChatPending.isNotEmpty() ||
            youtubeChatInFlightTabs.isNotEmpty() || !extension.metaData.enabled) return
        youtubeChatDisabling = true
        if (diagOn) diagEvent("直播聊天：停用聊天扩展")
        extensionController.disable(extension, WebExtensionController.EnableSource.APP).accept(
            GeckoResult.Consumer<WebExtension> { disabled ->
                youtubeChatExtension = disabled
                syncBuiltinIdleFlag()
                youtubeChatPorts.values.toList().forEach { try { it.disconnect() } catch (_: Exception) { } }
                youtubeChatPorts.clear()
                youtubeChatInjector.reset()
                youtubeChatDisabling = false
                startYoutubeChatActivation()
            },
            GeckoResult.Consumer<Throwable?> {
                youtubeChatDisabling = false
                if (extension.metaData.enabled) finishYoutubeChatActivation(true, disableIfIdle = false)
                else startYoutubeChatActivation()
            }
        )
    }

    /** 两个内置扩展都已停用时记下来，下次冷启动就不用等扩展列表；只由启动读列表和停用成功的回调调用。 */
    private fun syncBuiltinIdleFlag() {
        val idle = translationExtension?.metaData?.enabled != true &&
            youtubeChatExtension?.metaData?.enabled != true
        BrowserPrefs.setBuiltinMayBeEnabled(applicationContext, !idle)
    }

    private fun translationMessageDelegate(tab: Tab): WebExtension.MessageDelegate =
        object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                // 只收这个标签当前会话、且用户还在等结果的连接；请求已取消的注入直接断开
                if (port.sender.session !== tab.session || tab.id !in translationPendingCommands) {
                    try { port.disconnect() } catch (_: Exception) { }
                    return
                }
                translationPorts.remove(tab.id)?.let { try { it.disconnect() } catch (_: Exception) { } }
                translationPorts[tab.id] = port
                if (tab === current) updateTranslateBar()
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        val data = message as? JSONObject ?: return
                        when (data.optString("type")) {
                            "diag" -> {
                                val text = data.optString("text")
                                runOnUiThread { if (!isDestroyed) diagEvent("网页 ${tab.id.take(8)}：$text") }
                            }
                            "diagNetwork" -> {
                                val phase = data.optString("phase")
                                val summary = data.optString("summary")
                                runOnUiThread {
                                    if (!isDestroyed && diagOn && translationPorts[tab.id] === port) {
                                        diagEvent("网页 ${tab.id.take(8)}：网络计时[$phase] $summary")
                                    }
                                }
                            }
                            "batch" -> {
                                if (translateGen[tab.id] != data.optInt("gen")) return
                                val textsJson = data.optJSONArray("texts") ?: return
                                if (textsJson.length() == 0 || textsJson.length() > 20) return
                                val texts = ArrayList<String>(textsJson.length())
                                for (i in 0 until textsJson.length()) {
                                    val value = textsJson.optString(i)
                                    if (value.isEmpty() || value.length > 3000) return
                                    texts.add(value)
                                }
                                val requestId = data.optInt("id")
                                val engine = data.optString("engine", "google")
                                val target = data.optString("target", "zh-CN")
                                if (translationExecutor.isShutdown) return
                                val job = TranslationJob()
                                val work = Runnable work@{
                                    synchronized(job) {
                                        if (job.cancelled) return@work
                                        job.thread = Thread.currentThread()
                                    }
                                    val reply = JSONObject()
                                        .put("type", "batchResult")
                                        .put("id", requestId)
                                    try {
                                        val translated = TranslationService.translateBatch(engine, target, texts)
                                        reply.put("translations", JSONArray(translated))
                                    } catch (e: Exception) {
                                        reply.put("error", e.message ?: "翻译请求失败")
                                    } finally {
                                        synchronized(job) {
                                            job.thread = null
                                            Thread.interrupted() // 清掉中断标记，线程还要给下一批用
                                        }
                                        translationWorkers[tab.id]?.let { workers ->
                                            workers.remove(job)
                                            if (workers.isEmpty()) translationWorkers.remove(tab.id, workers)
                                        }
                                    }
                                    runOnUiThread {
                                        if (!isDestroyed && !job.cancelled && translationPorts[tab.id] === port) {
                                            try { port.postMessage(reply) } catch (_: Exception) { }
                                        }
                                    }
                                }
                                translationWorkers.computeIfAbsent(tab.id) {
                                    Collections.newSetFromMap(ConcurrentHashMap<TranslationJob, Boolean>())
                                }.add(job)
                                translationExecutor.execute(work)
                            }
                            "failed" -> {
                                val reason = data.optString("message", "翻译失败")
                                runOnUiThread {
                                    if (isDestroyed || translationPorts[tab.id] !== port ||
                                        translateGen[tab.id] != data.optInt("gen")) return@runOnUiThread
                                    cancelTranslationRequests(tab.id)
                                    translateGen.remove(tab.id)
                                    translateState.remove(tab.id)
                                    if (tab === current) {
                                        updateTranslateBar()
                                        Toast.makeText(this@BrowserActivity, reason, Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            "partial" -> {
                                val reason = data.optString("message", "翻译失败")
                                runOnUiThread {
                                    if (isDestroyed || translationPorts[tab.id] !== port ||
                                        translateGen[tab.id] != data.optInt("gen")) return@runOnUiThread
                                    translateState[tab.id] = 3
                                    if (tab === current) {
                                        updateTranslateBar()
                                        Toast.makeText(this@BrowserActivity, "部分内容没翻成：$reason。点“!”重试", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            "idle" -> runOnUiThread {
                                // 队列翻完了：按钮从“翻译中…”变成“显示原文”
                                if (!isDestroyed && translationPorts[tab.id] === port && translateState[tab.id] == 1 &&
                                    translateGen[tab.id] == data.optInt("gen")) {
                                    translateState[tab.id] = 2
                                    if (tab === current) updateTranslateBar()
                                }
                            }
                            "info" -> runOnUiThread {
                                if (!isDestroyed && translationPorts[tab.id] === port) {
                                    translateSourceLang[tab.id] = data.optString("lang", "")
                                    if (tab === current) updateTranslateBar()
                                }
                            }
                        }
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        // 主动断开的都先从表里移除了；还在表里说明是扩展或网页那边断的，按钮要复位
                        if (translationPorts[tab.id] !== port) return
                        translationPorts.remove(tab.id)
                        cancelTranslationRequests(tab.id)
                        translateGen.remove(tab.id)
                        translateState.remove(tab.id)
                        if (!isDestroyed && tab === current) updateTranslateBar()
                    }
                })
                translationPendingCommands.remove(tab.id)?.let { pending ->
                    try { port.postMessage(pending) } catch (_: Exception) {
                        translateState.remove(tab.id)
                        if (tab === current) runOnUiThread { if (!isDestroyed) updateTranslateBar() }
                    }
                }
                // 只在诊断模式下请求网页 Performance API 计时；正常浏览不发送、不采集。
                if (diagOn) {
                    try { port.postMessage(JSONObject().put("type", "diagNetworkTiming")) } catch (_: Exception) { }
                }
            }
        }

    private fun youtubeChatMessageDelegate(tab: Tab): WebExtension.MessageDelegate =
        object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                if (port.sender.session !== tab.session || !youtubeChatPending.containsKey(tab.id)) {
                    try { port.disconnect() } catch (_: Exception) { }
                    return
                }
                youtubeChatPorts.remove(tab.id)?.let {
                    youtubeChatInFlightTabs.remove(tab.id)
                    try { it.disconnect() } catch (_: Exception) { }
                }
                youtubeChatPorts[tab.id] = port
                if (diagOn) diagEvent("直播聊天：页面连接建立 标签=${tab.id.take(8)} 有挂起命令=${youtubeChatPending.containsKey(tab.id)}")
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        val data = message as? JSONObject ?: return
                        if (data.optString("type") != "youtubeChatResult") return
                        runOnUiThread {
                            if (isDestroyed) return@runOnUiThread
                            if (youtubeChatPorts[tab.id] !== port) {
                                if (diagOn) diagEvent("直播聊天：回报来自旧连接，已忽略 标签=${tab.id.take(8)}")
                                return@runOnUiThread
                            }
                            youtubeChatInFlightTabs.remove(tab.id)
                            val expanded = data.optBoolean("expanded")
                            if (diagOn) {
                                diagEvent("直播聊天：收到页面回报 标签=${tab.id.take(8)} success=${data.optBoolean("success")} expanded=$expanded error=${data.optString("error", "")}")
                            }
                            if (data.optBoolean("success")) {
                                if (expanded) youtubeChatExpandedTabs.add(tab.id) else youtubeChatExpandedTabs.remove(tab.id)
                                if (tab === current) Toast.makeText(this@BrowserActivity,
                                    if (expanded) "已在直播下方展开实时聊天" else "已收起直播实时聊天", Toast.LENGTH_SHORT).show()
                                if (!expanded) maybeDisableYoutubeChatExtension()
                            } else {
                                youtubeChatExpandedTabs.remove(tab.id)
                                if (tab === current) Toast.makeText(this@BrowserActivity,
                                    data.optString("error", "无法展开直播实时聊天"), Toast.LENGTH_LONG).show()
                                maybeDisableYoutubeChatExtension()
                            }
                            // 用户在上一条命令执行期间又点了聊天：等上一条回报后再发送最新目标。
                            val next = youtubeChatPending.remove(tab.id)
                            if (next != null) {
                                try {
                                    port.postMessage(next)
                                    youtubeChatInFlightTabs.add(tab.id)
                                } catch (_: Exception) {
                                    youtubeChatPending[tab.id] = next
                                }
                            }
                        }
                    }
                    override fun onDisconnect(port: WebExtension.Port) {
                        if (youtubeChatPorts[tab.id] === port) {
                            youtubeChatPorts.remove(tab.id)
                            youtubeChatInFlightTabs.remove(tab.id)
                            if (diagOn) runOnUiThread { diagEvent("直播聊天：页面连接断开 标签=${tab.id.take(8)}") }
                            maybeDisableYoutubeChatExtension()
                        }
                    }
                })
                youtubeChatPending.remove(tab.id)?.let { pending ->
                    try {
                        port.postMessage(pending)
                        youtubeChatInFlightTabs.add(tab.id)
                    } catch (_: Exception) {
                        youtubeChatPending[tab.id] = pending
                    }
                }
            }
        }

    // ───────────────────────── 翻译（地址框里的“译”按钮） ─────────────────────────

    private fun translateButtonShown(): Boolean =
        ::translateButton.isInitialized && translateButton.visibility == View.VISIBLE

    /** 按当前标签的状态刷新“译”按钮：没打开或正在输入网址时隐藏；样子没变就不重画。 */
    private fun updateTranslateBar() {
        if (!::translateButton.isInitialized) return
        val tab = current
        val show = tab != null && tab.url != null && tab.id in translateBarTabs && !urlInput.hasFocus()
        val visibility = if (show) View.VISIBLE else View.GONE
        if (translateButton.visibility != visibility) {
            translateButton.visibility = visibility
            syncTranslateSlot()
        }
        if (tab == null || !show) return
        val state = translateState[tab.id] ?: 0
        if (state == translateIconState) return
        translateIconState = state
        // 0 未翻译：白底黑字；1 翻译中：蓝色省略号；2 已翻译：蓝底白字
        translateButton.text = when (state) {
            1 -> "…"
            3 -> "!"
            else -> "译"
        }
        translateButton.setTextColor(
            when (state) {
                1 -> BLUE
                2 -> Color.WHITE
                3 -> Color.rgb(217, 48, 37)
                else -> INK
            }
        )
        translateButton.background = InsetDrawable(rounded(if (state == 2) BLUE else Color.WHITE, 8), dp(3), dp(6), dp(3), dp(6))
        translateButton.contentDescription = when (state) {
            1 -> "停止翻译"
            2 -> "显示原文"
            3 -> "重试失败部分"
            else -> "翻译"
        }
    }

    /** “译”按钮出现 / 消失时，给它和耗时文字让位。 */
    private fun syncTranslateSlot() {
        if (!::translateButton.isInitialized) return
        val params = pageTimeText.layoutParams as FrameLayout.LayoutParams
        val end = dp(44) + if (translateButtonShown()) dp(36) else 0
        if (params.marginEnd != end) {
            params.marginEnd = end
            pageTimeText.layoutParams = params
        }
        updateUrlPadding(urlInput.hasFocus())
        updatePageTime(current)
    }

    private fun showTranslateMenu() {
        val tab = current ?: return
        val popup = PopupMenu(this, translateButton, Gravity.END)
        popup.menu.add(0, 0, 0, "源语言：" + languageName(translateSourceLang[tab.id] ?: "")).isEnabled = false
        popup.menu.add(0, 1, 1, "翻译为：" + translateTargetLabel(BrowserPrefs.translateTarget(this)))
        if (translateState[tab.id] != null) popup.menu.add(0, 3, 2, "显示原文")
        popup.menu.add(0, 2, 3, "关闭翻译")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> chooseTranslateTarget()
                2 -> closeTranslateBar()
                3 -> if (tab === current) stopTranslation(tab)
            }
            true
        }
        popup.show()
    }

    /**
     * 【排查记号 81/82：翻译或直播聊天出问题，先查这里】
     * 这个标签开始加载一个新网页（含刷新、点链接）时，旧网页上的翻译 / 聊天已经不存在：
     * 马上清状态、取消未完成的注入和待发命令，没有别的标签在用就停用扩展。
     */
    private fun releaseBuiltInsForNewPage(tab: Tab) {
        // 旧页面的入口脚本和未完成的注入都作废；新页面要用户再点一次才会注入
        translationInjector.cancel(tab.id)
        youtubeChatInjector.cancel(tab.id)
        translationPorts.remove(tab.id)?.let { try { it.disconnect() } catch (_: Exception) { } }
        youtubeChatPorts.remove(tab.id)?.let { try { it.disconnect() } catch (_: Exception) { } }
        if (tab.id in translateBarTabs || tab.id in translateState) {
            resetTranslateState(tab.id)
            if (tab === current) updateTranslateBar()
            maybeDisableTranslationExtension()
        }
        val hadPending = youtubeChatPending.remove(tab.id) != null
        val hadWaiter = youtubeChatActivationWaiters.remove(tab.id) != null
        val wasInFlight = youtubeChatInFlightTabs.remove(tab.id)
        val wasExpanded = youtubeChatExpandedTabs.remove(tab.id)
        if (hadPending || hadWaiter || wasInFlight || wasExpanded) maybeDisableYoutubeChatExtension()
    }

    private fun cancelTranslationRequests(tabId: String) {
        val workers = translationWorkers.remove(tabId) ?: return
        workers.toList().forEach { job ->
            synchronized(job) {
                job.cancelled = true
                job.thread?.let { TranslationService.cancel(it) }
            }
        }
    }

    private fun resetTranslateState(tabId: String) {
        cancelTranslationRequests(tabId)
        translateBarTabs.remove(tabId)
        translateState.remove(tabId)
        translateGen.remove(tabId)
        translateSourceLang.remove(tabId)
        translationPendingCommands.remove(tabId)
    }

    /** 菜单“翻译”：显示“译”按钮并立即翻译当前网页；正在翻译或已翻译时不重复发起。 */
    private fun openTranslateBar() {
        val tab = current ?: return
        if (tab.url == null) return
        translateBarTabs.add(tab.id)
        updateTranslateBar()
        // 长按不容易发现：第一次打开时提示一次
        val hints = getSharedPreferences("ui_hints", MODE_PRIVATE)
        if (!hints.getBoolean("translate_button", false)) {
            hints.edit().putBoolean("translate_button", true).apply()
            Toast.makeText(this, "点地址栏里的“译”切换原文 / 译文，长按选语言或关闭", Toast.LENGTH_LONG).show()
        }
        if (translateState[tab.id] == null) startTranslation(tab)
    }

    private fun closeTranslateBar() {
        val tab = current ?: return
        cancelTranslationRequests(tab.id)
        translateBarTabs.remove(tab.id)
        translationPendingCommands.remove(tab.id)
        // 恢复原文、断开网页观察并清掉页面里的缓存
        try { translationPorts[tab.id]?.postMessage(JSONObject().put("type", "close")) } catch (_: Exception) { }
        translateGen.remove(tab.id)
        translateState.remove(tab.id)
        translateSourceLang.remove(tab.id)
        if (translateBarTabs.isEmpty()) TranslationService.clearCache()
        updateTranslateBar()
        maybeDisableTranslationExtension()
    }

    private fun onTranslateButton() {
        val tab = current ?: return
        when (translateState[tab.id]) {
            1, 2 -> stopTranslation(tab)
            3 -> retryTranslation(tab)
            else -> startTranslation(tab)
        }
    }

    /** 停止并恢复原文：取消请求、丢掉待发命令，脚本没连上也要把按钮复位。 */
    private fun stopTranslation(tab: Tab) {
        cancelTranslationRequests(tab.id)
        translationPendingCommands.remove(tab.id)
        translateGen.remove(tab.id)
        translateState.remove(tab.id)
        try { translationPorts[tab.id]?.postMessage(JSONObject().put("type", "restore")) } catch (_: Exception) { }
        updateTranslateBar()
    }

    private fun retryTranslation(tab: Tab) {
        val port = translationPorts[tab.id] ?: return startTranslation(tab)
        try {
            port.postMessage(JSONObject().put("type", "retry"))
            translateState[tab.id] = 1
            updateTranslateBar()
        } catch (_: Exception) {
            translationFailed(tab, "翻译通道已断开")
        }
    }

    private fun startTranslation(tab: Tab) {
        // 上一轮（比如换目标语言前）的请求不再需要
        cancelTranslationRequests(tab.id)
        val gen = ++nextTranslateGen
        translateGen[tab.id] = gen
        val command = JSONObject()
            .put("gen", gen)
            .put("type", "translate")
            .put("engine", BrowserPrefs.translateEngine(this))
            .put("target", BrowserPrefs.translateTarget(this))
        val port = translationPorts[tab.id]
        if (port != null && !translationDisabling) {
            try {
                port.postMessage(command)
                translateState[tab.id] = 1
                updateTranslateBar()
            } catch (_: Exception) {
                Toast.makeText(this, "无法启动网页翻译", Toast.LENGTH_SHORT).show()
            }
            return
        }
        // 只有用户真正点击“翻译”才启用扩展；等待当前网页建立 Native Messaging 端口后发送命令。
        translationPendingCommands[tab.id] = command
        translateState[tab.id] = 1
        updateTranslateBar()
        ensureTranslationExtension(
            onReady = {
                // 用户可能在扩展启用过程中关闭了翻译；此时不保留一个无用的已启用扩展。
                if (tab.id !in translateBarTabs) {
                    translationPendingCommands.remove(tab.id)
                    translateState.remove(tab.id)
                    maybeDisableTranslationExtension()
                } else {
                    deliverTranslation(tab)
                }
            },
            onFailure = {
                translationPendingCommands.remove(tab.id)
                translateState.remove(tab.id)
                if (tab === current) updateTranslateBar()
            }
        )
    }

    private fun chooseTranslateTarget() {
        val tab = current ?: return
        val labels = TRANSLATE_LANGS.map { it.second }.toTypedArray()
        val selected = TRANSLATE_LANGS.indexOfFirst { it.first == BrowserPrefs.translateTarget(this) }.coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("翻译为")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                dialog.dismiss()
                val code = TRANSLATE_LANGS[which].first
                if (code != BrowserPrefs.translateTarget(this)) {
                    BrowserPrefs.setTranslateTarget(this, code)
                    // 已经翻译过（或正在翻译）：按新语言重新翻译一次，只由这次点选触发
                    if (translateState[tab.id] != null && tab === current) startTranslation(tab) else updateTranslateBar()
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun translateTargetLabel(code: String): String =
        TRANSLATE_LANGS.firstOrNull { it.first == code }?.second ?: code

    /** 网页声明的语言（html 的 lang）转成中文名；没有或认不出来就显示“自动检测”（翻译接口会自己判断源语言）。 */
    private fun languageName(tag: String): String {
        if (tag.isBlank()) return "自动检测"
        val name = Locale.forLanguageTag(tag.replace('_', '-')).getDisplayLanguage(Locale.SIMPLIFIED_CHINESE)
        return if (name.isBlank()) "自动检测" else name
    }

    /** 扩展已启用：页面连着就直接发挂起的命令，否则只往这个标签注入入口脚本，连上后由 onConnect 发送。 */
    private fun deliverTranslation(tab: Tab) {
        if (tab.id !in translationPendingCommands) return
        val port = translationPorts[tab.id]
        if (port != null) {
            val command = translationPendingCommands.remove(tab.id) ?: return
            try { port.postMessage(command) } catch (_: Exception) { translationFailed(tab, "翻译通道已断开") }
            return
        }
        val session = tab.session
        if (session == null) {
            translationFailed(tab, "当前没有打开的网页")
            return
        }
        // 这个标签的翻译入口脚本只认这一次设置的委托
        translationExtension?.let {
            session.webExtensionController.setMessageDelegate(it, translationMessageDelegate(tab), TRANSLATION_NATIVE_APP)
        }
        translationInjector.inject(tab.id, session) { reason -> translationFailed(tab, reason) }
    }

    private fun translationFailed(tab: Tab, reason: String) {
        translationPendingCommands.remove(tab.id)
        translateState.remove(tab.id)
        if (tab === current) {
            updateTranslateBar()
            Toast.makeText(this, "无法翻译这个页面：$reason", Toast.LENGTH_LONG).show()
        }
    }

    /** 只在 GeckoView 报告扩展进程启动已被禁用时提示；用户选择后不自动重复弹出。 */
    private fun showExtensionProcessRecoveryPrompt() {
        if (!isStarted || isFinishing || isDestroyed ||
            !BrowserExtensions.needsRecoveryPrompt() ||
            extensionProcessRecoveryDialog?.isShowing == true) return

        val dialog = AlertDialog.Builder(this)
            .setTitle("扩展进程已停止")
            .setMessage(
                "GeckoView 检测到扩展进程多次崩溃或被系统终止，已暂时禁止继续启动。扩展功能可能无法使用。\n\n" +
                    "你可以手动恢复；浏览器不会自动重试。"
            )
            .setNegativeButton("暂不恢复") { _, _ ->
                BrowserExtensions.deferRecoveryPrompt()
                extensionProcessRecoveryDialog = null
            }
            .setPositiveButton("恢复扩展") { _, _ ->
                extensionProcessRecoveryDialog = null
                recoverExtensionProcess()
            }
            .create()
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        extensionProcessRecoveryDialog = dialog
        dialog.setOnDismissListener {
            if (extensionProcessRecoveryDialog === dialog) extensionProcessRecoveryDialog = null
        }
        dialog.show()
    }

    /** 只由用户点击触发：恢复弹窗里的按钮，或主菜单里的“恢复扩展进程”。 */
    private fun recoverExtensionProcess() {
        BrowserExtensions.recoveryRequested()
        extensionController.enableExtensionProcessSpawning()
        Toast.makeText(this, "已请求恢复扩展进程", Toast.LENGTH_SHORT).show()
    }

    /** 扩展枚举不是当前网页运行所必需；当前标签导航期间先延后，后台标签不抢占前台优先级。 */
    private fun requestInstalledExtensionsLoad() {
        extensionsLoadPending = true
        backgroundTaskScheduler.enqueueCancellable(
            "extensions-refresh",
            BackgroundTaskScheduler.Priority.EXTENSION_REFRESH
        ) { control, done ->
            if (isDestroyed || control.isCancelled()) {
                done()
                return@enqueueCancellable
            }
            extensionsLoadPending = false
            loadInstalledExtensions({
                runOnUiThread {
                    if (control.isCancelled()) {
                        extensionsLoadPending = true
                        done()
                        if (isStarted) requestInstalledExtensionsLoad()
                    } else {
                        done()
                    }
                }
            }, { control.isCancelled() })
        }
    }

    /** 当前网页开始导航时中止正在进行的图标请求，并将它放回待处理队列。 */
    private fun pauseIconFetchForPageLoad() {
        val active = iconFetchCurrent ?: return
        iconsWanted[active.first] = active.second
        iconFetchControl?.cancel()
    }

    /** 取消书签 / 历史页图标请求；完成回调会把任务重新排队。 */
    private fun pauseListIconFetchForPageLoad() {
        listIconFetchControl?.cancel()
    }

    /** 当前标签停止后再启动延后的非必要工作；后台标签加载不阻塞前台。完全由 Gecko 回调驱动。 */
    private var sessionStateSerializationQueued = false

    private fun requestSessionStateSerialization() {
        if (sessionStateSerializationQueued || isDestroyed) return
        // 已经序列化过的（sessionStateJson 非空）跳过；dirty 要等落盘后才清
        // 当前标签不提前序列化：一滚动快照就过期；退后台时 saveAsync 会在后台线程处理它
        val tab = tabs.firstOrNull {
            it !== current && it.sessionStateDirty && it.sessionState != null && it.sessionStateJson == null
        } ?: return
        sessionStateSerializationQueued = true
        backgroundTaskScheduler.enqueue(
            "session-state-serialize:" + tab.id,
            BackgroundTaskScheduler.Priority.MAINTENANCE
        ) { done ->
            tabStore.serializeSessionStateAsync(tab) {
                runOnUiThread {
                    sessionStateSerializationQueued = false
                    done()
                }
            }
        }
    }

    private fun runDeferredBackgroundWorkIfIdle() {
        val loading = externalChoicePending || tabs.any { it.loading }
        backgroundTaskScheduler.setForegroundLoading(loading)
        if (loading) return
        requestSessionStateSerialization()
        if (extensionsLoadPending) requestInstalledExtensionsLoad()
        if (startPageShowing() && iconsWanted.isNotEmpty()) fetchWantedIcons()
        if (listMode != LIST_NONE && iconQueue.isNotEmpty()) pumpIcons()
    }

    private fun loadInstalledExtensions(
        onComplete: (() -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ) {
        extensionController.list().accept(
            GeckoResult.Consumer<List<WebExtension>?> { extensions ->
                if (isDestroyed || isCancelled()) {
                    onComplete?.invoke()
                    return@Consumer
                }
                extensionHidden = BrowserPrefs.extensionHidden(this)
                for (old in installedExtensions.values) {
                    old.setActionDelegate(null)
                    old.setTabDelegate(null)
                    for (tab in tabs) tab.session?.webExtensionController?.setActionDelegate(old, null)
                }
                installedExtensions.clear()
                sortedExtensionsCache = null
                extensionDefaults.clear()
                extensionSessionActions.clear()
                // 扩展更新后图标地址可能不变、内容变了：丢掉按地址缓存的位图和按钮上的记号
                extensionIconCache.evictAll()
                for (button in extensionActionViews.values) button.getChildAt(0)?.tag = null
                val builtInsToDisable = ArrayList<WebExtension>()
                for (extension in extensions.orEmpty()) {
                    if (extension.id == TRANSLATION_EXTENSION_ID) {
                        translationExtension = extension
                        if (!translationRequested && extension.metaData.enabled) builtInsToDisable.add(extension)
                        continue
                    }
                    if (extension.id == YOUTUBE_CHAT_EXTENSION_ID) {
                        youtubeChatExtension = extension
                        if (!youtubeChatRequested && extension.metaData.enabled) builtInsToDisable.add(extension)
                        continue
                    }
                    // 视频诊断扩展由 VideoDiag 自己管，不算用户扩展
                    if (extension.id == VideoDiag.ID) continue
                    if (!extension.metaData.enabled) continue
                    installedExtensions[extension.id] = extension
                    extensionDefaults[extension.id] = ExtensionActions()
                    extension.setActionDelegate(extensionActionDelegate)
                    extension.setTabDelegate(extensionTabDelegate)
                }
                BrowserPrefs.setUserExtensionsMayBeEnabled(applicationContext, installedExtensions.isNotEmpty())
                // 之前没有扩展时没告诉过内核哪个是活动标签，这里补上
                if (installedExtensions.isNotEmpty()) {
                    for (tab in tabs) {
                        val session = tab.session ?: continue
                        if (!tab.awaitingOpen) extensionController.setTabActive(session, tab === current)
                    }
                }
                current?.takeIf { it.session != null && !it.awaitingOpen }?.session?.let {
                    activateSessionExtensionActions(it)
                }
                renderExtensionActions()
                if (builtInsToDisable.isEmpty()) {
                    if (!translationRequested && !youtubeChatRequested) syncBuiltinIdleFlag()
                    onComplete?.invoke()
                } else {
                    var remaining = builtInsToDisable.size
                    for (extension in builtInsToDisable) {
                        extensionController.disable(extension, WebExtensionController.EnableSource.APP).accept(
                            GeckoResult.Consumer<WebExtension> { disabled ->
                                if (isCancelled()) {
                                    remaining--
                                    if (remaining == 0) onComplete?.invoke()
                                    return@Consumer
                                }
                                if (extension.id == TRANSLATION_EXTENSION_ID) translationExtension = disabled
                                else if (extension.id == YOUTUBE_CHAT_EXTENSION_ID) youtubeChatExtension = disabled
                                remaining--
                                if (remaining == 0 && !translationRequested && !youtubeChatRequested) syncBuiltinIdleFlag()
                                if (remaining == 0 && !isDestroyed) onComplete?.invoke()
                            },
                            GeckoResult.Consumer<Throwable?> { error ->
                                if (isCancelled()) {
                                    remaining--
                                    if (remaining == 0) onComplete?.invoke()
                                    return@Consumer
                                }
                                if (!isDestroyed) Toast.makeText(
                                    this, "无法停用旧版网页组件：${error?.message ?: "未知错误"}", Toast.LENGTH_LONG
                                ).show()
                                remaining--
                                if (remaining == 0 && !isDestroyed) onComplete?.invoke()
                            }
                        )
                    }
                }
            },
            GeckoResult.Consumer<Throwable?> { error ->
                if (isDestroyed || isCancelled()) {
                    onComplete?.invoke()
                    return@Consumer
                }
                renderExtensionActions()
                if (error != null) Toast.makeText(this, "读取扩展列表失败：${error.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                onComplete?.invoke()
            }
        )
    }

    /**
     * 扩展 Action 的会话级回调只绑定当前前台标签。
     * 扩展全局委托仍保留，保证扩展自身的全局动作和新建标签能力；
     * 后台标签不再持续向 Activity 回传工具栏动作状态。
     */
    private fun activateSessionExtensionActions(session: GeckoSession) {
        // 还在等新网页提交：切标签、读完扩展列表等路径也不能提前接上
        if (tabs.any { it.holdExtensionActions && it.session === session }) return
        for (extension in installedExtensions.values) {
            session.webExtensionController.setActionDelegate(extension, extensionActionDelegate)
        }
    }

    /** 新网页已提交（或这次加载不会换页了）：补接扩展角标回调。后台标签等切回时由 selectTab 接。 */
    private fun releaseExtensionActions(tab: Tab) {
        if (!tab.holdExtensionActions) return
        tab.holdExtensionActions = false
        if (tab === current) tab.session?.let { activateSessionExtensionActions(it) }
    }

    private fun deactivateSessionExtensionActions(session: GeckoSession) {
        for (extension in installedExtensions.values) {
            session.webExtensionController.setActionDelegate(extension, null)
        }
        extensionSessionActions.remove(session)
    }

    private fun sortedExtensions(): List<WebExtension> = sortedExtensionsCache
        ?: installedExtensions.values.sortedBy { it.metaData.name ?: it.id }.also { sortedExtensionsCache = it }

    /** 当前标签下某个扩展的浏览器动作（browser = true）或页面动作；没有或未启用返回 null。 */
    private fun currentExtensionAction(extension: WebExtension, browser: Boolean): WebExtension.Action? {
        val override = current?.session?.let { extensionSessionActions[it]?.get(extension.id) }
        val defaults = extensionDefaults[extension.id]
        val action = if (browser) resolveExtensionAction(override?.browser, defaults?.browser)
        else resolveExtensionAction(override?.page, defaults?.page)
        return action?.takeIf { it.enabled == true }
    }

    /** 收进主菜单的扩展动作：只在打开菜单 / 导出诊断时收集。 */
    private fun collectExtensionMenuActions() {
        extensionMenuActions.clear()
        for (extension in sortedExtensions()) {
            if (extension.id !in extensionHidden) continue
            currentExtensionAction(extension, true)?.let { extensionMenuActions.add(extension to it) }
            currentExtensionAction(extension, false)?.let { extensionMenuActions.add(extension to it) }
        }
    }

    /** 切换标签 / 扩展列表变化时：把工具栏按钮整组对到当前标签。 */
    private fun renderExtensionActions() {
        if (!::extensionActionRow.isInitialized) return
        // 没有扩展、也没有要移除的旧按钮：什么都不做
        if (installedExtensions.isEmpty() && extensionActionViews.isEmpty()) return
        val extensions = sortedExtensions()
        // 只移除已经不存在（卸载 / 停用 / 收进菜单）的扩展按钮；其余原位复用
        val wantedKeys = HashSet<String>()
        for (extension in extensions) {
            if (extension.id in extensionHidden) continue
            wantedKeys.add("${extension.id}:browser")
            wantedKeys.add("${extension.id}:page")
        }
        for (key in extensionActionViews.keys.filter { it !in wantedKeys }) {
            extensionActionViews.remove(key)?.let { extensionActionRow.removeView(it) }
        }
        extensionActionAnchors.clear()
        for (extension in extensions) applyExtensionButtons(extension)
        // 扩展更新后名称可能变了：只挪动顺序不对的按钮
        var index = 0
        for (extension in extensions) {
            for (key in arrayOf("${extension.id}:browser", "${extension.id}:page")) {
                val button = extensionActionViews[key] ?: continue
                if (extensionActionRow.indexOfChild(button) != index) {
                    extensionActionRow.removeView(button)
                    extensionActionRow.addView(button, index)
                }
                index++
            }
        }
        updateExtensionBarVisibility()
    }

    /** 某一个扩展的状态变了：只更新它自己的按钮。 */
    private fun refreshExtensionAction(changed: WebExtension) {
        if (!::extensionActionRow.isInitialized) return
        val extension = installedExtensions[changed.id] ?: return
        applyExtensionButtons(extension)
        updateExtensionBarVisibility()
    }

    private fun applyExtensionButtons(extension: WebExtension) {
        if (extension.id in extensionHidden) return
        applyExtensionButton(extension, true)
        applyExtensionButton(extension, false)
    }

    private fun applyExtensionButton(extension: WebExtension, browser: Boolean) {
        val key = extension.id + if (browser) ":browser" else ":page"
        val action = currentExtensionAction(extension, browser)
        var button = extensionActionViews[key]
        if (action == null) {
            if (button != null) {
                extensionActionViews.remove(key)
                extensionActionRow.removeView(button)
            }
            if (browser) extensionActionAnchors.remove(extension.id)
            return
        }
        if (button == null) {
            button = FrameLayout(this).also {
                it.tag = key
                it.clipChildren = false
                it.clipToPadding = false
                it.background = ripple(20)
            }
            extensionActionRow.addView(button, extensionButtonIndex(key), LinearLayout.LayoutParams(dp(36), dp(36)))
            extensionActionViews[key] = button
        }
        updateExtensionActionButton(button, extension, action)
        if (browser) extensionActionAnchors[extension.id] = button
    }

    /** 新按钮应该插在第几个：数一数排在它前面的现有按钮。 */
    private fun extensionButtonIndex(key: String): Int {
        var index = 0
        for (extension in sortedExtensions()) {
            for (candidate in arrayOf("${extension.id}:browser", "${extension.id}:page")) {
                if (candidate == key) return index
                if (candidate in extensionActionViews) index++
            }
        }
        return index
    }

    private fun updateExtensionBarVisibility() {
        val wanted = if (extensionActionViews.isEmpty()) View.GONE else View.VISIBLE
        if (extensionActionBar.visibility != wanted) extensionActionBar.visibility = wanted
    }

    private fun resolveExtensionAction(override: WebExtension.Action?, defaultAction: WebExtension.Action?): WebExtension.Action? = when {
        override != null && defaultAction != null -> override.withDefault(defaultAction)
        override != null -> override
        else -> defaultAction
    }

    private fun updateExtensionActionButton(
        button: FrameLayout,
        extension: WebExtension,
        action: WebExtension.Action
    ) {
        val title = action.title?.takeIf { it.isNotBlank() } ?: extension.metaData.name ?: extension.id
        if (button.contentDescription != title) button.contentDescription = title
        // 只更新点击动作，不触碰图标视图；数字变化不会导致图标重绘。
        button.setOnClickListener { clickExtensionAction(button, extension, action) }
        updateExtensionActionIcon(button, extension, action.icon ?: extension.metaData.icon)
        updateExtensionActionBadge(button, action)
    }

    /**
     * 点扩展按钮。扩展只认“有会话的活动标签”：起始页没有会话（`GeckoSession`），点了 Gecko 里会报
     * nativeTab is null、不会弹窗，所以起始页上只提示、不触发。
     */
    private fun clickExtensionAction(anchor: View, extension: WebExtension, action: WebExtension.Action) {
        val tab = current
        if (tab == null || tab.session == null || tab.awaitingOpen) {
            if (diagOn) diagEvent("点击扩展图标 ${extension.id}：当前是起始页或会话未就绪，未触发")
            Toast.makeText(this, "请先打开一个网页，再使用扩展", Toast.LENGTH_SHORT).show()
            return
        }
        if (diagOn) diagEvent("点击扩展图标 ${extension.id}")
        extensionPopupAnchor = anchor
        releaseExtensionActions(tab)
        action.click()
    }

    /** 图标独立更新：只有扩展真正换了图标资源时才解码并替换 ImageView。 */
    private fun updateExtensionActionIcon(button: FrameLayout, extension: WebExtension, icon: Image) {
        val iconView = (button.getChildAt(0) as? ImageView) ?: ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            isDuplicateParentStateEnabled = true
        }.also {
            // 格子 36dp，图标 20dp 水平垂直居中（两边各留 8dp，和刷新按钮的图标中心对齐）；角标贴在格子右上角
            button.addView(it, 0, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }
        // 扩展每次更新都给新的 Image 对象；按实际要解码的图片地址认，地址没变就不重新解码
        val size = dp(20)
        val key = extensionIconKey(icon, size)
        if (iconView.tag == key) return
        iconView.tag = key
        val cached = extensionIconCache.get(key)
        if (cached != null) {
            iconView.setImageBitmap(cached)
            return
        }
        if (diagOn) diagEvent("解码扩展图标 ${extension.id}")
        icon.getBitmap(size).accept(
            GeckoResult.Consumer<Bitmap> { bitmap ->
                if (!isDestroyed && bitmap != null) {
                    extensionIconCache.put(key, bitmap)
                    if (iconView.parent === button && iconView.tag == key) iconView.setImageBitmap(bitmap)
                }
            },
            // 解码失败：清掉记号，扩展下一次更新时还能再试
            GeckoResult.Consumer<Throwable?> { if (iconView.tag == key) iconView.tag = null }
        )
    }

    private fun extensionIconKey(icon: Image, size: Int): Any = runCatching {
        (imageCollectionField?.get(icon) as? ImageResource.Collection)?.getBest(size)?.src
    }.getOrNull() ?: icon

    /** 徽标独立更新：只修改数字 / 徽标样式，不访问或重绘图标 ImageView。 */
    private fun updateExtensionActionBadge(button: FrameLayout, action: WebExtension.Action) {
        val badgeText = action.badgeText?.takeIf { it.isNotBlank() }
        var badge = button.findViewWithTag<TextView>("extension-badge")
        if (badgeText == null) {
            // 刷新导航期间的空值可能只是扩展状态重置，不应立即抹掉用户看到的计数。
            if (current?.id?.let { it in refreshingTabs } == true) return
            if (badge != null && badge.visibility != View.GONE) badge.visibility = View.GONE
            return
        }
        if (badge == null) {
            badge = TextView(this).apply {
                tag = "extension-badge"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(2), 0, dp(2), 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            button.addView(badge, FrameLayout.LayoutParams(
                dp(16), dp(16), Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(7)
                marginEnd = dp(2)
            })
        }
        val shownText = badgeText.take(4)
        if (badge.text.toString() != shownText) {
            badge.text = shownText
            // 宽高固定时改文字只重画；只有需要的宽度变了才重新布局
            val width = (kotlin.math.ceil(badge.paint.measureText(shownText)).toInt() + dp(4))
                .coerceIn(dp(16), dp(26))
            val params = badge.layoutParams
            if (params.width != width) {
                params.width = width
                badge.layoutParams = params
            }
        }
        val textColor = action.badgeTextColor ?: Color.WHITE
        if (badge.currentTextColor != textColor) badge.setTextColor(textColor)
        val backgroundColor = action.badgeBackgroundColor ?: BLUE
        val currentBackgroundColor = (badge.background as? GradientDrawable)?.color?.defaultColor
        if (currentBackgroundColor != backgroundColor) badge.background = rounded(backgroundColor, 10)
        if (badge.visibility != View.VISIBLE) badge.visibility = View.VISIBLE
    }

    /** 扩展弹窗收尾：清掉状态、释放视图和会话。弹窗被关掉、显示失败、残留状态都走这里。 */
    private fun releaseExtensionPopup(session: GeckoSession) {
        if (extensionPopupSession !== session) return
        diagEvent("弹窗已关闭或被清理")
        val view = extensionPopupView
        extensionPopup = null
        extensionPopupSession = null
        extensionPopupId = null
        extensionPopupAnchor = null
        extensionPopupView = null
        try { view?.releaseSession() } catch (_: Exception) { }
        try { session.close() } catch (_: Exception) { }
    }

    private fun isWebUrl(url: String) =
        url.startsWith("http://", true) || url.startsWith("https://", true)

    private fun openFromExtensionPopup(url: String) {
        // 等内核回调返回后再关弹窗会话
        window.decorView.post {
            if (isDestroyed) return@post
            val envId = current?.envId ?: return@post
            extensionPopup?.dismiss()
            openTab(envId, url)
        }
    }

    private fun toggleExtensionPopup(extension: WebExtension, force: Boolean): GeckoResult<GeckoSession>? {
        val existing = extensionPopupSession
        if (existing != null) {
            if (extensionPopup?.isShowing == true) {
                if (force && extensionPopupId == extension.id) return GeckoResult.fromValue(existing)
                extensionPopup?.dismiss()
                if (!force) return null
            } else {
                // 上一次没有真正显示出来（显示失败或已被系统收掉）留下的残留：清掉，当作没有弹窗，
                // 否则之后每次点击都会被当成“关闭弹窗”而什么也不显示
                releaseExtensionPopup(existing)
            }
        }
        if (current == null) return null
        val session = GeckoSession()
        val view = GeckoView(this).apply { setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW) }
        val width = minOf(dp(360), resources.displayMetrics.widthPixels - dp(24)).coerceAtLeast(dp(240))
        val height = minOf(dp(480), resources.displayMetrics.heightPixels - dp(160)).coerceAtLeast(dp(240))
        val popup = PopupWindow(view, width, height, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.WHITE))
            elevation = dp(12).toFloat()
            isOutsideTouchable = true
            setOnDismissListener { releaseExtensionPopup(session) }
        }
        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) {
                if (extensionPopupSession === session) extensionPopup?.dismiss()
            }
        })
        // 弹窗会话不属于任何账号：里面要打开网页时拦下，改到当前账号的标签里
        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny>? {
                if (!isWebUrl(request.uri)) return null
                if (request.hasUserGesture) openFromExtensionPopup(request.uri)
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (isWebUrl(uri)) openFromExtensionPopup(uri)
                return null
            }
        })
        session.open(Gecko.runtime(this))
        view.setSession(session)
        extensionPopup = popup
        extensionPopupSession = session
        extensionPopupView = view
        extensionPopupId = extension.id
        val anchor = extensionPopupAnchor?.takeIf { it.isAttachedToWindow }
            ?: extensionActionAnchors[extension.id]?.takeIf { it.isAttachedToWindow }
            ?: urlInput
        extensionPopupAnchor = anchor
        // 弹窗右边缘对齐按钮右边缘、紧贴按钮下方，并限制在屏幕内
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val screenW = resources.displayMetrics.widthPixels
        val margin = dp(8)
        val left = (loc[0] + anchor.width - width).coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
        var shown = try { popup.showAsDropDown(anchor, left - loc[0], 0); true } catch (_: Exception) { false }
        if (!shown) {
            // 锚点按钮不可用（刚被重建、窗口还没准备好等）：改贴在窗口右上角
            shown = try {
                popup.showAtLocation(window.decorView, Gravity.TOP or Gravity.END, dp(8), dp(72))
                true
            } catch (_: Exception) { false }
        }
        if (!shown) {
            diagEvent("弹窗显示失败")
            releaseExtensionPopup(session)
            Toast.makeText(this, "无法打开扩展弹出窗口", Toast.LENGTH_SHORT).show()
            return null
        }
        if (diagOn) diagEvent("弹窗已显示 ${extension.id}")
        // 从按钮位置向下缩放展开：一次性属性动画，播完就停
        val decor = view.rootView
        decor.pivotX = (loc[0] + anchor.width / 2f - left).coerceIn(0f, width.toFloat())
        decor.pivotY = 0f
        decor.scaleX = 0.85f
        decor.scaleY = 0.85f
        decor.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        return GeckoResult.fromValue(session)
    }

    /** 主菜单里的一个格子：图标 + 文字；不可用时保留固定位置并禁用点击。 */
    private class MenuCell(
        val id: Int, val label: String, val icon: Icon.Kind, val tint: Int,
        val enabled: Boolean = true
    )

    /**
     * 菜单：固定显示全部内置功能，按当前状态启用或置灰，不因功能可用性改变排列。
     * 第一排四个常用入口；下面固定四列网格。扩展动作统一追加在内置功能之后。
     */
    private fun showBrowserMenu(anchor: View) {
        endUrlEdit()
        collectExtensionMenuActions()
        val tab = current
        val hasPage = tab?.url != null
        val hasSession = tab?.session != null
        val chatAvailable = hasPage && !tab!!.desktop && youtubeLiveChatUrl(tab.url.orEmpty()) != null
        val desktopNow = tab != null && isDesktopShown(tab)
        val activeDownloads = DownloadCenter.items.count { it.state == DownloadItem.RUNNING }
        val topCells = listOf(
            MenuCell(MENU_BOOKMARKS, "书签", Icon.Kind.STAR_FILLED, BLUE),
            MenuCell(MENU_HISTORY, "历史记录", Icon.Kind.HISTORY, BLUE),
            MenuCell(MENU_DOWNLOADS, if (activeDownloads > 0) "下载（$activeDownloads）" else "下载", Icon.Kind.DOWNLOAD, BLUE),
            MenuCell(MENU_SETTINGS, "设置", Icon.Kind.GEAR, BLUE)
        )
        // 内置功能顺序固定。不可用项仍占据原格子，避免后续图标因页面状态变化而移动。
        val cells = arrayListOf(
            MenuCell(MENU_DESKTOP, if (desktopNow) "手机版网站" else "桌面版网站",
                if (desktopNow) Icon.Kind.PHONE else Icon.Kind.DESKTOP, INK, hasPage),
            MenuCell(MENU_JAVASCRIPT, if (tab?.noJs == true) "启用 JS" else "禁用 JS", Icon.Kind.SHIELD, if (tab?.noJs == true) BLUE else INK, hasPage),
            MenuCell(MENU_FIND, "在页面中查找", Icon.Kind.SEARCH, INK, hasPage),
            MenuCell(MENU_PAGE_SHOT, "整页长截图", Icon.Kind.DOWNLOAD, INK, hasPage && hasSession),
            MenuCell(MENU_TRANSLATE, "翻译", Icon.Kind.TRANSLATE, INK, hasPage),
            MenuCell(MENU_READER, "阅读模式", Icon.Kind.FILE, INK, hasSession),
            MenuCell(MENU_EXTRACT, "提取正文", Icon.Kind.FILE, INK, hasSession),
            MenuCell(MENU_PIP, "画中画播放", Icon.Kind.DESKTOP, INK, hasSession),
            MenuCell(MENU_YOUTUBE_CHAT, "聊天（新标签）", Icon.Kind.CHAT, INK, chatAvailable),
            MenuCell(MENU_YOUTUBE_CHAT_INLINE,
                if (tab != null && tab.id in youtubeChatExpandedTabs) "收起下方聊天" else "下方展开聊天",
                Icon.Kind.CHAT, INK, chatAvailable),
            MenuCell(MENU_RECENT_CLOSED, "最近关闭的标签页", Icon.Kind.UNDO, INK),
            MenuCell(MENU_PASSWORDS, "密码管理", Icon.Kind.KEY, INK, tab != null),
            MenuCell(MENU_EXTENSIONS, "扩展管理", Icon.Kind.PUZZLE, INK),
            MenuCell(MENU_EXT_RECOVER, "恢复扩展进程", Icon.Kind.REFRESH, INK, BrowserExtensions.canRecover()),
            MenuCell(MENU_DIAG, "导出诊断日志", Icon.Kind.FILE, INK, diagOn)
        )
        // 扩展动作放在固定内置菜单之后，扩展数量变化不会挤动内置功能的位置。
        for ((i, entry) in extensionMenuActions.withIndex()) {
            val badgeText = entry.second.badgeText?.takeIf { it.isNotBlank() }
            val name = entry.first.metaData.name ?: entry.first.id
            cells.add(MenuCell(MENU_EXT_BASE + i,
                if (badgeText != null) "$name（$badgeText）" else name,
                Icon.Kind.PUZZLE, INK, entry.second.enabled == true))
        }

        var popup: PopupWindow? = null
        val pick: (Int) -> Unit = { id ->
            popup?.dismiss()
            onBrowserMenuPick(id, anchor)
        }
        fun cellView(c: MenuCell): View = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(12), dp(4), dp(12))
            minimumHeight = dp(84)
            background = if (c.enabled) rowRipple() else null
            isEnabled = c.enabled
            isClickable = c.enabled
            if (c.enabled) setOnClickListener { pick(c.id) }
            val color = if (c.enabled) c.tint else Color.rgb(180, 185, 193)
            addView(ImageView(this@BrowserActivity).apply {
                setImageDrawable(Icon(c.icon, color, dp(24)))
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(TextView(this@BrowserActivity).apply {
                text = c.label
                textSize = 12f
                setTextColor(color)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        fun rowOf(items: List<MenuCell>): View = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for (i in 0 until MENU_COLUMNS) {
                val child = if (i < items.size) cellView(items[i]) else View(this@BrowserActivity)
                addView(child, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        box.addView(rowOf(topCells), LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(View(this).apply { setBackgroundColor(Color.rgb(229, 229, 229)) },
            LinearLayout.LayoutParams(MATCH, dp(1)).apply { setMargins(dp(8), dp(4), dp(8), dp(4)) })
        for (chunk in cells.chunked(MENU_COLUMNS)) {
            box.addView(rowOf(chunk), LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val scroll = ScrollView(this).apply { addView(box) }

        val metrics = resources.displayMetrics
        val width = minOf(dp(344), metrics.widthPixels - dp(16))
        // 内容太高（手机小屏）时限制高度，里面可以滚动
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val height = minOf(scroll.measuredHeight, metrics.heightPixels - dp(120))
        val p = PopupWindow(scroll, width, height, true)
        p.setBackgroundDrawable(rounded(Color.WHITE, 20))
        p.elevation = dp(10).toFloat()
        popup = p
        // 手机上菜单按钮在底栏最左边，弹窗左边对齐按钮；平板在最右边，右边对齐
        p.showAsDropDown(anchor, 0, 0, if (tablet) Gravity.END else Gravity.START)
    }

    /** 地址栏盾牌弹层：不在网页加载期间读取报告或启动额外任务。 */
    /** 任意标签的网页在用摄像头 / 麦克风就提示；只在设备状态变化、切换或关闭会话时调用。 */
    private fun updateRecordingBadge() {
        if (!::recordingText.isInitialized) return
        val names = LinkedHashSet<String>()
        for (t in tabs) {
            val devices = t.recording ?: continue
            if (t.session != null && t.session === t.recordingSession) names.addAll(devices.split("+"))
        }
        val text = if (names.isEmpty()) "" else "● " + names.joinToString("+")
        if (!TextUtils.equals(recordingText.text, text)) recordingText.text = text
        val visibility = if (names.isEmpty()) View.GONE else View.VISIBLE
        if (recordingText.visibility != visibility) recordingText.visibility = visibility
    }

    /** 整页长截图：内核出图 → 后台线程写临时文件 → 用户选保存位置。只在点菜单时执行。 */
    private fun saveFullPageShot() {
        if (pageShotBusy || current?.session == null) return
        pageShotBusy = true
        Toast.makeText(this, "正在截取整页…", Toast.LENGTH_SHORT).show()
        fun failed() {
            pageShotBusy = false
            Toast.makeText(applicationContext, "截图失败，网页可能太长", Toast.LENGTH_SHORT).show()
        }
        try {
            geckoView.captureFullPage().accept({ bitmap ->
                if (bitmap == null) {
                    failed()
                } else {
                    val file = File(cacheDir, PAGE_SHOT_FILE)
                    Thread {
                        val ok = try {
                            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        } catch (_: Throwable) {
                            false
                        } finally {
                            bitmap.recycle()
                        }
                        runOnUiThread {
                            if (!ok || isDestroyed || !isStarted) {
                                file.delete()
                                failed()
                            } else {
                                pageShotBusy = false
                                launchPageShotSave(file)
                            }
                        }
                    }.start()
                }
            }, { _ -> failed() })
        } catch (_: Exception) {
            failed()
        }
    }

    @Suppress("DEPRECATION")
    private fun launchPageShotSave(file: File) {
        val name = "网页长截图-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".png"
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("image/png")
            .putExtra(Intent.EXTRA_TITLE, name)
        try {
            startActivityForResult(intent, REQ_PAGE_SHOT)
        } catch (_: Exception) {
            file.delete()
            Toast.makeText(this, "无法打开保存界面", Toast.LENGTH_SHORT).show()
        }
    }

    private fun writePageShot(resultCode: Int, data: Intent?) {
        val file = File(cacheDir, PAGE_SHOT_FILE)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            file.delete()
            return
        }
        val app = applicationContext
        Thread {
            val ok = try {
                app.contentResolver.openOutputStream(uri)?.use { output ->
                    file.inputStream().use { it.copyTo(output) }
                    true
                } ?: false
            } catch (_: Exception) {
                false
            }
            file.delete()
            runOnUiThread { Toast.makeText(app, if (ok) "长截图已保存" else "保存失败", Toast.LENGTH_SHORT).show() }
        }.start()
    }

    private fun updateTrackingShield() {
        updateRecordingBadge()
        if (!::trackingShieldButton.isInitialized) return
        val tab = current
        val enabled = BrowserPrefs.trackingEnabled(this)
        val hasSite = tab?.url?.startsWith("http") == true
        val color = when {
            !hasSite || !enabled -> MUTED
            tab?.trackingProtectionExcluded == true -> Color.rgb(210, 125, 35)
            else -> Color.rgb(35, 145, 92)
        }
        if (color != shieldColor) {
            shieldColor = color
            trackingShieldButton.setImageDrawable(Icon(Icon.Kind.SHIELD, color, dp(22)))
        }
        val description = when {
            !hasSite -> "网站防护与权限"
            !enabled -> "跟踪防护已关闭"
            tab?.trackingProtectionExcluded == true -> "此网站已暂停跟踪防护"
            else -> "网站防护与权限"
        }
        if (description != shieldDescription) {
            shieldDescription = description
            trackingShieldButton.contentDescription = description
        }
    }

    private fun showCurrentTrackingPopup(anchor: View) {
        trackingPopup?.dismiss()
        val tab = current
        val url = tab?.url
        val hasSite = tab?.session != null && url?.startsWith("http") == true
        val enabled = BrowserPrefs.trackingEnabled(this)
        val host = url?.let { runCatching { Uri.parse(it).host }.getOrNull() }.orEmpty()
        val excluded = tab?.trackingProtectionExcluded == true
        val permissionAvailable = hasSite && tab?.trackingPermission?.permission ==
            GeckoSession.PermissionDelegate.PERMISSION_TRACKING
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(12))
        }
        box.addView(TextView(this).apply {
            text = "网站防护与权限"; textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(INK)
        }, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(TextView(this).apply {
            text = "跟踪防护和定位使用 Gecko 内核权限；摄像头、麦克风按账号与网站单独管理。不控制 AdGuard 广告拦截。"
            textSize = 11f
            setTextColor(MUTED)
            setPadding(0, dp(4), 0, dp(8))
        }, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(TextView(this).apply {
            text = when {
                !hasSite -> "当前不是普通网站页面"
                !enabled -> "$host · 全局防护已关闭"
                excluded -> "$host · 当前网站防护已关闭"
                else -> "$host · 防护运行中"
            }
            textSize = 12f
            setTextColor(if (enabled && hasSite && !excluded) Color.rgb(35, 130, 85) else MUTED)
            setPadding(0, dp(5), 0, dp(12))
        }, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(TextView(this).apply {
            text = if (BrowserPrefs.dohEnabled(this@BrowserActivity)) "安全 DNS（DoH）：已开启" else "安全 DNS（DoH）：未开启"
            textSize = 12f
            setTextColor(MUTED)
            setPadding(0, 0, 0, dp(8))
        }, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun addSwitch(title: String, detail: String, checked: Boolean, switchEnabled: Boolean = true, onChanged: (Boolean) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
            labels.addView(TextView(this).apply {
                text = title; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(INK)
            })
            labels.addView(TextView(this).apply {
                text = detail; textSize = 11f; setTextColor(MUTED); setPadding(0, dp(2), 0, 0)
            })
            row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Switch(this).apply {
                isChecked = checked; isEnabled = switchEnabled; contentDescription = title
                setOnCheckedChangeListener { _, value -> onChanged(value) }
            })
            box.addView(row, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        fun addDivider() {
            box.addView(View(this).apply { setBackgroundColor(Color.rgb(232, 234, 238)) },
                LinearLayout.LayoutParams(MATCH, dp(1)))
        }
        addSwitch("全局跟踪防护", "控制所有网站和所有账号环境；切换后刷新当前网页生效", enabled) { checked ->
            BrowserPrefs.setTrackingEnabled(this, checked)
            Gecko.applyTrackingProtection(this)
            updateTrackingShield()
            trackingPopup?.dismiss(); trackingPopup = null
            showCurrentTrackingPopup(anchor)
        }
        addDivider()
        addSwitch("当前网站防护",
            if (!hasSite) "打开普通网站后可单独控制"
            else if (!permissionAvailable) "当前页面暂时没有可切换的站点权限"
            else "只影响当前账号中的 $host",
            !excluded, permissionAvailable) { checked ->
            if (checked == excluded) {
                toggleCurrentSiteTrackingProtection()
                updateTrackingShield()
                trackingPopup?.dismiss(); trackingPopup = null
                showCurrentTrackingPopup(anchor)
            }
        }
        addDivider()
        fun addAction(title: String, detail: String, active: Boolean = true, parent: LinearLayout = box, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10)); alpha = if (active) 1f else 0.45f
                if (active) { background = ripple(18); setOnClickListener { action() } }
            }
            row.addView(TextView(this).apply {
                text = title; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(INK)
            })
            row.addView(TextView(this).apply {
                text = detail; textSize = 11f; setTextColor(MUTED); setPadding(0, dp(2), 0, 0)
            })
            parent.addView(row, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        addDivider()
        box.addView(TextView(this).apply {
            text = "网站权限"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(INK)
            setPadding(0, dp(10), 0, dp(4))
        }, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(TextView(this).apply {
            text = "只对当前账号的当前网站生效；更改后刷新当前网页。"
            textSize = 11f; setTextColor(MUTED); setPadding(0, 0, 0, dp(4))
        }, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        val siteOrigin = if (hasSite) SiteMediaPermissionStore.originOf(url) else null
        // 权限行固定放在“网站权限”标题下面；定位结果是异步返回的，也加到这里
        val permissionBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(permissionBox, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (tab != null && siteOrigin != null) {
            for (kind in listOf(SiteMediaPermissionStore.Kind.CAMERA, SiteMediaPermissionStore.Kind.MICROPHONE)) {
                val saved = SiteMediaPermissionStore.get(this, tab.envId, siteOrigin, kind)
                addAction("${kind.title} · ${permissionLabel(saved)}", "点击更改", parent = permissionBox) {
                    trackingPopup?.dismiss(); trackingPopup = null
                    chooseSitePermission(tab, siteOrigin, kind, saved, emptyList())
                }
            }
        } else {
            addAction("打开网站后可设置", "摄像头、麦克风、位置信息", false, permissionBox) {}
        }
        addAction("本网站防护报告", "查看拦截统计、事件分类和来源域名", hasSite) {
            trackingPopup?.dismiss(); trackingPopup = null; showCurrentSiteTrackingReport()
        }
        addAction("防护规则与 Cookie 设置", "管理防护级别、拦截类别和 Cookie 策略") {
            trackingPopup?.dismiss(); trackingPopup = null
            needEnvRefresh = true
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        var maxPopupHeight = resources.displayMetrics.heightPixels - dp(120)
        val popupScroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(
                    widthMeasureSpec,
                    View.MeasureSpec.makeMeasureSpec(maxPopupHeight, View.MeasureSpec.AT_MOST)
                )
            }
        }
        popupScroll.addView(box)
        val p = PopupWindow(popupScroll, minOf(dp(340), resources.displayMetrics.widthPixels - dp(24)),
            ViewGroup.LayoutParams.WRAP_CONTENT, true)
        maxPopupHeight = p.getMaxAvailableHeight(anchor, dp(4))
        p.setBackgroundDrawable(rounded(Color.WHITE, 18)); p.elevation = dp(12).toFloat()
        p.isOutsideTouchable = true; trackingPopup = p
        p.setOnDismissListener { if (trackingPopup === p) trackingPopup = null }
        p.showAsDropDown(anchor, 0, dp(4), Gravity.START)
        if (tab != null && siteOrigin != null) {
            // StorageController.getPermissions 是 HandlerThread API；仅在用户打开盾牌时启动一次查询。
            val queryThread = HandlerThread("SitePermissionQuery").apply { start() }
            Handler(queryThread.looper).post {
                try {
                    Gecko.runtime(this@BrowserActivity).storageController
                        .getPermissions(siteOrigin, tab.envId, false)
                        .accept({ permissions ->
                            runOnUiThread {
                                if (trackingPopup !== p || !p.isShowing || current !== tab || tab.session == null ||
                                    SiteMediaPermissionStore.originOf(tab.url) != siteOrigin) return@runOnUiThread
                                val records = permissions.orEmpty().filter {
                                    it.permission == GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION &&
                                        it.contextId == tab.envId && !it.privateMode &&
                                        SiteMediaPermissionStore.originOf(it.uri) == siteOrigin
                                }
                                val kind = SiteMediaPermissionStore.Kind.LOCATION
                                val temporary = temporaryLocationPermissions.containsKey("${tab.envId}|$siteOrigin")
                                // 应用里固定的选择优先；没有时显示内核里以前记住的决定
                                val saved = SiteMediaPermissionStore.get(this@BrowserActivity, tab.envId, siteOrigin, kind)
                                    ?: records.firstOrNull {
                                        !temporary && it.value != GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
                                    }?.let { it.value == GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW }
                                addAction("${kind.title} · ${permissionLabel(saved)}", "点击更改", parent = permissionBox) {
                                    p.dismiss()
                                    chooseSitePermission(tab, siteOrigin, kind, saved, records)
                                }
                            }
                            queryThread.quitSafely()
                        }, { _ -> queryThread.quitSafely() })
                } catch (_: Exception) {
                    queryThread.quitSafely()
                }
            }
        }
    }

    private fun permissionLabel(allowed: Boolean?): String = when (allowed) {
        true -> "允许"
        false -> "拒绝"
        null -> "每次询问"
    }

    /** 盾牌面板里改某一项权限；records 是内核里这个网站已有的定位记录。 */
    private fun chooseSitePermission(
        tab: Tab,
        origin: String,
        kind: SiteMediaPermissionStore.Kind,
        saved: Boolean?,
        records: List<GeckoSession.PermissionDelegate.ContentPermission>
    ) {
        val values = arrayOf<Boolean?>(null, true, false)
        val labels = Array(values.size) { permissionLabel(values[it]) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(kind.title)
            .setSingleChoiceItems(labels, values.indexOf(saved)) { d, which ->
                d.dismiss()
                val chosen = values[which]
                if (chosen == saved || current !== tab ||
                    SiteMediaPermissionStore.originOf(tab.url) != origin) return@setSingleChoiceItems
                if (chosen == null) SiteMediaPermissionStore.remove(this, tab.envId, origin, kind)
                else SiteMediaPermissionStore.set(this, tab.envId, origin, kind, chosen)
                if (kind == SiteMediaPermissionStore.Kind.LOCATION) {
                    forgetTemporaryLocation("${tab.envId}|$origin")
                    // 清掉内核里的旧决定，下次网页请求时按这里的选择回答
                    val storage = Gecko.runtime(this).storageController
                    for (record in records) {
                        storage.setPermission(record, GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT)
                    }
                }
                tab.session?.reload()
                Toast.makeText(this, "${kind.title}：${labels[which]}，正在刷新网页", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnDismissListener { sitePermissionDialogs.remove(dialog) }
        sitePermissionDialogs.add(dialog)
        dialog.show()
    }

    private fun locationPermissionKey(accountId: String, uri: String): String =
        "$accountId|${SiteMediaPermissionStore.originOf(uri) ?: uri}"

    private fun hasAndroidLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun isSitePermissionRequestActive(session: GeckoSession): Boolean =
        !isFinishing && !isDestroyed && isStarted && current?.session === session

    private fun isSitePermissionRequestActive(tab: Tab, session: GeckoSession): Boolean =
        tab.session === session && tab === current && isSitePermissionRequestActive(session)

    private fun handleAndroidSitePermissionRequest(
        tab: Tab,
        session: GeckoSession,
        permissions: Array<out String>?,
        callback: GeckoSession.PermissionDelegate.Callback
    ) {
        val requested = permissions?.distinct().orEmpty()
        val origin = SiteMediaPermissionStore.originOf(tab.url)
        val supported = setOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        if (requested.isEmpty() || origin == null || requested.any { it !in supported } ||
            !isSitePermissionRequestActive(tab, session) || pendingAndroidPermissionRequest != null) {
            callback.reject()
            return
        }
        // 已明确记住的网站级拒绝优先于 Android 系统权限申请，避免每次都弹系统授权框。
        val effective = requested.filterNot { permission ->
            when (permission) {
                Manifest.permission.CAMERA ->
                    SiteMediaPermissionStore.get(this, tab.envId, origin, SiteMediaPermissionStore.Kind.CAMERA) == false
                Manifest.permission.RECORD_AUDIO ->
                    SiteMediaPermissionStore.get(this, tab.envId, origin, SiteMediaPermissionStore.Kind.MICROPHONE) == false
                else -> false
            }
        }
        if (effective.isEmpty()) {
            callback.reject()
            return
        }
        val locationRequested = effective.any {
            it == Manifest.permission.ACCESS_COARSE_LOCATION || it == Manifest.permission.ACCESS_FINE_LOCATION
        }
        val locationGranted =
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val missing = effective.filter {
            it != Manifest.permission.ACCESS_COARSE_LOCATION && it != Manifest.permission.ACCESS_FINE_LOCATION &&
                checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }.toMutableList()
        if (locationRequested && !locationGranted) {
            missing.addAll(effective.filter {
                it == Manifest.permission.ACCESS_COARSE_LOCATION || it == Manifest.permission.ACCESS_FINE_LOCATION
            })
        }
        if (missing.isEmpty()) {
            callback.grant()
            return
        }
        pendingAndroidPermissionRequest = PendingAndroidPermissionRequest(session, origin, effective, callback)
        try {
            requestPermissions(missing.toTypedArray(), sitePermissionRequestCode)
        } catch (_: Exception) {
            pendingAndroidPermissionRequest = null
            callback.reject()
        }
    }

    /** 正在等用户回答的局域网访问请求：同一个请求只弹一个框。 */
    private val localAccessPending = HashMap<String, GeckoResult<Int>>()
    /** 本次运行里拒绝过的请求，不再重复弹框。不写盘。 */
    private val localAccessDenied = HashSet<String>()
    private val externalAppDenied = HashSet<String>()
    private var externalAppDialogShowing = false

    /** 内核开了局域网访问防护、网站要访问局域网或本机时才会走到这里。 */
    private fun showLocalAccessRequest(
        tab: Tab,
        session: GeckoSession,
        permission: GeckoSession.PermissionDelegate.ContentPermission
    ): GeckoResult<Int> {
        val prompt = GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
        val origin = SiteMediaPermissionStore.originOf(permission.uri)
            ?: return GeckoResult.fromValue(prompt)
        if (!isSitePermissionRequestActive(tab, session) ||
            permission.contextId != tab.envId || permission.privateMode) {
            return GeckoResult.fromValue(prompt)
        }
        if (permission.value != prompt) return GeckoResult.fromValue(permission.value)
        val third = permission.thirdPartyOrigin.orEmpty()
        val key = tab.envId + " " + origin + " " + permission.permission + " " + third
        if (key in localAccessDenied) return GeckoResult.fromValue(prompt)
        localAccessPending[key]?.let { return it }
        val (title, message) = when (permission.permission) {
            GeckoSession.PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS ->
                "访问本机服务" to "$origin 请求访问这台手机上运行的其他服务。"
            GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS ->
                "播放版权保护内容" to "$origin 请求使用本机的版权解密组件（DRM）播放视频或音频。"
            GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS ->
                "嵌入内容使用 Cookie" to "${third.ifBlank { "嵌入的网站" }} 请求在 $origin 里使用它自己的 Cookie（常用于内嵌登录），这样它能知道你在访问这个网站。"
            GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE ->
                "长期保存数据" to "$origin 请求长期保存离线数据，避免被系统自动清理。允许后不能单独撤销。"
            else -> "访问局域网" to "$origin 请求访问你局域网里的设备（比如路由器、打印机）。"
        }
        val result = GeckoResult<Int>()
        var resolved = false
        fun answer(value: Int) {
            if (resolved) return
            resolved = true
            localAccessPending.remove(key)
            result.complete(value)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("允许") { _, _ ->
                answer(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
            }
            .setNegativeButton("拒绝") { _, _ ->
                localAccessDenied.add(key)
                // 回“待询问”：内核不会保存成永久拒绝
                answer(prompt)
            }
            .create()
        dialog.setOnShowListener { permission.notifyShown() }
        dialog.setOnDismissListener {
            sitePermissionDialogs.remove(dialog)
            answer(prompt)
        }
        localAccessPending[key] = result
        sitePermissionDialogs.add(dialog)
        dialog.show()
        return result
    }

    private fun showLocationPermissionRequest(
        tab: Tab,
        session: GeckoSession,
        permission: GeckoSession.PermissionDelegate.ContentPermission
    ): GeckoResult<Int> {
        val origin = SiteMediaPermissionStore.originOf(permission.uri)
            ?: return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT)
        if (!isSitePermissionRequestActive(tab, session) ||
            permission.contextId != tab.envId || permission.privateMode ||
            SiteMediaPermissionStore.originOf(tab.url) != origin) {
            return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT)
        }
        val choice = SiteMediaPermissionStore.get(this, tab.envId, origin, SiteMediaPermissionStore.Kind.LOCATION)
        if (choice == false) return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
        if (choice == true) {
            if (!hasAndroidLocationPermission()) {
                // 系统授权还没给：先按临时记录，系统授权失败时内核里的拒绝会在离开页面时撤销
                val key = locationPermissionKey(tab.envId, permission.uri)
                temporaryLocationPermissions[key] = permission
                TemporaryLocationStore.put(this, key, permission)
                locationKeyAwaitingSystem = key
            }
            return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
        }
        if (permission.value != GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT) {
            return GeckoResult.fromValue(permission.value)
        }
        val result = GeckoResult<Int>()
        var resolved = false
        val remember = CheckBox(this).apply {
            text = "记住此网站的定位权限决定"
            isChecked = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), 0)
            addView(TextView(this@BrowserActivity).apply {
                text = "$origin 请求访问你的位置"
                textSize = 13f
                setTextColor(INK)
            })
            addView(remember, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("位置信息权限")
            .setView(content)
            .setPositiveButton("允许") { _, _ ->
                if (!isSitePermissionRequestActive(tab, session) ||
                    SiteMediaPermissionStore.originOf(tab.url) != origin) {
                    resolved = true
                    result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT)
                } else {
                    // 内核先问网站权限，返回允许后才申请系统定位权限
                    val key = locationPermissionKey(tab.envId, permission.uri)
                    val systemGranted = hasAndroidLocationPermission()
                    if (remember.isChecked) {
                        SiteMediaPermissionStore.set(this, tab.envId, origin, SiteMediaPermissionStore.Kind.LOCATION, true)
                    }
                    if (remember.isChecked && systemGranted) {
                        forgetTemporaryLocation(key)
                    } else {
                        temporaryLocationPermissions[key] = permission
                        TemporaryLocationStore.put(this, key, permission)
                        locationKeyAwaitingSystem = if (remember.isChecked) key else null
                    }
                    resolved = true
                    result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
                }
            }
            .setNegativeButton("拒绝") { _, _ ->
                resolved = true
                if (remember.isChecked && SiteMediaPermissionStore.originOf(tab.url) == origin) {
                    forgetTemporaryLocation(locationPermissionKey(tab.envId, permission.uri))
                    SiteMediaPermissionStore.set(this, tab.envId, origin, SiteMediaPermissionStore.Kind.LOCATION, false)
                    result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                } else {
                    // 只拒绝这一次：内核不会保存成“已拒绝”
                    result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT)
                }
            }
            .create()
        dialog.setOnShowListener { permission.notifyShown() }
        dialog.setOnDismissListener {
            sitePermissionDialogs.remove(dialog)
            if (!resolved) {
                resolved = true
                result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT)
            }
        }
        sitePermissionDialogs.add(dialog)
        dialog.show()
        return result
    }

    private fun showMediaPermissionRequest(
        tab: Tab,
        session: GeckoSession,
        uri: String,
        video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        callback: GeckoSession.PermissionDelegate.MediaCallback
    ) {
        val origin = SiteMediaPermissionStore.originOf(uri)
        val pageOrigin = SiteMediaPermissionStore.originOf(tab.url)
        val cameraSource = video?.firstOrNull {
            it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_CAMERA
        }
        val microphoneSource = audio?.firstOrNull {
            it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_MICROPHONE
        }
        val asksCamera = cameraSource != null
        val asksMicrophone = microphoneSource != null
        if (origin == null || origin != pageOrigin || (!asksCamera && !asksMicrophone) ||
            !isSitePermissionRequestActive(tab, session)) {
            callback.reject()
            return
        }
        val cameraAvailable = asksCamera &&
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val microphoneAvailable = asksMicrophone &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val savedCamera = if (cameraAvailable) {
            SiteMediaPermissionStore.get(this, tab.envId, origin, SiteMediaPermissionStore.Kind.CAMERA)
        } else false
        val savedMicrophone = if (microphoneAvailable) {
            SiteMediaPermissionStore.get(this, tab.envId, origin, SiteMediaPermissionStore.Kind.MICROPHONE)
        } else false
        val askCamera = cameraAvailable && savedCamera == null
        val askMicrophone = microphoneAvailable && savedMicrophone == null

        fun finish(cameraAllowed: Boolean, microphoneAllowed: Boolean) {
            if (!isSitePermissionRequestActive(tab, session) ||
                SiteMediaPermissionStore.originOf(tab.url) != origin) {
                callback.reject()
                return
            }
            val allowCamera = cameraAvailable && cameraAllowed
            val allowMicrophone = microphoneAvailable && microphoneAllowed
            if (!allowCamera && !allowMicrophone) callback.reject()
            else callback.grant(
                cameraSource.takeIf { allowCamera },
                microphoneSource.takeIf { allowMicrophone }
            )
        }

        if (!askCamera && !askMicrophone) {
            finish(savedCamera == true, savedMicrophone == true)
            return
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), 0)
            addView(TextView(this@BrowserActivity).apply {
                text = origin
                textSize = 12f
                setTextColor(MUTED)
            })
        }
        var cameraChoice: CheckBox? = null
        var cameraRemember: CheckBox? = null
        var microphoneChoice: CheckBox? = null
        var microphoneRemember: CheckBox? = null
        fun addMediaChoice(title: String, rememberTitle: String): Pair<CheckBox, CheckBox> {
            val allow = CheckBox(this).apply {
                text = "允许使用$title"
                isChecked = true
            }
            val remember = CheckBox(this).apply {
                text = rememberTitle
                isChecked = false
            }
            content.addView(allow, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
            content.addView(remember, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
            return allow to remember
        }
        if (askCamera) {
            val pair = addMediaChoice("摄像头", "记住此网站的摄像头决定")
            cameraChoice = pair.first
            cameraRemember = pair.second
        }
        if (askMicrophone) {
            val pair = addMediaChoice("麦克风", "记住此网站的麦克风决定")
            microphoneChoice = pair.first
            microphoneRemember = pair.second
        }
        val title = when {
            askCamera && askMicrophone -> "网站请求使用摄像头和麦克风"
            askCamera -> "网站请求使用摄像头"
            else -> "网站请求使用麦克风"
        }
        var resolved = false
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(content)
            .setPositiveButton("继续") { _, _ ->
                if (!isSitePermissionRequestActive(tab, session) ||
                    SiteMediaPermissionStore.originOf(tab.url) != origin) {
                    resolved = true
                    callback.reject()
                    return@setPositiveButton
                }
                val allowCamera = when {
                    !cameraAvailable -> false
                    savedCamera != null -> savedCamera
                    else -> cameraChoice?.isChecked == true
                }
                val allowMicrophone = when {
                    !microphoneAvailable -> false
                    savedMicrophone != null -> savedMicrophone
                    else -> microphoneChoice?.isChecked == true
                }
                if (cameraRemember?.isChecked == true) {
                    SiteMediaPermissionStore.set(this, tab.envId, origin, SiteMediaPermissionStore.Kind.CAMERA, allowCamera)
                }
                if (microphoneRemember?.isChecked == true) {
                    SiteMediaPermissionStore.set(this, tab.envId, origin, SiteMediaPermissionStore.Kind.MICROPHONE, allowMicrophone)
                }
                resolved = true
                finish(allowCamera, allowMicrophone)
            }
            .setNegativeButton("拒绝") { _, _ ->
                if (SiteMediaPermissionStore.originOf(tab.url) == origin && cameraRemember?.isChecked == true) {
                    SiteMediaPermissionStore.set(this, tab.envId, origin, SiteMediaPermissionStore.Kind.CAMERA, false)
                }
                if (SiteMediaPermissionStore.originOf(tab.url) == origin && microphoneRemember?.isChecked == true) {
                    SiteMediaPermissionStore.set(this, tab.envId, origin, SiteMediaPermissionStore.Kind.MICROPHONE, false)
                }
                resolved = true
                callback.reject()
            }
            .create()
        dialog.setOnDismissListener {
            sitePermissionDialogs.remove(dialog)
            if (!resolved) {
                resolved = true
                callback.reject()
            }
        }
        sitePermissionDialogs.add(dialog)
        dialog.show()
    }

    private fun isExternalUri(uri: String): Boolean {
        val scheme = uri.substringBefore(':', "").lowercase()
        return scheme.isNotEmpty() && scheme !in ENGINE_SCHEMES
    }

    /** 网页要打开别的应用：先问用户。没有点击就自己跳的链接，拒绝过一次后不再问。 */
    private fun askOpenExternal(tab: Tab, session: GeckoSession, uri: String, gesture: Boolean) {
        if (!isSitePermissionRequestActive(tab, session) || externalAppDialogShowing) return
        val key = tab.id + " " + uri.substringBefore(':')
        if (!gesture && key in externalAppDenied) return
        val intent = try {
            when (uri.substringBefore(':').lowercase()) {
                "intent" -> Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
                "android-app" -> Intent.parseUri(uri, Intent.URI_ANDROID_APP_SCHEME)
                else -> Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            }
        } catch (e: Exception) {
            return
        }
        // 网页给的 intent 不能指定组件，也不能带读写授权或读本机文件
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        val dataScheme = intent.data?.scheme?.lowercase()
        if (dataScheme == "file" || dataScheme == "content") return
        val fallback = intent.getStringExtra("browser_fallback_url")
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        externalAppDialogShowing = true
        val dialog = AlertDialog.Builder(this)
            .setTitle("打开其他应用")
            .setMessage("${hostOf(tab.url.orEmpty())} 想打开其他应用（${intent.scheme ?: uri.substringBefore(':')} 链接）。")
            .setPositiveButton("打开") { _, _ ->
                try {
                    startActivity(intent)
                } catch (e: Exception) {
                    if (fallback != null && tab.session === session) load(tab, fallback)
                    else Toast.makeText(this, "没有能打开这个链接的应用", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消") { _, _ -> externalAppDenied.add(key) }
            .create()
        dialog.setOnDismissListener {
            externalAppDialogShowing = false
            sitePermissionDialogs.remove(dialog)
        }
        sitePermissionDialogs.add(dialog)
        dialog.show()
    }

    private fun cancelSitePermissionDialogs() {
        sitePermissionDialogs.toList().forEach { it.cancel() }
        sitePermissionDialogs.clear()
    }

    private fun resetTemporaryLocationPermission(accountId: String, origin: String) {
        val key = "$accountId|$origin"
        val permission = temporaryLocationPermissions.remove(key) ?: return
        TemporaryLocationStore.remove(this, key)
        Gecko.runtime(this).storageController.setPermission(
            permission,
            GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
        )
    }

    private fun forgetTemporaryLocation(key: String) {
        if (temporaryLocationPermissions.remove(key) != null) TemporaryLocationStore.remove(this, key)
    }

    private fun clearTemporaryLocationPermissions() {
        if (temporaryLocationPermissions.isEmpty()) return
        val storage = Gecko.runtime(this).storageController
        for ((key, permission) in temporaryLocationPermissions) {
            TemporaryLocationStore.remove(this, key)
            storage.setPermission(
                permission,
                GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
            )
        }
        temporaryLocationPermissions.clear()
    }

    private fun toggleCurrentSiteTrackingProtection() {
        val tab = current ?: return
        val permission = tab.trackingPermission
        if (tab.session == null || tab.url?.startsWith("http") != true ||
            permission == null ||
            permission.permission != GeckoSession.PermissionDelegate.PERMISSION_TRACKING
        ) {
            Toast.makeText(this, "当前页面暂时没有可管理的防护权限记录", Toast.LENGTH_SHORT).show()
            return
        }
        // ContentPermission 是导航回调时的快照；setPermission() 后其 value 不会即时更新。
        // 使用标签内同步状态，才能在不刷新页面时连续暂停 / 恢复。
        val wasExcluded = tab.trackingProtectionExcluded
        Gecko.runtime(this).storageController.setPermission(
            permission,
            if (wasExcluded) {
                GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
            } else {
                GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
            }
        )
        tab.trackingProtectionExcluded = !wasExcluded
        Toast.makeText(
            this,
            if (wasExcluded) "已恢复此站跟踪防护，刷新页面后生效" else "已暂停此站跟踪防护，刷新页面后生效",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun showCurrentSiteTrackingReport() {
        val tab = current ?: return
        val session = tab.session
        val pageHost = tab.url?.let { runCatching { Uri.parse(it).host }.getOrNull() }.orEmpty()
        if (session == null || tab.url?.startsWith("http") != true) {
            Toast.makeText(this, "当前没有可查看的网站页面", Toast.LENGTH_SHORT).show()
            return
        }
        Gecko.runtime(this).contentBlockingController.getLog(session).accept({ entries ->
            runOnUiThread {
                if (isFinishing || isDestroyed || current !== tab || tab.session !== session) return@runOnUiThread
                val domainEvents = LinkedHashMap<String, MutableList<org.mozilla.geckoview.ContentBlockingController.LogEntry.BlockingData>>()
                entries.orEmpty().forEach { entry ->
                    val parsedHost = runCatching { Uri.parse(entry.origin).host }.getOrNull()
                    val host = parsedHost?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT) ?: "浏览器内部来源"
                    domainEvents.getOrPut(host) { ArrayList() }.addAll(entry.blockingData)
                }
                fun categoryName(category: Int): String = when (category) {
                    org.mozilla.geckoview.ContentBlockingController.Event.BLOCKED_TRACKING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.LOADED_LEVEL_1_TRACKING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.LOADED_LEVEL_2_TRACKING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.REPLACED_TRACKING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.ALLOWED_TRACKING_CONTENT -> "跟踪器"
                    org.mozilla.geckoview.ContentBlockingController.Event.BLOCKED_FINGERPRINTING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.LOADED_FINGERPRINTING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.REPLACED_FINGERPRINTING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.BLOCKED_SUSPICIOUS_FINGERPRINTING -> "指纹识别"
                    org.mozilla.geckoview.ContentBlockingController.Event.BLOCKED_CRYPTOMINING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.LOADED_CRYPTOMINING_CONTENT -> "加密货币挖矿"
                    org.mozilla.geckoview.ContentBlockingController.Event.BLOCKED_SOCIALTRACKING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.LOADED_SOCIALTRACKING_CONTENT -> "社交跟踪器"
                    org.mozilla.geckoview.ContentBlockingController.Event.BLOCKED_EMAILTRACKING_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.LOADED_EMAILTRACKING_LEVEL_1_CONTENT,
                    org.mozilla.geckoview.ContentBlockingController.Event.LOADED_EMAILTRACKING_LEVEL_2_CONTENT -> "邮件跟踪器"
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_BLOCKED_ALL,
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_BLOCKED_BY_PERMISSION,
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_BLOCKED_FOREIGN,
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_BLOCKED_SOCIALTRACKER,
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_BLOCKED_TRACKER,
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_PARTITIONED_FOREIGN,
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_PARTITIONED_TRACKER,
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_LOADED,
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_LOADED_TRACKER,
                    org.mozilla.geckoview.ContentBlockingController.Event.COOKIES_LOADED_SOCIALTRACKER -> "Cookie"
                    org.mozilla.geckoview.ContentBlockingController.Event.BLOCKED_UNSAFE_CONTENT -> "危险内容"
                    org.mozilla.geckoview.ContentBlockingController.Event.PURGED_BOUNCETRACKER -> "清理跳转跟踪器"
                    else -> "其他防护事件"
                }
                val allEvents = domainEvents.values.flatten()
                val blockedTotal = allEvents.filter { it.blocked }.sumOf { it.count.coerceAtLeast(0) }
                val processedTotal = allEvents.filterNot { it.blocked }.sumOf { it.count.coerceAtLeast(0) }
                val externalDomains = domainEvents.keys.count { it != "浏览器内部来源" }
                val sortedDomains = domainEvents.entries.sortedByDescending { (_, events) ->
                    events.sumOf { it.count.coerceAtLeast(0) }
                }
                fun eventSummary(events: List<org.mozilla.geckoview.ContentBlockingController.LogEntry.BlockingData>): String {
                    val blocked = events.filter { it.blocked }.sumOf { it.count.coerceAtLeast(0) }
                    val processed = events.filterNot { it.blocked }.sumOf { it.count.coerceAtLeast(0) }
                    return "拦截 $blocked 次 · 其他处理 $processed 次"
                }
                fun showDomainDetails(host: String, events: List<org.mozilla.geckoview.ContentBlockingController.LogEntry.BlockingData>) {
                    val categories = events.groupBy { categoryName(it.category) }
                        .mapValues { (_, values) ->
                            val blocked = values.filter { it.blocked }.sumOf { it.count.coerceAtLeast(0) }
                            val processed = values.filterNot { it.blocked }.sumOf { it.count.coerceAtLeast(0) }
                            blocked to processed
                        }.entries.sortedByDescending { it.value.first + it.value.second }
                    val details = if (categories.isEmpty()) "没有可显示的分类事件"
                    else categories.joinToString("\n") { (name, counts) ->
                        name + "：拦截 " + counts.first + " 次 · 其他处理 " + counts.second + " 次"
                    }
                    AlertDialog.Builder(this).setTitle(host).setMessage(details)
                        .setPositiveButton("完成", null).show()
                }
                val content = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(12), dp(18), dp(16))
                }
                content.addView(TextView(this).apply {
                    text = pageHost; textSize = 12f; setTextColor(MUTED)
                })
                val stats = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, dp(14))
                }
                fun addStat(value: String, label: String) {
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(10), dp(8), dp(10))
                        background = rounded(Color.rgb(244, 246, 248), 12)
                    }
                    card.addView(TextView(this).apply {
                        text = value; textSize = 22f; typeface = Typeface.DEFAULT_BOLD; setTextColor(INK)
                    })
                    card.addView(TextView(this).apply { text = label; textSize = 11f; setTextColor(MUTED) })
                    stats.addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(8)
                    })
                }
                addStat(blockedTotal.toString(), "拦截事件")
                addStat(processedTotal.toString(), "其他处理")
                addStat(externalDomains.toString(), "来源域名")
                content.addView(stats)
                content.addView(TextView(this).apply {
                    text = "来源明细"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(INK); setPadding(0, 0, 0, dp(6))
                })
                if (sortedDomains.isEmpty()) {
                    content.addView(TextView(this).apply {
                        text = "当前页面暂无防护事件记录。"; textSize = 13f; setTextColor(MUTED)
                        setPadding(0, dp(12), 0, dp(12))
                    })
                } else sortedDomains.forEach { (host, events) ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(9), 0, dp(9)); background = ripple(12)
                        setOnClickListener { showDomainDetails(host, events) }
                    }
                    val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    labels.addView(TextView(this).apply {
                        text = host; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(INK)
                    })
                    labels.addView(TextView(this).apply {
                        text = eventSummary(events); textSize = 11f; setTextColor(MUTED); setPadding(0, dp(2), 0, 0)
                    })
                    row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(TextView(this).apply {
                        text = events.sumOf { it.count.coerceAtLeast(0) }.toString()
                        textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(INK)
                    })
                    content.addView(row, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
                    content.addView(View(this).apply { setBackgroundColor(Color.rgb(238, 240, 243)) },
                        LinearLayout.LayoutParams(MATCH, dp(1)))
                }
                content.addView(TextView(this).apply {
                    text = "数据来自 GeckoView 当前页面记录。点击来源可查看分类；“其他处理”不等同于拦截。"
                    textSize = 11f; setTextColor(MUTED); setPadding(0, dp(12), 0, 0)
                })
                val scroll = ScrollView(this).apply { isFillViewport = true; addView(content) }
                AlertDialog.Builder(this).setTitle("网站防护报告").setView(scroll)
                    .setPositiveButton("完成", null).show()
            }
        }, { error ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this, "读取防护报告失败：${error?.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                }
            }
        })
    }

    private fun onBrowserMenuPick(id: Int, anchor: View) {
        when (id) {
            MENU_DESKTOP -> toggleDesktop()
            MENU_JAVASCRIPT -> toggleJavascript()
            MENU_FIND -> openFind()
            MENU_PAGE_SHOT -> saveFullPageShot()
            MENU_TRANSLATE -> openTranslateBar()
            MENU_READER -> extractCurrentPage(openReader = true)
            MENU_EXTRACT -> extractCurrentPage(openReader = false)
            MENU_PIP -> requestPictureInPicture()
            MENU_YOUTUBE_CHAT -> current?.let { tab ->
                val chatUrl = tab.url?.let { youtubeLiveChatUrl(it) }
                if (chatUrl != null) openTab(tab.envId, chatUrl)
            }
            MENU_YOUTUBE_CHAT_INLINE -> current?.let { toggleYoutubeLiveChatBelow(it) }
            MENU_BOOKMARKS -> showList(LIST_BOOKMARKS)
            MENU_HISTORY -> showList(LIST_HISTORY)
            MENU_DOWNLOADS -> showDownloads()
            MENU_RECENT_CLOSED -> showRecentlyClosed()
            MENU_PASSWORDS -> current?.envId?.let { envId ->
                startActivity(Intent(this, PasswordsActivity::class.java).putExtra(PasswordsActivity.EXTRA_ACCOUNT_ID, envId))
            }
            MENU_EXTENSIONS -> {
                needEnvRefresh = true
                startActivity(Intent(this, ExtensionsActivity::class.java))
            }
            MENU_DIAG -> exportDiagnosticLog()
            MENU_EXT_RECOVER -> recoverExtensionProcess()
            MENU_SETTINGS -> {
                needEnvRefresh = true
                startActivity(Intent(this, SettingsActivity::class.java))
            }
            else -> extensionMenuActions.getOrNull(id - MENU_EXT_BASE)?.let { entry ->
                // 弹窗锚定在三个点按钮上；点击只触发这一个扩展动作
                clickExtensionAction(anchor, entry.first, entry.second)
            }
        }
    }

    // ───────────────────────── 诊断日志 ─────────────────────────

    /** 记一条关键事件。诊断模式关着时什么都不做；只追加到内存里的小列表，不写盘、不读日志。 */
    private fun diagEvent(msg: String) {
        if (!diagOn) return
        if (diagEvents.size >= DIAG_EVENT_MAX) diagEvents.removeAt(0)
        diagEvents.add(diagEventTime.format(Date()) + " [elapsed=" + android.os.SystemClock.elapsedRealtime() + "ms] " + msg)
    }

    /** 回前台时当前标签的会话状态。 */
    private fun diagResume() {
        val tab = current ?: return
        val state = when {
            tab.url == null -> if (tab.parked != null) "起始页，会话停放" else "起始页，没有会话"
            tab.session != null -> "会话还在"
            else -> "会话不在：${tab.lostReason ?: "原因未记录"}"
        }
        diagEvent("回前台：标签 ${tab.id.take(8)}，$state")
    }

    private fun diagScroll(msg: String) {
        if (diagScrolls.size >= 60) diagScrolls.removeAt(0)
        diagScrolls.add(diagEventTime.format(Date()) + " " + msg)
    }

    /** 以用户触发导航的时刻为零点，记录每个加载阶段的累计耗时。 */
    private fun diagLoadBegin(tab: Tab, stage: String, uri: String) {
        if (!diagOn) return
        diagLoadStarted[tab.id] = android.os.SystemClock.elapsedRealtime()
        diagProgressLogged.remove(tab.id)
        diagLoadEvent(tab, stage + " host=${hostOf(uri)}")
    }

    /** 启动分段：from 是本次 onCreate 开始的时刻，记录累计耗时。 */
    private fun diagStartup(stage: String, from: Long) {
        if (!diagOn) return
        diagEvent("启动：onCreate +${android.os.SystemClock.elapsedRealtime() - from}ms $stage")
    }

    private fun diagLoadEvent(tab: Tab, stage: String) {
        if (!diagOn) return
        val now = android.os.SystemClock.elapsedRealtime()
        val start = diagLoadStarted.getOrPut(tab.id) { now }
        diagEvent("导航 ${tab.id.take(8)} +${now - start}ms $stage")
    }

    /**
     * 菜单“导出诊断日志”（诊断模式开着才有）：只在用户点这一项时，在一个一次性后台线程里读一次系统日志，
     * 筛掉界面刷新等无关噪音、只留本次启动以来和 Gecko / 扩展 / 崩溃相关的行，连同状态摘要和关键事件记录，
     * 再弹出系统的“保存到”界面让用户选位置，保存成一个 txt 文件。读不到系统日志也会导出状态摘要，不重试。
     * 日志里可能含访问过的网址，发给别人前请自己看一眼。
     */
    @Suppress("DEPRECATION")
    private fun exportDiagnosticLog() {
        val header = diagnosticHeader()
        Toast.makeText(this, "正在读取诊断日志…", Toast.LENGTH_SHORT).show()
        val sinceMs = System.currentTimeMillis() -
            (android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime())
        Thread {
            val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
            val since = fmt.format(Date(sinceMs))
            val useSince = since <= fmt.format(Date()) // 跨年时时间串不能直接比，这时不按时间筛
            val lines = ArrayList<String>()
            var failure: String? = null
            var proc: Process? = null
            try {
                proc = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "20000").redirectErrorStream(true).start()
                proc.inputStream.bufferedReader().useLines { seq ->
                    for (line in seq) {
                        val m = DIAG_LINE.find(line) ?: continue
                        val level = m.groupValues[1]
                        val tag = m.groupValues[2].trim()
                        val crash = tag == "AndroidRuntime" || tag == "DEBUG"
                        if (!crash && useSince && line.length >= 18 && line.substring(0, 18) < since) continue
                        val keep = crash || tag == "WebExtension" || tag == "libc" ||
                            (tag.startsWith("Gecko") && !DIAG_NOISE_TAG.matches(tag)) ||
                            ((level == "E" || level == "F") && !DIAG_NOISE_TAG.matches(tag))
                        if (!keep) continue
                        lines.add(line)
                        if (lines.size > DIAG_MAX_LINES) lines.removeAt(0)
                    }
                }
            } catch (e: Exception) {
                failure = "${e.javaClass.simpleName}: ${e.message}"
            } finally {
                try { proc?.destroy() } catch (_: Exception) { }
            }
            var body = lines.joinToString("\n")
            if (body.length > DIAG_MAX_CHARS) body = body.takeLast(DIAG_MAX_CHARS)
            val text = header + "\n\n" + memoryReport() + "\n\n" + exitReport() + "\n\n" + (failure?.let { "读取系统日志失败：$it" }
                ?: "系统日志（本次启动以来，筛选后共 ${lines.size} 行）：\n$body")
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                pendingDiagText = text
                val name = "zhi-wen-diag-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE, name)
                try {
                    startActivityForResult(intent, REQ_DIAG_EXPORT)
                } catch (e: Exception) {
                    pendingDiagText = null
                    Toast.makeText(this, "无法打开保存界面，导出失败", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** 用户在系统“保存到”界面选好位置回来：把日志写进去（一次性后台线程，写完提示一次）。 */
    private fun writeDiagnosticFile(resultCode: Int, data: Intent?) {
        val text = pendingDiagText
        pendingDiagText = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return // 用户取消
        if (text == null) {
            Toast.makeText(this, "导出失败：日志已丢失，请重新导出", Toast.LENGTH_SHORT).show()
            return
        }
        val app = applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val ok = try {
                app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
            } catch (e: Exception) { false }
            main.post {
                Toast.makeText(app, if (ok) "诊断日志已导出" else "导出失败：无法写入所选位置", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    /** 导出诊断日志时读一次系统记下的本应用进程退出记录（Android 11+）。在导出线程里调用。 */
    private fun exitReport(): String {
        if (Build.VERSION.SDK_INT < 30) return "进程退出记录：需要 Android 11 及以上"
        return try {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            val list = am.getHistoricalProcessExitReasons(packageName, 0, 30)
            val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
            val out = StringBuilder("进程退出记录（系统保存，最新在前，共 ").append(list.size).append(" 条）：")
            var traces = 0
            for (info in list) {
                val reason = when (info.reason) {
                    android.app.ApplicationExitInfo.REASON_ANR -> "无响应 ANR"
                    android.app.ApplicationExitInfo.REASON_CRASH -> "Java 崩溃"
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生崩溃"
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "低内存被杀"
                    android.app.ApplicationExitInfo.REASON_SIGNALED -> "收到信号退出"
                    android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "资源占用过高"
                    android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "用户或系统要求停止"
                    android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "进程自行退出"
                    else -> "其他(${info.reason})"
                }
                out.append('\n').append(fmt.format(Date(info.timestamp))).append(' ').append(reason)
                    .append("，进程 ").append(info.processName)
                    .append("，状态 ").append(info.status)
                    .append("，PSS ").append(info.pss / 1024).append("MB")
                info.description?.let { out.append("，").append(it) }
                // 只给最近 3 条无响应附主线程堆栈
                if (info.reason == android.app.ApplicationExitInfo.REASON_ANR && traces < 3) {
                    traces++
                    try {
                        info.traceInputStream?.bufferedReader()?.useLines { lines ->
                            lines.dropWhile { !it.startsWith("\"main\"") }.take(40)
                                .forEach { out.append("\n    ").append(it) }
                        }
                    } catch (e: Exception) {
                        out.append("\n    堆栈读取失败：").append(e.message)
                    }
                }
            }
            out.toString()
        } catch (e: Exception) {
            "读取进程退出记录失败：${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /** 导出诊断日志时读一次本应用各进程的内存（PSS）。在导出线程里调用。 */
    private fun memoryReport(): String = try {
        val manager = applicationContext.getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val processes = manager.runningAppProcesses.orEmpty()
        val infos = manager.getProcessMemoryInfo(IntArray(processes.size) { processes[it].pid })
        var total = 0
        val sb = StringBuilder("进程内存 PSS（系统限频，可能是几分钟前的值；部分内核子进程可能列不出）：")
        for (i in processes.indices) {
            val pss = infos.getOrNull(i)?.totalPss ?: continue
            total += pss
            sb.append("\n  ").append(processes[i].processName).append(' ').append(pss / 1024).append("MB")
        }
        sb.append("\n  合计 ").append(total / 1024).append("MB").toString()
    } catch (e: Exception) {
        "进程内存读取失败：${e.javaClass.simpleName}"
    }

    /** 当前状态摘要：版本、设备、所有标签、扩展状态、弹窗状态和关键事件记录（网址只写域名）。 */
    @Suppress("DEPRECATION")
    private fun diagnosticHeader(): String {
        val version = try {
            val info = packageManager.getPackageInfo(packageName, 0)
            "${info.versionName} (${info.versionCode})"
        } catch (_: Exception) { "未知" }
        val tab = current
        val sb = StringBuilder()
        sb.append("知文安全浏览器 诊断日志\n")
        sb.append("导出时间 ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        sb.append("版本 ").append(version).append('\n')
        sb.append("设备 ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append("，Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("布局 ").append(if (tablet) "平板" else "手机").append("，屏幕宽 ")
            .append(resources.configuration.screenWidthDp).append("dp\n")
        sb.append("当前标签：")
        if (tab == null) sb.append("无")
        else sb.append("会话 ").append(if (tab.session != null) "有" else "无")
            .append("，网页 ").append(tab.url?.let { hostOf(it) } ?: "无（起始页）")
            .append("，awaitingOpen=").append(tab.awaitingOpen)
        sb.append('\n')
        sb.append("全部标签（共 ").append(tabs.size).append(" 个）：")
        for ((i, t) in tabs.withIndex()) {
            sb.append("\n  #").append(i + 1).append(if (t === tab) "（当前）" else "")
                .append(" 会话").append(if (t.session != null) "有" else "无")
                .append(" 网页 ").append(t.url?.let { hostOf(it) } ?: "起始页")
        }
        sb.append("\n已启用扩展：")
        if (installedExtensions.isEmpty()) sb.append("无")
        for (e in installedExtensions.values) {
            sb.append("\n  ").append(e.metaData.name ?: "").append(" (").append(e.id).append(')')
            val def = extensionDefaults[e.id]
            val own = tab?.session?.let { extensionSessionActions[it]?.get(e.id) }
            sb.append("：默认动作 ").append(actionBrief(def?.browser))
                .append("；当前会话动作 ").append(actionBrief(own?.browser))
        }
        sb.append("\n直播聊天：记录已展开 ").append(youtubeChatExpandedTabs.size).append(" 个标签，已连上页面 ")
            .append(youtubeChatPorts.size).append(" 个，挂起命令 ").append(youtubeChatPending.size)
            .append(" 个，扩展").append(if (youtubeChatExtension?.metaData?.enabled == true) "启用中" else "未启用")
        sb.append("\n工具栏扩展按钮：").append(extensionActionViews.keys.joinToString(", ").ifEmpty { "无" })
        collectExtensionMenuActions()
        sb.append("\n收进主菜单的扩展动作数：").append(extensionMenuActions.size)
        sb.append("\n扩展弹窗：").append(if (extensionPopup?.isShowing == true) "显示中" else "未显示")
        sb.append("，残留会话 ").append(if (extensionPopupSession != null) "有" else "无")
        sb.append("\n滑动诊断说明：仅在诊断模式下采集纵向滑动；窗口帧耗时不覆盖 GeckoView 独立合成器的全部帧，触摸到下一帧及滚动位置更新延迟用于近似评估跟手响应。")
        sb.append("\n关键事件记录（最近 ").append(diagEvents.size).append(" 条，旧的在前）：")
        if (diagEvents.isEmpty()) sb.append("\n  （没有）")
        for (e in diagEvents) sb.append("\n  ").append(e)
        sb.append("\n滑动记录（网页、列表和工具栏，最近 ").append(diagScrolls.size).append(" 条）：")
        for (e in diagScrolls) sb.append("\n  ").append(e)
        return sb.toString()
    }

    private fun actionBrief(a: WebExtension.Action?): String =
        if (a == null) "无" else "enabled=${a.enabled}，标题=${a.title ?: "无"}，角标=${a.badgeText ?: "无"}"

    // ───────────────────────── 桌面版 / 手机版网站 ─────────────────────────

    /** 改这个会话的设置（只影响这一个标签的会话），下次加载生效。 */
    private fun applyDesktop(s: GeckoSession, desktop: Boolean) {
        s.settings.setUserAgentMode(
            if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
            else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        )
        s.settings.setViewportMode(
            if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
            else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        )
    }

    /** 当前页面所在网站记住的模式；不是网页时看标签自己的值。 */
    private fun isDesktopShown(tab: Tab): Boolean =
        SiteMode.siteOf(tab.url)?.let { SiteMode.isDesktop(this, it) } ?: tab.desktop

    /** 让会话的模式和 url 所在网站一致。改了返回 true。 */
    private fun syncSiteMode(tab: Tab, session: GeckoSession, url: String): Boolean {
        val site = SiteMode.siteOf(url) ?: return false
        val desktop = SiteMode.isDesktop(this, site)
        if (tab.desktop == desktop) return false
        tab.desktop = desktop
        applyDesktop(session, desktop)
        return true
    }

    /** 页面已经按旧模式请求过：刷新一次。同一标签同一网站 10 秒内只自动刷一次，防止两个网站互相跳转时死循环。 */
    private fun reloadForSiteMode(tab: Tab, session: GeckoSession, url: String) {
        val site = SiteMode.siteOf(url) ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        val last = tab.siteModeReloads[site]
        if (last != null && now - last < SITE_MODE_RELOAD_MS) return
        tab.siteModeReloads[site] = now
        session.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
    }

    /** 菜单里点“桌面版 / 手机版网站”：记住当前网站的选择，改当前标签并刷新一次。 */
    private fun toggleDesktop() {
        val tab = current ?: return
        val desktop = !isDesktopShown(tab)
        SiteMode.siteOf(tab.url)?.let { SiteMode.setDesktop(this, it, desktop) }
        tab.desktop = desktop
        val s = tab.session
        if (s != null) {
            applyDesktop(s, desktop)
            if (tab.url != null) s.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
        }
        Toast.makeText(
            this,
            if (desktop) "此网站已切换到桌面版" else "此网站已切换到手机版",
            Toast.LENGTH_SHORT
        ).show()
    }

    /** 菜单里点“禁用 / 启用 JS”：只改当前标签的会话并刷新一次。 */
    private fun toggleJavascript() {
        val tab = current ?: return
        tab.noJs = !tab.noJs
        val s = tab.session
        if (s != null) {
            s.settings.setAllowJavascript(!tab.noJs)
            // 脚本开关不改变资源内容，普通刷新即可沿用 HTTP 缓存
            if (tab.url != null) s.reload()
        }
        Toast.makeText(
            this,
            if (tab.noJs) "本标签已禁用 JavaScript" else "本标签已启用 JavaScript",
            Toast.LENGTH_SHORT
        ).show()
    }

    // ───────────────────────── 页内查找 ─────────────────────────

    private fun buildFindBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setBackgroundColor(Color.WHITE)
            elevation = dp(4).toFloat()
            visibility = View.GONE
            isClickable = true // 吞掉触摸，免得点穿到下面的网页
        }
        findBar = bar
        findInput = EditText(this).apply {
            hint = "在页面中查找"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine(true)
            textSize = 14f
            setTextColor(INK)
            setHintTextColor(MUTED)
            setPadding(dp(14), 0, dp(14), 0)
            background = rounded(FIELD, 18)
            // 只在按键盘上的“搜索”时查找，输入过程中不查
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    runFind(false)
                    true
                } else false
            }
        }
        bar.addView(findInput, LinearLayout.LayoutParams(0, dp(36), 1f))
        findCount = TextView(this).apply {
            textSize = 12f
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            minWidth = dp(48)
        }
        bar.addView(findCount, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
        // 用“后退”箭头转一下当上 / 下箭头，不新增图标
        val prev = iconButton(Icon.Kind.BACK, "上一个") { runFind(true) }.apply { rotation = 90f }
        val next = iconButton(Icon.Kind.BACK, "下一个") { runFind(false) }.apply { rotation = -90f }
        val close = iconButton(Icon.Kind.CLOSE, "关闭查找") { closeFind() }
        for (b in listOf<View>(prev, next, close)) bar.addView(b, LinearLayout.LayoutParams(dp(40), dp(40)))
        return bar
    }

    private fun openFind() {
        val s = current?.session ?: return
        ensureFindBar()
        findBar.visibility = View.VISIBLE
        findCount.text = ""
        try {
            s.finder.setDisplayFlags(GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL)
        } catch (e: Exception) {
            // 高亮不可用就只定位到当前匹配
        }
        findInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(findInput, 0)
    }

    /** 查找一次：由键盘“搜索”键或上 / 下箭头触发。 */
    private fun runFind(backwards: Boolean) {
        val s = current?.session ?: return
        val q = findInput.text.toString()
        if (q.isEmpty()) {
            findCount.text = ""
            try { s.finder.clear() } catch (e: Exception) { }
            return
        }
        val flags = if (backwards) GeckoSession.FINDER_FIND_BACKWARDS else GeckoSession.FINDER_FIND_FORWARD
        try {
            s.finder.find(q, flags).accept(
                GeckoResult.Consumer<GeckoSession.FinderResult> { r ->
                    if (r != null && findBar.visibility == View.VISIBLE) {
                        findCount.text = when {
                            !r.found -> "无结果"
                            r.total > 0 -> "${r.current}/${r.total}"
                            else -> "已找到"
                        }
                    }
                },
                GeckoResult.Consumer<Throwable> { }
            )
        } catch (e: Exception) {
            // 查找不可用就算了
        }
    }

    private fun closeFind() {
        if (!::findBar.isInitialized || findBar.visibility != View.VISIBLE) return
        findBar.visibility = View.GONE
        try { current?.session?.finder?.clear() } catch (e: Exception) { }
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(findInput.windowToken, 0)
        findInput.clearFocus()
    }

    // ───────────────────────── 书签 / 历史 / 地址栏联想 ─────────────────────────

    private fun recordHistory(tab: Tab) {
        val u = tab.url ?: return
        if (!u.startsWith("http://") && !u.startsWith("https://")) return
        history.record(tab.envId, u, tab.title)
        invalidateSuggestionCache()
    }

    private fun toggleBookmark() {
        // 首次点击时如果预加载尚未完成，先读取完整数据并刷新星星；
        // 这次点击不能被解释成“删除”，因为界面此前显示的空心状态并不可靠。
        val wasLoaded = bookmarkDataLoaded
        ensureBookmarkDataLoaded()
        val tab = current ?: return
        val url = tab.url ?: return
        val i = bookmarks.indexOfFirst { it.url == url }
        if (!wasLoaded) {
            updateStar()
            if (i >= 0) {
                Toast.makeText(this, "该网页已收藏", Toast.LENGTH_SHORT).show()
                return
            }
        }
        if (i >= 0) {
            val removed = bookmarks.removeAt(i)
            listStableIds.remove(removed)
            saveBookmarks()
            updateStar()
            Toast.makeText(this, "已移除书签", Toast.LENGTH_SHORT).show()
        } else {
            val title = tab.title?.takeIf { it.isNotBlank() } ?: hostOf(url)
            setStarState(2) // 点了立刻变色；弹窗点取消 / 按返回时 updateStar() 会还原
            showBookmarkDialog(url, title)
        }
    }

    private fun bookmarkFolderPath(id: String?): String {
        if (id == null) return "书签"
        val byId = bookmarkFolders.associateBy { it.id }
        val parts = ArrayList<String>()
        val seen = HashSet<String>()
        var current = byId[id]
        while (current != null && seen.add(current.id)) {
            parts.add(current.name)
            current = current.parentId?.let { byId[it] }
        }
        return parts.asReversed().joinToString(" / ")
    }

    /** 添加书签的小窗：可改名称，网址只显示。点“完成”才保存；点“取消”或按返回就不收藏。 */
    private fun showBookmarkDialog(url: String, defaultTitle: String) {
        val nameInput = EditText(this).apply {
            setText(defaultTitle)
            textSize = 16f
            setTextColor(INK)
            setSingleLine(true)
            setSelectAllOnFocus(true)
        }
        val urlText = TextView(this).apply {
            text = url
            textSize = 12f
            setTextColor(MUTED)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), dp(10), dp(4), 0)
        }
        // 文件夹：默认最外层；一个文件夹都没有时不显示这一行
        var pickedFolder: String? = null
        fun folderLabel(): String = "文件夹：" + bookmarkFolderPath(pickedFolder)
        val folderRow = TextView(this).apply {
            text = folderLabel()
            textSize = 14f
            setTextColor(BLUE)
            setPadding(dp(4), dp(14), dp(4), dp(4))
            visibility = if (bookmarkFolders.isEmpty()) View.GONE else View.VISIBLE
            setOnClickListener {
                val names = ArrayList<String>()
                names.add("书签")
                for (f in bookmarkFolders) names.add(bookmarkFolderPath(f.id))
                AlertDialog.Builder(this@BrowserActivity)
                    .setTitle("文件夹")
                    .setItems(names.toTypedArray()) { _, which ->
                        pickedFolder = if (which == 0) null else bookmarkFolders[which - 1].id
                        text = folderLabel()
                    }
                    .show()
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(nameInput, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(urlText, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(folderRow, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("添加书签")
            .setView(box)
            .setPositiveButton("完成") { _, _ ->
                val title = nameInput.text.toString().trim().ifBlank { defaultTitle }
                if (bookmarks.none { it.url == url }) {
                    bookmarks.add(0, Bookmark(title, url, pickedFolder, System.currentTimeMillis(), isNew = true))
                    saveBookmarks()
                }
                updateStar()
                Toast.makeText(this, "已添加书签", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消") { _, _ -> updateStar() }
            .setOnCancelListener { updateStar() }
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
    }

    private fun buildSuggestBox(): View {
        suggestBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 键盘弹出后页面区域会变矮，放不下的行可以上下滑
        suggestScroll = ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            elevation = dp(6).toFloat()
            visibility = View.GONE
            addView(suggestBox, ViewGroup.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return suggestScroll
    }

    /** 行在第一次用到时创建，之后只改文字和显示 / 隐藏。 */
    private fun addSuggestRow() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rowRipple()
            visibility = View.GONE
            minimumHeight = dp(44)
        }
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(8), dp(8))
        }
        val title = TextView(this).apply {
            textSize = 14f
            setTextColor(INK)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val url = TextView(this).apply {
            textSize = 12f
            setTextColor(MUTED)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val fill = TextView(this).apply {
            this.text = "↖"
            textSize = 18f
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            contentDescription = "填入地址栏"
            background = ripple(22)
        }
        text.addView(title)
        text.addView(url)
        root.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(fill, LinearLayout.LayoutParams(dp(48), dp(44)))
        val row = SuggestRow(root, title, url, fill)
        root.setOnClickListener { row.data?.let { pickSuggestion(it) } }
        root.setOnLongClickListener { row.data?.let { showSuggestionMenu(it) } ?: false }
        fill.setOnClickListener { row.data?.let { fillSuggestion(it) } }
        suggestBox.addView(root, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        suggestRows.add(row)
    }

    /** 地址栏进入 / 退出输入：星标换成“×”，看网页时铺上空白点击层。 */
    private fun showUrlEditControls(editing: Boolean) {
        starButton.visibility = if (editing) View.INVISIBLE else View.VISIBLE
        cancelEditButton.visibility = if (editing) View.VISIBLE else View.GONE
        val scrim = editing && current?.url != null
        if (scrim) ensureDeferredChrome()
        if (::suggestScrim.isInitialized) suggestScrim.visibility = if (scrim) View.VISIBLE else View.GONE
    }

    private var suggestionCacheEnvId: String? = null
    private var suggestionCacheVersion = 0
    private var suggestionCacheBuiltVersion = -1
    private var suggestionCacheMatches: List<AddressSuggest.Item> = emptyList()
    /** 候选列表（快捷方式 + 书签 + 本账号历史，已去重）；数据变化后下次打字时重建。 */
    private var suggestionItems: List<AddressSuggest.Item> = emptyList()
    private var suggestionItemsEnvId: String? = null
    private var suggestionItemsVersion = -1
    private var suggestionSites: Map<String, AddressSuggest.Item> = emptyMap()
    private var suggestionPins: Map<String, SuggestPins.Pin> = emptyMap()
    private val suggestPins by lazy { SuggestPins(this) }
    private var suggestionCacheWords: List<String> = emptyList()
    /** 已打开标签的网址解析结果，跟着候选列表一起清。 */
    private val suggestionTabItems = HashMap<String, AddressSuggest.Item>()

    /** 用户实际打的内容（不含自动补全的部分）。 */
    private var typedText = ""
    private var urlEdited = false
    private var applyingInline = false
    private var inlineText: String? = null
    private var inlineUrl: String? = null

    private fun invalidateSuggestionCache() {
        suggestionCacheVersion++
        suggestionCacheBuiltVersion = -1
        suggestionCacheWords = emptyList()
        suggestionCacheMatches = emptyList()
        suggestionItems = emptyList()
        suggestionItemsVersion = -1
        suggestionSites = emptyMap()
        suggestionTabItems.clear()
    }

    private fun suggestionCandidates(envId: String): List<AddressSuggest.Item> {
        if (suggestionItemsVersion == suggestionCacheVersion && suggestionItemsEnvId == envId) return suggestionItems
        if (!shortcutsLoaded) {
            shortcuts.clear()
            shortcuts.addAll(shortcutStore.load())
            shortcutsLoaded = true
        }
        val raw = ArrayList<AddressSuggest.Item>()
        for (s in shortcuts) raw.add(AddressSuggest.Item(s.url, s.name, AddressSuggest.SHORTCUT, 0, 0L))
        for (b in bookmarks) raw.add(AddressSuggest.Item(b.url, b.title, AddressSuggest.BOOKMARK, 0, 0L))
        if (history.isLoaded) {
            for (e in history.all()) if (e.envId == envId) {
                raw.add(AddressSuggest.Item(e.url, e.title, AddressSuggest.HISTORY, e.visits, e.time))
            }
        }
        suggestionItems = AddressSuggest.merge(raw)
        AddressSuggest.romanize = Pinyin::of
        suggestionPins = suggestPins.forEnv(envId)
        suggestionSites = AddressSuggest.applyPins(
            AddressSuggest.representatives(suggestionItems), suggestionItems, suggestionPins
        )
        suggestionItemsEnvId = envId
        suggestionItemsVersion = suggestionCacheVersion
        return suggestionItems
    }

    /** 连续追加字符时只筛上次命中项；删除字符、匹配范围变大或数据变化时才重新遍历。 */
    private fun updateSuggestions(allowInline: Boolean = false) {
        ensureDeferredChrome()
        val tab = current
        if (tab == null || !urlInput.hasFocus()) {
            hideSuggestions()
            return
        }
        val full = urlInput.text.toString()
        // 补全部分还选中着时，仍按用户打的内容匹配
        val completing = inlineText == full && urlInput.selectionEnd == full.length &&
            urlInput.selectionStart == typedText.length
        val q = (if (completing) typedText else full).trim()
        // 刚点进地址栏、内容还是当前网址：不弹
        if (!urlEdited && q.isNotEmpty()) {
            hideSuggestions()
            return
        }
        if (q.isEmpty()) {
            // 只有起始页在空输入时列常用网站
            if (tab.url != null) {
                hideSuggestions()
                return
            }
            suggestionCandidates(tab.envId)
            val list = AddressSuggest.frequent(suggestionSites, SUGGEST_MAX)
            showSuggestions(list.map { suggestionOf(it, null, true) }, "")
            return
        }
        val needle = AddressSuggest.needle(q)
        var matches: List<AddressSuggest.Item> = emptyList()
        var ranked: List<AddressSuggest.Item> = emptyList()
        val openTabs = HashMap<String, String>()
        val words = AddressSuggest.words(needle)
        if (words.isNotEmpty()) {
            val all = suggestionCandidates(tab.envId)
            val canNarrow = suggestionCacheBuiltVersion == suggestionCacheVersion &&
                suggestionCacheEnvId == tab.envId &&
                AddressSuggest.canNarrow(suggestionCacheWords, words)
            matches = (if (canNarrow) suggestionCacheMatches else all)
                .filter { AddressSuggest.tier(it, words) >= 0 }
            suggestionCacheWords = words
            suggestionCacheEnvId = tab.envId
            suggestionCacheBuiltVersion = suggestionCacheVersion
            suggestionCacheMatches = matches

            // 同一账号里已经打开的其他标签
            val extra = ArrayList<AddressSuggest.Item>()
            for (t in tabs) {
                val u = t.url ?: continue
                if (t === tab || t.envId != tab.envId) continue
                val item = suggestionTabItems[u]
                    ?: AddressSuggest.Item(u, t.title ?: "", AddressSuggest.HISTORY, 0, 0L)
                        .also { suggestionTabItems[u] = it }
                if (openTabs.put(item.key, t.id) == null && AddressSuggest.tier(item, words) >= 0 &&
                    matches.none { it.key == item.key }
                ) extra.add(item)
            }
            ranked = AddressSuggest.rank(if (extra.isEmpty()) matches else matches + extra, suggestionSites, words, SUGGEST_MAX)
        }

        if (allowInline) applyInline(needle, ranked)
        val rows = ArrayList<Suggestion>(ranked.size + 2)
        val completed = inlineUrl.takeIf { urlInput.text.toString() == inlineText }
        val wholeSite = '/' !in needle && words.size <= 1
        // 已经单独放到第一行的那一项，下面不再重复
        var firstKey: String? = null
        if (completed != null) {
            // 自动补全时，第一行就是按“前往”会打开的页面
            val hit = ranked.firstOrNull { it.url == completed }
            if (hit != null) {
                firstKey = hit.key
                val row = suggestionOf(hit, openTabs[hit.key], wholeSite)
                rows.add(Suggestion(row.title, "按“前往”打开 · " + row.sub, row.url, row.item, row.tabId, wholeSite))
            } else rows.add(Suggestion("打开：" + displayUrl(completed), "", completed, null, null))
            rows.add(Suggestion("搜索：$q", "", BrowserPrefs.searchUrl(this, q), null, null))
        } else {
            val url = AddressSuggest.asUrl(q)
            if (url != null) {
                firstKey = AddressSuggest.Item(url, "", AddressSuggest.HISTORY, 0, 0L).key
                rows.add(Suggestion("打开：$q", "", url, null, null))
            } else rows.add(Suggestion("搜索：$q", "", BrowserPrefs.searchUrl(this, q), null, null))
        }
        for (item in ranked) if (item.key != firstKey) rows.add(suggestionOf(item, openTabs[item.key], wholeSite))
        showSuggestions(rows, needle)
    }

    private fun suggestionOf(item: AddressSuggest.Item, tabId: String?, wholeSite: Boolean): Suggestion {
        val pinned = wholeSite && suggestionPins[item.host]?.let { pageKey(it.url) } == item.key
        val sub = (if (pinned) "已固定 · " else "") + displayUrl(item.url)
        return Suggestion(
            item.title.ifBlank { hostOf(item.url) },
            if (tabId != null) "切换到标签 · $sub" else sub,
            item.url, item, tabId, wholeSite
        )
    }

    /** 域名开头匹配时把剩下的部分补进地址栏并选中：继续打字就覆盖，按“前往”直接打开。 */
    private fun applyInline(needle: String, ranked: List<AddressSuggest.Item>) {
        if (needle.isEmpty() || needle.any { it.isWhitespace() || it == '/' }) return
        val hit = ranked.firstOrNull { it.isWeb && it.host.length > needle.length && it.host.startsWith(needle) } ?: return
        val editable = urlInput.text
        val typed = editable.length
        if (!editable.toString().endsWith(needle, true)) return
        applyingInline = true
        editable.append(hit.host.substring(needle.length))
        Selection.setSelection(editable, typed, editable.length)
        applyingInline = false
        inlineText = editable.toString()
        inlineUrl = hit.url
    }

    private fun showSuggestions(list: List<Suggestion>, needle: String) {
        while (suggestRows.size < list.size) addSuggestRow()
        for (i in suggestRows.indices) {
            val row = suggestRows[i]
            val entry = list.getOrNull(i)
            row.data = entry
            if (entry == null) {
                if (row.root.visibility != View.GONE) row.root.visibility = View.GONE
                continue
            }
            val drawn = needle + "\u0000" + entry.title + "\u0000" + entry.sub
            if (row.drawn != drawn) {
                row.drawn = drawn
                row.title.text = if (entry.item == null) entry.title else highlight(entry.title, needle)
                row.url.text = highlight(entry.sub, needle)
                row.url.visibility = if (entry.sub.isEmpty()) View.GONE else View.VISIBLE
                row.fill.visibility = if (entry.item == null) View.GONE else View.VISIBLE
            }
            if (row.root.visibility != View.VISIBLE) row.root.visibility = View.VISIBLE
        }
        if (list.isEmpty()) {
            hideSuggestions()
            return
        }
        hideUrlActionsPopup()
        suggestScroll.scrollTo(0, 0)
        if (suggestScroll.visibility != View.VISIBLE) suggestScroll.visibility = View.VISIBLE
    }

    private fun highlight(text: String, needle: String): CharSequence {
        var marked: SpannableString? = null
        for (word in AddressSuggest.words(needle)) {
            val at = text.indexOf(word, 0, true)
            if (at < 0) continue
            val span = marked ?: SpannableString(text).also { marked = it }
            span.setSpan(ForegroundColorSpan(BLUE), at, at + word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return marked ?: text
    }

    private fun hideSuggestions() {
        if (::suggestScroll.isInitialized && suggestScroll.visibility != View.GONE) {
            suggestScroll.visibility = View.GONE
        }
    }

    private fun pickSuggestion(entry: Suggestion) {
        val tab = current ?: return
        hideSuggestions()
        val open = entry.tabId?.let { id -> tabs.firstOrNull { it.id == id } }
        releaseUrlFocus()
        if (open != null) {
            updateLocation(tab, false) // 原标签的地址栏恢复成它自己的网址
            selectTab(open)
        } else load(tab, entry.url)
    }

    /** 右侧箭头：只把网址填进地址栏，方便接着改。 */
    private fun fillSuggestion(entry: Suggestion) {
        val text = if (entry.url.startsWith("http://", true)) entry.url else displayUrl(entry.url)
        typedText = text
        inlineText = null
        urlEdited = true
        urlInput.setText(text)
        urlInput.setSelection(urlInput.text.length)
    }

    private fun pageKey(url: String): String = AddressSuggest.Item(url, "", AddressSuggest.HISTORY, 0, 0L).key

    /** 长按结果行的小菜单。“打开 / 搜索”行没有菜单。 */
    private fun showSuggestionMenu(entry: Suggestion): Boolean {
        val tab = current ?: return false
        val item = entry.item ?: return false
        // 网站行删这个域名的全部历史，具体页面行只删这一页
        val found = if (!history.isLoaded) emptyList() else history.all().filter {
            it.envId == tab.envId && AddressSuggest.Item(it.url, "", AddressSuggest.HISTORY, 0, 0L).let { other ->
                if (entry.wholeSite) other.host == item.host else other.key == item.key
            }
        }
        val pinned = suggestionPins[item.host]?.let { pageKey(it.url) } == item.key
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        labels.add("新标签页打开")
        actions.add {
            hideSuggestions()
            releaseUrlFocus()
            updateLocation(tab, false)
            openTab(tab.envId, item.url)
        }
        labels.add("复制链接")
        actions.add {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("网页地址", item.url))
            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
        }
        if (item.isWeb) {
            labels.add(if (pinned) "取消固定" else "固定为这个网站显示的页面")
            actions.add {
                if (pinned) suggestPins.remove(tab.envId, item.host)
                else suggestPins.set(tab.envId, item.host, item.url, item.title)
                invalidateSuggestionCache()
                updateSuggestions()
            }
        }
        if (found.isNotEmpty()) {
            labels.add(if (entry.wholeSite) "删除这个网站的历史" else "删除这条历史")
            actions.add { confirmRemoveHistory(tab.envId, entry, item, found) }
        }
        AlertDialog.Builder(this)
            .setTitle(entry.title)
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .show()
        return true
    }

    private fun confirmRemoveHistory(
        envId: String, entry: Suggestion, item: AddressSuggest.Item, found: List<History.Entry>
    ) {
        AlertDialog.Builder(this)
            .setTitle(if (entry.wholeSite) "删除这个网站的历史？" else "删除这条历史？")
            .setMessage(if (entry.wholeSite) "${item.host}（共 ${found.size} 条）" else displayUrl(item.url))
            .setPositiveButton("删除") { _, _ ->
                for (e in found) history.remove(e)
                // 删掉的网页如果是固定页面，固定也一起去掉
                if (entry.wholeSite || suggestionPins[item.host]?.let { pageKey(it.url) } == item.key) {
                    suggestPins.remove(envId, item.host)
                }
                invalidateSuggestionCache()
                updateSuggestions()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 书签 / 历史共用的列表页。ListView 只给看得见的行绑定数据。
     * 行有三种视图：分组标题、历史行（右边圆形 ×）、书签 / 文件夹行（右边 ⋮）。
     */
    private inner class PageListAdapter : BaseAdapter() {
        override fun getCount(): Int = listRows.size
        override fun getItem(position: Int): Any = listRows[position]
        override fun hasStableIds(): Boolean = true
        override fun getItemId(position: Int): Long {
            val ref = listRows[position].ref ?: return Long.MIN_VALUE + position
            return listStableIds.getOrPut(ref) { nextListStableId++ }
        }
        override fun getViewTypeCount(): Int = 3
        override fun getItemViewType(position: Int): Int = when (listRows[position].kind) {
            ROW_HEADER -> 0
            ROW_HISTORY -> 1
            else -> 2
        }
        override fun areAllItemsEnabled(): Boolean = false
        override fun isEnabled(position: Int): Boolean = listRows[position].kind != ROW_HEADER

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = listRows[position]
            if (row.kind == ROW_HEADER) {
                val tv = (convertView as? TextView) ?: buildHeaderRow()
                tv.text = row.title
                return tv
            }
            val holder = (convertView?.tag as? ListHolder)
                ?: buildListRow(row.kind == ROW_HISTORY).also { it.root.tag = it }
            holder.title.text = row.title
            val bookmark = if (row.kind == ROW_BOOKMARK) row.ref as? Bookmark else null
            holder.newBadge.visibility = if (bookmark?.isNew == true) View.VISIBLE else View.GONE
            if (row.kind == ROW_FOLDER) {
                holder.sub.text = "${row.count} 个书签"
                holder.site = null
                holder.letter.visibility = View.GONE
                holder.pic.visibility = View.VISIBLE
                holder.pic.setImageDrawable(holder.folderIcon)
                holder.badge.background = holder.light
            } else {
                holder.sub.text = row.host
                holder.site = row.site
                bindRowIcon(holder, row.title, row.site)
            }
            holder.action.setOnClickListener { onRowAction(row, holder.action) }
            return holder.root
        }
    }

    private fun buildHeaderRow(): TextView = TextView(this).apply {
        textSize = 14f
        setTextColor(Color.rgb(70, 80, 95))
        setPadding(dp(16), dp(18), dp(16), dp(8))
    }

    private fun buildListRow(history: Boolean): ListHolder {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(8), dp(8))
            // 反馈画在当前绑定的数据行上，不再依赖 ListView 的固定位置选择器。
            background = rowRipple()
        }
        val light = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(228, 236, 250)) }
        val dark = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(142, 150, 162)) }
        val badge = FrameLayout(this)
        val pic = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(9), dp(9), dp(9), dp(9))
        }
        val letter = TextView(this).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        badge.addView(pic, FrameLayout.LayoutParams(MATCH, MATCH))
        badge.addView(letter, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(badge, LinearLayout.LayoutParams(dp(40), dp(40)))
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(8), 0)
        }
        val title = TextView(this).apply {
            textSize = 16f
            setTextColor(INK)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val sub = TextView(this).apply {
            textSize = 13f
            setTextColor(MUTED)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val titleLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleLine.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val newBadge = TextView(this).apply {
            text = "新"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(1), dp(6), dp(1))
            background = rounded(Color.rgb(220, 55, 55), 5)
            visibility = View.GONE
        }
        titleLine.addView(newBadge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        info.addView(titleLine)
        info.addView(sub)
        root.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val action: View
        if (history) {
            // 历史行：圆形的 ×，点它删除这一条
            action = ImageView(this).apply {
                setImageDrawable(Icon(Icon.Kind.CLOSE, ICON, dp(16)))
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = "删除"
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(233, 236, 240)) }
                foreground = ripple(16)
            }
            root.addView(action, LinearLayout.LayoutParams(dp(32), dp(32)).apply { rightMargin = dp(8) })
        } else {
            action = iconButton(Icon.Kind.MORE, "更多") {}
            root.addView(action, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        return ListHolder(root, badge, pic, letter, title, newBadge, sub, action, light, dark, Icon(Icon.Kind.FOLDER, BLUE, dp(22)))
    }

    /**
     * 书签 / 历史页。平板（宽度 >= TABLET_DP）：贴右的面板 + 半透明遮罩，顶上一排图标（书签 / 历史 / 下载 / 关闭），
     * 和下载页一样；手机：全屏，顶部是返回箭头。两种形式用同一套视图，只在 layoutListPanel 里切换显示。
     * 大标题右边是排序图标（书签页还有新建文件夹图标）；历史页标题下面是“删除浏览数据…”。
     */
    private fun buildListPage(): FrameLayout {
        val outer = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true // 吞掉触摸，免得点穿到下面的网页
        }
        listPage = outer
        listScrim = View(this).apply {
            setBackgroundColor(Color.argb(110, 0, 0, 0))
            setOnClickListener { closeList() }
        }
        outer.addView(listScrim, FrameLayout.LayoutParams(MATCH, MATCH))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            isClickable = true
        }
        listPanel = box
        outer.addView(box, FrameLayout.LayoutParams(MATCH, MATCH))

        // 平板才显示的一排图标：书签 / 历史 / 下载 / 关闭；当前那一格底下有蓝色下划线
        val listTabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }
        listTabs = listTabsRow
        listStarIcon = ImageView(this)
        listStarLine = View(this).apply { setBackgroundColor(BLUE) }
        listHistIcon = ImageView(this)
        listHistLine = View(this).apply { setBackgroundColor(BLUE) }
        listTabsRow.addView(listTabCell(listStarIcon, listStarLine) { showList(LIST_BOOKMARKS) }, LinearLayout.LayoutParams(0, MATCH, 1f))
        listTabsRow.addView(listTabCell(listHistIcon, listHistLine) { showList(LIST_HISTORY) }, LinearLayout.LayoutParams(0, MATCH, 1f))
        val dlIcon = ImageView(this).apply { setImageDrawable(Icon(Icon.Kind.DOWNLOAD, ICON, dp(26))) }
        listTabsRow.addView(listTabCell(dlIcon, null) { closeList(); downloadsPage.show() }, LinearLayout.LayoutParams(0, MATCH, 1f))
        val closeIcon = ImageView(this).apply { setImageDrawable(Icon(Icon.Kind.CLOSE, ICON, dp(26))) }
        listTabsRow.addView(listTabCell(closeIcon, null) { closeList() }, LinearLayout.LayoutParams(0, MATCH, 1f))
        box.addView(listTabsRow, LinearLayout.LayoutParams(MATCH, dp(52)))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(4))
            setBackgroundColor(Color.WHITE)
        }
        listBack = iconButton(Icon.Kind.BACK, "返回") { listBackAction() }
        header.addView(listBack, LinearLayout.LayoutParams(dp(48), dp(48)))
        listTitle = TextView(this).apply {
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            setPadding(dp(8), 0, 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(listTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        listSync = iconButton(Icon.Kind.REFRESH, "从坚果云同步") { syncList() }
        header.addView(listSync, LinearLayout.LayoutParams(dp(44), dp(44)))
        listSort = iconButton(Icon.Kind.SORT, "排序") { showSortMenu(listSort) }
        header.addView(listSort, LinearLayout.LayoutParams(dp(44), dp(44)))
        listAddFolder = iconButton(Icon.Kind.FOLDER_ADD, "新建文件夹") { promptNewFolder() }
        header.addView(listAddFolder, LinearLayout.LayoutParams(dp(44), dp(44)))
        box.addView(header, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 只有历史页显示：蓝色的“删除浏览数据…”，右边是当前账号名
        val histBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }
        val clearLink = TextView(this).apply {
            text = "删除浏览数据…"
            textSize = 15f
            setTextColor(BLUE)
            setPadding(0, dp(10), dp(12), dp(10))
            setOnClickListener { confirmClearHistory() }
        }
        histBar.addView(clearLink, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        listAccount = TextView(this).apply {
            textSize = 13f
            setTextColor(MUTED)
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        histBar.addView(listAccount, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        listHistBar = histBar
        box.addView(histBar, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(View(this).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(MATCH, dp(1)))

        val frame = FrameLayout(this)
        listAdapter = PageListAdapter()
        listView = ListView(this).apply {
            setBackgroundColor(Color.WHITE)
            adapter = listAdapter
            selector = ColorDrawable(Color.TRANSPARENT)
            divider = null
            dividerHeight = 0
            setOnItemClickListener { _, _, position, _ ->
                listRows.getOrNull(position)?.let { openFromList(it) }
            }
        }
        listEmpty = TextView(this).apply {
            textSize = 14f
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        frame.addView(listView, FrameLayout.LayoutParams(MATCH, MATCH))
        frame.addView(listEmpty, FrameLayout.LayoutParams(MATCH, MATCH))
        box.addView(frame, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return outer
    }

    /** 顶上一排图标里的一格；line 不为空的那格是可选中的（选中时才显示下划线）。 */
    private fun listTabCell(icon: ImageView, line: View?, onClick: () -> Unit): View {
        val cell = FrameLayout(this).apply {
            background = rowRipple()
            setOnClickListener { onClick() }
        }
        icon.scaleType = ImageView.ScaleType.CENTER
        cell.addView(icon, FrameLayout.LayoutParams(MATCH, MATCH))
        if (line != null) cell.addView(line, FrameLayout.LayoutParams(MATCH, dp(3), Gravity.BOTTOM))
        return cell
    }

    /** 平板：贴右的面板 + 遮罩；手机：全屏、没有遮罩、没有图标排、有返回箭头。 */
    private fun layoutListPanel() {
        val widthPx = resources.displayMetrics.widthPixels
        val wide = resources.configuration.screenWidthDp >= TABLET_DP
        val lp = listPanel.layoutParams as FrameLayout.LayoutParams
        if (wide) {
            listScrim.visibility = View.VISIBLE
            listTabs.visibility = View.VISIBLE
            lp.width = maxOf(dp(360), widthPx / 2).coerceAtMost(widthPx)
            lp.height = MATCH
            lp.gravity = Gravity.END or Gravity.TOP
            lp.topMargin = topInRoot(pageFrame)
        } else {
            listScrim.visibility = View.GONE
            listTabs.visibility = View.GONE
            lp.width = MATCH
            lp.height = MATCH
            lp.gravity = Gravity.TOP
            lp.topMargin = 0
        }
        listPanel.layoutParams = lp
        updateListBack()
    }

    /** 返回箭头：手机一直显示；平板只在书签的文件夹里显示（回上一级）。 */
    private fun updateListBack() {
        val wide = resources.configuration.screenWidthDp >= TABLET_DP
        val inFolder = listMode == LIST_BOOKMARKS && listFolder != null
        val show = !wide || inFolder
        listBack.visibility = if (show) View.VISIBLE else View.GONE
        listTitle.setPadding(if (show) dp(8) else dp(16), 0, 0, 0)
    }

    /** v 的顶边相对整个界面（listPage 的父布局）的位置：沿着父视图一路把 top 加上去。 */
    private fun topInRoot(v: View): Int {
        val stop = listPage.parent
        var y = 0
        var cur: View? = v
        while (cur != null && cur !== stop) {
            y += cur.top
            cur = cur.parent as? View
        }
        return y
    }

    /** 书签 / 历史两个图标：当前模式的变蓝并显示下划线。只在打开 / 切换时调用。 */
    private fun refreshListTabs() {
        val bm = listMode == LIST_BOOKMARKS
        listStarIcon.setImageDrawable(Icon(Icon.Kind.STAR, if (bm) BLUE else ICON, dp(26)))
        listStarLine.visibility = if (bm) View.VISIBLE else View.GONE
        listHistIcon.setImageDrawable(Icon(Icon.Kind.HISTORY, if (bm) ICON else BLUE, dp(26)))
        listHistLine.visibility = if (bm) View.GONE else View.VISIBLE
    }

    private fun showList(mode: Int) {
        endUrlEdit()
        ensureSecondaryPages()
        val tab = current
        if (mode == LIST_HISTORY && tab == null) {
            Toast.makeText(this, "先新建标签", Toast.LENGTH_SHORT).show()
            return
        }
        listMode = mode
        listEnvId = tab?.envId
        listFolder = null
        if (mode == LIST_BOOKMARKS) ensureBookmarkDataLoaded()
        rebuildListRows()
        refreshListHeader()
        refreshListTabs()
        listAdapter.notifyDataSetChanged()
        listView.setSelection(0)
        layoutListPanel()
        clearListHighlight()
        listPage.visibility = View.VISIBLE
    }

    /** 上次点击的水波纹在页面隐藏时可能没播完，显示前直接结束掉，免得在别的书签行上亮一下。 */
    private fun clearListHighlight() {
        listView.isPressed = false
        listView.jumpDrawablesToCurrentState()
    }

    private fun rebuildListRows() {
        listRows.clear()
        if (listMode == LIST_BOOKMARKS) buildBookmarkRows() else buildHistoryRows()
        // 只保留当前列表仍在使用的数据对象，避免删除 / 清空后长期持有旧条目。
        val active = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        listRows.forEach { row -> row.ref?.let { active.add(it) } }
        listStableIds.keys.retainAll(active)
    }

    private fun <T> sortItems(
        src: List<T>, mode: Int,
        label: (T) -> String, added: (T) -> Long, opened: (T) -> Long
    ): List<T> = when (mode) {
        SORT_MANUAL -> src
        SORT_NEWEST -> src.sortedByDescending { added(it) }
        SORT_OLDEST -> src.asReversed().sortedBy { added(it) }
        SORT_OPENED -> src.sortedByDescending { opened(it) }
        SORT_AZ -> src.sortedWith(Comparator { a, b -> collator.compare(label(a), label(b)) })
        else -> src.sortedWith(Comparator { a, b -> collator.compare(label(b), label(a)) })
    }

    /** 当前目录只显示直接子文件夹和直接书签。 */
    private fun buildBookmarkRows() {
        val folderId = listFolder
        val children = bookmarkFolders.filter { it.parentId == folderId }
        val counts = HashMap<String, Int>()
        for (bookmark in bookmarks) {
            val parent = bookmark.folder ?: continue
            counts[parent] = (counts[parent] ?: 0) + 1
        }
        val fs = sortItems(children, bookmarkSort, { it.name }, { it.added }, { it.opened })
        for (f in fs) {
            listRows.add(ListRow(ROW_FOLDER, f.name, "", f, counts[f.id] ?: 0))
        }
        val items = bookmarks.filter { it.folder == folderId }
        val sorted = sortItems(items, bookmarkSort, { it.title.ifBlank { hostOf(it.url) } }, { it.added }, { it.opened })
        for (b in sorted) listRows.add(ListRow(ROW_BOOKMARK, b.title.ifBlank { hostOf(b.url) }, b.url, b))
    }

    private fun historyRow(e: History.Entry) = ListRow(ROW_HISTORY, e.title.ifBlank { hostOf(e.url) }, e.url, e)

    /** 历史页的行：按日期 / 网站分组的带标题行，或 A–Z、Z–A 的平铺列表。 */
    private fun buildHistoryRows() {
        val envId = listEnvId
        val src = history.all().filter { it.envId == envId } // 最新在前
        when (historySort) {
            HSORT_NEWEST -> addDateGroups(src)
            HSORT_OLDEST -> addDateGroups(src.asReversed())
            HSORT_SITE -> {
                val groups = LinkedHashMap<String, ArrayList<History.Entry>>()
                for (e in src) groups.getOrPut(hostOf(e.url)) { ArrayList() }.add(e)
                for ((host, entries) in groups) {
                    listRows.add(ListRow(ROW_HEADER, host))
                    for (e in entries) listRows.add(historyRow(e))
                }
            }
            else -> {
                val mode = if (historySort == HSORT_AZ) SORT_AZ else SORT_ZA
                val sorted = sortItems(src, mode, { it.title.ifBlank { hostOf(it.url) } }, { it.time }, { it.time })
                for (e in sorted) listRows.add(historyRow(e))
            }
        }
    }

    private fun zeroTime(cal: Calendar) {
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
    }

    /** 按天分组：今天 – 日期、昨天 – 日期、更早的只写日期。list 已经按时间排好，换一天就加一个标题行。 */
    private fun addDateGroups(list: List<History.Entry>) {
        val fmt = SimpleDateFormat("yyyy年M月d日", Locale.CHINA)
        val cal = Calendar.getInstance()
        zeroTime(cal)
        val todayStart = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, -1)
        val yesterdayStart = cal.timeInMillis
        var curStart = 0L
        var curEnd = 0L // 起点 = 终点 = 0：第一条一定会开一个新分组
        for (e in list) {
            if (e.time < curStart || e.time >= curEnd) {
                cal.timeInMillis = e.time
                zeroTime(cal)
                curStart = cal.timeInMillis
                cal.add(Calendar.DAY_OF_YEAR, 1)
                curEnd = cal.timeInMillis
                val date = fmt.format(Date(curStart))
                val head = when (curStart) {
                    todayStart -> "今天 – $date"
                    yesterdayStart -> "昨天 – $date"
                    else -> date
                }
                listRows.add(ListRow(ROW_HEADER, head))
            }
            listRows.add(historyRow(e))
        }
    }

    /** 标题（书签 / 文件夹名 / 历史记录）、各个按钮的显示、空列表提示。 */
    private fun refreshListHeader() {
        val bm = listMode == LIST_BOOKMARKS
        val folder = listFolder?.let { id -> bookmarkFolders.firstOrNull { it.id == id } }
        listTitle.text = if (bm) (folder?.name ?: "书签") else "历史记录"
        listAddFolder.visibility = if (bm) View.VISIBLE else View.GONE
        listHistBar.visibility = if (bm) View.GONE else View.VISIBLE
        if (!bm) {
            val name = listEnvId?.let { envs[it]?.name } ?: ""
            listAccount.text = "账号：$name"
        }
        listEmpty.text = when {
            !bm -> "这个账号还没有历史记录"
            folder != null -> "这个文件夹是空的"
            else -> "还没有书签，在网页的菜单里选“添加书签”"
        }
        listEmpty.visibility = if (listRows.isEmpty()) View.VISIBLE else View.GONE
        updateListBack()
    }

    private fun closeList() {
        listPage.visibility = View.GONE
        listMode = LIST_NONE
        listFolder = null
        listRows.clear()
        listAdapter.notifyDataSetChanged()
        // 关页后不再拉图标：队列清空。解码好的小图留着，重开列表直接用（内存紧张时在 onTrimMemory 里清）
        iconQueue.clear()
        iconQueued.clear()
        iconMissing.clear()
    }

    /** 返回箭头 / 返回键：逐级返回父文件夹，根目录再关闭列表页。 */
    private fun listBackAction() {
        if (listMode == LIST_BOOKMARKS && listFolder != null) {
            listFolder = bookmarkFolders.firstOrNull { it.id == listFolder }?.parentId
            showCurrentList()
        } else closeList()
    }

    /** 重新排行并刷新（只在用户改排序 / 进出文件夹 / 编辑移动书签时调用），回到列表顶部。 */
    private fun showCurrentList() {
        if (listMode == LIST_BOOKMARKS) ensureBookmarkDataLoaded()
        rebuildListRows()
        refreshListHeader()
        listAdapter.notifyDataSetChanged()
        listView.setSelection(0)
        clearListHighlight()
    }

    private fun openFromList(row: ListRow) {
        when (row.kind) {
            ROW_HEADER -> {}
            ROW_FOLDER -> {
                val f = row.ref as? BookmarkFolder ?: return
                f.opened = System.currentTimeMillis()
                bookmarksDirty = true
                listFolder = f.id
                showCurrentList()
            }
            else -> {
                val tab = current
                if (tab == null) {
                    Toast.makeText(this, "先新建标签", Toast.LENGTH_SHORT).show()
                    return
                }
                if (row.kind == ROW_BOOKMARK) {
                    (row.ref as? Bookmark)?.let {
                        it.opened = System.currentTimeMillis()
                        it.isNew = false
                        bookmarksDirty = true
                    }
                }
                closeList()
                load(tab, row.url)
            }
        }
    }

    private fun saveBookmarks() {
        bookmarkUrlCache = null
        invalidateSuggestionCache()
        bookmarkStore.save(bookmarks, bookmarkFolders)
        bookmarksDirty = false
    }

    /**
     * 书签 / 历史页右上角的同步按钮：只在点它的时候联网（后台线程，一次 PROPFIND + 别的设备的文件各一次下载 + 变了才上传一次）。
     * 同步期间弹一个不能取消的提示框，免得列表在合并中被改；失败只提示，不自动重试。
     */
    private fun syncList() {
        if (listSyncing) return
        val cfg = CloudSync.load(this)
        if (cfg == null) {
            Toast.makeText(this, "请先在 设置 → 本地备份与恢复 → 坚果云设置 里填好坚果云账号", Toast.LENGTH_LONG).show()
            return
        }
        val isBookmarks = listMode == LIST_BOOKMARKS
        val now = System.currentTimeMillis()
        val state = ListSync.State(this)
        val envNameById = HashMap<String, String>()
        val envIdByName = HashMap<String, String>()
        // 历史按固定的同步标识对应账号（不是当前名称）：改名、重名都不会串账号
        if (!isBookmarks) envs = envStore.assignSyncKeys().associateBy { it.id }
        for (e in envs.values) {
            val key = e.syncKey ?: e.name
            envNameById[e.id] = key
            envIdByName.putIfAbsent(key, e.id)
        }
        if (isBookmarks) saveBookmarks() // 顺便让每条书签的 ot 和列表顺序对齐，下面按它算本机记录
        val local = if (isBookmarks) {
            ListSync.bookmarkRecords(bookmarks, bookmarkFolders, state.meta(false), now, bookmarkSort, BrowserPrefs.bookmarkSortChangedAt(this))
        } else {
            ListSync.historyRecords(history.all(), envNameById, state.meta(true), now, History.MAX)
        }
        val known: Set<String>? = if (isBookmarks) null else envIdByName.keys
        listSyncing = true
        val dialog = AlertDialog.Builder(this).setMessage("正在和坚果云同步…").setCancelable(false).create()
        dialog.show()
        Thread {
            val result = runCatching { ListSync.run(cfg, state, !isBookmarks, local, now, known) }
            runOnUiThread {
                dialog.dismiss()
                listSyncing = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { outcome ->
                    val applied = ListSync.Applied()
                    if (isBookmarks) {
                        val a = ListSync.applyBookmarks(outcome.merged, local, bookmarks, bookmarkFolders, now)
                        applied.added = a.added; applied.updated = a.updated; applied.removed = a.removed
                        outcome.merged["s:bookmark-sort"]?.takeIf { !it.dead }?.title?.toIntOrNull()?.let { mode ->
                            if (mode in SORT_MANUAL..SORT_ZA) {
                                bookmarkSort = mode
                                BrowserPrefs.setBookmarkSort(this, mode, outcome.merged["s:bookmark-sort"]?.mt)
                            }
                        }
                        saveBookmarks()
                        ListSync.finishBookmarks(state, outcome.merged, bookmarks, bookmarkFolders)
                        if (listFolder != null && bookmarkFolders.none { it.id == listFolder }) listFolder = null
                        updateStar()
                    } else {
                        val list = ListSync.applyHistory(outcome.merged, local, history.all(), envIdByName, History.MAX, applied)
                        history.replaceAll(list)
                        invalidateSuggestionCache()
                        ListSync.finishHistory(state, outcome.merged, list, envNameById)
                    }
                    if (listMode == LIST_BOOKMARKS || listMode == LIST_HISTORY) {
                        rebuildListRows()
                        refreshListHeader()
                        listAdapter.notifyDataSetChanged()
                    }
                    var msg = "同步完成：新增 ${applied.added}、更新 ${applied.updated}、删除 ${applied.removed}"
                    if (outcome.badFiles > 0) msg += "；有 ${outcome.badFiles} 份别的设备的文件解不开（坚果云应用密码是否一致？）"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    Toast.makeText(this, error.message ?: "同步失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** 从列表里去掉一行（不重排）；它是某个分组里的最后一行时，分组标题也一起去掉。 */
    private fun removeListRow(row: ListRow) {
        val i = listRows.indexOf(row)
        if (i < 0) return
        listRows.removeAt(i)
        if (i > 0 && listRows[i - 1].kind == ROW_HEADER && (i >= listRows.size || listRows[i].kind == ROW_HEADER)) {
            listRows.removeAt(i - 1)
        }
        refreshListHeader()
        listAdapter.notifyDataSetChanged()
    }

    /** 行右边按钮：历史行 = 删除这一条；书签 / 文件夹 = 弹 ⋮ 菜单。 */
    private fun onRowAction(row: ListRow, anchor: View) {
        when (row.kind) {
            ROW_HISTORY -> {
                val e = row.ref as? History.Entry ?: return
                history.remove(e)
                invalidateSuggestionCache()
                removeListRow(row)
            }
            ROW_BOOKMARK -> (row.ref as? Bookmark)?.let { showBookmarkMenu(anchor, it, row) }
            ROW_FOLDER -> (row.ref as? BookmarkFolder)?.let { showFolderMenu(anchor, it, row) }
        }
    }

    /** 手动顺序下，书签 i 在同一个文件夹里往 dir（-1 上 / +1 下）方向的邻居位置；没有返回 -1。 */
    private fun bookmarkPeer(i: Int, dir: Int): Int {
        val f = bookmarks[i].folder
        var j = i + dir
        while (j in bookmarks.indices) {
            if (bookmarks[j].folder == f) return j
            j += dir
        }
        return -1
    }

    private fun showBookmarkMenu(anchor: View, b: Bookmark, row: ListRow) {
        val popup = PopupMenu(this, anchor, Gravity.END)
        popup.menu.add(0, LMENU_EDIT, 0, "编辑")
        popup.menu.add(0, LMENU_MOVE, 1, "移到文件夹")
        if (bookmarkSort == SORT_MANUAL) {
            val i = bookmarks.indexOf(b)
            if (i >= 0 && bookmarkPeer(i, -1) >= 0) popup.menu.add(0, LMENU_UP, 2, "上移")
            if (i >= 0 && bookmarkPeer(i, 1) >= 0) popup.menu.add(0, LMENU_DOWN, 3, "下移")
        }
        popup.menu.add(0, LMENU_DELETE, 4, "删除")
        popup.setOnMenuItemClickListener { m ->
            when (m.itemId) {
                LMENU_EDIT -> showEditBookmarkDialog(b)
                LMENU_MOVE -> showMoveDialog(b)
                LMENU_UP, LMENU_DOWN -> {
                    val i = bookmarks.indexOf(b)
                    val j = if (i >= 0) bookmarkPeer(i, if (m.itemId == LMENU_UP) -1 else 1) else -1
                    if (j >= 0) {
                        Collections.swap(bookmarks, i, j)
                        saveBookmarks()
                        rebuildListRows()
                        listAdapter.notifyDataSetChanged()
                    }
                }
                LMENU_DELETE -> {
                    bookmarks.remove(b)
                    listStableIds.remove(b)
                    saveBookmarks()
                    updateStar() // 当前网页正好是这条书签时，星星变回未收藏
                    removeListRow(row)
                }
            }
            true
        }
        popup.show()
    }

    private fun showFolderMenu(anchor: View, f: BookmarkFolder, row: ListRow) {
        val popup = PopupMenu(this, anchor, Gravity.END)
        popup.menu.add(0, LMENU_RENAME, 0, "重命名")
        if (bookmarkSort == SORT_MANUAL) {
            val peers = bookmarkFolders.filter { it.parentId == f.parentId }
            val i = peers.indexOf(f)
            if (i > 0) popup.menu.add(0, LMENU_UP, 1, "上移")
            if (i >= 0 && i < peers.size - 1) popup.menu.add(0, LMENU_DOWN, 2, "下移")
        }
        popup.menu.add(0, LMENU_DELETE, 3, "删除")
        popup.setOnMenuItemClickListener { m ->
            when (m.itemId) {
                LMENU_RENAME -> Ui.promptName(this, "重命名文件夹", f.name) { name ->
                    f.name = name
                    saveBookmarks()
                    rebuildListRows()
                    listAdapter.notifyDataSetChanged()
                }
                LMENU_UP, LMENU_DOWN -> {
                    val peers = bookmarkFolders.filter { it.parentId == f.parentId }
                    val i = peers.indexOf(f)
                    val j = if (m.itemId == LMENU_UP) i - 1 else i + 1
                    if (i >= 0 && j in peers.indices) {
                        val other = peers[j]
                        Collections.swap(bookmarkFolders, bookmarkFolders.indexOf(f), bookmarkFolders.indexOf(other))
                        saveBookmarks()
                        rebuildListRows()
                        listAdapter.notifyDataSetChanged()
                    }
                }
                LMENU_DELETE -> confirmDeleteFolder(f, row)
            }
            true
        }
        popup.show()
    }

    private fun confirmDeleteFolder(f: BookmarkFolder, row: ListRow) {
        val subtree = HashSet<String>()
        subtree.add(f.id)
        var changed: Boolean
        do {
            changed = false
            for (child in bookmarkFolders) if (child.parentId in subtree && subtree.add(child.id)) changed = true
        } while (changed)
        val n = bookmarks.count { it.folder in subtree }
        AlertDialog.Builder(this)
            .setTitle("删除文件夹")
            .setMessage("删除文件夹“${bookmarkFolderPath(f.id)}”及其子文件夹和 $n 个书签？")
            .setPositiveButton("删除") { _, _ ->
                val removedBookmarks = bookmarks.filter { it.folder in subtree }
                bookmarks.removeAll { it.folder in subtree }
                removedBookmarks.forEach { listStableIds.remove(it) }
                val removedFolders = bookmarkFolders.filter { it.id in subtree }
                removedFolders.forEach { listStableIds.remove(it) }
                bookmarkFolders.removeAll { it.id in subtree }
                listStableIds.remove(f)
                saveBookmarks()
                updateStar() // 当前网页的书签可能在这个文件夹里
                removeListRow(row)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptNewFolder() {
        Ui.promptName(this, "新建文件夹", "") { name ->
            bookmarkFolders.add(0, BookmarkFolder(BookmarkFolder.newId(), name, System.currentTimeMillis(), parentId = listFolder))
            saveBookmarks()
            showCurrentList()
        }
    }

    private fun showMoveDialog(b: Bookmark) {
        if (bookmarkFolders.isEmpty()) {
            Toast.makeText(this, "还没有文件夹，先点右上角的图标新建", Toast.LENGTH_SHORT).show()
            return
        }
        val names = ArrayList<String>()
        names.add("书签")
        for (f in bookmarkFolders) names.add(bookmarkFolderPath(f.id))
        AlertDialog.Builder(this)
            .setTitle("移到文件夹")
            .setItems(names.toTypedArray()) { _, which ->
                val target = if (which == 0) null else bookmarkFolders[which - 1].id
                if (target != b.folder) {
                    b.folder = target
                    saveBookmarks()
                    rebuildListRows()
                    refreshListHeader()
                    listAdapter.notifyDataSetChanged()
                }
            }
            .show()
    }

    /** 编辑书签：改名称和网址。网址没写协议时补 https://；和别的书签重复就不保存。 */
    private fun showEditBookmarkDialog(b: Bookmark) {
        val nameInput = EditText(this).apply {
            setText(b.title)
            hint = "名称"
            textSize = 16f
            setTextColor(INK)
            setSingleLine(true)
        }
        val editUrl = EditText(this).apply {
            setText(b.url)
            hint = "网址"
            textSize = 14f
            setTextColor(INK)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(nameInput, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(editUrl, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("编辑书签")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                var u = editUrl.text.toString().trim()
                if (u.isEmpty()) {
                    Toast.makeText(this, "网址不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (!u.contains("://")) u = "https://$u"
                if (bookmarks.any { it !== b && it.url == u }) {
                    Toast.makeText(this, "已有相同网址的书签", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                b.title = nameInput.text.toString().trim().ifBlank { hostOf(u) }
                b.url = u
                saveBookmarks()
                updateStar()
                rebuildListRows()
                listAdapter.notifyDataSetChanged()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 排序下拉菜单：圆角白卡片，当前选中的那一项右边打钩；选择会记住。 */
    private fun showSortMenu(anchor: View) {
        val bm = listMode == LIST_BOOKMARKS
        val names = if (bm) {
            arrayOf("按手动顺序排序", "从新到旧排序", "从旧到新排序", "按上次打开时间排序", "从 A 到 Z 排序", "从 Z 到 A 排序")
        } else {
            arrayOf("从新到旧排序", "从旧到新排序", "按网站分组", "从 A 到 Z 排序", "从 Z 到 A 排序")
        }
        val selected = if (bm) bookmarkSort else historySort
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        var popup: PopupWindow? = null
        for (i in names.indices) {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(20), 0, dp(16), 0)
                background = rowRipple()
                setOnClickListener {
                    popup?.dismiss()
                    chooseSort(i)
                }
            }
            line.addView(TextView(this).apply {
                text = names[i]
                textSize = 16f
                setTextColor(INK)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(ImageView(this).apply {
                setImageDrawable(Icon(Icon.Kind.CHECK, BLUE, dp(22)))
                visibility = if (i == selected) View.VISIBLE else View.INVISIBLE
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
            box.addView(line, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val p = PopupWindow(box, dp(270), ViewGroup.LayoutParams.WRAP_CONTENT, true)
        p.setBackgroundDrawable(rounded(Color.WHITE, 14))
        p.elevation = dp(10).toFloat()
        popup = p
        p.showAsDropDown(anchor, 0, 0, Gravity.END)
    }

    private fun chooseSort(mode: Int) {
        if (listMode == LIST_BOOKMARKS) {
            if (mode == bookmarkSort) return
            bookmarkSort = mode
            BrowserPrefs.setBookmarkSort(this, mode)
        } else {
            if (mode == historySort) return
            historySort = mode
            BrowserPrefs.setHistorySort(this, mode)
        }
        showCurrentList()
    }

    // ───────────────────────── 书签 / 历史行的网站图标 ─────────────────────────

    /** 有图标就显示图标（浅色圆底），没有就显示名称首字母（灰色圆底）；没有图标的网站排队去拉。 */
    private fun bindRowIcon(h: ListHolder, label: String, site: String?) {
        val bmp = if (site != null) iconFor(site) else null
        if (bmp != null) {
            h.letter.visibility = View.GONE
            h.pic.visibility = View.VISIBLE
            h.pic.setImageBitmap(bmp)
            h.badge.background = h.light
        } else {
            h.pic.visibility = View.GONE
            h.letter.visibility = View.VISIBLE
            h.letter.text = firstLetter(label)
            h.badge.background = h.dark
        }
    }

    private fun firstLetter(label: String): String {
        val t = label.trim()
        if (t.isEmpty()) return "?"
        return String(Character.toChars(t.codePointAt(0))).uppercase()
    }

    /** 先看内存里的小图；没有就在后台读文件，文件也没有才排队去拉（这之前先显示首字母）。 */
    private fun iconFor(site: String): Bitmap? {
        iconCache.get(site)?.let { return it }
        if (site in iconMissing) {
            queueIcon(site)
        } else if (iconReading.add(site)) {
            Favicons.loadAsync(this, site) { bmp -> onIconRead(site, bmp) }
        }
        return null
    }

    private fun onIconRead(site: String, bmp: Bitmap?) {
        iconReading.remove(site)
        if (isDestroyed || listMode == LIST_NONE) return
        if (bmp != null) {
            iconCache.put(site, bmp)
            refreshIconRows(site)
        } else {
            iconMissing.add(site)
            if (isSiteVisible(site)) queueIcon(site)
        }
    }

    /** 只刷新还在屏幕上、属于这个网站的那几行。 */
    private fun refreshIconRows(site: String) {
        for (i in 0 until listView.childCount) {
            val h = listView.getChildAt(i).tag as? ListHolder ?: continue
            if (h.site == site) bindRowIcon(h, h.title.text.toString(), site)
        }
    }

    private fun queueIcon(site: String) {
        if (site in Favicons.failed || site in iconQueued || site == iconFetching) return
        iconQueued.add(site)
        iconQueue.addLast(site)
        // 等这一轮布局结束、看得见的行确定了再开始（只 post 一次，不循环）
        if (!iconPumpPosted) {
            iconPumpPosted = true
            listView.post {
                iconPumpPosted = false
                pumpIcons()
            }
        }
    }

    private fun isSiteVisible(site: String): Boolean {
        for (i in listView.firstVisiblePosition..listView.lastVisiblePosition) {
            if (listRows.getOrNull(i)?.site == site) return true
        }
        return false
    }

    /** 一次只拉一个：按排队顺序取，已经滚出屏幕的丢掉（再滚回来会重新排队）。 */
    private fun pumpIcons() {
        if (iconFetching != null || listMode == LIST_NONE || iconQueue.isEmpty()) return
        backgroundTaskScheduler.enqueue(
            "list-icon",
            BackgroundTaskScheduler.Priority.BACKGROUND_ICON
        ) { done ->
            while (iconQueue.isNotEmpty()) {
                val site = iconQueue.removeFirst()
                iconQueued.remove(site)
                if (!isSiteVisible(site) || iconCache.get(site) != null) continue
                iconFetching = site
                val app = applicationContext
                val control = Favicons.FetchControl()
                listIconFetchControl = control
                Thread {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                    val ok = Favicons.fetch(app, site, control)
                    val bmp = if (ok && !control.isCancelled()) Favicons.load(app, site) else null
                    runOnUiThread {
                        if (listIconFetchControl === control) listIconFetchControl = null
                        onIconFetched(site, bmp, control.isCancelled())
                        done()
                        pumpIcons()
                    }
                }.start()
                return@enqueue
            }
            done()
        }
    }

    private fun onIconFetched(site: String, bmp: Bitmap?, cancelled: Boolean = false) {
        iconFetching = null
        if (cancelled) {
            if (!isDestroyed && listMode != LIST_NONE && isSiteVisible(site) && iconQueued.add(site)) {
                iconQueue.addFirst(site)
            }
            return
        }
        if (isDestroyed) return
        if (bmp != null) {
            iconMissing.remove(site)
            iconCache.put(site, bmp)
            // 只刷新还在屏幕上、属于这个网站的那几行
            for (i in 0 until listView.childCount) {
                val h = listView.getChildAt(i).tag as? ListHolder ?: continue
                if (h.site == site) bindRowIcon(h, h.title.text.toString(), site)
            }
        } else {
            Favicons.failed.add(site) // 本次运行不再重试，下次启动应用再试一次
        }
    }

    private fun confirmClearHistory() {
        val envId = listEnvId ?: return
        val name = envs[envId]?.name ?: ""
        AlertDialog.Builder(this)
            .setTitle("删除浏览数据")
            .setMessage("清空账号“$name”的全部历史记录？")
            .setPositiveButton("清空") { _, _ ->
                history.clear(envId)
                invalidateSuggestionCache()
                listRows.clear()
                refreshListHeader()
                listAdapter.notifyDataSetChanged()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun iconButton(kind: Icon.Kind, description: String, onClick: () -> Unit) =
        ImageView(this).apply {
            setImageDrawable(Icon(kind, ICON, dp(24)))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = description
            background = ripple()
            setOnClickListener { onClick() }
        }

    /**
     * 图标按钮的点按反馈：控件正中一个圆，直径 = 图标自己的大小（iconDp），水纹波被遮罩限制在这个圆里，不会超出图标。
     * 不用主题自带的无边界水纹波：它的半径跟着控件大小走，大按钮和整行上会特别大。
     */
    private fun ripple(iconDp: Int = 24): Drawable =
        RippleDrawable(ColorStateList.valueOf(Color.argb(48, 0, 0, 0)), null, CircleMask(dp(iconDp)))

    /** 整行 / 文字按钮的点按反馈：限制在控件自己的范围内，不向外扩散。 */
    private fun rowRipple(): Drawable =
        RippleDrawable(ColorStateList.valueOf(Color.argb(30, 0, 0, 0)), null, ColorDrawable(Color.WHITE))

    private fun dp(value: Int) = Ui.dp(this, value)

    /** 快捷方式图标方块上的按下效果：限制在方块内（圆角和方块一致），不向外扩散。 */
    private fun tileRipple(): Drawable = RippleDrawable(
        ColorStateList.valueOf(Color.argb(60, 0, 0, 0)), null, rounded(Color.WHITE, 14)
    )

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    companion object {
        @Volatile private var restoreRefreshPending = false

        fun markRestoreApplied() {
            restoreRefreshPending = true
        }

        private fun consumeRestoreRefresh(): Boolean {
            val pending = restoreRefreshPending
            restoreRefreshPending = false
            return pending
        }

        const val EXTRA_ID = "com.example.multiaccount.extra.ENV_ID"
        const val EXTRA_NAME = "com.example.multiaccount.extra.ENV_NAME"

        /** 后台最多保留几个还活着的会话（不含当前标签）。 */
        private const val MAX_BACKGROUND = 4
        /** 应用退到后台时保留的后台会话数（不含当前标签）。 */
        private const val MAX_BACKGROUND_HIDDEN = 2
        /** 退后台后补存晚到快照的次数上限和时间范围。 */
        private const val MAX_LATE_STATE_SAVES = 3
        private const val LATE_STATE_WINDOW_MS = 10_000L
        private const val BLANK = "about:blank"
        private const val HTTPS_ONLY_ERROR_PAGE = "resource://android/assets/https_only_error.html"
        private const val SAFE_BROWSING_ERROR_PAGE = "resource://android/assets/safe_browsing_error.html"
        private const val DOH_ERROR_PAGE = "resource://android/assets/doh_error.html"
        private const val NET_ERROR_PAGE = "resource://android/assets/net_error.html"
        /** 内核自己能处理的协议；其余的交给别的应用 */
        private val ENGINE_SCHEMES = setOf(
            "http", "https", "about", "data", "blob", "javascript", "file", "resource",
            "moz-extension", "ws", "wss", "view-source"
        )
        /** Tab 内部进度记录的起始值，不用于视觉填充。 */
        private const val PROGRESS_MIN = 8
        /** 连接阶段浅色细线；开始加载后切换为 BLUE 实色。 */
        private val PROGRESS_CONNECTING = Color.rgb(170, 195, 220)
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

        private val BLUE = Color.rgb(35, 105, 190)
        private val INK = Color.rgb(35, 45, 58)
        private val MUTED = Color.rgb(125, 135, 148)
        private const val START_TEXT_PLAIN = 0
        private const val START_TEXT_BLACK = 1
        private const val START_TEXT_WHITE = 2
        private val ICON = Color.rgb(55, 65, 80)
        private val FIELD = Color.rgb(238, 241, 245)
        private val STAR_ON = Color.rgb(240, 170, 30)
        private val STRIP_COUNT = Color.rgb(215, 45, 45)
        private const val STRIP_COUNT_W = 30
        private const val TAB_MENU_MAX_PHONE = 4
        private const val TAB_MENU_MAX_TABLET = 6
        private const val TAB_MENU_W = 360
        private const val TAB_MENU_ROW_H = 100
        private const val TAB_MENU_COUNT_H = 22
        private const val TAB_MENU_PAD = 4
        private const val DOWNLOAD_BAR_MS = 4000L
        /** 下载提示条底边距屏幕底部的高度（dp），按原系统 Toast 的位置量的；不合适只改这个数。 */
        private const val DOWNLOAD_BAR_BOTTOM_DP = 116
        private val DIVIDER = Color.rgb(228, 232, 237)

        /** 屏幕宽度达到这个 dp 就用平板布局。 */
        private const val TABLET_DP = 600
        private const val MENU_SETTINGS = 2
        private const val MENU_DESKTOP = 3
        private const val SITE_MODE_RELOAD_MS = 10_000L
        private const val MENU_FIND = 4
        private const val MENU_BOOKMARKS = 6
        private const val MENU_HISTORY = 7
        private const val MENU_DOWNLOADS = 8
        private const val MENU_EXTENSIONS = 9
        private const val MENU_DIAG = 10
        private const val MENU_TRANSLATE = 11
        private const val MENU_PASSWORDS = 12
        private const val MENU_RECENT_CLOSED = 13
        private const val MENU_YOUTUBE_CHAT = 14
        private const val MENU_YOUTUBE_CHAT_INLINE = 15
        private const val MENU_EXT_RECOVER = 16
        private const val MENU_JAVASCRIPT = 17
        private const val MENU_PIP = 18
        private const val MENU_READER = 19
        private const val MENU_EXTRACT = 20
        private const val MENU_PAGE_SHOT = 21
        private const val MENU_EXT_BASE = 1000
        private const val MENU_COLUMNS = 4
        private const val TRANSLATION_EXTENSION_ID = "page-translation@multiaccount.local"
        private const val TRANSLATION_EXTENSION_URI = "resource://android/assets/page_translation/"
        private const val TRANSLATION_NATIVE_APP = "browser"
        private const val YOUTUBE_CHAT_EXTENSION_ID = "youtube-live-chat@multiaccount.local"
        private const val YOUTUBE_CHAT_EXTENSION_URI = "resource://android/assets/youtube_live_chat/"
        private const val YOUTUBE_CHAT_NATIVE_APP = "browser"
        /** 翻译栏可选的目标语言：（接口用的语言代码，显示名）。 */
        private val TRANSLATE_LANGS = listOf(
            "zh-CN" to "中文 (简体中文)",
            "zh-TW" to "中文 (繁體中文)",
            "en" to "英语",
            "ja" to "日语",
            "ko" to "韩语",
            "fr" to "法语",
            "de" to "德语",
            "es" to "西班牙语",
            "ru" to "俄语"
        )
        /** 诊断日志只保留和 Gecko / 扩展 / 本应用相关的行。 */
        /** logcat threadtime 格式：时间 进程 线程 级别 标签: 内容。 */
        private val DIAG_LINE = Regex("^\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d+\\s+\\d+\\s+\\d+\\s+([VDIWEF])\\s+(.*?)\\s*: ")
        /** 这些标签即使以 Gecko 开头或是 E 级别也只是启动 / 网络 / 渲染的无关记录，不要。 */
        private val DIAG_NOISE_TAG = Regex("GeckoLibLoad|GeckoLoader|GeckoNetworkManager|GeckoThread|RenderInspector|VRI\\[.*|ContentCatcher_injector|ImeTracker|OpenGLRenderer|ServiceAllocator|BpBinder|Looper|FramePredict|AdrenoGLES.*")
        private const val DIAG_MAX_LINES = 1500
        private const val DIAG_MAX_CHARS = 400_000
        private const val DIAG_EVENT_MAX = 200

        /** 本进程是否已经走过一次 onCreate：重建界面时不再记“进程启动到 onCreate”。 */
        private var startupTimed = false
        /** 本进程是否收到过内核的网页事件。 */
        private var engineResponded = false
        private const val REQ_DIAG_EXPORT = 4712
        private const val REQ_WALLPAPER = 4717
        private const val REQ_NOTIFY = 4791
        private const val METERED_WARN_BYTES = 100L * 1024 * 1024
        private const val REQ_PAGE_SHOT = 4790
        private const val PAGE_SHOT_FILE = "page_shot.png"
        private val DEFAULT_ENV_NAME = Regex("^账号\\s*(\\d+)$")
        private const val LIST_NONE = 0
        private const val LIST_BOOKMARKS = 1
        private const val LIST_HISTORY = 2
        /** 书签 / 历史页里行的种类。 */
        private const val ROW_HEADER = 0
        private const val ROW_HISTORY = 1
        private const val ROW_BOOKMARK = 2
        private const val ROW_FOLDER = 3
        /** 书签页排列方式（和 BrowserPrefs.bookmarkSort 存的数字一致）。 */
        private const val SORT_MANUAL = 0
        private const val SORT_NEWEST = 1
        private const val SORT_OLDEST = 2
        private const val SORT_OPENED = 3
        private const val SORT_AZ = 4
        private const val SORT_ZA = 5
        /** 历史页排列方式（和 BrowserPrefs.historySort 存的数字一致）。 */
        private const val HSORT_NEWEST = 0
        private const val HSORT_OLDEST = 1
        private const val HSORT_SITE = 2
        private const val HSORT_AZ = 3
        private const val HSORT_ZA = 4
        /** 书签 / 历史行的 ⋮ 菜单项。 */
        private const val LMENU_EDIT = 1
        private const val LMENU_MOVE = 2
        private const val LMENU_UP = 3
        private const val LMENU_DOWN = 4
        private const val LMENU_DELETE = 5
        private const val LMENU_RENAME = 6
        /** 书签 / 历史页内存里最多缓存多少个网站图标。 */
        private const val ICON_CACHE = 64
        /** 地址栏联想最多显示几条。 */
        private const val SUGGEST_MAX = 12
        private const val RELOAD_REPEAT_MS = 1500L
        private const val STRIP_H = 34
        private const val REPO_UPLOADER_URL = "https://leitian2026.github.io/-ok/repo-uploader.html"
        /** 仓库的首页和所有子页面。 */
        private val OWN_REPO_PAGE = Regex(
            """https://(?:www\.)?github\.com/(leitian2026/[A-Za-z0-9._-]+)(?:[/?#].*)?""",
            RegexOption.IGNORE_CASE
        )
        private const val TAB_W = 176
        private const val TILE_DP = 50
        private const val SHORTCUT_COLUMNS = 5
        /** 切换页缩略图的宽度（像素），高度按比例。 */
        private const val THUMB_W = 240
        private val STRIP = Color.rgb(222, 224, 228)
        private val TOOLBAR = Color.rgb(245, 246, 248)
        private val START_PAGE_COLOR = Color.rgb(245, 247, 250)
        private val STRIP_TAB_ON_IMAGE = Color.argb(242, 255, 255, 255)
        private val STRIP_TAB_OFF_IMAGE = Color.argb(178, 255, 255, 255)
        private val SHORTCUT_COLORS = intArrayOf(
            Color.rgb(204, 120, 92), Color.rgb(35, 105, 190), Color.rgb(46, 139, 87),
            Color.rgb(142, 84, 180), Color.rgb(214, 90, 90), Color.rgb(48, 140, 160),
            Color.rgb(196, 140, 40), Color.rgb(90, 100, 120)
        )
    }
}
