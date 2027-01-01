# AGENTS.md

知文安全浏览器（Android 多账号浏览器）。每个“环境”有独立的 Cookie / 本地存储 / 缓存，用来在同一台手机上同时登录同一网站的多个账号。内核是 GeckoView。

## 构建方式（重要）

- 不能在本地编译。改动的文件上传到 GitHub，由 `.github/workflows/build.yml` 构建，APK 在 Actions 的 Artifacts 里下载。
- 构建失败时，先查看对应 Actions 的完整失败日志，找根因，只修已证实的问题，不要推倒重来。
- 不使用 gradle wrapper。工作流里直接安装 Gradle 9.6.0（AGP 9.4.1 要求的版本）。
- 工具链：JDK 17、AGP 9.4.1、Kotlin Gradle Plugin 2.5.0、compileSdk 37.2、minSdk 26、targetSdk 36。
- AGP 9.4.1 用于满足 GeckoView 162 要求的 Android API 37.2；Kotlin Gradle Plugin 2.5.0 用于读取 GeckoView 传递依赖中的 Kotlin 2.4.x metadata。
- 依赖只有一个：`org.mozilla.geckoview:geckoview-omni:162.0.20261218144139`，版本号在 `app/build.gradle.kts` 的 `geckoVersion`。升级只改这一行；升级后 GeckoView 的 API 可能变，要对照官方 javadoc 逐个核对用到的方法签名。
- 只打 arm64-v8a。
- `.github/workflows/build.yml` 支持 `workflow_dispatch`，并在 push 到 `main` 时自动构建；修改后必须检查该提交对应的 Actions 实际结果。
- release 已开启 R8（`isMinifyEnabled = true`），规则在 `app/proguard-rules.pro`。AGP 9 不允许用 `proguard-android.txt`，必须用 `proguard-android-optimize.txt`。构建报 R8 的 Missing classes 时，按日志建议的规则补进 `proguard-rules.pro`；混淆后才出现的运行时崩溃，需要用户贴 logcat。
- 签名用仓库里固定的 `app/multiaccount.keystore`（个人侧载用，密码写在 `app/build.gradle.kts`），保证新 APK 能覆盖安装、不丢环境数据。不要换掉这个文件。

## 代码结构（包名 `com.example.multiaccount`，路径 `app/src/main/java/com/example/multiaccount/`）

- `BrowserActivity.kt`：唯一的主界面，也是启动入口（没有“环境首页”了）。**手机布局**：顶部是当前标签的「账号名（带账号颜色）+ 地址栏」，底部是「菜单 刷新 后退 前进 新建标签 标签数」（菜单里有“起始页”，没有刷新）；点标签数进入全屏的**标签切换页**（卡片列表，每张卡片带账号颜色，可关闭 / 新建）。新建标签先选账号（也可以当场新建账号）。
  - 多标签：一个标签 = 一个 `Tab`（见 `Tabs.kt`）。只有当前标签的 `GeckoSession` 挂在唯一的 `GeckoView` 上并 `setActive(true)`，其他标签 `setActive(false)`。
  - 非当前标签调用 `setActive(false)` 后，`GeckoSessionSettings.suspendMediaWhenInactive(true)` 会暂停其媒体播放；GeckoView 同时降低非活跃会话的内存占用并冻结页面脚本活动。设置“后台标签继续播放媒体”时，只有正在播放媒体的标签保持 active（0.22.24：按 MediaSession 的播放 / 暂停事件记 `Tab.mediaPlaying`，切标签 / 退后台 / 回前台时定下 `mediaHeld`；保活标签不回收、不占后台名额，其余照常暂停和回收；不上报媒体事件的网页会被暂停）。
  - 应用界面整个不可见时（`onTrimMemory` 的 `UI_HIDDEN` / `BACKGROUND`，打开应用内的设置等页面不算）只留 `MAX_BACKGROUND_HIDDEN`（2）个后台会话。当前标签的会话设 `setPriorityHint(PRIORITY_HIGH)`（`attach` 里设，换下时降回默认）。
  - 后台最多保留 `MAX_BACKGROUND`（4）个还活着的会话（不含当前标签），超过的按 `lastUsed` 最久没用的 `close()`；标签和网址保留，并保存 GeckoView `SessionState`，再次选择时优先恢复后退历史、滚动位置、缩放和表单数据；没有有效快照时才按网址重新加载，登录状态在存储里，不受影响。
  - 还没打开过网页的新标签不创建会话（显示起始页）。会话的 `contextId` = 账号 id，这是存储隔离的唯一依据，同账号的多个标签共享登录。
  - 标签列表在 `onStop` 写（`TabStore`；另见下面“恢复与后台返回（0.22.38）”的两处补存），标签没增删、没换当前标签、要保存的字段没变（`Tab.changed`），且会话快照没变化（`Tab.sessionStateDirty`）时不生成 JSON。**新增要持久化的 `Tab` 字段时，必须像 `url` / `title` 一样在 setter 里置 `changed`，否则不会保存**；保存时复用未变化标签已序列化的快照，只对快照变化的标签调用 `SessionState.toString()`；启动时恢复，只给当前标签创建会话。
  - `target="_blank"` / `window.open`：在同一账号下开新标签（只响应当前标签），`onNewSession` 把新会话交给网页，`window.opener` 可用（见下面“已知限制”里的 `window.open` 一条）。
  - **平板布局**：屏幕宽度 `screenWidthDp >= 600`（`TABLET_DP`）时，顶部是标签条（每个标签：账号色圆点 + 标题 + ×，当前标签与工具栏同色，最后一个标签后面跟着 ＋，和标签一起滚动；`addStripTab` 把标签插在 ＋ 前面），下面是单行工具栏「后退 前进 地址栏 主页 账号名 刷新 标签数 菜单」（0.24.3 起主页在账号名左边），不显示底栏；起始页搜索框和快捷方式限宽 520dp。手机布局不变。手机 / 平板两套控件都在 `buildUi` 里创建，`applyLayoutMode()` 只切换显示（`onCreate` 和 `onConfigurationChanged` 调用，Manifest 已声明 configChanges，不会重建 Activity）。标签条的视图在第一次进入平板布局时才创建（`ensureStrip`），之后随标签增删 / 切换只增删 / 刷新对应的那一项（`addStripTab` / `removeStripTab` / `styleStripTab` / `updateStripLabel`）。标签条上关闭标签用 `closeTabFromStrip`（关当前标签立刻切到旁边的）；切换页里关闭仍用 `closeTab`。主页按钮（`goHome`）让当前标签回到起始页（返回键在标签的第一个页面上也走这里，已经在起始页时才退出应用）：关掉它的会话（连接、内存释放，页面里的声音 / 视频停掉），网址和标题清空；但 `Tab.homeFrom` 记下离开的网址（`Tab.atHome` = 正显示起始页且有可回去的网页），后退箭头 / 手势保持可点（`navBackEnabled`），点它 `restoreFromHome` 重新加载这个网址回到页面（走 `load`，和在起始页打开网址同一条路径）；网页自己的后退历史随会话丢失，登录状态不受影响。起始页是按返回键从第一个页面退回来的（`homeViaBack`），再按返回键退出应用，不回网页（否则永远退不出）。`homeFrom` / `homeTitle` / `homeViaBack` 不写盘，重启后该标签是起始页、没有可回去的网页。停在起始页的标签（`url == null`），标签卡片只显示账号色底块，不显示离开前的旧截图（0.24.31；截图仍保留，后退回到网页后照常显示）。缩略图在展开标签列表、以及不经列表离开当前标签时（`selectTab`）截当前标签一张，正在加载时不截（0.24.32）。
  - **起始页布局**：账号名前有应用图标；手机上由 `StartPageScroll` 把搜索框固定在网页区域中间偏下约半个快捷方式处，平板整块居中。\n  - **起始页快捷方式**：5 列网格（`GridLayout`），最后一格是“添加”；点击在当前标签里加载网址，长按编辑 / 删除。列表在 `Shortcuts.kt`，所有账号共用一份，只有名称和网址，不含登录信息；点开时用的是当前标签自己的会话（`contextId`），所以账号之间仍然隔离。网站图标：点击一个还没有图标的快捷方式、且网页加载成功后（`iconAfterLoad` + `onPageStop`），`BrowserActivity.ensureIcon` 在一个一次性后台线程里调 `Favicons.fetch`（直接访问该网站，解析首页 `<link rel=icon / apple-touch-icon>`，找不到用 `/favicon.ico`，存成 `filesDir/favicons/<网址 SHA-1 前 20 位>.png`），成功后只刷新这一格；失败不记录、不自动重试，下次点击再试。换链接 / 删除时删旧文件（别的快捷方式还在用同一网址则保留）。没有图标时用名称首字母 + 颜色方块代替。第一次启动写入一组默认快捷方式，用户可改可删。
- `AutoHideLayout.kt`：主界面竖向容器；设置里两个二选一的开关（默认都关）控制滑动收起顶栏和底栏 / 只收底栏。只在看网页时生效，垂直手势超过 24dp 阈值后按方向启动平滑动画（上滑收起、下滑展开），不跟随手指位移，也不跟随网页惯性滚动；反向手势可从当前进度打断并反向，动画完成、切换会话、关闭功能或视图脱离窗口时停止帧回调；用 `GeckoView.setDynamicToolbarMaxHeight` / `setVerticalClipping` 配合内核排版，视图移动时补偿分发给内核的触摸坐标；换会话后要调 `sessionChanged()`。\n- `Prompts.kt`：网页弹窗、选择框、文件选择。`Downloads.kt`：下载保存 + 下载记录（`Downloads` / `DownloadItem` / `DownloadCenter`）；新记录持久化下载来源账号 ID 和名称，旧记录没有归属信息时显示“未知账号”。`DownloadsPage.kt`：菜单里的下载页，文件名下方显示来源账号。
  - 保存类型按扩展名定（0.24.29，`Downloads.mimeFor`）：不要直接用响应头的 Content-Type，否则系统会给文件名追加扩展名（如 `.js.txt`）。
  - 下载最多两个任务同时执行，其余排队；网页文件上传复制可在来源标签导航或 Activity 销毁时取消，复制按 64 KB 分块检查取消状态并清理临时文件。`DownloadDialogs.kt`：下载确认弹窗（`confirm`）和重命名对话框（`askRename`）。`SelectionBar.kt`：网页选中文字后的选项条。
- `TranslationService.kt`：用户主动触发的谷歌 / 微软网页文本翻译请求；内置 GeckoView WebExtension 位于 `app/src/main/assets/page_translation/`，打开翻译栏只显示界面，不启用扩展；只有用户点击蓝色“翻译”按钮时才启用扩展并向当前网页发送翻译命令，普通启动、网页导航和仅打开翻译栏不向网页注入任何东西（定向注入见“内置扩展定向注入”一条）；整页扫描不受当前屏幕可见范围限制，动态新增内容由翻译期间的 DOM MutationObserver 事件补充；恢复原文会断开观察器。
  - 翻译接口请求全局最多两个并行；标签导航、关闭翻译栏、恢复原文或 Activity 销毁时取消该标签正在执行的 HTTP 请求。接口连接超时 5 秒、读取超时 8 秒，缓存命中不联网。YouTube 直播聊天独立位于 `app/src/main/assets/youtube_live_chat/`，仅在用户点击“下方展开聊天”时启用；启用后只向点击的那个标签注入入口脚本，聊天面板和 iframe 逻辑仅在收到展开命令后动态导入。
  - **翻译按钮**（0.24.28，取代地址栏下面的翻译栏）：菜单“翻译”只在地址框星标左边显示“译”按钮，不联网；点按才发 `translate` 命令（接口取 `BrowserPrefs.translateEngine`，目标语言取 `BrowserPrefs.translateTarget`），翻译中显示“…”，已翻译是蓝底，再点发 `restore`。长按弹菜单：源语言（网页 html 的 `lang`，没有就显示“自动检测”）、翻译为、关闭翻译。手机上按钮显示时不显示加载耗时，平板保留；输入网址时按钮隐藏。状态存在 `translateBarTabs` / `translateState` / `translateSourceLang`（按标签 id，内存里），页面脚本每次新页面连上来（`onConnect`）或会话关闭（`discardSession`）就重置并隐藏按钮。脚本在队列翻完时发一次 `idle`，出错发 `failed`。没有定时器和轮询。没法编译验证，要实机看按钮位置和状态。
- `VideoDiag.kt` + `assets/video_diag/`（0.21.17）：视频诊断扩展，记录 YouTube 的点击视频、loadstart / loadedmetadata / loadeddata / canplay / playing / waiting / stalled / emptied / error（带是否广告、缓冲秒数、分辨率、掉帧），写进诊断日志的关键事件记录。只在诊断模式开着时启用，关掉后在启动 / 从设置页返回时停用。它是唯一带静态 `content_scripts` 的内置扩展（`content.js` 仅 youtube.com；0.22.21 起 `timing.js` 匹配所有 http/https 网页，页面加载完发一条 Navigation Timing 分段耗时；诊断模式关着时扩展停用，不注入），全部由页面事件触发，每个网页最多 150 条。修复 GeckoView `disable()` 返回可空 `WebExtension?` 时的空值处理；返回 null 会记录失败，不再对空对象直接访问。
- `Tabs.kt`：`Tab`（标签状态：账号 id、网址、网页标题、会话、能否后退前进、加载进度、最近使用序号、`openerId`、`awaitingOpen`、内存里的 `thumb`）和 `TabStore`（标签列表的 JSON 持久化，含标题）。
- `Favicons.kt`：网站图标的读取 / 拉取 / 保存 / 删除。快捷方式用整条网址当 key；书签 / 历史页用 `Favicons.site(url)`（“协议://域名[:端口]”）当 key，同一个网站的所有页面共用一个文件。`Favicons.failed` 是本次进程里拉取失败的网站集合（只在主线程读写，进程结束清空，下次启动再试一次）。
  - 拉取时先尝试站点根路径 `/favicon.ico`；只有失败才读取首页并解析自定义图标，避免每次都先下载首页。请求仍可由 `FetchControl` 取消，失败不自动重试。
