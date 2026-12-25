package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.util.Calendar

/**
 * 菜单里的“下载”页，排版照 Edge 的下载面板：
 * - 平板（屏幕宽度 >= 600dp）：贴右边的面板，宽度约一半，顶部从网页区域开始，左边露出网页并盖一层半透明遮罩，点遮罩关闭。
 * - 手机：全屏。
 * 内容：最上面一排图标（书签 / 历史 / 下载（当前，蓝色下划线）/ 关闭），“下载”标题，一行“使用 总空间 的 下载大小”，
 * 然后按“刚才 / 今天 / 昨天 / 更早”分组的列表。每行：文件图标、文件名、大小（下载中换成进度条和百分比）、⋮ 菜单。
 * 数据在 DownloadCenter；本页打开期间是它的监听者，进度变化时只刷新对应那一行（不整表重建）。
 * 页面关闭时取消监听，下载继续在后台线程里跑，只改内存里的数字。
 */
class DownloadsPage(
    private val activity: Activity,
    /** 平板面板的顶部对齐到这个视图（网页区域）的顶边。 */
    private val anchor: () -> View,
    private val onBookmarks: () -> Unit,
    private val onHistory: () -> Unit
) : DownloadCenter.Listener {

    private class Holder(
        val root: View,
        val name: TextView,
        val bar: ProgressBar,
        val account: TextView,
        val status: TextView,
        val more: ImageView
    ) {
        var item: DownloadItem? = null
    }

    val view: FrameLayout
    private val scrim: View
    private val panel: LinearLayout
    private val clear: TextView
    private val usage: TextView
    private val empty: TextView
    private val list: ListView
    private val adapter = Adapter()
    private val blueTint = ColorStateList.valueOf(BLUE)
    private val mutedTint = ColorStateList.valueOf(MUTED)
    /** 列表的展开形式：String = 分组标题，DownloadItem = 一条下载。 */
    private val rows = ArrayList<Any>()
    private var totalSpace = -1L

    val isShowing: Boolean get() = view.visibility == View.VISIBLE

    init {
        view = FrameLayout(activity).apply {
            visibility = View.GONE
            isClickable = true // 吞掉触摸，免得点穿到下面的网页
        }
        scrim = View(activity).apply {
            setBackgroundColor(Color.argb(110, 0, 0, 0))
            setOnClickListener { hide() }
        }
        view.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))

        panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            isClickable = true
        }
        view.addView(panel, FrameLayout.LayoutParams(MATCH, MATCH))

        // 顶上一排图标
        val tabs = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        tabs.addView(tabCell(Icon.Kind.STAR, false) { hide(); onBookmarks() }, LinearLayout.LayoutParams(0, MATCH, 1f))
        tabs.addView(tabCell(Icon.Kind.HISTORY, false) { hide(); onHistory() }, LinearLayout.LayoutParams(0, MATCH, 1f))
        tabs.addView(tabCell(Icon.Kind.DOWNLOAD, true) { }, LinearLayout.LayoutParams(0, MATCH, 1f))
        tabs.addView(tabCell(Icon.Kind.CLOSE, false) { hide() }, LinearLayout.LayoutParams(0, MATCH, 1f))
        panel.addView(tabs, LinearLayout.LayoutParams(MATCH, dp(52)))
        panel.addView(View(activity).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(MATCH, dp(1)))

        // 标题行：“下载” + 右边的“清空”
        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(8), 0)
        }
        titleRow.addView(
            TextView(activity).apply {
                text = "下载"
                textSize = 24f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(INK)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        clear = TextView(activity).apply {
            text = "清空"
            textSize = 15f
            setTextColor(BLUE)
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            background = rowRipple()
            setOnClickListener { confirmClear() }
        }
        titleRow.addView(clear, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)))
        panel.addView(titleRow, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))

        usage = TextView(activity).apply {
            textSize = 15f
            setTextColor(MUTED)
            setPadding(dp(20), dp(6), dp(20), dp(10))
        }
        panel.addView(usage, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))

        val frame = FrameLayout(activity)
        list = ListView(activity).apply {
            setBackgroundColor(Color.WHITE)
            adapter = this@DownloadsPage.adapter
            divider = null
            dividerHeight = 0
            setOnItemClickListener { _, _, position, _ ->
                (rows.getOrNull(position) as? DownloadItem)?.let {
                    // 下载中：单击暂停 / 继续；已完成：打开
                    if (it.state == DownloadItem.RUNNING) togglePause(it) else open(it)
                }
            }
        }
        empty = TextView(activity).apply {
            text = "还没有下载"
            textSize = 14f
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        frame.addView(list, FrameLayout.LayoutParams(MATCH, MATCH))
        frame.addView(empty, FrameLayout.LayoutParams(MATCH, MATCH))
        panel.addView(frame, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    /** 顶上一排图标里的一格；selected 的那格底下有蓝色下划线。 */
    private fun tabCell(kind: Icon.Kind, selected: Boolean, onClick: () -> Unit): View {
        val cell = FrameLayout(activity).apply {
            background = rowRipple()
            setOnClickListener { onClick() }
        }
        cell.addView(
            ImageView(activity).apply {
                setImageDrawable(Icon(kind, if (selected) BLUE else ICON, dp(26)))
                scaleType = ImageView.ScaleType.CENTER
            },
            FrameLayout.LayoutParams(MATCH, MATCH)
        )
        if (selected) {
            cell.addView(
                View(activity).apply { setBackgroundColor(BLUE) },
                FrameLayout.LayoutParams(MATCH, dp(3), Gravity.BOTTOM)
            )
        }
        return cell
    }

    // ───────────── 显示 / 隐藏 ─────────────

    fun show() {
        DownloadCenter.load(activity.applicationContext)
        DownloadCenter.listener = this
        if (totalSpace < 0) {
            totalSpace = try {
                StatFs(Environment.getExternalStorageDirectory().path).totalBytes
            } catch (e: Exception) {
                0L
            }
        }
        view.visibility = View.VISIBLE
        layoutPanel()
        rebuild()
    }

    fun hide() {
        if (DownloadCenter.listener === this) DownloadCenter.listener = null
        view.visibility = View.GONE
    }

    /** 旋转 / 折叠屏展开后重新决定是面板还是全屏（等界面先排完版）。 */
    fun relayout() {
        view.post { if (isShowing) layoutPanel() }
    }

    /** 平板：贴右的面板 + 遮罩；手机：全屏、不要遮罩。 */
    private fun layoutPanel() {
        val widthPx = activity.resources.displayMetrics.widthPixels
        val tablet = activity.resources.configuration.screenWidthDp >= TABLET_DP
        val lp = panel.layoutParams as FrameLayout.LayoutParams
        if (tablet) {
            scrim.visibility = View.VISIBLE
            lp.width = maxOf(dp(360), widthPx / 2).coerceAtMost(widthPx)
            lp.height = MATCH
            lp.gravity = Gravity.END or Gravity.TOP
            lp.topMargin = topInParent(anchor())
        } else {
            scrim.visibility = View.GONE
            lp.width = MATCH
            lp.height = MATCH
            lp.gravity = Gravity.TOP
            lp.topMargin = 0
        }
        panel.layoutParams = lp
    }

    /** v 的顶边相对本页的父布局（整个界面）的位置：沿着父视图一路把 top 加上去。 */
    private fun topInParent(v: View): Int {
        val stop = view.parent
        var y = 0
        var cur: View? = v
        while (cur != null && cur !== stop) {
            y += cur.top
            cur = cur.parent as? View
        }
        return y
    }

    // ───────────── DownloadCenter.Listener ─────────────

    override fun onItemChanged(item: DownloadItem) {
        if (!isShowing) return
        refreshRow(item)
        if (item.state != DownloadItem.RUNNING) refreshHeader()
    }

    /** 只刷新看得见的、对应这一条的那一行。 */
    private fun refreshRow(item: DownloadItem) {
        for (i in 0 until list.childCount) {
            val h = list.getChildAt(i).tag as? Holder ?: continue
            if (h.item === item) {
                bind(h, item)
                break
            }
        }
    }

    private fun togglePause(item: DownloadItem) {
        item.setPaused(!item.paused)
        refreshRow(item)
    }

    override fun onListChanged() {
        if (!isShowing) return
        rebuild()
    }

    // ───────────── 列表 ─────────────

    private fun rebuild() {
        rows.clear()
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val today = cal.timeInMillis
        val now = System.currentTimeMillis()
        var last: String? = null
        for (item in DownloadCenter.items) {
            val g = when {
                now - item.time < HOUR_MS -> "刚才"
                item.time >= today -> "今天"
                item.time >= today - DAY_MS -> "昨天"
                else -> "更早"
            }
            if (g != last) {
                rows.add(g)
                last = g
            }
            rows.add(item)
        }
        refreshHeader()
        adapter.notifyDataSetChanged()
    }

    private fun refreshHeader() {
        clear.visibility = if (DownloadCenter.hasFinished()) View.VISIBLE else View.GONE
        empty.visibility = if (DownloadCenter.items.isEmpty()) View.VISIBLE else View.GONE
        var used = 0L
        for (d in DownloadCenter.items) if (d.state == DownloadItem.DONE) used += d.total
        if (totalSpace > 0) {
            usage.visibility = View.VISIBLE
            usage.text = "使用${Formatter.formatFileSize(activity, totalSpace)}的${Formatter.formatFileSize(activity, used)}"
        } else {
            usage.visibility = View.GONE
        }
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun hasStableIds(): Boolean = true
        override fun getItemId(position: Int): Long = when (val row = rows[position]) {
            is DownloadItem -> row.id
            "刚才" -> Long.MIN_VALUE
            "今天" -> Long.MIN_VALUE + 1
            "昨天" -> Long.MIN_VALUE + 2
            else -> Long.MIN_VALUE + 3
        }
        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(position: Int): Int = if (rows[position] is String) 0 else 1
        override fun areAllItemsEnabled(): Boolean = false
        override fun isEnabled(position: Int): Boolean = rows[position] !is String
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val r = rows[position]
            if (r is String) {
                val tv = (convertView as? TextView) ?: TextView(activity).apply {
                    textSize = 15f
                    setTextColor(MUTED)
                    setPadding(dp(20), dp(16), dp(20), dp(6))
                }
                tv.text = r
                return tv
            }
            val h = (convertView?.tag as? Holder) ?: buildRow().also { it.root.tag = it }
            bind(h, r as DownloadItem)
            return h.root
        }
    }

    private fun buildRow(): Holder {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(4), dp(10))
        }
        // 圆形底的文件图标
        val iconBox = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(240, 241, 243))
            }
        }
        iconBox.addView(
            ImageView(activity).apply {
                setImageDrawable(Icon(Icon.Kind.FILE, INK, dp(26)))
                scaleType = ImageView.ScaleType.CENTER
            },
            FrameLayout.LayoutParams(MATCH, MATCH)
        )
        root.addView(iconBox, LinearLayout.LayoutParams(dp(52), dp(52)))

        val info = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val name = TextView(activity).apply {
            textSize = 17f
            setTextColor(INK)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(BLUE)
            progressBackgroundTintList = ColorStateList.valueOf(DIVIDER)
        }
        val account = TextView(activity).apply {
            textSize = 12f
            setTextColor(MUTED)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val status = TextView(activity).apply {
            textSize = 14f
            setTextColor(MUTED)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        info.addView(name)
        info.addView(account, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        info.addView(bar, LinearLayout.LayoutParams(MATCH, dp(4)).apply { topMargin = dp(5) })
        info.addView(status, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        root.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })

        val more = ImageView(activity).apply {
            setImageDrawable(Icon(Icon.Kind.MORE, ICON, dp(24)))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "更多"
            background = ripple()
        }
        root.addView(more, LinearLayout.LayoutParams(dp(48), dp(48)))
        return Holder(root, name, bar, account, status, more)
    }

    private fun bind(h: Holder, item: DownloadItem) {
        h.item = item
        if (h.name.text.toString() != item.name) h.name.text = item.name
        val accountName = item.envName?.takeIf { it.isNotBlank() } ?: "未知账号"
        val accountText = "账号：$accountName"
        if (h.account.text.toString() != accountText) h.account.text = accountText
        val size = { b: Long -> Formatter.formatFileSize(activity, b) }
        val text: String
        when (item.state) {
            DownloadItem.RUNNING -> {
                val p = item.percent
                h.bar.visibility = View.VISIBLE
                h.bar.progress = maxOf(p, 0)
                val base = if (p >= 0) "$p%  ·  ${size(item.done)} / ${size(item.total)}"
                else "已下载 ${size(item.done)}"
                text = if (item.paused) "已暂停  ·  $base" else base
                val tint = if (item.paused) mutedTint else blueTint
                if (h.bar.progressTintList !== tint) h.bar.progressTintList = tint
                h.status.setTextColor(MUTED)
            }
            DownloadItem.DONE -> {
                h.bar.visibility = View.GONE
                text = size(item.total)
                h.status.setTextColor(MUTED)
            }
            DownloadItem.CANCELED -> {
                h.bar.visibility = View.GONE
                text = "已取消"
                h.status.setTextColor(MUTED)
            }
            else -> {
                h.bar.visibility = View.GONE
                text = "下载失败"
                h.status.setTextColor(Color.rgb(200, 60, 60))
            }
        }
        if (h.status.text.toString() != text) h.status.text = text
        h.more.setOnClickListener { showMenu(it, item) }
    }

    /** ⋮ 菜单：下载中只有“取消下载”；已完成有打开、分享、删除；其他只有删除记录。 */
    private fun showMenu(anchorView: View, item: DownloadItem) {
        val popup = PopupMenu(activity, anchorView, Gravity.END)
        if (item.state == DownloadItem.RUNNING) {
            popup.menu.add(0, M_PAUSE, 0, if (item.paused) "继续" else "暂停")
            popup.menu.add(0, M_CANCEL, 1, "取消下载")
        } else {
            if (item.state == DownloadItem.DONE) {
                popup.menu.add(0, M_OPEN, 0, "打开")
                if (item.uri != null) {
                    popup.menu.add(0, M_SHARE, 1, "分享")
                    popup.menu.add(0, M_RENAME, 2, "重命名")
                }
            }
            // 有文件地址的已完成下载：删除 = 记录和文件一起删；其他（失败 / 已取消 / Android 10 以下没有地址）只能删记录
            popup.menu.add(0, M_REMOVE, 3, if (hasFile(item)) "删除" else "删除记录")
        }
        popup.setOnMenuItemClickListener { m ->
            val app = activity.applicationContext
            when (m.itemId) {
                M_PAUSE -> togglePause(item)
                M_CANCEL -> item.cancel() // 下载线程读下一块数据时发现（暂停中的会被唤醒），中断并删掉半截文件
                M_RENAME -> rename(item)
                M_OPEN -> open(item)
                M_SHARE -> share(item)
                M_REMOVE -> DownloadCenter.remove(app, item, hasFile(item))
            }
            true
        }
        popup.show()
    }

    private fun open(item: DownloadItem) {
        if (item.state != DownloadItem.DONE) return
        val uri = item.uri
        if (uri == null) {
            Toast.makeText(activity, "文件在应用的下载目录里，系统版本太老，不能直接打开", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse(uri), item.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(activity, "没有能打开这个文件的应用", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(activity, "打不开，文件可能已被删除", Toast.LENGTH_SHORT).show()
        }
    }

    private fun hasFile(item: DownloadItem) = item.state == DownloadItem.DONE && (item.uri != null || item.path != null)

    /** 给已下载的文件改名：先查有没有同名文件，再改系统里的文件名，成功后同步记录。 */
    private fun rename(item: DownloadItem) {
        val uri = item.uri ?: return
        DownloadDialogs.askRename(activity, item.name) { raw ->
            val app = activity.applicationContext
            val newName = Downloads.cleanName(raw, item.name)
            if (newName == item.name) return@askRename
            if (Downloads.exists(app, newName)) {
                Toast.makeText(activity, "已有同名文件", Toast.LENGTH_SHORT).show()
            } else if (Downloads.rename(app, uri, newName)) {
                DownloadCenter.rename(app, item, newName)
            } else {
                Toast.makeText(activity, "重命名失败，文件可能已被删除", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun share(item: DownloadItem) {
        val uri = item.uri ?: return
        try {
            val send = Intent(Intent.ACTION_SEND)
                .setType(item.mime)
                .putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivity(Intent.createChooser(send, null))
        } catch (e: Exception) {
            Toast.makeText(activity, "分享失败，文件可能已被删除", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(activity)
            .setTitle("清空下载记录")
            .setMessage("清空已结束的下载记录？“下载”文件夹里的文件不会被删除。")
            .setPositiveButton("清空") { _, _ -> DownloadCenter.clearFinished(activity.applicationContext) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun dp(v: Int) = Ui.dp(activity, v)

    /** 图标按钮的点按反馈：圆形、直径等于图标大小（24dp），不超出图标。 */
    private fun ripple() =
        RippleDrawable(ColorStateList.valueOf(Color.argb(48, 0, 0, 0)), null, CircleMask(dp(24)))

    private fun rowRipple() =
        RippleDrawable(ColorStateList.valueOf(Color.argb(30, 0, 0, 0)), null, ColorDrawable(Color.WHITE))

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        /** 和 BrowserActivity.TABLET_DP 一致。 */
        const val TABLET_DP = 600
        const val HOUR_MS = 60L * 60 * 1000
        const val DAY_MS = 24L * HOUR_MS
        const val M_CANCEL = 1
        const val M_OPEN = 2
        const val M_SHARE = 3
        const val M_REMOVE = 4
        const val M_PAUSE = 6
        const val M_RENAME = 7
        val BLUE = Color.rgb(35, 105, 190)
        val INK = Color.rgb(35, 45, 58)
        val MUTED = Color.rgb(125, 135, 148)
        val ICON = Color.rgb(55, 65, 80)
        val DIVIDER = Color.rgb(228, 232, 237)
    }
}
