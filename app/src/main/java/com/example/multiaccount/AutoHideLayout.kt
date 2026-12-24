package com.example.multiaccount

import android.content.Context
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.widget.LinearLayout
import org.mozilla.geckoview.GeckoView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 主界面的竖向容器，支持“滑动时收起工具栏”。
 *
 * 开启且正在显示网页时，网页区域延伸到要收起的栏后面，收起 / 展开只移动视图、不重新排版；
 * 用 GeckoView 的动态工具栏接口告诉内核栏有多高、当前遮住多少。
 * 关闭时（默认）和普通 LinearLayout 一样。工具栏像网页内容一样跟着手指滚出 / 滚回。
 * 只由布局和触摸事件触发，没有定时器和动画。
 */
class AutoHideLayout(context: Context) : LinearLayout(context) {
    private var page: View? = null
    private var web: GeckoView? = null
    private var canHide: () -> Boolean = { false }

    var mode = OFF
        set(value) {
            if (field == value) return
            field = value
            offset = 0f
            requestLayout()
        }

    /** 已经滚出去的距离（像素）：0 = 完全展开，scrollRange() = 完全收起。 */
    private var offset = 0f
    private var drag = IGNORE
    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    private var startPageY = 0f
    private var topExtra = 0
    private var bottomExtra = 0
    private var appliedMax = 0
    private var appliedClip = 0

    /** 诊断输出；为 null（诊断模式关）时不做任何统计。 */
    var log: ((String) -> Unit)? = null
    /** 网页根文档的纵向滚动位置（内核 CSS 像素）。 */
    private var pageScrollY: Int? = null
    /** 抬手后惯性滚动的方向：1 向下（收栏），-1 向上（展开），0 不跟随。 */
    private var coast = 0
    private var moveDir = 0

    /** ScrollDelegate 回调：抬手后栏跟着网页同方向的实际滚动走。 */
    fun pageScrolled(y: Int) {
        val last = pageScrollY
        pageScrollY = y
        if (coast == 0 || last == null || mode == OFF) return
        val delta = y - last
        if (delta == 0) return
        if ((delta > 0) != (coast > 0)) {
            coast = 0
            return
        }
        val next = (offset + delta * resources.displayMetrics.density).coerceIn(0f, scrollRange())
        if (next == offset) return
        offset = next
        apply()
    }

    private var tracking = false
    private var downAt = 0L
    private var downOffset = 0f
    private var downScroll: Int? = null
    private var upScroll: Int? = null
    private var clipCalls = 0
    private var lastFrame = 0L
    private var frames = 0
    private var slowFrames = 0
    private var longestFrameMs = 0f