- `Bookmarks.kt`：`Bookmark`（标题、网址、所在文件夹 id、添加时间 `added`、上次从书签页点开的时间 `opened`）、`BookmarkFolder`（id、名称、添加时间、`opened`；只有一层）和 `BookmarkStore`（SharedPreferences 里一个 JSON 对象，键 `data`，所有账号共用一份；列表顺序 = 手动顺序，新添加的在最前；只在用户添加 / 编辑 / 移动 / 删除 / 从书签页点开时写）。旧格式（键 `list`，只有标题和网址的数组）读取时自动兼容，旧书签都在最外层、没有时间，第一次保存后写成新格式，旧键保留不动。冷启动书签预加载将偏好读取、JSON 解析和主线程应用拆成三个阶段，经低优先级调度器逐阶段执行；网页导航在阶段间开始时，后续阶段会让出执行权，导航空闲后再恢复。
- `History.kt`：`History`（历史记录）。**按账号分开保存**（和账号隔离的初衷一致），最新在前，同账号同网址只留一条，最多 500 条。存在 SQLite `history.db`。构造 `History` 时不启动预热线程；由 `BrowserActivity` 在所有标签导航空闲时通过低优先级调度任务调用 `preload()`，避免冷启动时和首个网页争抢磁盘 / CPU。若用户先打开历史页，则由 `all()` 按同一同步锁完成首次读取。页面加载完成（`onPageStop` 成功且是 http/https）只改内存并记下变化的记录，`onStop` 时只把变化的写进数据库（`saveIfDirty`）；SharedPreferences `history/list` 是旧版格式，现在只作“待导入”入口（旧版升级、备份恢复写在这里，下次创建 `History` 时整份导入后删除），备份格式不变（`History.exportJson`）；进程被直接杀掉会丢最近的历史。删除账号时 `clearDeletedData` 顺带 `removeEnvs`。
- `Shortcuts.kt`：`Shortcut`（名称 + 网址；`icon` 只在内存里）和 `ShortcutStore`（SharedPreferences 里一个 JSON，只在用户添加 / 编辑 / 删除时写）。
- `EnvStore.kt`：账号列表存储（SharedPreferences 里一个 JSON）。`Env` 带账号颜色（旧数据第一次读取时自动补色并保存）。`remove` 只从列表里删除，并把 id 记入“待清数据”；真正清数据由 `BrowserActivity` 在关闭该账号所有会话之后做。
- `SettingsActivity.kt`：设置页仅由浏览器菜单“设置”主动进入。单页滚动，没有分类层级和页内搜索；内容铺满宽度（备份页也一样）。包含“隐私与跟踪防护”分组（预设 / 自定义类别、Cookie 策略、按账号隔离的网站例外）；页尾有“检查内核更新”按钮：只在点击时联网：Mozilla 版本清单，加一份 Firefox 安卓版更新说明（github.com/mozilla/release-notes，有新版时另查 product-details 的版本号），说明用网页翻译接口译成中文；不缓存、不自动检查。按小标题分组：账号（只做重命名 / 清除网站数据 / 删除，新建账号在首页 ＋）、浏览器（默认搜索引擎、翻译接口弹单选框；新标签打开搜索引擎首页、下载前确认是开关）、运行与安全（后台媒体 / 通行密钥 / 诊断模式，都是开关）、数据与系统（Edge 收藏夹导入 / 本地备份恢复 / 默认浏览器）；页尾显示应用名和版本。从备份页返回时整页按最新数据填一次。二选一的开 / 关项用开关，不要再弹对话框。设置项沿用原 BrowserPrefs 键、默认值和数据操作，不参与普通网页加载。
- `ExtensionsActivity.kt`：Firefox WebExtension 管理页。仅在用户打开该页时读取扩展列表；XPI 导入、HTTPS 安装、权限确认、启用 / 禁用、手动更新和卸载均由用户操作触发。
- `CloudSync.kt`：坚果云（WebDAV）同步，只用 MKCOL / PUT / GET 传一份加密备份（云端 `zhi-wen-browser/zhi-wen-backup.zwbackup`，每次上传覆盖）。网盘地址 / 账号 / 应用密码存在单独的 SharedPreferences `cloud_sync`（不在备份白名单里），应用密码用 Keystore AES-GCM（别名 `zhi_wen_cloud_sync_key`）加密。入口在 `BackupActivity`（上传备份到坚果云 / 从坚果云恢复 / 坚果云设置），全部由点击触发，网络请求在一次性后台线程里做，失败只提示、不自动重试，没有后台工作。上传时仍先让用户保存 `.zwkey`（每次上传都是新的随机密钥），再上传 `.zwbackup`；从云端恢复是下载到内存后走原来的“选择 .zwkey → 确认恢复”，确认框显示云端文件的最后修改时间。依赖 `okhttp:4.12.0`（和互传一致）。没法编译验证，要实机测上传 / 恢复。
- `ListSync.kt`：书签 / 历史多设备同步（走 `CloudSync` 的坚果云 WebDAV，书签页和历史页标题栏的刷新图标触发，只在点击时联网，没有后台工作）。云端 `zhi-wen-browser/sync/` 里每台设备只写自己的 `bm-<设备>.zws`（书签和文件夹）、`hist-<设备>.zws`（历史），从不改别人的；内容是一批记录（key、修改时间 mt、是否已删除），gzip + AES-256-GCM，密钥由坚果云应用密码加固定盐 PBKDF2 得到。合并规则只有一条：同一 key 谁的 mt 大听谁的，一样大时已删除优先，再一样大保留本机。删除靠“上次同步时的样子”（`sync_state` 里的 meta，不进备份）：同步时拿现在的列表和 meta 对比，少了的记为已删除保留 30 天。key：书签 = 网址，文件夹 = 名称，历史 = 账号名称 + 网址（各设备账号 id 是随机的，所以历史按账号名称对应，本机没有的账号跳过）。书签同步还包含当前书签排序方式（手动 / 添加时间 / 上次打开时间 / 名称及方向）、每条书签和文件夹的手动位置 `ot`、上次打开时间 `opened`；这些字段发生变化时刷新记录修改时间并按同一 key 的修改时间解决冲突，合并后应用云端位置和排序设置。切换自动排序不会清除手动位置，切回手动排序仍可恢复。流程：主线程算本机记录 → 后台线程列目录、下载别的设备的文件、合并、变了才上传 → 主线程应用结果并刷新列表。没法编译验证，要实机测。
- `BrowserPrefs.kt`：持久化搜索引擎、新标签起始页、书签 / 历史排序偏好和跟踪防护策略；书签排序额外保存选择变更时间，供多设备同步冲突判断。
- 地址栏左侧盾牌：仅在用户点击时创建防护弹层；显示全局防护状态、当前网站例外状态，提供全局开关、本网站例外开关、本页防护报告和详细设置入口。网站防护报告只从盾牌弹层点击进入，点击后才读取 `ContentBlockingController.getLog(session)`；不在网页加载时统计或轮询。
- `Gecko.kt`：`GeckoRuntime` 进程内单例，`runtime()` 在首次调用时创建；但 `BrowserActivity.onCreate` 会在浏览器启动时立即调用它，因此 Runtime 并非等到首个会话创建时才启动。设置页自身不直接创建 Runtime；跟踪防护通过 GeckoView `ContentBlocking.Settings` 配置 ETP category / level、反跟踪类别、CookieBehavior 和 Cookie purging。
- 跟踪防护网站例外保存在 GeckoView `StorageController` 权限中，按 `ContentPermission.contextId`（浏览器账号环境）隔离；当前网站的例外开关只使用该标签 `NavigationDelegate.onLocationChange` 返回的 `PERMISSION_TRACKING` 权限对象。每个 `newSession` 都设置空实现 `ContentBlocking.Delegate`，以启用 GeckoView 的 `GeckoViewContentBlocking` 模块并注册 `ContentBlocking:RequestLog`；否则 `ContentBlockingController.getLog(session)` 会因消息处理器未注册而失败。Delegate 不额外处理内容事件。当前网站报告只在用户点击地址栏盾牌弹层中的“本网站防护报告”时调用 `ContentBlockingController.getLog(session)`；全局统计数据库仅在跟踪防护开启时启用，累计总数 / 日期分类统计只在用户点击设置页“全局防护统计”时查询，不在网页加载时采集或轮询。ETP Level 只有 CookieBehavior 为 `ACCEPT_NON_TRACKERS` 或 dFPI 时生效，其他 Cookie 策略下 UI 必须明确提示这一限制。
- `Passwords.kt`：`PasswordVault` / `SavedLogin`。密码库用 SQLite 保存，按 `account_id` 隔离；密码使用 Android Keystore AES-GCM 加密，GeckoView 登录表单自动保存 / 填充通过 Autocomplete API 接入。运行时读取只返回当前活动标签所属账号的凭据；保存确认时把来源标签的账号 ID 绑定到该条记录，StorageDelegate 只接受这次确认绑定，不得回退到当前活动账号，避免标签切换时错存。保存 / 更新提示由 GeckoSession.PromptDelegate.onLoginSave 处理；取消会 dismiss，不写入密码库。 网站凭据按规范化后的精确主机名匹配（忽略大小写和末尾点，可接受带 scheme / 端口的 domain 输入），不向相邻子域名共享密码；同一网站多组凭据全部交给 GeckoView，由 onLoginSelect 展示用户名、网站和 HTTP realm 供用户选择，选中后成对填充用户名与密码。浏览器进入前台时恢复当前账号范围，离开前台时立即清空活动账号，避免后台延迟回调继续访问密码库。
- `PasswordsActivity.kt`：当前账号的密码管理页，支持按网站地址 / 用户名搜索，并可查看、复制用户名或密码、添加、编辑和删除登录信息；每条记录直接显示常用操作；由浏览器菜单“密码管理”打开。
- `Ui.kt`：边到边适配、dp 换算、系统栏图标深浅色、账号颜色淡色 / 圆点、起名对话框。
- 应用图标：自适应图标，全矢量（`res/drawable/ic_launcher_background.xml`、`ic_launcher_foreground.xml`、`ic_launcher_monochrome.xml`，入口 `res/mipmap-anydpi-v26/ic_launcher.xml`），蓝底白色地球线圈 + 三个账号色圆点；monochrome 供 Android 13+ 主题图标。Manifest 的 `icon` / `roundIcon` 指向 `@mipmap/ic_launcher`。
- `Icons.kt`：用 Canvas 画的线条图标（后退、前进、起始页、刷新、更多（竖三点）、搜索、加号、关闭、星标、历史（时钟）、下载、文件、文件夹、排序、新建文件夹、对勾），不依赖字体和图片资源。

- `AddressSuggest.kt`（0.32.0）：地址栏联想的匹配 / 排序和“输入是网址还是搜索词”的判断（`asUrl`）。起始页搜索框只是把焦点交给地址栏，两处是同一套。匹配前去掉协议头和 `www.`；顺序：域名开头 > 域名分段开头 > 域名包含 > 标题 > 路径参数（输入不足 3 个字符且不带网址符号时不匹配路径），同级按快捷方式、书签、历史，再按访问次数和时间；每个域名只出一行，显示访问最多（同次数取最近）的页面，输入带 `/` 或空格分开的多个词时才列具体页面；最多 12 条。联想框铺满屏幕宽度；输入时点空白处或地址框右侧“×”退出。界面在 `BrowserActivity`（`updateSuggestions`）：首行“打开 / 搜索”（自动补全时首行是将打开的页面）、域名自动补全、箭头填入、长按小菜单（新标签打开 / 复制 / 固定页面 / 删历史；固定存在 `SuggestPins`，按账号、只在本机）、空格分开的多词同时匹配、中文标题支持拼音和首字母（`Pinyin`，Android 10+）、切换到同账号已打开标签、起始页空输入列常用网站。快捷方式增删改后要调 `invalidateSuggestionCache()`。访问次数是 `history.db` 第 2 版的 `visits` 列，只记本机、不参与同步。全部由按键 / 聚焦触发，没有后台工作。

## 约束

- 0.23.6 启动性能配置：`app/src/main/baseline-prof.txt`（应用自身和 GeckoView 的 Java 代码）加依赖 `androidx.profileinstaller:1.4.1`。这是“不引入 androidx”的唯一例外（只用于装配置文件，代码里不直接调用）。库在每次安装 / 更新后首次启动时做一次性写入；系统在空闲充电时才据此预编译。只影响 Java / Kotlin 代码，不影响原生内核。
- 0.23.5 状态显示：地址框耗时位置显示“内核加载中 / 网页连接中 / 网页加载中 / 加载失败”，加载成功后显示耗时，字号和地址一致（`updatePageTime`；把 `tab.loading` 置 false 的地方要调它）；正在播放的标签条文字前加 ♪（`setMediaPlaying`）；切换页账号名后显示播放中 / 未加载 / 桌面版 / 禁用 JS（建卡片时读一次）；菜单“下载（N）”点开菜单时数一次；盾牌弹层显示 DoH 开关状态。全部事件驱动，没有后台工作。
- 0.23.2：工具栏的账号按钮，默认编号账号（`DEFAULT_ENV_NAME`）显示为 18dp 账号色实心圆 + 白色数字，点按范围 36dp（手机、平板相同）；改过名的账号仍是圆点 + 名称。样式在 `bindChip`。
- 0.23.0：菜单“整页长截图”（`GeckoView.captureFullPage`，经系统保存界面写 PNG）；`MediaDelegate.onRecordingStatusChanged` 在地址栏左侧提示摄像头 / 麦克风使用中；启动后停在起始页时调一次 `GeckoRuntime.warmUp()`。`GeckoWebExecutor.speculativeConnect` 不带账号 contextId，建的连接账号标签用不上，不要用。
- 0.22.50：启动内核时设 `network.http.close_connections_on_background=true`（默认 false）。进后台时内核停止复用 HTTP/2、HTTP/3 长连接，回前台后新建连接。用于解决“放后台回来第一次打开慢”，实机效果待确认。0.22.51：设置“连接”分组加开关“退后台断开长连接”（`close_connections_on_background`，默认开；关掉清除内核用户值）。
- 0.22.36（网页加载链路）：已有会话时 `load` 直接 `startLoad`，只有新建会话才等两帧；起始页、标签切换页、页内查找栏改为第一次使用时创建（访问它们前先判断是否已创建，用 `ensureStartPage` / `ensureSwitcher` / `ensureFindBar`、`startPageShowing` / `switcherShowing` / `findBarShowing`），书签 / 历史 / 下载页不再在首个网页加载后预建；标签会话快照按 `session_<标签 id>` 单独存在 `tabs` 偏好里（`state` 里不再带 `sessionState`，旧格式兼容读取）；加载完成后不再提前序列化当前标签的快照。
- 0.22.32：严格自动播放开启时，视频尚未开始播放就触发的网页全屏请求会被退出，避免首次点击播放连带全屏；视频播放中再点击全屏仍走原流程。此判断依赖 MediaSession 的播放状态回调，暂停状态下主动请求全屏也会被拦截。
- 0.22.27：断网 / 解析失败 / 超时 / 拒绝 / 中断 / 代理失败显示本地 `net_error.html`（0.22.31 起证书 / TLS 错误也显示此页，不提供跳过按钮；不自动重试），和 DoH 错误页共用 `Tab.dohErrorPage` 标记（含义：保留原网址的本地错误页）；下文“其他错误保持原行为”以此为准。上传缓存每次选择一个子目录，不删之前的，会话关闭时整个标签目录一起删；下文“下次再弹文件选择时清掉”以此为准。复制失败和 20MB 以上大文件弹一次提示。
- 0.22.26：`ScrollDelegate` 只在诊断模式设置（创建会话时和 `onStart` 里开关变化时同步），不要给所有会话常设；内容进程退出（`handleContentProcessDeath`）要和 `discardSession` 一样复位媒体标记、释放上传临时文件、关画中画、停用闲置的内置扩展；`saveAsync` 不在主线程序列化 `SessionState`。
- 0.22.25：设置、密码管理、扩展设置页旋转 / 分屏不重建（Manifest `configChanges`，不含字体、密度、深色、语言，这些仍会重建）；固定尺寸的标签数量框和扩展角标文字用 dp 单位。
- 0.22.24：下载结束核对 content-length（压缩传输不核对），不足记失败；文件名过滤控制 / 方向字符并限长；删账号、清网站数据（可选）时清该账号下载记录，文件保留；网页翻译的节点检查用 `requestIdleCallback` 分批；改内置扩展脚本要同时升 manifest 版本。
- 0.24.27：网页翻译进入开放的 Shadow DOM（如 GitHub 的 `relative-time` 文件修改时间），扫描时给每个 `shadowRoot` 挂同一个观察器；只在翻译期间执行。翻译之后才给已有元素挂上的 `shadowRoot` 监听不到。
- 顶栏推页面（0.22.48，以此为准）：`AutoHideLayout` 让网页视图跟着顶栏移动（`translationY`），底栏盖在网页上；动态工具栏高度与裁剪按“顶栏 + 底栏”算，网页底部固定栏停在底栏上方；进度条在网页区域内，随网页移动，不单独平移。“只收底栏”顶栏高度按 0，行为不变。下面 0.22.20 的覆盖试验作废。没法编译验证，要实机看动画时固定栏是否跳动、选中文字条和长按菜单位置。
- 顶栏覆盖试验（0.22.20，已作废）：`AutoHideLayout` 不再移动网页视图，顶栏用 `translationZ` 盖在网页上；动态工具栏高度与裁剪只算底栏。已知缺陷：顶栏展开时挡住网页顶部。本文旧的“网页跟着顶栏下移”描述以此为准。
- 用户同意的白底三处（0.22.19）：`selectTab` 新建会话、`sessionOpened` 用 `coverUntilFirstPaint(白)`；`onFullScreen` 只用 `setClearColor(白)`，不能用盖层（无新首帧会一直盖住视频）。`coverUntilFirstPaint(TRANSPARENT)` 会被记住并成为下一会话底色（显黑）。
- 手势触发收起 / 展开（0.22.17）：垂直手势越过 24dp 阈值后启动独立的 Choreographer 平滑动画；使用真实帧时间和 cubic ease-out，反向手势从当前进度反向，不跟随手指或网页惯性滚动。动画完成或取消后移除帧回调；`ScrollDelegate` 不驱动工具栏。0.22.18：同方向的手势不重启正在进行的动画；重启时第一帧就前进；系统关闭动画时直接到位。
- 工具栏滑动诊断（0.22.14，仅诊断模式）：`AutoHideLayout.touchEnd` 每次拖动写一行汇总，帧回调只在拖动期间运行；记录单独存 60 条。只加记录，不改手感。
- 恢复标签以地址栏网址（`tab.url`）为准（0.22.12）：快照当前页网址与它完全一致才 `restoreState`（允许用缓存），否则 `loadUri(tab.url)`。
- 默认不用遮罩解决问题。用户指定保留两处内核遮盖（0.22.13）：`onStop`、从起始页打开网址（`load`）；`selectTab` 用透明色撤掉残留遮盖。新增其他遮盖需用户同意。
- 界面全部用代码创建，只依赖 Android 框架控件，不引入 androidx / Material，减少版本冲突。
- 功耗：一切事件驱动，只由用户点击、GeckoView 回调触发（标题回调里内容没变就不更新界面）。禁止定时器、`Handler.postDelayed` 循环、轮询、`AlarmManager`、周期性 `WorkManager`。后台不做任何工作。扩展管理页只在打开时读取本地扩展列表；不自动搜索商店、不自动检查更新、不做后台轮询。内置网页翻译扩展在用户点击蓝色“翻译”按钮前保持停用；扩展启用期间只有点击过翻译的标签被注入入口脚本，其他网页不注入，完整翻译逻辑模块仅在收到用户的翻译命令后动态导入，随后才扫描文本、启动 DOM 变更观察并请求所选翻译接口；关闭翻译栏时恢复原文并停止观察。后台标签在后台播放关闭时停止未完成的主文档导航，切回时重新加载保存的网址；后台播放开启时允许后台标签保持活动。扩展自身可能运行后台脚本，其额外功耗由用户安装的扩展决定。
- 删除账号必须先 `session.close()` 再调用 `clearDataForSessionContext`（官方文档要求）。设置页只调用 `EnvStore.remove`（记入待清数据）；`BrowserActivity` 在 `onStart`（从设置页回来）和 `onCreate` 里，先关闭该账号所有标签的会话并移除标签，再 `takePendingClear()` 逐个清数据。
- 改动范围最小，不顺手重构。
- 用到的 GeckoView API 都已对照官方 javadoc 核对过：`GeckoSessionSettings.Builder.contextId`、`StorageController.clearDataForSessionContext`、`GeckoSession.NavigationDelegate` 的 `onLocationChange(session, url, perms, hasUserGesture)` / `onCanGoBack` / `onCanGoForward` / `onNewSession`、`GeckoSession.ProgressDelegate` 的三个回调。
- `GeckoSession.ContentDelegate.onTitleChange(session, title)`（`title` 可空）和 `setContentDelegate`：已对照 mozilla-central（164）javadoc 核对，不是 162 的；升级 GeckoView 后若构建报错，以对应版本的 javadoc 为准。
- 多标签新增用到的 API，已对照 gecko-dev 主干源码核对（不是 162 的 javadoc）：`GeckoView.setSession` / `releaseSession` / `getSession`（源码注释要求已有会话时先 `releaseSession` 再 `setSession`，代码里照做）、`GeckoSession.close` / `setActive` / `open` / `loadUri` / `reload` / `goBack` / `goForward`。升级 GeckoView 后若构建报错，以对应版本的 javadoc 为准。

