package com.example.multiaccount

import android.content.Context

/**
 * 地址栏联想里“固定为这个网站显示的页面”。按账号分开，只在本机保存（不进备份、不同步）。
 * 键是“账号 id|域名”，值是“网址\n标题”。只在用户固定 / 取消固定 / 删账号时写。
 */
class SuggestPins(context: Context) {

    class Pin(val url: String, val title: String)

    private val prefs = context.applicationContext.getSharedPreferences("suggest_pins", Context.MODE_PRIVATE)

    fun forEnv(envId: String): Map<String, Pin> {
        val prefix = "$envId|"
        val out = HashMap<String, Pin>()
        for ((key, value) in prefs.all) {
            if (!key.startsWith(prefix) || value !is String) continue
            val cut = value.indexOf('\n')
            if (cut > 0) out[key.substring(prefix.length)] = Pin(value.substring(0, cut), value.substring(cut + 1))
        }
        return out
    }

    fun set(envId: String, host: String, url: String, title: String) {
        prefs.edit().putString("$envId|$host", "$url\n$title").apply()
    }

    fun remove(envId: String, host: String) {
        prefs.edit().remove("$envId|$host").apply()
    }

    fun removeEnv(envId: String) {
        val keys = prefs.all.keys.filter { it.startsWith("$envId|") }
        if (keys.isEmpty()) return
        val editor = prefs.edit()
        for (key in keys) editor.remove(key)
        editor.apply()
    }
}
