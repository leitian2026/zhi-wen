package com.example.multiaccount

/**
 * 地址栏联想的匹配和排序。纯计算，只由用户在地址栏打字 / 聚焦触发，没有后台工作。
 * [Item] 在建候选列表时解析一次，之后每次按键只做字符串比较。
 */
object AddressSuggest {

    const val SHORTCUT = 0
    const val BOOKMARK = 1
    const val HISTORY = 2

    private const val PER_HOST = 2
    private const val PATH_CHARS = "/?=&#%"

    class Item(val url: String, val title: String, val source: Int, val visits: Int, val time: Long) {
        /** 去掉协议头、用户名和 www. 的网址；匹配只看它，不看协议头。 */
        val bare: String = stripUrl(url)
        private val hostEnd = bare.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) bare.length else it }
        val host: String = bare.substring(0, hostEnd).lowercase()
        /** 去重用：http / https、www、末尾斜杠视为同一个网页。 */
        val key: String = host + bare.substring(hostEnd).trimEnd('/')
        val isHome: Boolean get() = key == host
        val isWeb: Boolean get() = url.startsWith("http://", true) || url.startsWith("https://", true)

        /** 网站首页网址，沿用这条记录的协议和域名写法。 */
        fun homeUrl(): String {
            val from = url.indexOf("://") + 3
            var end = url.length
            for (c in "/?#") url.indexOf(c, from).let { if (it in 0 until end) end = it }
            return url.substring(0, end)
        }
    }

    private fun stripUrl(url: String): String {
        var s = url
        if (s.startsWith("https://", true)) s = s.substring(8)
        else if (s.startsWith("http://", true)) s = s.substring(7)
        else return s
        val end = s.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) s.length else it }
        val at = s.lastIndexOf('@', end - 1)
        if (at >= 0) s = s.substring(at + 1)
        if (s.startsWith("www.", true)) s = s.substring(4)
        return s
    }

    /** 输入内容 → 用来匹配的字符串。 */
    fun needle(query: String): String {
        var s = query.lowercase()
        if (s.startsWith("https://")) s = s.substring(8)
        else if (s.startsWith("http://")) s = s.substring(7)
        if (s.startsWith("www.")) s = s.substring(4)
        return s
    }

    /** 输入很短时不匹配路径和参数（里面数字和符号太多），除非输入里带网址符号。 */
    fun pathAllowed(needle: String): Boolean = needle.length >= 3 || needle.any { it in PATH_CHARS }

    /** 越小越相关；-1 = 不匹配。 */
    fun tier(item: Item, needle: String, path: Boolean): Int {
        if (item.host.startsWith(needle)) return 0
        if (path && item.bare.startsWith(needle, true)) return 0
        var i = item.host.indexOf(needle)
        if (i >= 0) {
            while (i >= 0) {
                if (i > 0 && (item.host[i - 1] == '.' || item.host[i - 1] == '-')) return 1
                i = item.host.indexOf(needle, i + 1)
            }
            return 2
        }
        if (item.title.contains(needle, true)) return 3
        if (path && item.bare.contains(needle, true)) return 4
        return -1
    }

    /** 同一网页只留一条：标题和来源取优先级高的（快捷方式 > 书签 > 历史），网址优先 https。 */
    fun merge(items: List<Item>): List<Item> {
        val map = LinkedHashMap<String, Item>(items.size * 2)
        for (b in items) {
            val a = map[b.key]
            if (a == null) {
                map[b.key] = b
                continue
            }
            val main = if (b.source < a.source) b else a
            val other = if (main === a) b else a
            val url = if (!main.url.startsWith("https://", true) && other.url.startsWith("https://", true)) other.url else main.url
            map[b.key] = Item(url, main.title.ifBlank { other.title }, main.source, maxOf(a.visits, b.visits), maxOf(a.time, b.time))
        }
        return map.values.toList()
    }

    private val byUse = Comparator<Item> { a, b ->
        var c = a.source.compareTo(b.source)
        if (c == 0) c = b.visits.compareTo(a.visits)
        if (c == 0) c = b.time.compareTo(a.time)
        c
    }

    /** 空输入（起始页）：最常访问的历史。 */
    fun frequent(all: List<Item>, limit: Int): List<Item> {
        val sorted = all.filter { it.visits > 0 }.sortedWith { a, b ->
            val c = b.visits.compareTo(a.visits)
            if (c != 0) c else b.time.compareTo(a.time)
        }
        val used = HashMap<String, Int>()
        val out = ArrayList<Item>(limit)
        for (item in sorted) {
            val n = used[item.host] ?: 0
            if (n >= PER_HOST) continue
            used[item.host] = n + 1
            out.add(item)
            if (out.size == limit) break
        }
        return out
    }

    /**
     * 按相关度排序，每个域名最多 2 条；按域名匹配上时第一条给网站首页。
     * [matched] 是已经匹配上的项，[all] 用来找现成的首页记录。
     */
    fun rank(matched: List<Item>, all: List<Item>, needle: String, limit: Int): List<Item> {
        val path = pathAllowed(needle)
        val sorted = matched.map { it to tier(it, needle, path) }
            .sortedWith { a, b ->
                val c = a.second.compareTo(b.second)
                if (c != 0) c else byUse.compare(a.first, b.first)
            }
        val used = HashMap<String, Int>()
        val shown = HashSet<String>()
        val out = ArrayList<Item>(limit)
        fun add(item: Item) {
            if (out.size >= limit) return
            val n = used[item.host] ?: 0
            if (n >= PER_HOST || !shown.add(item.key)) return
            used[item.host] = n + 1
            out.add(item)
        }
        for ((item, tier) in sorted) {
            if (out.size >= limit) break
            if (tier <= 2 && item.isWeb && !item.isHome && item.host !in used && '/' !in needle) {
                add(all.firstOrNull { it.key == item.host }
                    ?: Item(item.homeUrl(), item.host, item.source, 0, 0L))
            }
            add(item)
        }
        return out
    }

    /** 输入看起来是网址时返回要打开的地址，否则返回 null（拿去搜索）。 */
    fun asUrl(input: String): String? {
        if (input.contains("://") || input.startsWith("about:")) return input
        if (input.any { it.isWhitespace() }) return null
        var s = input
        if ('。' in s) {
            // 中文句号当点号：只在换完后域名全是英文数字时才算网址，免得把中文句子当网址
            val t = s.replace('。', '.')
            if (authority(t).all { it.code < 128 }) s = t
        }
        val auth = authority(s)
        if ('@' in auth) return null
        if (auth.startsWith("[") && ']' in auth) return "https://$s"
        var host = auth
        val colon = auth.lastIndexOf(':')
        if (colon >= 0) {
            val port = auth.substring(colon + 1)
            if (port.isEmpty() || port.length > 5 || !port.all { it in '0'..'9' }) return null
            host = auth.substring(0, colon)
        }
        if (host.equals("localhost", true)) return "http://$s"
        val labels = host.removeSuffix(".").split('.')
        if (labels.size < 2) return null
        if (labels.any { label -> label.isEmpty() || !label.all { it.isLetterOrDigit() || it == '-' || it == '_' } }) return null
        if (labels.all { label -> label.all { it in '0'..'9' } }) {
            return if (labels.size == 4 && labels.all { (it.toIntOrNull() ?: 256) <= 255 }) "https://$s" else null
        }
        val last = labels.last()
        val ok = last.startsWith("xn--", true) ||
            (last.length >= 2 && last.all { it in 'a'..'z' || it in 'A'..'Z' }) ||
            last.all { it.code >= 128 && it.isLetter() }
        return if (ok) "https://$s" else null
    }

    private fun authority(s: String): String {
        val end = s.indexOfAny(charArrayOf('/', '?', '#'))
        return if (end < 0) s else s.substring(0, end)
    }
}