- 恢复与后台返回（0.22.38）：① 退后台后 10 秒内当前标签晚到的快照由 `onSessionStateChange` 补存，最多 3 次，备份恢复待刷新时不存。② `onDestroy` 且非 `isFinishing`（系统重建 / 回收界面）时 `TabStore.saveBlocking` 同步保存。③ `BrowserActivity` 的 `configChanges` 增加 navigation、colorMode、touchscreen、mcc、mnc、fontWeightAdjustment。④ 起始页按返回退出改为 `moveTaskToBack`，会话保留。⑤ 历史已读入时回前台不再开预加载线程。⑥ 诊断模式记录回前台时当前会话是否还在及原因。界面隐藏时后台仍只保留 2 个会话（用户决定不改）。没有定时器和后台工作。

- 标签内存清理（0.22.39）：切换页缩略图缩小后立即释放整屏原图；`hideSwitcher` 清掉所有卡片（打开时本来就重建）；切换页锁定 / 解锁只换那一张卡片；移除标签统一调 `forgetTabState` 删掉按标签 id 记的状态（新增按标签 id 的内存表要在这里或 `discardSession` 里清）；保留会话的关标签路径（下载空白页）也撤掉扩展动作委托。

- 主线程响应（0.22.40）：① 密码管理页在一次性后台线程读取解密（`loadGeneration` 丢弃过期结果），卡片数据变化时建一次，搜索只切换显示。② Edge 收藏夹导入在后台读取解析，回主线程合并保存，页面已关则放弃。③ 标签切换页改为 `ListView`（`switcherAdapter` / `switcherItems`，只建可见卡片，关页置空适配器并记住滚动位置），本文旧的切换页卡片描述中“全部建好”以此为准。④ 点开书签 / 文件夹只标记 `bookmarksDirty`，`onStop` 时写盘（进程在前台被杀会丢最后的打开时间和“新”标记变化）。⑤ 账号名控件仅在手机 / 平板布局切换时移动；列表页记住没有图标文件的网站。

- 数据与存储（0.22.45）：① 历史同步按 `Env.syncKey` 对应账号（首次同步时定为当时的名称，重名的加本机 id，改名不变）；本机已删账号的记录不生成删除墓碑。② 恢复备份在覆盖数据前 `ListSync.State.clearMeta()`。③ 备份文件读写走 `BackupActivity.fileIo`。④ Android 10 以下下载先写 `.zwpart`，记录带 `path`。⑤ 手动添加 / 改名密码记录时查重。没法编译验证，要实机测。

- 隔离（0.22.46）：① 扩展弹窗 / `ExtensionOptionsActivity` 的会话没有账号容器，主框架的 http(s) 导航一律拦下改到账号标签（内嵌框架未拦）。② 扩展全局生效，无法按账号停用，只在安装提示和开页面时说明。③ 设置页“网站权限”可撤销内核按账号保存的权限。④ 删账号时同步标识记入 `envs/retired_sync_keys`，不再分配。

## 已知限制

- **清除账号网站数据**（设置 → 账号 → 清除网站数据）：只清这一个账号的 Cookie 和网站存储（`clearDataForSessionContext` 不能选类型，是整个账号的网站数据一起清），账号和标签保留。**缓存例外（0.24.33）**：`clearDataForSessionContext` 清 HTTP 缓存时按不带 `partitionKey` 的 OriginAttributes 精确匹配（162 源码，实机已确认网页缓存残留），所以清完后再调一次 `clearData(ClearFlags.ALL_CACHES)`，**所有账号**的网络和图片缓存一起清。TLS 会话票据、HSTS 等不在这两次清理里，仍可能保留。删除账号不清全部缓存（残留缓存别的账号读不到）。账号间缓存靠缓存键里的 `contextId` 分开，但应用的匿名请求（保存图片）缓存不分账号。改缓存 / 隔离相关代码时，不能因为 Cookie 隔离就认为缓存也一样；确认框另有两个默认不勾选的选项，可同时清除该账号的历史记录和最近关闭记录，书签、快捷方式不受影响。设置页确认后调 `EnvStore.requestWipe`（记入 `pending_wipe` 及可选清理集合，和删账号的 `pending_clear` 分开）；`BrowserActivity.wipePendingData`（`clearDeletedData` 末尾调用，onCreate 和从设置页回来的 `reconcileEnvs` 都会走）先 `discardSession` 关掉该账号所有标签的会话（标签和网址保留），再清数据；当前标签属于该账号的话清完 `selectTab` 重新加载。`clearDataForSessionContext` 返回 void，没有完成回调：靠“先关会话、再清、再开新会话”的调用顺序，没法编译 / 静态验证，要实机测（清完重新加载的页面是不是已退出登录）。只在用户确认后做一次，没有后台工作。
- **内核拦截开关**：设置页“屏蔽远程字体 / 预读取四项（预取下一页、DNS 预解析、访问预测、预连接，0.21.7 起分开；旧键 `disable_prefetch` 只作默认值）/ 屏蔽 CSP 报告”（全局，默认关，只在拨开关、启动内核、恢复备份时应用）；菜单“禁用 JS”按标签生效（`Tab.noJs`，随标签列表和最近关闭记录保存，`window.open` 的新标签继承）。
- **自动播放 / 跳转跟踪 / 已访问链接**：设置“禁止自动播放”（默认开，关掉则放行，权限回调里读偏好）、“跳转跟踪防护”（默认关）；`VisitedDelegate` 按标签账号查内存里的历史给链接变色，历史未加载时不回答。
- **网页分享 / 弹窗拦截提示**（`Prompts.kt`）：分享走系统分享面板（只支持文字和网址）；被内核拦下的弹窗只对当前标签弹确认框，一次一个，拒绝过的网址本会话不再问。
- **局域网访问防护**：设置开关（默认关 = 不改内核默认值），开启时写 `network.lna.enabled/blocking/block_trackers`；权限请求由 `showLocalAccessRequest` 弹框，拒绝只在本次运行内记住。内核把 198.18.0.0/15 归为本地网络，fake-ip 代理下公网域名之间基本不会触发。
- **系统画中画**：网页主动请求或用户从菜单点“画中画播放”时，使用 GeckoView `SessionPictureInPicture` 请求视频；`onEnterPictureInPicture` 给出的 placement token 用于创建克隆 `GeckoSession`（`GeckoSessionSettings.Builder.pictureInPictureToken`），由独立 `PictureInPictureActivity` 承载并进入 Android 系统画中画。来源会话在播放期间保持 active，并从后台会话回收中排除；切标签、后台跳转时不停用、不丢弃来源会话。退出时关闭克隆会话、通知来源会话 `exit()`，经 `PictureInPictureHost.Listener` 清除 `setKeepActive`，并按“当前标签且在前台，或开了后台播放”恢复活跃状态。点“放大”回到来源标签（靠 `onStop` 先后区分放大 / 关闭，需实机确认）。`onResume` 和模式回调的先后两种都要处理；画中画页面一律用 `finishAndRemoveTask()` 结束，Manifest 设 `excludeFromRecents`，避免最近任务里残留全屏卡片（0.21.6）。`request()` 在没有可用视频时也按成功返回，靠是否收到开窗回调给提示。主界面销毁时一起关闭画中画。按官方示例的要求：克隆会话带来源的 `contextId`，挂到视图后要 `loadUri("about:blank")`（否则小窗白屏）；`PictureInPictureActivity` 用独立 `taskAffinity` + `singleTask`，放大时等 `onResume` 再跳回浏览器。一个时刻只允许一个画中画窗口。162 没有视频尺寸回调，窗口比例暂用 16:9。
- **接收外部链接**：Manifest 里 `BrowserActivity` 改成 `launchMode="singleTask"`（避免从别的应用点链接时开出第二个浏览器界面），并加了 `VIEW` + `BROWSABLE` + `DEFAULT`、`http` / `https` 的 intent-filter，系统才会把它列为浏览器。`onCreate`（只在 `savedInstanceState == null` 时）/ `onNewIntent` 用 `externalUrlOf` 取出链接（只认 http / https），记进 `pendingExternalUrl`；界面可见时（`isStarted`，onStart 置 true、onStop 置 false）在 `onNewIntent` 里、否则在 `onStart` 末尾调 `handleExternalUrl`：先收起切换页 / 书签历史页 / 下载页，再弹“用哪个账号打开 域名”（和新建标签同样的账号列表，含“＋ 新建账号”），选好后 `openTab(账号, 链接)`；取消什么都不做；没有账号时直接让用户新建。带外部链接冷启动时不先弹普通的“选择账号”。只由别的应用的点击触发，没有后台工作。没法编译验证，要实机测：冷启动点链接、已运行时点链接、从设置页上面点链接。

