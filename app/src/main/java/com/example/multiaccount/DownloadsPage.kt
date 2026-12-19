package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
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

/**
 * 菜单里的“下载”页：全屏列表，每条显示文件名、进度条、百分比和大小；
 * 下载完成的点一下打开，右边按钮：下载中 = 取消，已结束 = 删除记录（可同时删文件）。
 * 数据在 DownloadCenter；本页打开期间是它的监听者，进度变化时只刷新对应那一行（不整表重建）。
 * 页面关闭时取消监听，下载继续在后台线程里跑，只改内存里的数字。
 */
class DownloadsPage(private val activity: Activity) : DownloadCenter.Listener {

    private class Holder(
        val root: View,
        val name: TextView,
        val bar: ProgressBar,
        val status: TextView,
        val action: ImageView
    ) {
        var item: DownloadItem? = null
    }

    val view: View
    private val title: TextView
    private val clear: TextView
    private val empty: TextView
    private val list: ListView
    private val adapter = Adapter()

    val isShowing: Boolean get() = view.visibility == View.VISIBLE

    init {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
            visibility = View.GONE
            isClickable = true // 吞掉触摸，免得点穿到下面的网页
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(
            ImageView(activity).apply {
                setImageDrawable(Icon(Icon.Kind.BACK, ICON, dp(24)))
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = "返回"
                background = ripple()
                setOnClickListener { hide() }
            },
            LinearLayout.LayoutParams(dp(48), dp(48))
        )
        title = TextView(activity).apply {
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            setPadding(dp(8), 0, 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        clear = TextView(activity).apply {
            text = "清空"
            textSize = 15f
            setTextColor(BLUE)
            gravity = Gravity.CENTER
            setPadding(dp(16), 0, dp(16), 0)
            background = rowRipple()
            setOnClickListener { confirmClear() }
        }
        header.addView(clear, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
        box.addView(header, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(View(activity).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(MATCH, dp(1)))

        val frame = FrameLayout(activity)
        list = ListView(activity).apply {
            setBackgroundColor(Color.WHITE)
            adapter = this@DownloadsPage.adapter
            divider = ColorDrawable(DIVIDER)
            dividerHeight = dp(1)
            setOnItemClickListener { _, _, position, _ ->
                DownloadCenter.items.getOrNull(position)?.let { open(it) }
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
        box.addView(frame, LinearLayout.LayoutParams(MATCH, 0, 1f))
        view = box
    }

    fun show() {
        DownloadCenter.load(activity.applicationContext)
        DownloadCenter.listener = this
        refreshHeader()
        adapter.notifyDataSetChanged()
        view.visibility = View.VISIBLE
    }

    fun hide() {
        if (DownloadCenter.listener === this) DownloadCenter.listener = null
        view.visibility = View.GONE
    }

    // ───────────── DownloadCenter.Listener ─────────────

    override fun onItemChanged(item: DownloadItem) {
        if (!isShowing) return
        // 只刷新看得见的、对应这一条的那一行
        for (i in 0 until list.childCount) {
            val h = list.getChildAt(i).tag as? Holder ?: continue
            if (h.item === item) {
                bind(h, item)
                break
            }
        }
        if (item.state != DownloadItem.RUNNING) refreshHeader()
    }

    override fun onListChanged() {
        if (!isShowing) return
        refreshHeader()
        adapter.notifyDataSetChanged()
    }

    // ───────────── 界面 ─────────────

    private fun refreshHeader() {
        val n = DownloadCenter.items.size
        title.text = if (n > 0) "下载 · $n" else "下载"
        clear.visibility = if (DownloadCenter.hasFinished()) View.VISIBLE else View.GONE
        empty.visibility = if (n == 0) View.VISIBLE else View.GONE
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = DownloadCenter.items.size
        override fun getItem(position: Int): Any = DownloadCenter.items[position]
        override fun getItemId(position: Int): Long = DownloadCenter.items[position].id
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val h = (convertView?.tag as? Holder) ?: buildRow().also { it.root.tag = it }
            bind(h, DownloadCenter.items[position])
            return h.root
        }
    }

    private fun buildRow(): Holder {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(4), dp(10))
        }
        val info = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val name = TextView(activity).apply {
            textSize = 15f
            setTextColor(INK)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(BLUE)
            progressBackgroundTintList = ColorStateList.valueOf(DIVIDER)
        }
        val status = TextView(activity).apply {
            textSize = 12f
            setTextColor(MUTED)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        info.addView(name)
        info.addView(bar, LinearLayout.LayoutParams(MATCH, dp(4)).apply { topMargin = dp(6) })
        info.addView(status, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        root.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val action = ImageView(activity).apply {
            setImageDrawable(Icon(Icon.Kind.CLOSE, ICON, dp(24)))
            scaleType = ImageView.ScaleType.CENTER
            background = ripple()
        }
        root.addView(action, LinearLayout.LayoutParams(dp(44), dp(44)))
        return Holder(root, name, bar, status, action)
    }

    private fun bind(h: Holder, item: DownloadItem) {
        h.item = item
        if (h.name.text.toString() != item.name) h.name.text = item.name
        val size = { b: Long -> Formatter.formatFileSize(activity, b) }
        val text: String
        when (item.state) {
            DownloadItem.RUNNING -> {
                val p = item.percent
                h.bar.visibility = View.VISIBLE
                h.bar.progress = maxOf(p, 0)
                text = if (p >= 0) "$p%  ·  ${size(item.done)} / ${size(item.total)}"
                else "已下载 ${size(item.done)}"
                h.status.setTextColor(MUTED)
                h.action.contentDescription = "取消下载"
            }
            DownloadItem.DONE -> {
                h.bar.visibility = View.GONE
                text = "已完成  ·  ${size(item.total)}"
                h.status.setTextColor(MUTED)
                h.action.contentDescription = "管理"
            }
            DownloadItem.CANCELED -> {
                h.bar.visibility = View.GONE
                text = "已取消"
                h.status.setTextColor(MUTED)
                h.action.contentDescription = "管理"
            }
            else -> {
                h.bar.visibility = View.GONE
                text = "下载失败"
                h.status.setTextColor(Color.rgb(200, 60, 60))
                h.action.contentDescription = "管理"
            }
        }
        if (h.status.text.toString() != text) h.status.text = text
        h.action.setOnClickListener { onAction(it, item) }
    }

    private fun onAction(anchor: View, item: DownloadItem) {
        if (item.state == DownloadItem.RUNNING) {
            item.cancelled = true // 下载线程读下一块数据时发现，中断并删掉半截文件
            return
        }
        val popup = PopupMenu(activity, anchor, Gravity.END)
        popup.menu.add(0, 1, 0, "删除记录")
        if (item.state == DownloadItem.DONE && item.uri != null) popup.menu.add(0, 2, 1, "删除记录和文件")
        popup.setOnMenuItemClickListener { m ->
            DownloadCenter.remove(activity.applicationContext, item, m.itemId == 2)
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

    private fun confirmClear() {
        AlertDialog.Builder(activity)
            .setTitle("清空下载记录")
            .setMessage("清空已结束的下载记录？“下载”文件夹里的文件不会被删除。")
            .setPositiveButton("清空") { _, _ -> DownloadCenter.clearFinished(activity.applicationContext) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun dp(v: Int) = Ui.dp(activity, v)

    private fun ripple() =
        RippleDrawable(ColorStateList.valueOf(Color.argb(48, 0, 0, 0)), null, null).apply { radius = dp(20) }

    private fun rowRipple() =
        RippleDrawable(ColorStateList.valueOf(Color.argb(30, 0, 0, 0)), null, ColorDrawable(Color.WHITE))

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        val BLUE = Color.rgb(35, 105, 190)
        val INK = Color.rgb(35, 45, 58)
        val MUTED = Color.rgb(125, 135, 148)
        val ICON = Color.rgb(55, 65, 80)
        val DIVIDER = Color.rgb(228, 232, 237)
    }
}
