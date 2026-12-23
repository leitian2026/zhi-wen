package com.example.multiaccount

import android.content.Context
import android.net.Uri
import java.util.Locale
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession

/**
 * 摄像头 / 麦克风 / 定位的站点选择。摄像头和麦克风在 GeckoView 里没有 ContentPermission 存储接口，
 * 因此按账号 ID + 标准化网站 origin + 权限类型保存在独立的本地偏好文件中。
 * 该文件不在 LocalBackup 的偏好白名单内。
 */
object SiteMediaPermissionStore {
    enum class Kind(val key: String, val title: String) {
        CAMERA("camera", "摄像头"),
        MICROPHONE("microphone", "麦克风"),
        /** 用户固定的定位选择；内核里另有一份决定，应用的选择优先。 */
        LOCATION("location", "位置信息")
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

/**
 * 内核会长期保存定位决定。“不记住”的决定在这里落盘，正常情况下离开页面就撤销；
 * 应用进程提前结束时，下次创建内核、打开任何网页之前补撤销。
 */
object TemporaryLocationStore {
    private const val FILE = "site_temp_location"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun put(context: Context, key: String, permission: GeckoSession.PermissionDelegate.ContentPermission) {
        val json = runCatching { permission.toJson().toString() }.getOrNull() ?: return
        // 只在用户点击授权弹窗时写一次；同步落盘，避免随后进程结束时丢失记录
        prefs(context).edit().putString(key, json).commit()
    }

    fun remove(context: Context, key: String) {
        prefs(context).edit().remove(key).apply()
    }

    /** 每个进程只在创建内核时调用一次；没有残留记录时只读一次空文件。 */
    fun revokeLeftovers(context: Context, runtime: GeckoRuntime) {
        val prefs = prefs(context)
        val all = prefs.all
        if (all.isEmpty()) return
        for (value in all.values) {
            val json = value as? String ?: continue
            val permission = runCatching {
                GeckoSession.PermissionDelegate.ContentPermission.fromJson(JSONObject(json))
            }.getOrNull() ?: continue
            runtime.storageController.setPermission(
                permission,
                GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
            )
        }
        prefs.edit().clear().apply()
    }
}