- 标签切换页的卡片：左边是缩略图，右边是账号名、网页标题（没有时域名）和网址。缩略图只在内存里，不保存：每次打开切换页时给**当前标签**用 `GeckoView.capturePixels()` 截一张（缩到 240px 宽），其他标签用它们上一次被截的图；从没截过的显示账号色底。重启应用后缩略图都没有。
- 点主页回到起始页后，该标签的会话关掉，网页自己的后退历史丢失；只保留“后退一步回到离开的那个网址”（重新加载，网页里没发出去的内容会丢）。重启应用后这一步也没有了。没法编译验证，要实机测：点主页→后退箭头 / 手势回到原页面（重新加载）、返回键在第一个页面 / 起始页的行为、起始页下 GPT 之类的连接是否已断。
- `load()` 先更新界面，再把重活（创建会话、`loadUri`，第一次还会启动 Gecko 引擎）推迟到两次一次性 `Choreographer` 帧回调之后（`startLoad`，用 `Tab.pendingUri` 只认最后一次）；点快捷方式 / 回车才能立刻有反应。快捷方式图标的按下效果是图标方块上限定范围的 `RippleDrawable`（`tileRipple`），不是整个格子的无边界水波纹。
- 水纹波：不用主题自带的无边界水纹（半径跟着控件大小，大按钮和整行上会很大）。`ripple(iconDp)`：有遮罩的水纹波，遮罩是控件正中一个直径 = 图标大小的圆（`Ui.kt` 的 `CircleMask`；图标按钮 24dp、星星 22dp、标签数方框 18dp、扩展图标 20dp、标签上的 × 14dp），水纹波不会超出图标；`DownloadsPage` 自己的 `ripple()` 同理（24dp）；`rowRipple()`：遮罩是控件自己的矩形，限制在范围内（联想行、“清空”）；`tileRipple()`：快捷方式图标方块。
- 防闪烁的约定：① `onLocationChange` 收到空白页（`about:blank`，会话刚打开时一定会先来一次）且标签已有网址时直接忽略，不清网址和标题；② `onPageStart` / `onProgressChange` / `onPageStop` 对空白页和“还没真正开始加载”（`Tab.started=false`，`createSession` 会重置）的事件一律忽略，进度条不会被空白页的开始 / 结束牵动；③ GeckoView 始终保持 VISIBLE；只有标签没有网址时显示起始页；从起始页打开网页时立即露出 GeckoView，**不再盖任何遮罩**（原来的 `pageCover` 已删除：它会在首绘回调缺失时一直盖到整页加载完）；④ 回起始页（`goHome`）仍立刻不透明地盖上，不做淡入；后退时不再盖半透明底色（原来的 `flashCover` 已删除）；⑤ 地址栏和标签文字内容没变就不 `setText`。
- 旧快照复活（0.22.8）：`saveAsync` 对脏快照不得回退到保存缓存（已清掉的快照会被写回）；恢复前核对快照当前页网址与 `tab.url`，不一致则丢弃并按网址加载。
- 进度条 / 过渡：页面顶端覆盖一条 1dp 细线（`pageFrame` 子视图，不占布局空间）。三状态且不做进度填充：`load()` 发起导航时整条浅色线立即出现（连接中）；`onPageStart` 时整条切换为蓝色实线（开始加载）；`onProgressChange` 达到 50% 时只作一次状态兜底更新，不逐步填充；`onPageStop` 后整条淡出 180ms。没有延迟显示、百分比动画、逐帧更新、定时器或轮询。切换标签时，正在连接的标签显示浅色，已开始加载的标签显示蓝色。
- `load()` 一调用就把 `tab.url` 设成目标网址（之后 `onLocationChange` 再用真实网址覆盖），地址栏立刻有反应。从起始页打开网页时，起始页立即隐藏，网页区域直接显示。`Tab.painted` 只用于缩略图：从起始页打开后置 false，`onFirstContentfulPaint` 或 `onPageStop`（含失败）时置 true（`markPainted`，只在 `Tab.started` 之后才算），false 期间不截缩略图。
- 三个点菜单是 `PopupMenu`（现在多了“下载”一项，在历史记录和设置之间），锚定在按钮上，每次点开时按当前标签状态重新生成：起始页（只在手机布局放，平板工具栏有主页按钮；手机的刷新在底栏）、切换到桌面版 / 手机版网站、在页面中查找、添加 / 移除书签（这三项只在当前标签有网页时出现）、书签、历史记录、设置。账号选择、快捷方式长按仍是对话框。
- **桌面版 / 手机版（0.22.49，按网站）**：`SiteMode.kt` 只存设为桌面版的网站（域名去掉 `www.` / `m.` / `mobile.`），所有账号共用，不进备份。`Tab.desktop` 表示会话当前的模式：`newSession` 按网址对应网站取值；主页面导航在 `onLoadRequest` 里请求前换好；后退 / 前进 / 重定向在 `onLocationChange` 里换好并刷新一次（同标签同网站 10 秒内只刷一次）；刷新按钮也会跟上。菜单点击只改当前网站，其他已打开的同网站标签到下次导航或刷新时生效。菜单图标：切到手机版用 `Icon.Kind.PHONE`。没法编译验证，要实机测。
- **页内查找**：`buildFindBar` 做的查找条，叠在 `pageFrame` 顶部（默认隐藏）。只在按键盘“搜索”键或上 / 下箭头（用后退图标旋转 ±90°）时调 `session.finder.find(...)`，输入过程中不查；打开时 `setDisplayFlags(FINDER_DISPLAY_HIGHLIGHT_ALL)`；结果显示 当前/总数。关闭（×、返回键、切换 / 关闭标签、回主页）时 `finder.clear()`。API（`SessionFinder.find/clear/setDisplayFlags`、`FinderResult.found/current/total`、`FINDER_*` 常量）对照 mozilla-central 主干源码核对。
- **地址框书签星星**：手机和平板共用的地址框（`urlBox` = `FrameLayout`，`urlInput` 右边留 44dp，星星 `starButton` 叠在右端）。`updateStar()` 按当前标签网址设三种状态（`starState`：0 没有网页灰色、1 未收藏空心、2 已收藏黄色实心 `Icon.Kind.STAR_FILLED`），只在 `updateLocation`、`updateChrome` 没有标签时、书签增删后调用，状态没变不重画。点星星 = `toggleBookmark()`（菜单里的“添加 / 移除书签”走同一个函数）：已收藏则直接移除并提示；未收藏则星星立刻变色并弹 `showBookmarkDialog`（可改名称，网址只显示，点“完成”才保存，点“取消”/返回/点窗外不动都不收藏并还原星星）。书签页里删除当前网页的书签时也会 `updateStar()`。没法编译验证的是实机效果（星星位置、地址文字会不会被挡住）。
- **页面加载耗时**：显示在地址框里、网址文字右侧、星星左边（`pageTimeText`，11sp 灰字，手机平板共用同一个地址框），格式“3.325秒”（字号 0.23.5 起和地址一致；`formatPageDuration`，秒 + 三位小数）。只显示当前标签；加载中、没有网页、地址栏正在输入（有焦点）时不显示。耗时宽度固定预留（按“88.888秒”量一次，100 秒以上只显示整秒），`urlInput` 右边留白固定为 `44dp + 预留宽 + 6dp`（输入时只留 44dp），加载开始 / 结束只改文字和可见性，不重新排版。耗时数据仍是 `pageLoadStartedAt` / `pageLoadDurations`（按标签 id，内存里）。`updatePageTime` 只在 `onPageStart`、`onPageStop`、`load`、`updateChrome`、`updateLocation`、地址栏焦点变化时调用，文字没变不改界面，没有定时器和后台工作。标签条里的耗时文字已删除。没法编译验证，要实机看：手机窄屏时网址被截断的位置、平板地址框、输入网址时耗时是否隐藏。
- **书签 / 历史页**：`buildListPage` 的列表（`ListView` + `BaseAdapter`，只给看得见的行绑定数据），书签和历史共用，没有搜索框。顶部大标题（书签 / 文件夹名 / 历史记录）右边是排序图标 `Icon.Kind.SORT`（书签页最外层还有新建文件夹图标 `FOLDER_ADD`）；历史页标题下面是蓝色的“删除浏览数据…”（弹确认后清空当前账号的历史）和账号名。每行：圆形图标、标题、网站域名；历史行右边是圆形 ×（删除这一条），书签 / 文件夹行右边是 ⋮ 菜单。点一行在当前标签加载。历史页只显示当前标签所属账号的记录。返回键先关这个页（在书签的文件夹里先回最外层）。**平板**（`screenWidthDp >= TABLET_DP`）和下载页一样是贴右的面板（宽度 `max(360dp, 屏宽/2)`，顶边对齐 `pageFrame`，左边露出网页并盖半透明遮罩，点遮罩关闭），顶上多一排图标（书签 / 历史 / 下载 / 关闭，当前模式蓝色 + 下划线；点书签 / 历史在同一个面板里切换，点下载先 `closeList` 再 `downloadsPage.show()`），返回箭头只在书签的文件夹里显示；**手机**仍是全屏、有返回箭头、没有图标排和遮罩。`layoutListPanel()` 在 `showList` 和 `onConfigurationChanged` 里决定哪种形式，`updateListBack()` 决定返回箭头显不显示。没法编译验证的是实机效果（面板位置、遮罩、图标排、排序弹窗位置），要实机看。
  - **排序**：标题右边的排序图标弹 `showSortMenu`（`PopupWindow`，圆角白卡片，当前项右边打钩），选择写进 `BrowserPrefs`（`bookmarkSort` / `historySort`）。书签：手动顺序（0）/ 从新到旧（1，按 `added`）/ 从旧到新（2）/ 按上次打开时间（3，默认，没打开过的排最后）/ A→Z（4）/ Z→A（5，`Collator` 中文排序）；最外层文件夹排在书签前面，同一种排序规则也用在文件夹上（文件夹的“打开时间”是上次点进去的时间）。历史：从新到旧（0，默认，按日期分组：“今天 – 2026年12月20日”、“昨天 – …”、更早的只写日期）/ 从旧到新（1，按日期分组）/ 按网站分组（2，组按最近访问排，标题是域名）/ A→Z（3）/ Z→A（4）（按标题平铺，不分组）。排序只在打开页面 / 改排序 / 编辑移动书签时对内存里的列表算一次（`rebuildListRows`）；删除一行只去掉那一行（分组里最后一行删掉时分组标题一起去掉），不重排。
  - **书签文件夹**：只有一层。最外层列表里文件夹在前（文件夹图标 + 名称 + “N 个书签”），点进去只看里面的书签；标题右边的新建文件夹图标弹起名对话框（`Ui.promptName`）。书签的 ⋮：编辑（改名称和网址，没写协议补 `https://`，和别的书签重复不保存）/ 移到文件夹（列表对话框，“全部书签” = 最外层）/ 上移、下移（只在手动顺序下出现，和同一文件夹里的邻居互换）/ 删除。文件夹的 ⋮：重命名 / 上移、下移（手动顺序）/ 删除（弹确认，里面的书签一起删）。从列表里点开书签会记录 `opened` 并写一次盘。地址框星星的添加书签小窗里，有文件夹时多一行“文件夹：…”（默认最外层），一个文件夹都没有时不显示这一行。
  - **网站图标**：行里的图标按“协议 + 域名”（`Favicons.site`）取：先看内存里的 `iconCache`（`LruCache`，最多 `ICON_CACHE` 个，关页清空），再看 `filesDir/favicons` 里的文件；都没有就显示灰色圆底 + 名称首字母，并排队去拉（`queueIcon`）。拉取只由“打开列表 / 滚动让这一行出现”触发：队列先进先出，一次只拉一个（一个一次性后台线程调 `Favicons.fetch`，逻辑和快捷方式完全一样），取下一个前检查它是否还在屏幕上（`isSiteVisible`），不在就丢掉（滚回来会再排队）；拉到后只刷新屏幕上属于这个网站的行（`onIconFetched`）；拉取失败的网站记进 `Favicons.failed`，本次运行不再重试。没有定时器、没有轮询，关页清空队列。
- **地址栏联想**：`TextWatcher.afterTextChanged` → `updateSuggestions`，只在地址栏有焦点（用户在输入）时，用内存里的书签（先）和当前账号历史（后）筛“标题或网址包含输入”的，最多 `SUGGEST_MAX`（6）条；6 行视图预先建好，只改文字和显示 / 隐藏。程序改写地址栏时没有焦点，不会触发。失去焦点、回车、点联想都会收起。
- 长按菜单：`ContentDel.onContextMenu` → `showContextMenu`。`pageFrame` 里放了一个 1px 的透明 `menuAnchor`，用 `translationX/Y` 移到手指位置（用 `dispatchTouchEvent` 记下的最近一次 ACTION_DOWN 的 `rawX/rawY`，没有记录时才用回调给的坐标；减去 `pageFrame` 的屏幕位置），`PopupMenu` 挂在它上面。链接：在新标签打开、在后台打开（只加标签，不创建会话，点到才加载）、在其他账号中打开（第二个 `PopupMenu`，账号数 > 1 才有）、复制、分享；图片（`TYPE_IMAGE` 且有 `srcUri`）：新标签打开、复制地址、分享地址。没有保存图片（要下载 + 存储权限）和后台打开。API（`linkUri`、`srcUri`、`type`、`TYPE_IMAGE`）已对照 mozilla-central 164 javadoc。
- 平板布局下 `applyLayoutMode` 会设置窗口底色和状态栏 / 导航栏颜色；新版 Android（35+）上状态栏颜色由系统决定，应用只能设窗口底色，实际效果要实机看。
- `window.open` / `target=_blank`：`NavDelegate.onNewSession` 返回 `GeckoResult.fromValue(新会话)`（`openWindowTab`），所以 `window.opener` 可用。新会话必须是没打开过的（Gecko 自己打开它），所以新标签的 `awaitingOpen=true`，等该会话第一个回调（`onLocationChange` / `onPageStart` / `onProgressChange` / `onPageStop`，见 `sessionOpened`）来了才 `attach` 到 GeckoView；`selectTab` 对 `awaitingOpen` 的标签不 attach。网页 `window.close()` → `ContentDelegate.onCloseRequest` → 关掉该标签，优先回到打开它的标签（`Tab.openerId`）。这套逻辑没法编译验证，要实机测第三方登录弹窗。
- **网站权限**（`BrowserActivity.SitePermissionDelegate`）：摄像头、麦克风、定位，只在网页请求时弹窗。内核顺序：定位**先问网站权限**（`onContentPermissionRequest`），返回允许后才申请系统权限（`onAndroidPermissionsRequest`），所以不能因为还没有系统权限就拒绝；摄像头 / 麦克风先申请系统权限，再回调 `onMediaPermissionRequest`。
  - 定位决定由内核按 `contextId` 长期保存。没有选择 / 只拒绝一次时返回 `VALUE_PROMPT`；“不记住”的允许记入 `TemporaryLocationStore`（`site_temp_location`），跳转 / 切标签时撤销，进程提前结束则下次创建内核时补撤销。
  - 摄像头 / 麦克风记录在 `SiteMediaPermissionStore`（账号 ID + 网站来源），不进备份。跨站框架的媒体请求会被拒绝。
  - 盾牌面板固定显示摄像头、麦克风、定位三项，可选“每次询问 / 允许 / 拒绝”。定位的固定选择存在 `SiteMediaPermissionStore`（`Kind.LOCATION`）并优先于内核记录；更改时把内核记录设回 `VALUE_PROMPT`，下次请求按应用的选择回答。
