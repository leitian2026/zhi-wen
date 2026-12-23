package com.example.multiaccount

import android.content.Context
import android.net.Uri
import java.util.Locale

/**
 * 摄像头 / 麦克风的站点决定。GeckoView 没有对应的 ContentPermission 存储接口，
 * 因此按账号 ID + 标准化网站 origin + 权限类型保存在独立的本地偏好文件中。
 * 该文件不在 LocalBackup 的偏好白名单内。
 */
object SiteMediaPermissionStore {
    enum class Kind(val key: String, val title: String) {
        CAMERA("camera", "摄像头"),
        MICROPHONE("microphone", "麦克风")
    }

    private const val FILE = "site_media_permissions"

    fun originOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return runCatching {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "http" && scheme != "https") return null
            val rawHost = uri.host?.lowercase(Locale.ROOT) ?: return null
            val host = if (rawHost.contains(":") && !rawHost.startsWith("[")) "[$rawHost]" else rawHost
            val port = uri.port
            val defaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
            "$scheme://$host" + if (port >= 0 && !defaultPort) ":$port" else ""
        }.getOrNull()
    }

    fun get(context: Context, accountId: String, origin: String, kind: Kind): Boolean? {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val key = key(accountId, origin, kind)
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    fun set(context: Context, accountId: String, origin: String, kind: Kind, allowed: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(key(accountId, origin, kind), allowed).apply()
    }

    fun remove(context: Context, accountId: String, origin: String, kind: Kind) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().remove(key(accountId, origin, kind)).apply()
    }

    fun forSite(context: Context, accountId: String, origin: String): Map<Kind, Boolean> {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return Kind.values().mapNotNull { kind ->
            val key = key(accountId, origin, kind)
            if (prefs.contains(key)) kind to prefs.getBoolean(key, false) else null
        }.toMap()
    }

    fun removeAccount(context: Context, accountId: String) {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val prefix = "$accountId|"
        val keys = prefs.all.keys.filter { it.startsWith(prefix) }
        if (keys.isEmpty()) return
        prefs.edit().apply { keys.forEach { remove(it) } }.apply()
    }

    private fun key(accountId: String, origin: String, kind: Kind): String =
        "$accountId|$origin|${kind.key}"
}
