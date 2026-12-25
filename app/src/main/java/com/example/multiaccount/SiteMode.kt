package com.example.multiaccount

import android.content.Context
import android.net.Uri

/**
 * 按网站记住“桌面版”：只存设为桌面版的网站，其余都是手机版；所有账号共用。
 * 网站 = 域名去掉开头的 www. / m. / mobile.（同一网站的手机域名和桌面域名算一个）。
 * 只在用户点菜单切换时写盘；读取在进程内缓存一份。只在主线程用。
 */
object SiteMode {
    private const val FILE = "site_mode"
    private const val KEY = "desktop"
    private var cache: HashSet<String>? = null

    /** 不是 http / https 网址时返回 null。 */
    fun siteOf(url: String?): String? {
        if (url == null || !(url.startsWith("http://", true) || url.startsWith("https://", true))) return null
        var host = Uri.parse(url).host?.lowercase()?.trimEnd('.') ?: return null
        for (prefix in arrayOf("www.", "m.", "mobile.")) {
            // 去掉后至少还要是“名字.后缀”
            if (host.startsWith(prefix) && host.indexOf('.', prefix.length) > 0) {
                host = host.substring(prefix.length)
                break
            }
        }
        return host
    }

    private fun sites(context: Context): HashSet<String> = cache ?: HashSet(
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getStringSet(KEY, null).orEmpty()
    ).also { cache = it }

    fun isDesktop(context: Context, site: String): Boolean = site in sites(context)

    fun setDesktop(context: Context, site: String, desktop: Boolean) {
        val set = sites(context)
        val changed = if (desktop) set.add(site) else set.remove(site)
        if (changed) {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit().putStringSet(KEY, HashSet(set)).apply()
        }
    }
}