- **网页全屏**：`onFullScreen` 隐藏浏览器工具栏和系统栏，返回键退出；会话关闭或内容进程结束时也要退出。
- **扩展进程恢复**：内核禁用扩展进程后提示一次；点过“暂不恢复”后，主菜单里有“恢复扩展进程”。不自动重试。
- `Prompts.kt`（`GeckoSession.PromptDelegate`）：处理 alert / confirm / prompt、`<select>` 下拉框（`onChoicePrompt`，单选 / 多选）、`<input type=file>`（`onFilePrompt`，用 `ACTION_GET_CONTENT`，选好后在后台线程把文件拷到 `cacheDir/uploads/<标签 id>/<序号>/<原名>` 再给 GeckoView `file://` 地址，因为 GeckoView 读不了 `content://`，官方 bug 1875732；同一标签下次再弹文件选择或它的会话关闭时清掉，不动别的标签的；上个进程遗留的在本次第一次选文件时清）、离开页面确认（`onBeforeUnloadPrompt`）。另外处理了：`onRepostConfirmPrompt`（POST 重新提交确认，`confirm(AllowOrDeny)`）、`onAuthPrompt`（HTTP 认证，用户名 + 密码或只要密码 `AuthOptions.Flags.ONLY_PASSWORD`，连接未加密 `Level.NONE` 时提示）、`onColorPrompt`（16 色色块 + #rrggbb 输入框，`confirm(String)`）、`onDateTimePrompt`（`Type.DATE/MONTH/WEEK/TIME/DATETIME_LOCAL`，用系统 `DatePickerDialog` / `TimePickerDialog`，日期时间类型先选日期再选时间；日期类型按 `minValue` / `maxValue` 限制范围；月和周也弹日期选择器，只取年月 / ISO 周；`confirm(String)` 的格式是 `yyyy-MM-dd` / `yyyy-MM` / `yyyy-Www` / `HH:mm` / `yyyy-MM-ddTHH:mm`）。没处理的（弹窗拦截提示、文件夹上传）保持 GeckoView 默认行为（相当于取消）。所有对话框都由网页触发，没有后台工作。已对照 mozilla-central javadoc 核对的 API：`onAlertPrompt` / `onButtonPrompt`（`confirm(ButtonPrompt.Type.POSITIVE/NEGATIVE)`）/ `onTextPrompt`（`confirm(String)`）/ `onBeforeUnloadPrompt`（`confirm(AllowOrDeny)`）/ `onChoicePrompt`（`Choice` 的 `id` `label` `selected` `disabled` `separator` `items`，`ChoicePrompt.Type.MENU/SINGLE/MULTIPLE`）/ `onFilePrompt`（`mimeTypes`、`FilePrompt.Type.SINGLE/MULTIPLE`、`confirm(Context, Uri)` / `confirm(Context, Uri[])`）、`BasePrompt.dismiss()` 返回 `PromptResponse`；`AuthPrompt`（`authOptions`、`confirm(String)` / `confirm(String, String)`）、`ColorPrompt`（`defaultValue`、`predefinedValues`）、`DateTimePrompt`（`type`、`defaultValue`、`minValue`、`maxValue`）、`RepostConfirmPrompt` 对照 mozilla-central 主干源码核对（不是 162 的），升级 GeckoView 后若构建报错以对应版本为准。
- 下载：`ContentDelegate.onExternalResponse(session, WebResponse)`（`BrowserActivity.handleDownload`）。`skipConfirmation` 不为 true 且设置里“下载前确认”是“每次询问”时先弹确认窗（`DownloadDialogs.confirm`：标题“下载文件？”，同名文件已存在时标题“再次下载文件？”+“文件名已存在”；可改文件名（`Downloads.cleanName` 清理非法字符）、一行只读的保存位置、“不再显示”勾选框；勾了就写 `BrowserPrefs.setAskDownload(false)`，设置页里可改回“每次询问”；“已存在”用 `Downloads.exists` 查一次 MediaStore，Android 10+ 只能查到本应用保存的）；确认后 `startDownload` 在 `DownloadCenter`（`Downloads.kt`）里加一条记录，并在一个后台线程里读 `WebResponse.body` 写文件：Android 10+ 用 MediaStore 存到公共“下载”文件夹，更老的系统存到应用自己的下载目录。文件名取 Content-Disposition，其次网址最后一段。**不再发通知**（`DownloadNotice` 和通知权限 `POST_NOTIFICATIONS` 都已删除），下载的开始 / 完成 / 失败都不用系统 Toast，统一用浏览器自己的提示条（`showDownloadBar(完整文案)`，盖在整个窗口上并 `bringToFront`，底边距屏幕底部 `DOWNLOAD_BAR_BOTTOM_DP`（116dp，按原系统 Toast 的位置量的，不合适只改这个数；显示时减去根视图底部 padding），点击打开下载页，一次性延时约 4 秒后收起，`onStop` 时收掉；界面不在前台时下载结束不弹提示）。书签 / 历史页显示前会结束列表残留的水波纹（`clearListHighlight`）。
  - **下载页**（菜单 → 下载，`DownloadsPage.kt`，盖在最上层，返回键先关它），排版照 Edge 的下载面板：**平板**（`screenWidthDp >= 600`）是贴右的面板，宽度 `max(360dp, 屏宽/2)`，顶边对齐网页区域（`anchor` = `pageFrame`，用沿父视图累加 `top` 算，不读屏幕坐标），左边露出网页并盖半透明遮罩，点遮罩关闭；**手机**全屏、没有遮罩。内容从上到下：一排图标（书签 / 历史 / 下载（当前，蓝色下划线）/ 关闭，书签和历史是先关本页再打开原来的书签页 / 历史页）、“下载”标题（右边有“清空”）、一行“使用{设备存储总空间}的{已完成下载合计大小}”、按“刚才（1 小时内）/ 今天 / 昨天 / 更早”分组的列表（按开始时间分组，`DownloadItem.time` 结束时不改，保证顺序和分组一致；列表项是 `rows`：String = 分组标题，`DownloadItem` = 一条，两种 view type）。每行：圆形底的文件图标、文件名、大小（下载中换成进度条 + `37% · 35.9 MB / 97.1 MB`，不知道总大小只显示已下载大小、进度条不动；已取消 / 下载失败显示文字）、右边 ⋮ 菜单（下载中：取消下载；已完成：打开、分享、重命名、删除（有文件地址时记录和文件一起删，`DownloadCenter.remove(.., deleteFile = true)`；其他状态 / Android 10 以下没有地址的只删记录，菜单项叫“删除记录”）；顶部“清空”仍然只清记录、不删文件；其他：删除记录）。点已完成的一行用系统打开（`ACTION_VIEW` + MediaStore 地址，Android 10 以下没有地址，只提示）。取消 = `DownloadItem.cancelled`，下载线程每读一块数据检查，取消后删掉半截文件。没有搜索框（用户不要）。旋转 / 折叠屏改变宽度时 `onConfigurationChanged` → `relayout()` 重新决定面板还是全屏。没法编译验证的是实机效果（面板位置、遮罩、各行排版），要实机看。
  - **暂停 / 继续**：下载中的一行单击（或 ⋮ → 暂停 / 继续）切换 `DownloadItem.paused`；下载线程每读一块数据前调 `awaitResume()`，暂停时用 `ReentrantLock` 的 `Condition.await()` 挂起（不占 CPU，没有轮询），继续 / 取消时 `signalAll` 唤醒。这不是断点续传：GeckoView 只给一条数据流，暂停期间连接保持着，暂停太久服务器断开连接时该下载会变成“下载失败”，只能重新下载。暂停状态不写盘。
  - **重命名**：已完成且有地址（Android 10+）的下载，⋮ → 重命名，`DownloadDialogs.askRename` → 先 `Downloads.exists` 查同名 → `Downloads.rename`（`ContentResolver.update` 改 `DISPLAY_NAME`）→ `DownloadCenter.rename` 同步记录并写盘。
  - **关空白页**：网页新开的标签（`Tab.openerId != null`）如果从没画出过内容（`Tab.hadContent`，由 `onFirstContentfulPaint` 置位），只是为了触发下载，弹窗结束后（点下载 / 取消 / 点窗外 / 直接下载）把它关掉并回到打开它的标签（`closeTabFromStrip`）。点下载时用 `keepSession = true`：只把会话从界面摘下，会话留到下载线程结束后再 `close()`，免得中断正在读的数据流；取消时直接关。没法编译验证，实机要看：下载数据流在标签被关后是否照常读完。
  - **数据**：`DownloadCenter`（`Downloads.kt`）持有记录列表，最新在前，最多 100 条。进度由下载线程在总大小已知且百分比变化时（最多 100 次；不知道总大小则每多 1MB 一次）post 到主线程，只改那一条记录；下载页打开时是它的监听者，只刷新看得见的那一行（不整表重建），页面关闭后不刷新界面。记录只在开始 / 结束 / 删除 / 清空时写一次 SharedPreferences（`downloads`，进度不写盘）；进程被杀时还在下载的记录，下次读出来标成“下载失败”。没有定时器、没有轮询、没有前台服务；下载仍在应用进程的后台线程里，应用被系统杀掉就中断。
  - `BrowserPrefs.notifyAsked` / `setNotifyAsked` 现在没人调用（原来是通知权限只问一次），保留未删。
- 选中文字的选项条：`SelectionBar.kt`，实现 `GeckoSession.SelectionActionDelegate`，`newSession` 里给每个会话设上。原因：不设的话 GeckoView 会用 `BasicSelectionActionDelegate`（系统浮动工具栏 ActionMode），在用户的设备上长按网页文字没有任何选项。选项条是 `pageFrame` 里一层普通视图（默认隐藏），按钮：复制、剪切、粘贴、全选（按 `Selection.isActionAvailable` 决定显示哪些），搜索 / 分享（选中的文字非空且不是密码框时显示；搜索 = 用默认搜索引擎在当前账号下新开标签，分享 = 系统分享）。`onShowActionRequest` 显示并用 `Selection.screenRect`（选区的屏幕坐标，可空，空时退回最近一次按下的位置）定位在选区上方，放不下放下方；`onHideAction` 任何原因都隐藏（Gecko 之后会再来一次 show）；切换 / 摘下会话（`attach` / `discardSession`）时也隐藏。复制后和系统一样取消选中（`ACTION_COLLAPSE_TO_END` → `ACTION_UNSELECT` → `ACTION_HIDE` 取第一个可用的）。API（`Selection.text` / `flags` / `screenRect` / `isActionAvailable` / `execute`、`ACTION_*`、`FLAG_IS_PASSWORD`、`onShowActionRequest` / `onHideAction`）对照 mozilla-central 主干源码核对（不是 162 的）；触发只来自 GeckoView 回调，没有后台工作。没法编译验证的是实机效果：选项条的位置和 GeckoView 选择手柄会不会互相挡住，要实机看。
- 被回收的后台标签重新加载时，页面内的滚动位置、表单输入和该标签的后退历史会丢失（登录状态不丢）。
- 不做指纹伪造和代理。


- **冷启动顺序**（0.12.10）：`onCreate` 一开始就调 `Gecko.runtime(this)` 启动内核（内核在自己的线程里启动，和后面读存储、搭界面重叠）。首个网页会话要不要等扩展列表，看 `BrowserPrefs.builtinMayBeEnabled`（内置翻译 / 直播聊天扩展上次是否可能还启用着，没有记录时按“可能”）：可能启用 → 和以前一样，等 `loadInstalledExtensions` 把它们停用后才 `initializeTabs`；已确认都停用 → 先 `initializeTabs` 创建会话，再 `loadInstalledExtensions()` 补扩展委托（它回来时会给当前会话补 `activateSessionExtensionActions`）。标志在 `ensureTranslationExtension` / `ensureYoutubeChatExtension`（用户点击）里记成“可能”，在启动读到列表且内置都停用、或 `maybeDisable*` 停用成功后由 `syncBuiltinIdleFlag` 记成“已停用”。没有定时器和后台工作；没法编译验证，要实机比冷启动到首个网页开始加载的时间。

- **直播聊天展开 / 收起**（0.12.12）：点“下方展开聊天”时 App 发给页面脚本的消息带 `toggle=true`，脚本按页面上有没有 `#__browser_youtube_live_chat` 面板决定展开还是收起（页面自己重绘掉面板时，点一下就是展开）；App 的 `youtubeChatExpandedTabs` 只跟着脚本回报走。`onLocationChange` 里空白页（`about:blank`）不算换页，不清聊天状态、不停用聊天扩展。诊断模式开着时，聊天的点击、连接、回报、断开、状态清除和扩展停用都会进“关键事件记录”，诊断头部有一行聊天状态摘要。
- **内置扩展启用**（0.12.13）：App 停用内置翻译 / 直播聊天扩展用的是 `EnableSource.APP`，重新启用统一走 `enableBuiltInExtension`：先用 `APP` 启用，返回的 `metaData.enabled` 仍为 false 时再用 `USER` 补一次，还不行就提示失败并清掉挂起命令，不重试。只由点击“展开聊天”/“翻译”触发。没法编译验证，要实机反复测展开 / 收起和翻译 / 换页后再翻译。
- **后台任务分段调度**：`BackgroundTaskScheduler.enqueueSteps` 按自然阶段执行任务；阶段完成后释放运行槽并重新进入优先级队列，网页导航事件可在阶段边界暂停后续阶段。不得增加轮询 / 监控线程；单阶段应保持短小，耗时 I/O 放后台线程。图标请求按单个图标任务调度，取消后保留可重试状态。
- **调度任务必须回调 `done`**（0.22.21）：任务的每条路径（包括“条件已不满足”的提前返回）都要调用 `done()`，否则运行槽不释放，之后所有后台任务都不再执行。诊断模式另记：内存回调、标签读取解析耗时和快照大小、导出时各进程 PSS。
- **标签状态一致性**（0.22.22）：网页权限 / 外部应用弹框只为当前标签弹出，`onLocationChange` 里只有当前标签跳转才关它们；`closeTabFromStrip` 关标签时同时移除切换页里的对应卡片（网页 `window.close()` 可能在切换页开着时发生）。
- **删除历史立即写盘**（0.22.23）：`History.remove` / `removeWhere`（单条删除、清空、删账号、清除网站数据时勾选历史）删完马上 `saveIfDirty`，不等退到后台。
- **加载期开销收紧**（0.12.14）：① 诊断请求（`diagNetworkTiming` / `diagMedia`）由 `page_translation/diag.js` 处理，不再导入 `translation.js`；改内置扩展脚本时要同时提高它 manifest 里的 `version`。② `discardSession` 发现该标签用过聊天 / 翻译时立即尝试停用扩展。③ 快捷方式图标改为网页加载成功后再拉，不和网页同时请求。没法编译验证，要实机测。
- **0.12.15**：① 内置扩展停用回调回来前（`translationDisabling` / `youtubeChatDisabling`），启用请求排队，停用完成后再启用。② 书签星星查 `bookmarkUrlCache`（任何改 `bookmarks` 的地方都要经 `saveBookmarks` 或置空）；`History` 用“账号 + 网址”索引。③ 自动填充的读库和解密在一次性后台线程，完成时活动账号已变则返回空。没法编译验证，要实机测。

## HTTPS-only 模式

- 设置页“HTTPS-only 模式”（`BrowserPrefs.httpsOnly`，默认关闭）控制 GeckoView `GeckoRuntimeSettings.setAllowInsecureConnections`：开启时使用 `HTTPS_ONLY`，关闭时使用 `ALLOW_ALL`；全浏览器生效。
- `Gecko.applyHttpsOnly` 只更新已经创建的 Runtime，不因打开设置页而启动内核；Runtime 首次创建时同步应用。启用后 HTTP 导航会尝试升级到 HTTPS，目标站点无法通过 HTTPS 访问时会被阻止；不强制重载现有标签。
- 当导航错误为 `WebRequestError.ERROR_HTTPS_ONLY` 时，`BrowserActivity.NavDelegate.onLoadError` 显示本地 `https_only_error.html` 中文错误页；仅提供返回上一页，不提供 HTTP 绕过按钮，不调用 `document.reloadWithHttpsOnlyException()`，也不保存站点例外。普通网页加载不执行该错误页脚本。

## 连接设置

- 设置页“连接设置”包含禁用 HTTP/3、禁用 IPv6 DNS 查询、禁用 HTTPS 记录和 ECH、安全 DNS（DoH），均默认关闭。
- 安全 DNS 完全由 GeckoView 内核执行 DNS 请求、解析和缓存；应用只保存启用状态与服务器 URI，并通过 `network.trr.mode=3`（TRR-only）和 `network.trr.uri` 配置内核。默认服务器为 `https://mozilla.cloudflare-dns.com/dns-query`，用户可在设置页修改；只接受有效 HTTPS URI，清空恢复默认。服务器地址存入 `browser_settings`，由现有备份白名单自动导出；恢复备份后调用 `Gecko.applyDoh` 同步到内核。
- 不设置 `network.trr.bootstrapAddress`，DoH 服务器域名首次解析仍使用系统 DNS。保持 Gecko 内置排除规则（如 localhost、.local、系统 hosts 等），这些例外不走 TRR。DoH 请求超时仅设置 `network.trr.request_timeout_mode_trronly_ms=5000`，不修改网页连接、响应等待或正文读取超时。
- DoH 开启时，仅主页面域名解析失败（`WebRequestError.ERROR_UNKNOWN_HOST`）显示本地 `doh_error.html`；错误页安全显示当前服务器 URI 和原始目标网址，不把用户输入当 HTML 解析。DoH 错误状态独立于页面标题并随标签保存；返回起始页、重试和工具栏刷新均以原始目标网址为准。错误页不写入浏览历史。连接失败、连接超时、TLS 错误等其他错误保持原行为。HTTPS-only 错误页和处理逻辑不变。构建后仍须实测 DoH 查询超时是否归类为 `ERROR_UNKNOWN_HOST` 并进入中文错误页。
- 服务器地址只在用户保存时写入设置并应用一次；DoH 开关仍由用户主动切换时应用。Runtime 创建时仅在用户操作过 DoH 开关后同步已保存配置；普通网页加载不触发 DoH 初始化或额外任务。关闭 DoH 清除三个相关 user prefs，恢复内核默认值。

## 通行密钥开关

- 设置页“通行密钥”（`BrowserPrefs.passkeys`，默认关闭）控制内核开关 `security.webauth.webauthn`，全浏览器生效。原因：本浏览器不在谷歌的特权浏览器名单里，通行密钥登录大概率卡住。
- `Gecko.applyPasskeys` 用 `GeckoPreferenceController.setGeckoPref`（实验性 API）设置，只在创建内核和用户改设置时各调一次，刷新网页后生效，不需要重启。失败只写 logcat。升级 GeckoView 时要对照 javadoc 核对。

## 浮层样式

- 网页选项条、地址栏“复制 / 编辑”、开始下载提示条统一为白底、浅灰边框（228,232,237）、深色字、圆角；宽度随内容，不占满屏幕。

## 标签条隐藏数量

- 平板布局标签条放不下时，两端显示红色的“<N”“N>”（`updateStripCounts`），点一下滚一屏。中心点在可见区域外的标签算隐藏。计算依赖所有标签等宽（`TAB_W` + 2dp 间距），改标签宽度规则时要同步改这里。
- 只由滑动和布局宽度变化触发，没有定时器；数字和可见性没变时不刷新。

