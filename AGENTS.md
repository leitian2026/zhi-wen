# AGENTS.md

多账号浏览器（Android）。每个“环境”有独立的 Cookie / 本地存储 / 缓存，用来在同一台手机上同时登录同一网站的多个账号。内核是 GeckoView。

## 构建方式（重要）

- 不能在本地编译。改动的文件上传到 GitHub，由 `.github/workflows/build.yml` 构建，APK 在 Actions 的 Artifacts 里下载。
- 构建失败时，先查看对应 Actions 的完整失败日志，找根因，只修已证实的问题，不要推倒重来。
- 不使用 gradle wrapper。工作流里直接安装 Gradle 9.6.0（AGP 9.4.1 要求的版本）。
- 工具链：JDK 17、AGP 9.4.1、Kotlin Gradle Plugin 2.5.0、compileSdk 37.2、minSdk 26、targetSdk 36。
- AGP 9.4.1 用于满足 GeckoView 162 要求的 Android API 37.2；Kotlin Gradle Plugin 2.5.0 用于读取 GeckoView 传递依赖中的 Kotlin 2.4.x metadata。
- 依赖只有一个：`org.mozilla.geckoview:geckoview-omni:162.0.20261214154921`，定义在 `app/build.gradle.kts`。升级只改这一行；升级后 GeckoView 的 API 可能变，要对照官方 javadoc 逐个核对用到的方法签名。
- 只打 arm64-v8a。
- 工作流只能手动触发（Actions 页面 Run workflow），不会随 push 自动构建。
- release 已开启 R8（`isMinifyEnabled = true`），规则在 `app/proguard-rules.pro`。AGP 9 不允许用 `proguard-android.txt`，必须用 `proguard-android-optimize.txt`。构建报 R8 的 Missing classes 时，按日志建议的规则补进 `proguard-rules.pro`；混淆后才出现的运行时崩溃，需要用户贴 logcat。
- 签名用仓库里固定的 `app/multiaccount.keystore`（个人侧载用，密码写在 `app/build.gradle.kts`），保证新 APK 能覆盖安装、不丢环境数据。不要换掉这个文件。

## 代码结构（包名 `com.example.multiaccount`，路径 `app/src/main/java/com/example/multiaccount/`）

- `MainActivity.kt`：环境首页卡片列表，新建 / 重命名 / 删除，并进入设置页。\n- `SettingsActivity.kt`：浏览器设置页（默认搜索引擎、新环境起始页）。\n- `BrowserPrefs.kt`：持久化搜索引擎和新环境起始页偏好。
- `BrowserActivity.kt`：打开某个环境。顶栏是环境名标签 + 地址栏，底栏是后退/前进/起始页/刷新/更多，没有页面内的第二个输入框。会话的 `contextId` = 环境 id，这是存储隔离的唯一依据。
- `EnvStore.kt`：环境列表存储（SharedPreferences 里一个 JSON）。
- `Gecko.kt`：`GeckoRuntime` 进程内单例，懒创建（每个进程只能创建一次）。
- `Ui.kt`：边到边适配、dp 换算、系统栏图标深浅色。
- `Icons.kt`：用 Canvas 画的线条图标（后退、前进、起始页、刷新、更多、搜索），不依赖字体和图片资源。

## 约束

- 界面全部用代码创建，只依赖 Android 框架控件，不引入 androidx / Material，减少版本冲突。
- 功耗：一切事件驱动，只由用户点击、GeckoView 回调触发。禁止定时器、`Handler.postDelayed` 循环、轮询、`AlarmManager`、周期性 `WorkManager`。后台不做任何工作。
- 删除环境必须先 `session.close()` 再调用 `clearDataForSessionContext`（官方文档要求），目前由 `BrowserActivity.onDestroy` 关闭会话。
- 改动范围最小，不顺手重构。
- 用到的 GeckoView API 都已对照官方 javadoc 核对过：`GeckoSessionSettings.Builder.contextId`、`StorageController.clearDataForSessionContext`、`GeckoSession.NavigationDelegate` 的 `onLocationChange(session, url, perms, hasUserGesture)` / `onCanGoBack` / `onCanGoForward` / `onNewSession`、`GeckoSession.ProgressDelegate` 的三个回调。

## 已知限制（第一版）

- 没有多标签；`target="_blank"` 和 `window.open` 会在当前页面打开，依赖 `window.opener` 的弹窗登录（部分第三方登录）可能不工作。
- 没有 PermissionDelegate / PromptDelegate：网站申请摄像头、麦克风、定位会被忽略；JS 的 alert/confirm 和文件选择框不会弹出。
- 没有下载处理。
- 不做指纹伪造和代理。
