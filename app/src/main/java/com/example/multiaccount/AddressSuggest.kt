package com.example.multiaccount

/**
 * 地址栏联想的匹配和排序。纯计算，只由用户在地址栏打字 / 聚焦触发，没有后台工作。
 * [Item] 在建候选列表时解析一次，之后每次按键只做字符串比较。
 */
object AddressSuggest {

    const val SHORTCUT = 0
    const val BOOKMARK = 1
    const val HISTORY = 2

    private const val PATH_CHARS = "/?=&#%"

    /** 汉字转拼音，由界面层接上系统实现。 */
    var romanize: (Char) -> String? = { null }

    /** 标题的拼音：全拼、首字母，以及全拼里可以开始匹配的位置。 */
    class Spelled(val full: String, val initials: String, val starts: IntArray)

    class Item(val url: String, val title: String, val source: Int, val visits: Int, val time: Long) {
        /** 去掉协议头、用户名和 www. 的网址；匹配只看它，不看协议头。 */
        val bare: String = stripUrl(url)
        private val hostEnd = bare.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) bare.length else it }
        val host: String = bare.substring(0, hostEnd).lowercase()
        /** 去重用：http / https、www、末尾斜杠视为同一个网页。 */
        val key: String = host + bare.substring(hostEnd).trimEnd('/')
        val isWeb: Boolean get() = url.startsWith("http://", true) || url.startsWith("https://", true)

        /** 第一次用拼音匹配到这一项时才算；标题里没有汉字时为 null。 */
        val spelled: Spelled? by lazy(LazyThreadSafetyMode.NONE) { spell(title) }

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

    private fun spell(title: String): Spelled? {
        val full = StringBuilder()
        val initials = StringBuilder()
        val starts = ArrayList<Int>()
        var han = false
        var inWord = false
        for (c in title) {
            val py = romanize(c)
            if (py != null) {
                han = true
                inWord = false
                starts.add(full.length)
                full.append(py)
                initials.append(py[0])
            } else if (c.isLetterOrDigit()) {
                if (!inWord) starts.add(full.length)
                inWord = true
                full.append(c.lowercaseChar())
                initials.append(c.lowercaseChar())
            } else inWord = false
        }
        return if (han) Spelled(full.toString(), initials.toString(), starts.toIntArray()) else null
    }

    /** 至少两个英文字母才按拼音匹配，单个字母命中太多。 */
    private fun pinyinAllowed(word: String) = word.length >= 2 && word.all { it in 'a'..'z' }

    private fun pinyinMatch(item: Item, word: String): Boolean {
        if (!pinyinAllowed(word)) return false
        val s = item.spelled ?: return false
        return word in s.initials || s.starts.any { s.full.startsWith(word, it) }
    }

    /** 空格分开的多个词要同时匹配。 */
    fun words(needle: String): List<String> = needle.split(' ', '\u3000').filter { it.isNotEmpty() }

    /** 这次的词能不能只在上次的结果里继续筛（只会更严格时才行）。 */
    fun canNarrow(previous: List<String>, now: List<String>): Boolean =
        previous.isNotEmpty() && now.size >= previous.size && previous.indices.all {
            now[it].startsWith(previous[it]) &&
                pathAllowed(now[it]) == pathAllowed(previous[it]) &&
                pinyinAllowed(now[it]) == pinyinAllowed(previous[it])
        }

    private fun wordTier(item: Item, needle: String): Int {
        val path = pathAllowed(needle)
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
        if (item.title.contains(needle, true) || pinyinMatch(item, needle)) return 3
        if (path && item.bare.contains(needle, true)) return 4
        return -1
    }

    /** 越小越相关；-1 = 不匹配。多个词时取最差的那个。 */
    fun tier(item: Item, words: List<String>): Int {
        var worst = -1
        for (word in words) {
            val t = wordTier(item, word)
            if (t < 0) return -1
            if (t > worst) worst = t
        }
        return worst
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

    private val byVisit = Comparator<Item> { a, b ->
        var c = b.visits.compareTo(a.visits)
        if (c == 0) c = b.time.compareTo(a.time)
        if (c == 0) c = a.source.compareTo(b.source)
        c
    }

    /** 每个域名的代表页：访问次数最多，次数一样取最近打开；都没访问过时取快捷方式 / 书签。 */
    fun representatives(all: List<Item>): Map<String, Item> {
        val map = HashMap<String, Item>(all.size * 2)
        for (item in all) {
            val old = map[item.host]
            if (old == null || byVisit.compare(item, old) < 0) map[item.host] = item
        }
        return map
    }

    /** 用户固定过页面的网站，代表页换成固定的那一页；排序仍按这个网站原来的访问次数。 */
    fun applyPins(
        representatives: Map<String, Item>, all: List<Item>, pins: Map<String, SuggestPins.Pin>
    ): Map<String, Item> {
        if (pins.isEmpty()) return representatives
        val out = HashMap(representatives)
        for ((host, pin) in pins) {
            val best = representatives[host] ?: continue
            val key = Item(pin.url, "", HISTORY, 0, 0L).key
            val page = all.firstOrNull { it.key == key }
            out[host] = Item(
                page?.url ?: pin.url, page?.title?.ifBlank { pin.title } ?: pin.title,
                page?.source ?: best.source, best.visits, best.time
            )
        }
        return out
    }

    /** 空输入（起始页）：最常访问的网站，每个域名一条。 */
    fun frequent(representatives: Map<String, Item>, limit: Int): List<Item> =
        representatives.values.filter { it.visits > 0 }.sortedWith(byVisit).take(limit)

    /**
     * 按相关度排序。平时每个域名只出一行，显示它的代表页；
     * 输入里带 / 或有多个词时是在找具体页面，列出匹配上的各个网页。
     */
    fun rank(matched: List<Item>, representatives: Map<String, Item>, words: List<String>, limit: Int): List<Item> {
        val sorted = matched.map { it to tier(it, words) }
            .sortedWith { a, b ->
                val c = a.second.compareTo(b.second)
                if (c != 0) c else byUse.compare(a.first, b.first)
            }
        // 带 / 或多个词是在找具体页面
        if (words.size > 1 || words.any { '/' in it }) return sorted.take(limit).map { it.first }
        val hosts = HashSet<String>()
        val out = ArrayList<Item>(limit)
        for ((item, _) in sorted) {
            if (!hosts.add(item.host)) continue
            out.add(representatives[item.host] ?: item)
            if (out.size == limit) break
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