## 密码存储约束

- 网站登录信息必须按浏览器账号 ID 隔离；禁止把一个账号的凭据返回给另一个账号的网页。
- 密码不得明文写入数据库、偏好设置或日志。数据库中的密码字段使用 Android Keystore AES-GCM 加密；明文仅在登录表单处理和用户主动查看 / 复制时短暂存在内存。
- 自动保存必须经过 GeckoView `PromptDelegate.onLoginSave` 用户确认；自动填充 / 多账号选择使用 GeckoView Autocomplete API，不自行注入网页脚本。
- 删除浏览器账号时，在关闭该账号会话并清理 Gecko 网站数据的同一清理流程中删除该账号密码；仅清除网站 Cookie / 缓存时保留密码。
- `Autocomplete.StorageDelegate` 是 Runtime 级接口且 fetch 回调不携带 session 参数；当前实现只在唯一活动标签切换时更新活动账号，并在保存确认时通过来源标签绑定账号。修改会话激活模型时必须重新审查账号隔离。

## 密码管理页安全增强

- 打开密码管理页必须通过 Android 系统设备凭据（PIN / 图案 / 密码）验证；未设置安全锁屏时不展示密码库内容，并提示用户先设置锁屏。
- 密码管理页离开前台时立即锁定并清空列表视图；重新进入必须重新验证。此锁定只保护密码管理 UI，不得改变 GeckoView 自动填充和保存流程。
- 复制密码时记录本次剪贴板标签；离开密码管理页时，仅当剪贴板仍是本次复制内容才清空，避免覆盖用户后来复制的其他内容。不使用定时器或后台任务；Android 系统剪贴板的跨应用自动清理能力有限。
- 密码管理页仅在本地解密后检查弱密码和重复密码，不上传密码、不写入日志；检查结果仅提示数量，不输出密码明文。弱密码规则是长度少于 10 或字符类别不足 3 类，另识别全字符相同的密码。
- 设备验证仅用于密码管理 UI 的查看、复制、编辑和删除；不阻断网页自动填充，也不要求用户每次网页登录都重新验证。

## 密码生成与强度提示

- 密码管理页添加 / 编辑登录信息时提供用户主动触发的随机密码生成按钮；默认不自动覆盖用户输入。
- 生成器使用 Java SecureRandom，默认生成 20 位，至少包含小写字母、大写字母、数字和符号；字符集排除容易混淆的字符。
- 密码输入变化时只在本地即时显示强度等级，不上传、不记录生成历史、不写入日志。
- 生成密码只有用户点击保存后才写入现有 PasswordVault；不得改变 GeckoView 自动填充、保存确认和账号隔离流程。

## 本地备份与恢复约束

- 本地备份由 `Backup.kt` 实现，使用系统 Storage Access Framework 选择单个文件；不申请存储权限、不使用云同步或后台任务。
- 备份收集明确列出的 SharedPreferences（`envs`、`tabs`、`bookmarks`、`history`、`shortcuts`、`browser_settings`）、`PasswordVault` 登录记录，以及 GeckoView 中普通浏览模式下按 `contextId` 隔离的 `PERMISSION_TRACKING` 允许例外（使用 `ContentPermission.toJson/fromJson`，不导出其他站点权限）；不要把 GeckoView Cookie、网站数据、缓存或下载文件混入备份。
- 备份整体使用 PBKDF2-HMAC-SHA256 派生密钥和 AES-256-GCM 加密；新备份由 SecureRandom 自动生成 256-bit 随机密码，不要求用户设置或记忆。密码以独立 `.zwkey` 恢复密钥文件形式导出，备份 `.zwbackup` 与恢复密钥必须分开保存；恢复时先选备份文件，再选对应恢复密钥文件。任何人同时取得两份文件即可解密，因此界面必须明确提示分开保管。保留旧版手动密码备份的恢复入口。密码记录恢复时必须通过当前设备 Android Keystore 重新加密，禁止导出 Keystore 原始密钥。
- 修改备份格式时递增版本并保留明确的版本校验；恢复时兼容旧版格式（旧备份没有网站防护例外时按空名单处理），先验证文件格式、版本、认证标签及权限对象归属，再写入数据，不能在密码错误或文件损坏时写入数据。
- 恢复是覆盖操作，必须明确告知用户备份范围和不包含的网站登录态；站点防护例外按备份名单替换，失败时与 SharedPreferences / 密码库一起回滚；恢复成功后立即调用 `Gecko.applyTrackingProtection` 和 `Gecko.applyHttpsOnly`，然后重新载入浏览器数据。不要声称 Cookie 或网站登录态可以恢复。
- 不增加自动备份、定时器、轮询、常驻服务或网络同步。

## WebExtensions 全局作用域约束

- 应用进程只创建一个 `GeckoRuntime`；`BrowserExtensions.controller(context)` 是全浏览器唯一的 `WebExtensionController` 入口。禁止按账号 / `contextId` 创建独立扩展管理器。
- 扩展安装、启用、停用、更新、卸载均为 Runtime 级操作；所有账号的 GeckoSession 共用已安装扩展。`BrowserActivity.loadInstalledExtensions()` 为现有会话注册 Action / Tab delegate，`newSession()` 为新会话注册 Action delegate。
- 账号隔离继续由 `GeckoSessionSettings.Builder.contextId(tab.envId)` 实现，隔离网页 Cookie 和站点存储。扩展自身的数据不应描述为账号隔离；当前不提供按账号分区扩展 `storage.local` 的机制。不得通过复制安装扩展来模拟隔离。
- 扩展管理页必须明确显示“全浏览器共用”；停用或卸载提示必须说明会影响所有账号。

## WebExtensions 第二阶段

- `BrowserActivity.kt` 负责扩展 Action：从 `WebExtensionController.list()` 读取已安装扩展，为运行中的 GeckoSession 注册 `WebExtension.ActionDelegate`；浏览器动作 / 页面动作通过回调更新工具栏，不轮询、不定时刷新。
- 扩展动作图标使用 GeckoView `Image.getBitmap()` 按需解码，并使用有限容量内存缓存；页面动作仅在 GeckoView 报告启用时显示。
- 扩展弹出窗口由 `onTogglePopup` / `onOpenPopup` 回调创建独立 GeckoSession，并在可关闭的 PopupWindow 中承载；关闭时释放视图和会话。
- `WebExtension.TabDelegate` 负责扩展新标签与 `runtime.openOptionsPage`；扩展设置页由 `ExtensionOptionsActivity.kt` 显示。
- 扩展自身后台脚本的耗电由扩展决定；浏览器不增加常驻服务、定时器或轮询。


## WebExtensions 第三阶段

- `ExtensionsActivity.kt` 在扩展管理页内接入 Mozilla Add-ons API v5：空关键词浏览 Android 推荐扩展，输入关键词搜索，分页加载结果，按用户点击读取单个扩展详情。
- `AmoStore.kt` 负责 AMO JSON 解析与 HTTPS 请求；请求限制响应体大小、连接 / 读取超时，只访问 `addons.mozilla.org`。XPI 下载地址必须是 HTTPS 的 Mozilla 官方域名且属于 Mozilla 官方扩展文件下载路径（`/downloads/file/`）或以 `.xpi` 结尾。
- 用户从详情页点击安装后，先检查扩展 GUID 是否已安装，再调用 GeckoView `WebExtensionController.install`；沿用现有权限确认弹窗和签名验证，不绕过 GeckoView 安装流程。
- 商店列表不自动加载图标、不预取详情；只在用户主动打开商店、搜索、翻页或打开详情时联网。不自动更新、不轮询、不增加常驻服务。

## WebExtensions 第四阶段（扩展管理页和工具栏）

- 扩展管理页（`ExtensionsActivity.kt`）的已安装列表：卡片左边是扩展自带图标（`metaData.icon.getBitmap`，建卡片时解码一次，解码完成前显示名称首字母），右边是启用 / 停用开关和 ⋮ 菜单（设置、查看权限、显示在工具栏 / 收进主菜单、检查更新、卸载）。启用 / 停用 / 检查更新 / 卸载只用返回的 `WebExtension` 换这一张卡片（`replaceCard` / `removeCard`），不重建整个列表；安装和菜单里的“刷新已安装列表”仍整表重读。操作失败时按旧状态重建这张卡片，开关随之复原。
- 页面右上角 ⋮ 菜单有“检查全部更新”：用户点了才联网，`controller.update` 一个接一个调用（`updateNext` 递归，不并发），失败只计数、不重试，结束后 toast 汇总；`updatingAll` 防止重复点击。
- “查看权限”读已安装扩展的 `metaData.requiredPermissions` / `grantedOptionalPermissions` / `requiredOrigins` / `grantedOptionalOrigins`（对照 mozilla-central 主干源码核对，不是 162 的；升级 GeckoView 后若构建报错以对应版本为准）。
- 安装 / 更新失败：`showError` 把 `WebExtension.InstallException.code` 翻成中文（`installErrorText`，只用较老的错误码常量，其余沿用原始报错）；用户取消只弹 toast。
- 工具栏显示：`BrowserPrefs.extensionHidden` 存“收进主菜单”的扩展 id（默认空 = 全部显示在工具栏），只在用户点菜单项时写。`BrowserActivity.loadInstalledExtensions` 读一次到 `extensionHidden`，`renderExtensionActions` 把这些扩展的动作放进 `extensionMenuActions`（不再画工具栏按钮），`showBrowserMenu` 在“下载”后、“扩展管理”前为每一项加一行（有角标时名称后面带括号数字），点击时以菜单按钮为锚点调用 `action.click()`，弹窗走原来的 `toggleExtensionPopup`。没有新增后台工作。
- 扩展弹出窗口的会话不再设置 `contextId`：扩展自己的页面不属于任何账号（扩展数据本来就是全浏览器共用）。

## 顶栏小约定

- 左上角账号名（`chip`）：点一下用当前标签的账号新开标签（`openTab(envId, startUrl())`，不弹选账号窗）。显示名由 `chipName` 决定：默认名“账号 N”只显示数字，自己起的名字最多 4 个字加省略号；账号名本身不改。
- 标签条上标签的文字颜色用账号色（`styleStripTab`），当前标签加粗；新建标签的“选择账号”窗口里账号名整个用账号色（`coloredName`）。
- 标签数方框 18dp（和刷新图标画出来的大小一致），平板工具栏的按钮格子统一 36dp、之间不加边距（0.24.4，手机底栏不变）；扩展图标 20dp，格子宽 36dp、图标水平垂直居中（两边各留 8dp），数字角标贴在格子右上角（`marginEnd` 2dp）。
- 扩展弹窗（`toggleExtensionPopup`）：显示失败时必须调用 `releaseExtensionPopup` 清掉残留状态；上一次残留的弹窗（`isShowing == false`）在下一次点击时先清掉，否则之后每次点击都会被当成“关闭”。锚点按钮不可用时退回贴在窗口右上角。弹窗右边缘对齐按钮右边缘、紧贴按钮下方（限制在屏幕内），用一次性缩放动画从按钮处展开。
- 扩展只认“有会话的活动标签”（`extensionController.setTabActive(session, true)`）：`selectTab`、`sessionOpened`、`startLoad`（起始页第一次加载网页时才创建会话）三处都要调；漏了的话点扩展按钮 Gecko 里报 `nativeTab is null`，不会回调弹窗。起始页（没有会话）上点扩展按钮不触发，只提示“请先打开一个网页，再使用扩展”（`clickExtensionAction`，工具栏按钮和主菜单里的扩展项共用）。
- **诊断模式**（设置 →“诊断模式”，`BrowserPrefs.diagnostics`，默认关；`BrowserActivity.diagOn` 在 onCreate / onStart 读一次）：开着时 ① 菜单最后多一项“导出诊断日志”（`exportDiagnosticLog`：只在点它时用一次性后台线程跑一次 `logcat -d -v threadtime -t 20000`，只留本次启动以来的行：Gecko 相关（去掉 `DIAG_NOISE_TAG` 里的启动 / 网络 / 渲染噪音）、WebExtension、E / F 级别、崩溃；最多 1500 行；前面加状态摘要 `diagnosticHeader`（版本、设备、全部标签、扩展动作状态、弹窗状态）和关键事件记录 `diagEvents`（`diagEvent` 追加，内存里最多 200 条，诊断关着时不记）；然后弹系统“保存到”界面（`ACTION_CREATE_DOCUMENT`，请求码 `REQ_DIAG_EXPORT`），用户选位置后一次性后台线程写成 txt，不需要存储权限；读不到系统日志也导出状态摘要，不重试）；② `GeckoRuntimeSettings.setConsoleOutputEnabled(true)`，网页 / 浏览器侧 JS 控制台信息写进系统日志（`Gecko.runtime` 创建时按开关设，设置页回来 `onStart` 里开关变了立即同步）。诊断模式开着时，内置网页脚本只响应浏览器发来的计时请求，读取 Navigation Timing：记录主文档 DNS、TCP、TLS、请求到首字节响应、下载、DOM 阶段及耗时较长资源的主机和阶段耗时；分别在 document_idle 和 window load 后记录。只记录资源主机，不记录完整资源 URL。跨源资源计时可能受 Timing-Allow-Origin 限制；0ms 可能表示连接复用或计时不可用，不能单独据此认定没有网络等待。关着时不请求、不采集，没有额外诊断工作。日志可能含访问过的网址。
- **纵向滑动性能诊断**（0.22.35，`ScrollPerfDiag.kt`）：只在诊断模式开启且用户在浏览器主窗口实际进行纵向拖动时启动；按触点命中的最深可滚动视图区分网页（GeckoView）、滚动页和列表。手指按下到越过系统 touch slop 前不采样；开始后临时注册 Choreographer、Window FrameMetrics 和视图树滚动回调，手指松开后最多观察 1.2 秒，并在连续 3 帧无滚动变化时提前结束。记录刷新率预算、主线程帧间隔超时估算、窗口帧总耗时、触摸到下一帧延迟、触摸到滚动位置更新延迟、手指位移、内容滚动位移和滚动更新次数；网页位置来自当前 GeckoSession.ScrollDelegate，原生列表优先读取可见项位置。每次手势只追加一条汇总到现有 `diagScrolls`（最多 60 条），由现有“导出诊断日志”一并导出。关闭诊断或 Activity 销毁时立即移除帧回调、FrameMetrics 和滚动监听；不记录网址、不写盘、不联网、不启动后台任务。FrameMetrics 只代表应用窗口帧，不覆盖 GeckoView 独立合成器的全部呈现；触摸到下一帧 / 滚动位置更新是跟手响应的近似指标，不是光子级输入延迟。

## 密码库完整性保护

- `PasswordVault.unreadableCount` 只统计无法通过当前 Android Keystore 密钥解密的密码记录，不返回或记录密码明文。
- 密码管理页在发现无法解密的记录时必须明确显示异常数量；这些记录暂时无法展示，不得自动删除或覆盖。
- `LocalBackup.export` 创建备份前必须检查全部账号密码记录；只要存在无法解密的记录就停止备份，避免静默生成缺少密码的不完整备份。
- 异常提示不得要求用户清除应用数据或卸载应用；应提醒保留当前数据，并在存在可用的旧备份时优先保留备份用于恢复。
## 密码库性能与管理页约定

