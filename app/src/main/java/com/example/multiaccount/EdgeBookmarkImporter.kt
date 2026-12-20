package com.example.multiaccount

import android.text.Html
import java.util.ArrayDeque
import java.util.regex.Pattern

/** 读取 Edge 导出的 Netscape Bookmark HTML 文件。 */
object EdgeBookmarkImporter {
    data class Entry(val title: String, val url: String, val folderPath: String?)

    private val tokenPattern = Pattern.compile(
        "(?is)<H3\\b[^>]*>(.*?)</H3\\s*>|<A\\b([^>]*)>(.*?)</A\\s*>|</?DL\\b[^>]*>"
    )
    private val hrefPattern = Pattern.compile("(?is)\\bHREF\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")

    fun parse(html: String): List<Entry> {
        val result = ArrayList<Entry>()
        val folders = ArrayDeque<String?>()
        var pendingFolder: String? = null
        val matcher = tokenPattern.matcher(html)
        while (matcher.find()) {
            val token = matcher.group()
            when {
                token.startsWith("<H3", true) -> {
                    pendingFolder = cleanText(matcher.group(1))
                }
                token.startsWith("<A", true) -> {
                    val attrs = matcher.group(2) ?: ""
                    val href = hrefPattern.matcher(attrs)
                    if (href.find()) {
                        val url = (href.group(1) ?: href.group(2) ?: href.group(3) ?: "").trim()
                        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                            val title = cleanText(matcher.group(3)).ifBlank { url }
                            val path = folders.filterNotNull().filter { it.isNotBlank() }.joinToString(" / ")
                            result.add(Entry(title, url, path.ifBlank { null }))
                        }
                    }
                }
                token.startsWith("</DL", true) -> if (folders.isNotEmpty()) folders.removeLast()
                token.startsWith("<DL", true) -> {
                    folders.addLast(pendingFolder)
                    pendingFolder = null
                }
            }
        }
        return result
    }

    private fun cleanText(value: String): String =
        Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString().trim()
}
