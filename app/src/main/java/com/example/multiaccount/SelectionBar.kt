package com.example.multiaccount

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.SelectionActionDelegate

/**
 * 网页里长按文字 / 选中文字后的选项条：复制、剪切、粘贴、全选、搜索、分享。
 * 自己画在页面上方（host 是 pageFrame 里的一层普通视图），不依赖系统的浮动工具栏（ActionMode）。
 * 只由 GeckoView 的回调触发：onShowActionRequest 时按可用动作显示并定位，onHideAction 时隐藏；
 * 没有定时器。6 个按钮预先建好，只改显示 / 隐藏。
 *
 * 点按钮 = 对当前 Selection 执行对应动作；搜索 / 分享是应用自己做的（用选中的文字）。
 */
class SelectionBar(
    private val activity: Activity,
    private val host: FrameLayout,
    /** 回调来自当前显示的会话才响应（后台标签的选择事件忽略）。 */
    private val isShown: (GeckoSession) -> Boolean,
    /** 没有选区位置时的备用定位：最近一次手指按下的屏幕坐标。 */
    private val touchX: () -> Float,
    private val touchY: () -> Float,
    private val onSearch: (String) -> Unit,
    private val onShare: (String) -> Unit,
    private val onCopied: () -> Unit
) : SelectionActionDelegate {

    private val bar = LinearLayout(activity)
    private val copyB: TextView
    private val cutB: TextView
    private val pasteB: TextView
    private val allB: TextView
    private val searchB: TextView
    private val shareB: TextView
    private var selection: SelectionActionDelegate.Selection? = null

    init {
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.visibility = View.GONE
        bar.elevation = dp(8).toFloat()
        bar.background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.rgb(228, 232, 237))
        }
        bar.setPadding(dp(4), 0, dp(4), 0)
        copyB = button("复制") { perform(SelectionActionDelegate.ACTION_COPY, copied = true) }
        cutB = button("剪切") { perform(SelectionActionDelegate.ACTION_CUT, copied = false) }
        pasteB = button("粘贴") { perform(SelectionActionDelegate.ACTION_PASTE, copied = false) }
        allB = button("全选") { perform(SelectionActionDelegate.ACTION_SELECT_ALL, copied = false) }
        searchB = button("搜索") { withText { t -> hide(); onSearch(t) } }
        shareB = button("分享") { withText { t -> hide(); onShare(t) } }
        host.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40), Gravity.TOP or Gravity.START))
    }

    private fun dp(v: Int) = Ui.dp(activity, v)

    private fun button(label: String, onClick: () -> Unit): TextView {
        val t = TextView(activity).apply {
            text = label
            textSize = 14f
            setTextColor(Color.rgb(35, 45, 58))
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            visibility = View.GONE
            background = RippleDrawable(
                ColorStateList.valueOf(Color.argb(30, 0, 0, 0)), null,
                GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(8).toFloat() }
            )
            setOnClickListener { onClick() }
        }
        bar.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return t
    }

    /** 用当前选中的文字做事；没有文字就什么也不做。 */
    private fun withText(block: (String) -> Unit) {
        val t = selection?.text?.trim()
        if (!t.isNullOrEmpty()) block(t)
    }

    private fun perform(action: String, copied: Boolean) {
        val sel = selection ?: return
        try {
            if (sel.isActionAvailable(action)) sel.execute(action)
            if (copied) {
                // 和系统行为一致：复制后取消选中
                when {
                    sel.isActionAvailable(SelectionActionDelegate.ACTION_COLLAPSE_TO_END) ->
                        sel.execute(SelectionActionDelegate.ACTION_COLLAPSE_TO_END)
                    sel.isActionAvailable(SelectionActionDelegate.ACTION_UNSELECT) ->
                        sel.execute(SelectionActionDelegate.ACTION_UNSELECT)
                    sel.isActionAvailable(SelectionActionDelegate.ACTION_HIDE) ->
                        sel.execute(SelectionActionDelegate.ACTION_HIDE)
                }
                onCopied()
            }
        } catch (e: Exception) {
            // 选区已经过期，动作无效，忽略
        }
        // 全选之后 Gecko 会再来一次 onShowActionRequest 重新显示；其他动作做完先收起
        if (action != SelectionActionDelegate.ACTION_SELECT_ALL) hide()
    }

    override fun onShowActionRequest(
        session: GeckoSession,
        selection: SelectionActionDelegate.Selection
    ) {
        if (!isShown(session)) return
        this.selection = selection
        val hasText = selection.text.isNotBlank() &&
            (selection.flags and SelectionActionDelegate.FLAG_IS_PASSWORD) == 0
        show(copyB, selection.isActionAvailable(SelectionActionDelegate.ACTION_COPY))
        show(cutB, selection.isActionAvailable(SelectionActionDelegate.ACTION_CUT))
        show(pasteB, selection.isActionAvailable(SelectionActionDelegate.ACTION_PASTE))
        show(allB, selection.isActionAvailable(SelectionActionDelegate.ACTION_SELECT_ALL))
        show(searchB, hasText)
        show(shareB, hasText)
        val any = listOf(copyB, cutB, pasteB, allB, searchB, shareB).any { it.visibility == View.VISIBLE }
        if (!any) {
            hide()
            return
        }
        bar.visibility = View.VISIBLE
        place(selection)
    }

    override fun onHideAction(session: GeckoSession, reason: Int) {
        hide()
    }

    private fun show(b: TextView, on: Boolean) {
        val v = if (on) View.VISIBLE else View.GONE
        if (b.visibility != v) b.visibility = v
    }

    /** 放在选区上方（放不下就放到下方），水平居中并限制在页面范围内。 */
    private fun place(selection: SelectionActionDelegate.Selection) {
        bar.measure(
            View.MeasureSpec.makeMeasureSpec(host.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dp(40), View.MeasureSpec.EXACTLY)
        )
        val w = bar.measuredWidth
        val h = bar.measuredHeight
        val loc = IntArray(2)
        host.getLocationOnScreen(loc)
        val r = selection.screenRect
        val cx: Float
        val top: Float
        val bottom: Float
        if (r != null) {
            cx = (r.left + r.right) / 2f - loc[0]
            top = r.top - loc[1]
            bottom = r.bottom - loc[1]
        } else {
            cx = touchX() - loc[0]
            top = touchY() - loc[1]
            bottom = top
        }
        var y = top - h - dp(14)
        // 上方放不下：放到选区下面，留出选择手柄的位置
        if (y < dp(4)) y = bottom + dp(32)
        y = y.coerceIn(dp(4).toFloat(), maxOf(dp(4), host.height - h - dp(4)).toFloat())
        val x = (cx - w / 2f).coerceIn(dp(8).toFloat(), maxOf(dp(8), host.width - w - dp(8)).toFloat())
        bar.translationX = x
        bar.translationY = y
    }

    fun hide() {
        selection = null
        if (bar.visibility != View.GONE) bar.visibility = View.GONE
    }
}