- `PasswordVault.onLoginFetch(domain)` 必须先在 SQLite 中按 `account_id` 与规范化 `origin` 精确筛选，再解密该网站的记录；不得先解密当前账号全部密码再在内存中过滤。继续保持主机精确匹配，不向相邻子域名泄露凭据。
- Android Keystore `SecretKey` 句柄允许在进程内缓存；不得缓存或导出密钥明文。密码加解密复用同一缓存句柄。
- 密码管理页进入前台并通过设备身份验证后，使用一次性数据快照同时取得可解密记录和异常计数；搜索只过滤内存快照，不重复访问数据库或解密。离开前台时清除密码明文快照。
- 弱密码与重复密码审计随快照计算，仅在初次载入或密码记录增删改后重新计算。账号切换或页面重新进入时不得复用其他账号快照。
- 密码管理页按规范化主机名分组（同一主机的 HTTP / HTTPS 记录放在一起），显示每条记录的最近修改时间（SQLite `updated_at`）。
- 密码 SQLiteOpenHelper 使用应用进程级单例，持有 applicationContext；不得在每次查询后关闭共享 helper。

## 加载期约束（0.12.17）

- 新功能和修改不能跟网页一起加载。
- **【排查记号 81/82】翻译或直播聊天出问题，先查 `releaseBuiltInsForNewPage`**：标签开始加载新网页（`onPageStart`，含刷新）时立即清翻译 / 聊天状态，没有别的标签在用就停用扩展（`maybeDisableTranslationExtension` / `maybeDisableYoutubeChatExtension`）。同时取消该标签未完成的注入和待发命令，断开旧端口。扩展没有静态 `content_scripts`，新网页不会被注入。
- 切到需要加载的标签时，后台会话回收推迟到 `onPageStop`（`trimPending`）；`History` 不在构造时读取数据库，而是在导航空闲时由低优先级调度任务预热。地址栏联想只在 `History.isLoaded` 为 true 时读取历史，未加载期间只显示书签，避免输入事件同步触发数据库 I/O；历史预热完成后若地址栏仍聚焦则刷新联想。
- 起始页快捷方式数据和网格延迟到起始页首次显示时才读取 / 创建，图标解码也只发生在创建对应卡片时；恢复到普通网页标签的启动过程不构建快捷方式卡片。书签数据在首次网页内容绘制（FCP）后由低优先级后台线程读取，收藏 / 书签页等主动操作仍先确保数据完整。
- 书签同步应用前建立 URL 与完整文件夹路径索引，避免每条记录反复遍历列表；应用后统一排序。同步前保存书签时若序列化内容与磁盘一致，不写 SharedPreferences。页面进度回调只在进度值实际变化时写入标签状态，不逐帧刷新界面。
- **内置扩展定向注入**（0.12.19，`BuiltinInjector.kt`）：两个内置扩展的 manifest **不得**再加 `content_scripts`（另一个标签在用时，普通网页也不许加载翻译 / 聊天）。扩展只有一个后台脚本 `background.js`（启用时运行，停用即关闭，不监听任何标签 / 网页事件）。流程：用户点击 → 启用扩展，后台脚本连上 App → App 只给目标会话设置 `SessionTabDelegate` 和内容脚本 `MessageDelegate`，发 `inject` → 后台对现有标签逐个 `tabs.update(id, {})`，只有目标会话放行 → `tabs.executeScript(id, content.js)`。定位阶段同一扩展同时只能有一个请求。不要用 `setTabActive` + `tabs.query` 或扩展按钮 `click()` 定位（只能落到“当前活动标签”，快速切换会错）。依据是 `FIREFOX_162_0_1_RELEASE` 源码，升级 GeckoView 要重新核对 `ext-tabs.js` 的 `update` / `executeScript` 和 `WebExtensionController.updateTab`。改两个扩展的任何脚本都要提高它 manifest 的 `version`。没法编译验证，要实机测。
- 内置翻译 / 聊天扩展的启停必须串行化：停用期间的新启用请求先暂存，停用回调完成后只启动一次启用流程；启用过程中合并请求；聊天命令发送后到收到页面回报前视为进行中，不得提前停用。
- 没有启用的扩展时（`BrowserPrefs.userExtensionsMayBeEnabled` 为 false，且内置扩展已确认停用），启动不读扩展列表，也不调用 `setTabActive`、不刷新扩展按钮栏。**新增任何安装 / 启用扩展的入口时，必须先调 `setUserExtensionsMayBeEnabled(true)`**，否则下次启动扩展不显示、收不到回调。


- 地址栏展示 HTTP(S) 网址时隐藏 `https://` / `http://` 协议头，内部标签 URL 保留完整协议；用户未修改当前地址直接确认时沿用原协议。


- 网站防护报告与暂停/恢复此站防护仅从地址栏盾牌面板进入；右上角菜单不再重复提供这两个入口，底层操作逻辑保留。

## 隐私与安全开关（0.19.3）

- 设置页三个开关，默认关闭：清除网址跟踪参数、全局隐私控制、限制 WebRTC 暴露本地地址。前两项只在开着时于内核启动时应用；WebRTC 沿用“拨过才处理”的做法。备份恢复后同步应用。
- `privacy.query_stripping.strip_list` 按空格分隔；GeckoView 的 `setQueryParameterStrippingStripList` 用逗号拼接，不要用它。
- 安全浏览使用内核默认设置；被拦截时显示 `safe_browsing_error.html`，不提供继续访问按钮。


## 阅读模式与正文提取（0.21.0）

- 菜单“阅读模式”和“提取正文”均由用户主动触发；仅对当前 HTTP(S) 网页调用 GeckoView 162 的 `PageExtractionController.SessionPageExtractor`，不在页面加载、切换标签或后台时扫描。
- 先读取 `PageMetadata.isReaderable` / `wordCount`，再调用 `getPageContent(ContentParams(true, true))`，优先使用 Reader Mode 去除导航、侧栏等 boilerplate，并返回纯文本；结果为空或提取失败时才以 `ContentParams(false, true)` 回退到普通正文提取。
- 阅读模式使用独立的原生 `ReaderActivity` 展示提取文本，支持字号调整、文本选择和复制；不导航原标签、不改原网页 URL / Session / 历史记录。返回时原网页仍在原标签。
- “提取正文”把提取文本复制到系统剪贴板；不保存正文、不上传正文、不写入日志。
- 异步结果返回前校验当前标签、会话和 URL；用户切换标签或原网页发生导航时丢弃过期结果。
- 不注入网页脚本、不创建 WebExtension、不增加定时器、轮询、后台服务或网络请求。GeckoView Reader Mode 不适用或提取失败时，使用普通正文提取回退；仍无正文则提示用户。


## 构建修正（0.21.1）

- 修复 GeckoView 162 正文提取和画中画异步回调中的可空类型处理：对可空 `Throwable` 使用安全调用；`PageMetadata` 为空时按不可阅读处理并使用通用正文提取回退。
- 不改变阅读模式、正文提取和画中画的既有交互、会话行为或触发时机。


## 自动播放与设置页分组（0.21.11）

- 自动播放：`Gecko.applyAutoplay` 按“禁止自动播放”写 `media.autoplay.default=5`，按“严格模式”（`BrowserPrefs.strictAutoplay`，默认关）写 `media.autoplay.blocking_policy=2`，关掉时清掉用户值。权限回调逻辑不变。
- 设置页分组（以此为准）：账号 / 常用 / 视频和声音 / 跟踪防护 / 隐私增强 / 安全 / 省流量和省电 / 连接 / 数据与系统。备份页分组：本地文件 / 坚果云 / 说明。


## 阅读模式改进（0.21.15）

- 正文不再走 Intent（超长网页超过 Binder 上限会闪退），改为 `ReaderActivity.open` 放进进程内的 `pending`，不写盘；阅读页关闭时清掉。进程被系统杀掉后恢复阅读页时正文已没有，直接关闭该页。
- 复制到剪贴板（阅读页和“提取正文”）超过系统上限时提示，不闪退。
- 阅读页顶部注明提取方式：阅读模式过滤 / 可能是整页 / 整页 / 无法判断。
- 正文按段落分块（每块最多约 `MAX_BLOCK` 字），用框架 `ListView` 只排版可见部分；分块每篇只做一次。文字选择只能在一个分块内，整篇用“复制”。
- 字号记在 SharedPreferences `reader/size`，只在点 A−/A+ 时写；跟随系统深色模式；宽屏正文限宽 `MAX_WIDTH_DP`。

## 网页字体等待时间（0.21.19）

- `Gecko.runtime` 创建时写一次 `gfx.downloadable_fonts.fallback_delay=300`（内核默认 3000）：`font-display` 未写 / `block` 的网页字体超过 0.3 秒未到就先用系统字体显示，到了再替换。只在启动内核时调用一次，没有定时器和后台工作。
- 依据 `FIREFOX_162_0_1_RELEASE` 的 `layout/style/nsFontFaceLoader.cpp`，升级 GeckoView 要重新核对。已知代价：版面可能跳动；图标字体慢时短暂显示方框或单词；`font-display: fallback` 的字体超过 0.3 秒才到时本次不替换。不要设成 0。没法编译验证，要实机测。

## 网页兼容（0.22.0）

- 非网页协议链接（`ENGINE_SCHEMES` 之外）：`onLoadRequest` / `onSubframeLoadRequest` 拦下，用户确认后交给系统；`intent://` 去掉组件和授权标记，打不开时用 `browser_fallback_url`。
- 全屏横向视频转横屏：`MediaSession.Delegate.onFullscreen`，退出全屏恢复。
- DRM、嵌入内容 Cookie、长期存储权限弹框（和局域网权限共用 `showLocalAccessRequest`）；拒绝只记在内存里。

## TLS 会话票据写盘（0.22.1）

启动内核时设 `network.ssl_tokens_cache_persistence=true`。内核在应用退后台和每日空闲时写盘，启动时在后台线程读回。这个值会留在内核配置里，撤销时要 `clearGeckoUserPref`，不能只删代码。

## 存储与图标（0.22.41，以此为准）

- 标签会话快照是单独文件 `filesDir/tab_sessions/<标签 id>`，不在 `tabs` 偏好里。启动只读当前标签的那个；其他标签用到或空闲预读时才读（`Tab.stateOnDisk`）。保存只写 `sessionStateDirty` 的标签；**作废快照时照旧置 `sessionStateDirty = true`**（setter 会同时清掉 `stateOnDisk`）。旧格式在 `TabStore.load` 搬进文件。备份格式不变（仍是 `tabs/session_<id>`），恢复成功后删快照目录。
- `filesDir/favicons` 最多 500 个，超过时在写入新图标后删最早拉到的（清到 450），快捷方式图标保留。列表和起始页的图标用 `Favicons.loadAsync` 在后台读。
- 历史写库在单独的写库线程（`History.saveIfDirty` 只提交任务）；读库和备份导出前先等写完。进程刚好被杀时可能丢最后一次改动。

## 扩展刷新与图标（0.22.42，以此为准）

- 从设置页回来不再重读扩展列表；扩展页只在真的改过扩展（安装、卸载、启停、更新、显示位置）时置 `ExtensionsActivity.markChanged()`。**扩展页新增任何改扩展的操作时必须调用它。** 恢复备份后照旧重读。
- 扩展按钮图标按图片地址缓存（反射读 `Image` 内的 `ImageResource.Collection` 字段；读不到退回按对象）。升级 GeckoView 要核对 `Image` / `ImageResource`。重读扩展列表时清图标缓存。


## 网络连接（0.22.43，以此为准）

- 切走加载中的标签不再关闭会话：`Tab.finishInBackground` 放行这一次加载，`onPageStop` / 切回 / `discardSession` 时清掉；加载结束后的后台新导航仍照旧拦截。普通后台会话上限只统计未固定的标签；固定标签不参与普通 LRU 回收，也不占后台名额。系统报告严重内存压力时仍允许回收固定标签。本文旧的“后台标签停止未完成的主文档导航”作废。
- 网络错误页（证书 / TLS 除外）：前台正显示时注册默认网络回调，换到已验证可用的网络（或原网络断开后恢复）重载一次，离开错误页或退后台即注销。没有定时器。
- 应用自己的请求统一用 `AppNet.client`（OkHttp）。安全 DNS 开启时用 `GeckoWebExecutor.resolve` 解析，不回退系统 DNS，应用层不缓存解析结果。新增联网代码也要走它。

## 布局与刷新（0.22.44，以此为准）

- `AutoHideLayout`：收起工具栏生效时自己测量，每个子视图只量一次；关闭时走 `LinearLayout` 原逻辑。子视图按无边距竖排。
- 扩展角标宽高固定，只有文字需要的宽度变化时才重新布局。
- 刷新发出后到 `onPageStart` 之前忽略连点（上限 1.5 秒兜底，没有定时器）。

## 网站进程隔离开关（0.24.0）

- 设置页“网站进程隔离”两个互斥开关：全部不隔离（0）、只隔离重要网站（2）；都关 = 全部隔离（1，162 内核默认）。偏好 `browser_settings/isolation_strategy`。
- `Gecko.applyIsolationStrategy` 用 `GeckoRuntimeSettings.setWebContentIsolationStrategy`（已对照 `FIREFOX_162_0_1_RELEASE` 源码）。只在启动内核（拨过开关时）、拨开关、恢复备份后调用。账号的 `contextId` 存储隔离不受影响。效果待实机对比。

## 起始页保留会话、取消两帧等待（0.24.1，以此为准）

- 本文旧描述“回起始页关掉会话”“新建会话先等两帧”作废。
- `goHome`：网页已加载完成时把会话停放到 `Tab.parked`（不活跃、不挂 GeckoView，`session` 为 null，回调被忽略）。正在加载、错误页、摄像头 / 麦克风使用中、画中画来源照旧关闭。
- 从起始页打开网址接着用停放的会话（历史接在后面，后退回到上一个网页）；直接后退回去不重新加载。
- 停放会话计入后台上限（`trimBackground`），内存紧张、关标签、删账号、清网站数据、恢复备份时关闭。新增遍历 `session` 做清理的代码要同时处理 `parked`。
- `load()` 直接调用 `startLoad`。没法编译验证，要实机看。

## 重用会话时的白层（0.24.2，用户同意新增）

- 从起始页打开网址且接着用停放会话时，`Tab.coverStale` + `syncStaleCover` 盖白层。内核的 `coverUntilFirstPaint` 会被旧网页的重绘撤掉，不能单靠它。
- 撤掉：`onPageStart` 之后的 `onFirstContentfulPaint`，兜底 `onPageStop`；下载、外部链接、停止加载、关会话、进程退出时也撤。没有定时器。

## 上下半屏返回手势（0.24.5）

- 系统返回手势从窗口下半部分的左右边缘滑出时：网页直接 `goHome()`（之后普通返回可回到该网页），已在起始页则退到后台。上半部分、返回键、无法识别位置时行为不变。全屏、弹窗、下载 / 书签页、标签切换页、地址栏编辑、页内查找打开时，上下都只关闭它。
- 判断依据（`takeLowerEdgeSwipe`）：最近一次按下位于 `systemGestureInsets` 的左右边缘内，且该触摸收到过 `ACTION_CANCEL`（系统接管）。Android 10 以下不区分。没有定时器和后台工作。没法编译验证，要实机测。

## 回主页后打开新网址时的扩展角标（0.24.6）

- 停放的会话里内核还记着上一页的角标。`load` 复用它打开新网址时置 `Tab.holdExtensionActions`，`activateSessionExtensionActions` 在此期间不接会话回调（没接时内核发来的 Action 消息直接丢弃，不补发）。
- `releaseExtensionActions` 在新网页提交（`onPageStart` 之后的 `onLocationChange`）、`onPageStop`、下载、外部链接、停止加载、点扩展按钮时补接。页内 `#` 跳转和从主页后退回原网页立即接。没有定时器。没法编译验证，要实机测。

## 扩大会话复用、翻译线程复用（0.24.7，以此为准）

- `goHome` 现在也停放加载中（先 `stopForPark`）和网络错误页的会话；拦截页、恢复快照中、摄像头 / 麦克风使用中、画中画来源仍关闭。0.24.1 里“正在加载、错误页照旧关闭”作废。
- 这两种置 `Tab.parkedNeedsLoad`：从起始页后退回来走 `load()` 重新加载（仍复用会话）；网址带 `#` 时改为新建会话。
- 网页翻译用固定 2 线程的 `translationExecutor`，取消按 `TranslationJob`，不直接按线程。没法编译验证，要实机测。

