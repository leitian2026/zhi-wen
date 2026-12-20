package com.example.multiaccount

import android.content.Context

/** 用户主动选择的浏览器偏好；仅在读取/保存设置时访问本地 SharedPreferences。 */
object BrowserPrefs {
    private const val FILE = "browser_settings"
    private const val KEY_SEARCH = "search_engine"
    private const val KEY_HOME = "open_home"
    private const val KEY_NOTIFY_ASKED = "notify_asked"
    private const val KEY_ASK_DOWNLOAD = "ask_download"

    fun searchEngine(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_SEARCH, "bing") ?: "bing"

    fun setSearchEngine(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_SEARCH, value).apply()
    }

    fun openHome(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_HOME, false)

    fun setOpenHome(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_HOME, value).apply()
    }

    /** 通知权限只在第一次下载时问一次，用户拒绝后不再反复弹。 */
    fun notifyAsked(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_NOTIFY_ASKED, false)

    fun setNotifyAsked(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_NOTIFY_ASKED, true).apply()
    }

    /** 下载前是否弹出确认窗口（默认弹；弹窗里勾“不再显示”后变成 false，设置里可以改回来）。 */
    fun askDownload(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_ASK_DOWNLOAD, true)

    fun setAskDownload(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ASK_DOWNLOAD, value).apply()
    }

    fun searchUrl(context: Context, query: String): String {
        val encoded = android.net.Uri.encode(query)
        return when (searchEngine(context)) {
            "google" -> "https://www.google.com/search?q=$encoded"
            "duckduckgo" -> "https://duckduckgo.com/?q=$encoded"
            else -> "https://www.bing.com/search?q=$encoded"
        }
    }

    fun homeUrl(context: Context): String =
        when (searchEngine(context)) {
            "google" -> "https://www.google.com"
            "duckduckgo" -> "https://duckduckgo.com"
            else -> "https://www.bing.com"
        }
}
