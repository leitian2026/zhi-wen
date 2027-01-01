package com.example.multiaccount

import android.icu.text.Transliterator
import android.os.Build

/**
 * 单个汉字转拼音（不带声调），给地址栏联想用。用系统自带的 ICU，Android 10 起可用，更老的系统返回 null。
 * 只在主线程由打字触发；同一个字只转一次（结果固定，不会过期）。
 */
object Pinyin {
    private val cache = HashMap<Char, String>()
    private var transliterator: Transliterator? = null

    fun of(c: Char): String? {
        if (c !in '\u4e00'..'\u9fff') return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        cache[c]?.let { return it.ifEmpty { null } }
        val t = transliterator
            ?: Transliterator.getInstance("Han-Latin; Latin-ASCII").also { transliterator = it }
        val s = t.transliterate(c.toString()).filter { it in 'a'..'z' || it in 'A'..'Z' }.lowercase()
        cache[c] = s
        return s.ifEmpty { null }
    }
}