## 起始页的后退记录写盘（0.24.8，以此为准）

- `homeFrom` / `homeTitle` / `homeViaBack` 随标签列表保存（带 `changed`），旧描述“不写盘”作废。快照仍是原来的文件。
- `restoreFromHome` 没有停放会话时，有快照就走 `selectTab`（`restoreState`，快照当前页与网址不一致则按网址加载），没有快照才 `load`。停放会话的 `onSessionStateChange` 也收下。没有定时器和后台工作；没法编译验证，要实机测。

## 标签缩略图存盘（0.24.9，以此为准）

- 本文和代码旧描述“缩略图只在内存”作废。截图时机不变（打开切换页时截当前标签一张）。
- 缩小后的图同时写到 `filesDir/tab_thumbs/<标签 id>`（JPEG 80，`TabStore` 的单线程）；内存紧张 / 退后台只释放内存副本。
- 切换页建可见卡片且内存里没有图时，后台读这一张；没有文件的记在 `thumbMissing`，本次运行不反复读。
- 删除：关标签 / 删账号（`forgetTabState`）、清网站数据（`wipePendingData`）、恢复备份（`clearSnapshots`）、启动恢复标签后清孤儿（`pruneThumbs`）。新增移除标签的路径要走 `forgetTabState`。
- 不进备份。没有定时器和后台工作。没法编译验证，要实机测。

## 保存打开来源标签（0.24.10，以此为准）

- `Tab.openerId` 随标签列表保存（键 `opener`，带 `changed`），旧描述“不保存”作废。
- 读回来的置 `openerRestored`：`isBlankDownloadTab` 排除它，因为 `hadContent` 不保存，否则重启后可能把正常标签当空白下载页关掉。
- 没有定时器和后台工作。没法编译验证，要实机测。

## 列表图标缓存保留、下载线程池进程级（0.24.11，以此为准）

- 关书签 / 历史页不再清 `iconCache`（旧描述“关页清空”作废）；`onTrimMemory` 除 `UI_HIDDEN` 外、级别达到 `RUNNING_LOW` 时清，恢复备份时清。
- 下载线程池是 `DownloadCenter.executor`（固定 2 线程，整个进程一个），不再每个 `BrowserActivity` 建一个。
- 没有定时器和后台工作。没法编译验证，要实机测。

## 返回手势诊断（0.24.12）

- 诊断模式开着时，每次返回在 `takeLowerEdgeSwipe` 开头记一条 `diagEvent`（取消事件、按下坐标和时间差、窗口尺寸、边缘手势宽度）。手势判断逻辑不变。关着时只多记一个按下时间。没法编译验证，要实机测。

## 返回事件探测（0.24.13，以此为准）

- 只给 `BrowserActivity` 开 `enableOnBackInvokedCallback`（应用级仍是 false）。Android 14+ 上系统不再调用 `onBackPressed`，由 `registerBackProbe` 注册的回调转调它；Android 13 及以下不变。
- 浏览器主界面不能再靠 `KEYCODE_BACK` 处理返回；改返回逻辑仍改 `onBackPressed`。
- 诊断模式记录 `onBackStarted` 的坐标和左右边。下半屏手势判断本身未改。没法编译验证，要实机测。

## 按返回事件区分上下半屏（0.24.14，以此为准）

- Android 14+：`registerBackCallback`（原 `registerBackProbe`）在 `onBackStarted` 里判断：从左右边缘滑出且起点 `touchY` 超过窗口高度一半 = 下半屏，`onBackInvoked` 时交给 `onBackPressed`。不再看触摸记录和 `ACTION_CANCEL`。
- 返回键、没收到开始事件、手势取消都按普通返回。Android 13 及以下沿用 0.24.5 的判断。
- 没法编译验证，要实机测左右两边、上下半屏和返回键。

## 手势回主页淡入、地址栏浮层靠右（0.24.15，以此为准）

- 下半屏手势回起始页时，起始页内容（`startPageContent`）150 毫秒淡入；起始页底色仍立刻盖上。主页按钮和普通返回不淡入。
- 地址栏“复制 / 编辑”浮层右边缘与地址栏右边缘对齐。
- 没法编译验证，要实机看。

## 标签数按钮与就地展开列表（0.24.16，以此为准）

- 标签数按钮没有方框，只显示数字（1 位 24dp、2 位 21dp、“99+” 15dp）。前文“标签数方框 18dp”“点标签数进入全屏的标签切换页”作废。
- 点数字在按钮旁弹出 `PopupWindow` 列表（`showTabMenu`）：有几个标签几行，最多露出 `TAB_MENU_MAX`（5）行，超出时上下滑动，两端红色“▲ N”“▼ N”（规则同 `updateStripCounts`），点一下滚一屏。点行切换，× 关闭（`closeTabFromStrip`），长按锁定 / 解锁。没有标签时点数字直接走新建标签。
- 列表用 `ListView`，只建可见行；标题 / 播放 / 锁定 / 当前标签变化经 `updateStripLabel`、`styleStripTab` 只重绑那一行，关闭经 `removeStripTab` 移除。没有定时器和后台工作。
- 全屏标签切换页（`showSwitcher` 及缩略图代码）保留在源码里，但已没有入口。

## 展开列表改为完整卡片（0.24.17，以此为准）

- 每项和原切换页卡片一样：缩略图、账号名和状态、标题、网址、×；行高 `TAB_MENU_ROW_H`（100dp，含间隙）。最多 5 张，按钮上下可用高度不够时更少（`tabMenuHeight` / `tabMenuVisible`）。
- 缩略图沿用原逻辑：展开时只截当前标签一次，看得见的卡片缺图时从磁盘读一次；`thumbViewFor` 现在查展开列表。

## 标签列表张数与手机账号按钮位置（0.24.19，以此为准）

- 展开列表最多露出：手机 4 张（`TAB_MENU_MAX_PHONE`），平板 6 张（`TAB_MENU_MAX_TABLET`）。
- 标签数字号 22dp（2 位 19dp，“99+” 14dp）。
- 手机上账号按钮 `chip` 从地址栏左侧移到底栏标签数右边（`phoneChipCell`）；底栏顺序：后退、前进、菜单、起始页、刷新、标签数、账号、新建标签。平板位置不变。

## 下载记录：重新下载、复制下载链接（0.24.20）

- `DownloadItem.url`（键 `url`）记下载响应的 http / https 网址；旧记录和 blob: / data: 下载没有，下载页不显示这两项。不进备份。
- ⋮ 菜单：“复制下载链接”在任何状态都有；“重新下载”只在已结束且记录有账号时有。
- 重新下载 = `BrowserActivity.redownload`：原账号新开标签打开该网址，`openerId` 设为原标签，纯下载的空白标签按原逻辑自动关闭。过期 / 一次性链接会失败，浏览器能直接显示的文件可能只打开不下载。
- 没有后台工作。没法编译验证，要实机测。

## 下载页管理功能（0.24.21，以此为准）

- 已完成且有文件的“删除”先弹确认；另有“仅删除记录”（文件保留）。
- `DownloadItem.pageUrl`（键 `page`）记来源网页；空白下载标签取打开它的标签网址，“重新下载”经 `Tab.downloadSource`（只在内存）带过去。旧记录没有。
- 标题行：搜索图标（点开才显示输入框，本文旧的“没有搜索框（用户不要）”作废）、“账号”筛选、清空。筛选和搜索关页即清。
- 长按已结束的记录进入多选；批量删除走 `DownloadCenter.removeMany`（删文件在一次性后台线程）。返回键先退多选 / 搜索。
- 图标按扩展名 / 类型：图片、压缩包、安装包、文档，其他用文件图标。
- 速度在 `DownloadCenter.progress` 的回调里算（间隔至少 500 毫秒），不加定时器；传输停住时显示的是最后一次的值。
- 没法编译验证，要实机测。

## 下载页扩展与下载前台服务（0.24.22，以此为准）

- `DownloadService`（dataSync 前台服务）只在有未暂停的下载时运行，固定通知、不刷新进度；由 `DownloadService.sync` 事件驱动启停。前文“没有前台服务 / 没有通知”作废。
- 通知权限第一次下载时问一次（复用 `BrowserPrefs.notifyAsked`）。
- 计费网络下超过 `METERED_WARN_BYTES`（100MB）先确认。
- 下载页：账号 / 类型 / 排序工具行、清理失效记录、链接下载、多选分享、详情、SHA-256、另存为、剩余时间、图片缩略图（Android 10+，内存缓存，关页清空）、安装包安装授权。筛选和排序关页即复位。
- 长按“保存图片”用 `GeckoWebExecutor` 匿名请求（不带账号 Cookie，需登录的图片会失败）；“下载链接”在当前账号新开标签。
- 没法编译验证，要实机测。

## 下载页让路给网页加载（0.24.23）

- 缩略图、SHA-256、另存为、清理失效、批量删文件的线程都是 `THREAD_PRIORITY_BACKGROUND`。新增同类线程照做。
- 网页加载期间不解码缩略图：`BackgroundTaskScheduler.onForegroundLoadingChanged` → `DownloadsPage.setPageLoading`，加载结束只补看得见的行。没法编译验证，要实机测。

## 按键尺寸微调（0.24.24，以此为准）

- 默认账号圆直径 20dp，里面数字 12.2dp（点按范围仍 36dp）。前文“18dp 账号色实心圆”作废。
- 标签数 1 位 20dp（2 位仍 19dp，“99+”仍 14dp）。前文“1 位 24dp”“22dp”作废。
- 标签条 × 图标 16dp（点按范围仍 30dp）。
- 没法编译验证，要实机看。

## 仓库首页的上传按钮（0.24.25，以此为准）

- 当前网址是 `github.com/leitian2026/<仓库>` 首页时，地址栏右边出现上传图标（手机、平板都有）；子页面、别人的仓库、起始页不显示。
- 点击：用当前账号新开标签打开 `leitian2026.github.io/-ok/repo-uploader.html?repo=leitian2026/<仓库>`（上传工具在 `leitian2026/-ok`）。
- 只在 `updateLocation` / `updateChrome` 里做一次正则判断，没有定时器和后台工作。没法编译验证，要实机测。

## 上传按钮扩到仓库所有页面（0.24.26，以此为准）

- `github.com/leitian2026/<仓库>` 的首页和所有子页面都显示上传图标；0.24.25 的“子页面不显示”作废。点击行为不变，只带仓库名，不带分支。

## 点主页关闭会话（0.24.30，以此为准）

- 用户要求起始页上原网页不再联网。`goHome` 一律 `discardSession`，不再停放；0.24.1、0.24.2、0.24.6、0.24.7 里停放 / 复用会话的描述作废（`Tab.parked` 相关代码现在走不到，暂未删除）。
- 会话快照 `Tab.sessionState` 保留：后退时 `restoreFromHome` → `selectTab` → `restoreState`；加载中和网络错误页丢弃快照，按网址重新加载。
- 在起始页打开新网址会建新会话，离开的网页不再接在后退历史里。不要改回停放会话。


## 翻译提速（0.25.0，以此为准）

- 菜单“翻译”显示“译”按钮并立即翻译；本文旧的“打开翻译栏只显示界面 / 点按钮才翻译”作废。
- 只翻屏幕内和前后附近（`IntersectionObserver`，上 50%、下 100%）；旧的“整页扫描不受可见范围限制”作废。未滚到的内容保持原文。
- 整批入队后组请求；本页相同文字只请求一次；每页最多 2 批并行；页面缓存约 100 万字符，原生缓存约 200 万字符，都只在内存。
- 网页把译文改回原文时从记录填回（每个节点最多 3 次）；监听 `aria-hidden` 变化。
- 没有定时器和轮询。没法编译验证，要实机测。

## 翻译质量与动态网页（0.26.0，以此为准）

- 同一段里的行内文字整句送翻，用 `[[n]]…[[/n]]` 标记分回原节点；不移动节点。标记缺失或换序时退回逐节点翻。接口是否保留标记没有验证过，要实机看。
- 网址、邮箱用占位符保护；行内代码原样保留；遵守 `translate="no"` / `.notranslate`（html / body 上的除外）。
- 已是中 / 日 / 韩目标语言的文字不请求。
- 记录每增加约 2000 条清一次已移除的节点。

## 翻译稳定性与内存（0.27.0，以此为准）

- 每轮翻译有编号（`translateGen`），`batch` / `idle` / `partial` / `failed` 编号不符即丢弃。
- 按钮：`…` 点一下停止；`!` 表示有请求失败，点一下只重试剩下的；长按菜单可“显示原文”。
- 请求失败时脚本暂停发新请求并保留已翻内容；单个请求总时长上限 20 秒。
- 连接意外断开时复位按钮并恢复原文。
- 节点记录在快进入屏幕时才建；关闭翻译清页面缓存；内存紧张或没有标签开着翻译时清原生缓存。

## 起始页背景图（0.29.0，以此为准）

- `StartBackground.kt`：关闭（默认）/ 必应每日 / 相册图片，偏好 `start_bg`，图片在 `filesDir/start_bg/`，当天的列表和图片缓存在 `filesDir/start_bg/cache/`（取到新一天的列表时清空），都不进备份。
- 入口只在起始页右上角的按钮（`syncBackgroundButton`），卡片里只有背景开关、固定背景图开关、模糊程度加减和拖动条、“编辑背景”（`WallpaperActivity`，壁纸中心）。设置页没有背景项。
- 联网只有两种触发：当天第一次显示起始页（`claimDailyFetch`，成败都算试过）、用户打开壁纸中心 / 在里面点重试。接口是必应的 `HPImageArchive.aspx`，非正式开放接口。走 `AppNet.client`，失败不缓存，不自动重试。
- 壁纸中心里选的必应图只用到当天，第二天自动换最新一张；相册图片一直固定。
- 固定背景图（0.30.0，`pinned`）：开着且已有必应图时不自动联网换图；壁纸中心另选一张就固定新的那张。
- 背景模糊（0.31.1，取代 0.30.0 的白色蒙层）：0–100%，每档 1%，默认 50%，0 是清晰原图。加减按钮每次 1%；拖动条拖动中只改数字，松手才处理。`StartBackground.blurred` 在后台做三遍均值模糊（半径带小数，和百分比成正比；半径大时先缩图，最多缩到 1/4），只在换图或改百分比时生成一次，绘制时不做实时模糊。起始页文字按图片平均亮度选：偏暗白字深阴影，偏亮黑字白光晕；背景关闭时黑字无阴影。新增起始页文字用 `paintStartText`。不要再加白色蒙层。没法编译验证，要实机看。
- 壁纸中心只解码当前和左右各一张。
- 显示：`syncStartBackground`（起始页显示 / 隐藏、`onStart`）；各栏和窗口底色统一在 `applyBarBackgrounds`，改栏颜色要改这里。窗口底和起始页各画一份 `WindowImageDrawable`（按窗口坐标对齐），因为 GeckoView 的 SurfaceView 会在网页区域挖洞。
- 没有定时器和常驻后台工作。

## 壁纸上的图标和标签底色（0.30.1）

- 起始页铺着壁纸时，后退、前进、主页、刷新、标签数、菜单、新建标签（标签条“＋”和手机底栏）以及状态栏图标跟起始页文字同一规则：图片偏暗白色，否则黑色。离开起始页或关掉背景恢复原色。导航栏图标不改。新增直接压在壁纸上的图标要加进 `barIcons`。
- 标签条：当前标签白底约 95%，其他标签约 70%，账号颜色和 × 不变；两端计数同样垫 70% 白底。
- 统一在 `syncBarContrast`（`applyBarBackgrounds` 末尾调用），状态没变就返回。没有定时器和后台工作。没法编译验证，要实机看。