    /** 只在拖动期间逐帧记录主线程帧间隔，抬手即停；不代表内核合成器的帧率。 */
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!tracking) return
            if (lastFrame != 0L) {
                val ms = (now - lastFrame) / 1_000_000f
                val budget = 1000f / (display?.refreshRate ?: 60f)
                frames++
                if (ms > budget * 1.5f) slowFrames++
                if (ms > longestFrameMs) longestFrameMs = ms
            }
            lastFrame = now
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** 抬手或手势取消：写一行汇总。 */
    fun touchEnd(y: Float, cancelled: Boolean) {
        coast = if (drag == DRAG && !cancelled) moveDir else 0
        if (!tracking) return
        tracking = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        upScroll = pageScrollY
        val from = downScroll
        val to = upScroll
        val scrolled = if (from != null && to != null) (to - from).toString() else "无数据"
        log?.invoke(
            "手势 ${SystemClock.elapsedRealtime() - downAt}ms：手指 ${(startY - y).roundToInt()}px，" +
                "栏 ${downOffset.roundToInt()}→${offset.roundToInt()}/${scrollRange().roundToInt()}px，" +
                "网页滚动 $scrolled，裁剪调用 $clipCalls 次，帧 $frames（超时 $slowFrames，最长 ${longestFrameMs.roundToInt()}ms）"
        )
    }

    fun bind(page: View, web: GeckoView, canHide: () -> Boolean) {
        this.page = page
        this.web = web
        this.canHide = canHide
    }

    /** 换了会话：新会话的显示层没有这两个值，下次布局重新告诉内核。 */
    fun sessionChanged() {
        offset = 0f
        coast = 0
        pageScrollY = null
        upScroll = null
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
        coast = 0
        if (offset == 0f) return
        offset = 0f
        apply()
    }

    /** 手指按下；坐标是屏幕坐标。只有按在网页可见区域里的手势才会带动工具栏。 */
    fun touchStart(x: Float, y: Float) {
        drag = IGNORE
        coast = 0
        moveDir = 0
        val p = page ?: return
        if (topExtra + bottomExtra == 0) return
        val at = IntArray(2)
        p.getLocationOnScreen(at)
        val visibleHeight = p.height - (topExtra + bottomExtra) * (1f - fraction())
        if (x < at[0] || x > at[0] + p.width || y < at[1] || y > at[1] + visibleHeight) return
        startX = x
        startY = y
        startPageY = p.translationY
        drag = WAIT
        if (log != null) {
            // 上次抬手到这次按下之间网页继续滚动的量（惯性），不用定时器判断停没停
            val last = upScroll
            val now = pageScrollY
            if (last != null && now != null && last != now) log?.invoke("上次抬手后网页又滚了 ${now - last}")
            upScroll = null
        }
    }

    /**
     * 本次手势里网页视图已经移动的距离。分发事件时把它加回纵坐标，内核看到的就是手指的真实移动：
     * 栏移动时和栏停住时一样，交接处不顿，抬手时的惯性速度也不丢。
     */
    fun pageShift(): Float = if (drag == DRAG) (page?.translationY ?: startPageY) - startPageY else 0f

    /** 手指移动，在事件分发给子视图之前调用。超过一小段距离并确认是上下滑动后，栏才开始动。 */
    fun touchMove(x: Float, y: Float) {
        if (drag == IGNORE) return
        if (drag == WAIT) {
            val slop = resources.displayMetrics.density * SLOP_DP
            val dx = abs(x - startX)
            val dy = abs(y - startY)
            if (dx < slop && dy < slop) return
            drag = if (dy > dx) DRAG else IGNORE
            lastY = y
            if (drag == DRAG && log != null) {
                tracking = true
                downAt = SystemClock.elapsedRealtime()
                downOffset = offset
                downScroll = pageScrollY
                clipCalls = 0
                lastFrame = 0L
                frames = 0
                slowFrames = 0
                longestFrameMs = 0f
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
            return
        }
        if (y != lastY) moveDir = if (y < lastY) 1 else -1
        val next = (offset + lastY - y).coerceIn(0f, scrollRange())
        lastY = y
        if (next == offset) return
        offset = next
        apply()
    }

    /** 有顶栏要收时，网页跟着顶栏走，行程 = 顶栏高度；否则 = 底栏高度。 */
    private fun scrollRange(): Float = (if (topExtra > 0) topExtra else bottomExtra).toFloat()

    private fun fraction(): Float {
        val range = scrollRange()
        return if (range == 0f) 0f else (offset / range).coerceIn(0f, 1f)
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
            offset = 0f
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
        // 展开时整块下移，让网页从顶栏下面开始；滚动中按比例移动
        offset = offset.coerceIn(0f, scrollRange())
        val f = fraction()
        p.translationY = topExtra * (1f - f)
        val pageIndex = indexOfChild(p)
        for (i in 0 until childCount) {
            if (i == pageIndex) continue
            getChildAt(i).translationY = if (i < pageIndex) -topExtra * f else bottomExtra * f
        }
        val view = web ?: return
        if (appliedMax != extra) {
            appliedMax = extra
            view.setDynamicToolbarMaxHeight(extra)
        }
        val clip = -(extra * f).roundToInt()
        if (appliedClip != clip) {
            appliedClip = clip
            view.setVerticalClipping(clip)
            if (tracking) clipCalls++
        }
    }

    companion object {
        const val OFF = 0
        const val BOTH = 1
        const val BOTTOM = 2
        private const val SLOP_DP = 24
        private const val IGNORE = 0
        private const val WAIT = 1
        private const val DRAG = 2
        private const val UNKNOWN = Int.MIN_VALUE
    }
}
