package com.example.multiaccount

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import org.mozilla.geckoview.GeckoView
import kotlin.math.abs

/**
 * 主界面的竖向容器，支持“滑动时收起工具栏”。
 *
 * 开启且正在显示网页时，网页区域延伸到要收起的栏后面，收起 / 展开只移动视图、不重新排版；
 * 用 GeckoView 的动态工具栏接口告诉内核栏有多高、当前遮住多少。
 * 关闭时（默认）和普通 LinearLayout 一样。只由布局和手指抬起触发，没有定时器。
 */
class AutoHideLayout(context: Context) : LinearLayout(context) {
    private var page: View? = null
    private var web: GeckoView? = null
    private var canHide: () -> Boolean = { false }

    var mode = OFF
        set(value) {
            if (field == value) return
            field = value
            hidden = false
            requestLayout()
        }

    private var hidden = false
    private var topExtra = 0
    private var bottomExtra = 0
    private var appliedMax = 0
    private var appliedClip = 0

    fun bind(page: View, web: GeckoView, canHide: () -> Boolean) {
        this.page = page
        this.web = web
        this.canHide = canHide
    }

    /** 换了会话：新会话的显示层没有这两个值，下次布局重新告诉内核。 */
    fun sessionChanged() {
        hidden = false
        if (mode == OFF) {
            appliedMax = 0
            appliedClip = 0
            return
        }
        appliedMax = UNKNOWN
        appliedClip = UNKNOWN
        requestLayout()
    }

    fun show() {
        if (!hidden) return
        hidden = false
        apply()
    }

    /** 手指抬起时调用；坐标是按下点的屏幕坐标和整个手势的位移。 */
    fun onSwipe(downX: Float, downY: Float, dx: Float, dy: Float) {
        val p = page ?: return
        val extra = topExtra + bottomExtra
        if (extra == 0) return
        if (abs(dy) < resources.displayMetrics.density * SWIPE_DP || abs(dy) <= abs(dx)) return
        val at = IntArray(2)
        p.getLocationOnScreen(at)
        val visibleHeight = if (hidden) p.height else p.height - extra
        if (downX < at[0] || downX > at[0] + p.width || downY < at[1] || downY > at[1] + visibleHeight) return
        val hide = dy < 0
        if (hide == hidden) return
        hidden = hide
        apply()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        topExtra = 0
        bottomExtra = 0
        val p = page ?: return
        if (mode != OFF && canHide()) {
            val pageIndex = indexOfChild(p)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (i == pageIndex || child.visibility == View.GONE) continue
                if (i > pageIndex) bottomExtra += child.measuredHeight
                else if (mode == BOTH) topExtra += child.measuredHeight
            }
        }
        val extra = topExtra + bottomExtra
        if (extra == 0) {
            hidden = false
            return
        }
        p.measure(
            MeasureSpec.makeMeasureSpec(p.measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(p.measuredHeight + extra, MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val extra = topExtra + bottomExtra
        if (extra == 0) {
            super.onLayout(changed, l, t, r, b)
        } else {
            // 子视图没有边距，按顺序竖排；网页区域向上、向下各多出要收起的高度
            var y = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == View.GONE) continue
                val h = child.measuredHeight
                if (child === page) {
                    child.layout(0, y - topExtra, child.measuredWidth, y - topExtra + h)
                    y += h - extra
                } else {
                    child.layout(0, y, child.measuredWidth, y + h)
                    y += h
                }
            }
        }
        apply()
    }

    /** 只移动视图；传给内核的值没变就不调用。 */
    private fun apply() {
        val p = page ?: return
        val extra = topExtra + bottomExtra
        // 展开时整块下移，让网页从顶栏下面开始
        p.translationY = if (hidden) 0f else topExtra.toFloat()
        val pageIndex = indexOfChild(p)
        for (i in 0 until childCount) {
            if (i == pageIndex) continue
            getChildAt(i).translationY = when {
                !hidden -> 0f
                i < pageIndex -> -topExtra.toFloat()
                else -> bottomExtra.toFloat()
            }
        }
        val view = web ?: return
        if (appliedMax != extra) {
            appliedMax = extra
            view.setDynamicToolbarMaxHeight(extra)
        }
        val clip = if (hidden) -extra else 0
        if (appliedClip != clip) {
            appliedClip = clip
            view.setVerticalClipping(clip)
        }
    }

    companion object {
        const val OFF = 0
        const val BOTH = 1
        const val BOTTOM = 2
        private const val SWIPE_DP = 24
        private const val UNKNOWN = Int.MIN_VALUE
    }
}
