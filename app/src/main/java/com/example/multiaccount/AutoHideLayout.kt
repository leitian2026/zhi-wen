package com.example.multiaccount

import android.animation.ValueAnimator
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
 * 开启且正在显示网页时，网页区域按“栏收起后”的高度排版，收起 / 展开只移动视图、不重新排版：
 * 网页跟着顶栏上下移动，底栏盖在网页上面；
 * 用 GeckoView 的动态工具栏接口告诉内核两条栏一共多高、当前收起多少，网页的底部固定栏停在底栏上方。
 * 关闭时（默认）和普通 LinearLayout 一样。垂直手势越过阈值后，工具栏按方向平滑动画收起 / 展开。
 * 动画只在触发后逐帧运行，完成或中断后立即停止帧回调。
 */
class AutoHideLayout(context: Context) : LinearLayout(context) {
    private var page: View? = null
    private var web: GeckoView? = null
    private var canHide: () -> Boolean = { false }

    var mode = OFF
        set(value) {
            if (field == value) return
            field = value
            cancelToolbarAnimation()
            offset = 0f
            requestLayout()
        }

    /** 已经滚出去的距离（像素）：0 = 完全展开，scrollRange() = 完全收起。 */
    private var offset = 0f
    private var drag = IGNORE
    /** 手势在动画期间开始时，即使尚未越过 slop，也要补偿网页视图位移。 */
    private var compensatePageShift = false
    private var startX = 0f
    private var startY = 0f
    private var startPageY = 0f
    /** 贴在网页视图左下角的浮层：随工具栏收起 / 展开移动，保持在可见区域内。 */
    var bottomOverlay: View? = null
    private var topExtra = 0
    private var bottomExtra = 0
    private var appliedMax = 0
    private var appliedClip = 0

    /** 工具栏动画状态；只有动画运行期间才保留 Choreographer 帧回调。 */
    private var toolbarAnimating = false
    private var animationFrom = 0f
    private var animationToHidden = false
    private var animationStartNanos = 0L
    private var animationDurationNanos = 240_000_000L
    /** 一帧的时长；每次启动动画时取一次，让第一帧就往前走。 */
    private var animationFrameNanos = 16_666_667L

    private val toolbarAnimationCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!toolbarAnimating) return
            // 起点记在一帧之前：第一帧进度大于 0，反向重启时栏不会原地停一帧。
            if (animationStartNanos == 0L) animationStartNanos = frameTimeNanos - animationFrameNanos
            val progress = ((frameTimeNanos - animationStartNanos).toFloat() /
                animationDurationNanos).coerceIn(0f, 1f)
            // cubic ease-out：起步响应快，接近目标时自然减速。
            val inverse = 1f - progress
            val eased = 1f - inverse * inverse * inverse
            val target = if (animationToHidden) scrollRange() else 0f
            offset = animationFrom + (target - animationFrom) * eased
            if (progress >= 1f) {
                offset = target
                toolbarAnimating = false
                animationStartNanos = 0L
            }
            apply()
            if (toolbarAnimating) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun cancelToolbarAnimation() {
        if (!toolbarAnimating) return
        toolbarAnimating = false
        animationStartNanos = 0L
        Choreographer.getInstance().removeFrameCallback(toolbarAnimationCallback)
    }

    /** 从当前进度开始或反向开始；不会跳回起点。 */
    private fun animateToolbar(hidden: Boolean) {
        // 已经在往这个方向走：保持原动画，重启会让速度突然变快。
        if (toolbarAnimating && animationToHidden == hidden) return
        val target = if (hidden) scrollRange() else 0f
        if (target == offset) {
            cancelToolbarAnimation()
            return
        }
        cancelToolbarAnimation()
        // 系统关闭了动画：直接到位，不注册帧回调。
        if (!ValueAnimator.areAnimatorsEnabled()) {
            offset = target
            apply()
            return
        }
        val refreshRate = display?.refreshRate?.takeIf { it > 0f } ?: 60f
        animationFrameNanos = (1_000_000_000f / refreshRate).toLong()
        animationFrom = offset
        animationToHidden = hidden
        animationStartNanos = 0L
        val range = scrollRange().coerceAtLeast(1f)
        val distance = abs(target - offset) / range
        animationDurationNanos = (240_000_000L * distance.coerceIn(0f, 1f))
            .toLong().coerceAtLeast(100_000_000L)
        toolbarAnimating = true
        Choreographer.getInstance().postFrameCallback(toolbarAnimationCallback)
    }

    /** 诊断输出；为 null（诊断模式关）时不做任何统计。 */
    var log: ((String) -> Unit)? = null
    /** 网页根文档的纵向滚动位置（内核 CSS 像素）。 */
    private var pageScrollY: Int? = null

    /** ScrollDelegate 只记录网页位置供诊断使用，不再驱动工具栏。 */
    fun pageScrolled(y: Int) {
        pageScrollY = y
    }

    /** 当前 GeckoView 文档的滚动位置；仅诊断采样读取，不触发额外回调。 */
    fun pageScrollPosition(): Int? = pageScrollY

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
    @Suppress("UNUSED_PARAMETER")
    fun touchEnd(y: Float, cancelled: Boolean) {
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
        cancelToolbarAnimation()
        offset = 0f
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
        cancelToolbarAnimation()
        if (offset == 0f) return
        offset = 0f
        apply()
    }

    /** 手指按下；坐标是屏幕坐标。只有按在网页可见区域里的手势才会触发工具栏切换。 */
    fun touchStart(x: Float, y: Float) {
        drag = IGNORE
        compensatePageShift = false
        val p = page ?: return
        if (topExtra + bottomExtra == 0) return
        val at = IntArray(2)
        p.getLocationOnScreen(at)
        // at[1] 已含网页视图的下移量：上边紧贴顶栏，下边有一截在底栏后面和屏幕外
        val visibleTop = at[1].toFloat()
        val visibleBottom = at[1] + p.height - (topExtra + bottomExtra) * (1f - fraction())
        if (x < at[0] || x > at[0] + p.width || y < visibleTop || y > visibleBottom) return
        startX = x
        startY = y
        startPageY = p.translationY
        drag = WAIT
        compensatePageShift = toolbarAnimating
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
    fun pageShift(): Float =
        if (drag == DRAG || compensatePageShift) (page?.translationY ?: startPageY) - startPageY else 0f

    /** 手指移动，在事件分发给子视图之前调用。确认垂直位移超过阈值后，按方向一次性切换工具栏。 */
    fun touchMove(x: Float, y: Float) {
        if (drag == IGNORE) return
        if (drag == WAIT) {
            val slop = resources.displayMetrics.density * SLOP_DP
            val dx = abs(x - startX)
            val dy = abs(y - startY)
            if (dx < slop && dy < slop) return
            drag = if (dy > dx) DRAG else IGNORE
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
            if (drag == DRAG) {
                compensatePageShift = true
                // 越过手势阈值后按方向启动独立动画，不跟随手指位移.
                // 动画从当前 offset 起步，因此反向手势可以平滑打断并反向。
                animateToolbar(hidden = y < startY)
            }
            return
        }
        // 已触发本次手势；后续移动和抬手后的网页惯性滚动都不再改变工具栏位置。
    }

    /** 有顶栏要收时，网页跟着顶栏走，行程 = 顶栏高度；否则 = 底栏高度。 */
    private fun scrollRange(): Float = (if (topExtra > 0) topExtra else bottomExtra).toFloat()

    private fun fraction(): Float {
        val range = scrollRange()
        return if (range == 0f) 0f else (offset / range).coerceIn(0f, 1f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        topExtra = 0
        bottomExtra = 0
        val p = page
        if (p == null || mode == OFF || !canHide()) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            if (p != null) {
                cancelToolbarAnimation()
                offset = 0f
            }
            return
        }
        // 自己量一遍：每个子视图只量一次。先量各条栏，网页区域按“剩余高度 + 要收起的高度”直接量
        val pageIndex = indexOfChild(p)
        var used = paddingTop + paddingBottom
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (i == pageIndex || child.visibility == View.GONE) continue
            measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, used)
            used += child.measuredHeight
            if (i > pageIndex) bottomExtra += child.measuredHeight
            else if (mode == BOTH) topExtra += child.measuredHeight
        }
        val extra = topExtra + bottomExtra
        if (extra == 0) {
            cancelToolbarAnimation()
            offset = 0f
        }
        val height = MeasureSpec.getSize(heightMeasureSpec)
        p.measure(
            getChildMeasureSpec(widthMeasureSpec, paddingLeft + paddingRight, p.layoutParams.width),
            MeasureSpec.makeMeasureSpec((height - used).coerceAtLeast(0) + extra, MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), height)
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

    override fun onDetachedFromWindow() {
        cancelToolbarAnimation()
        if (tracking) {
            tracking = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
        super.onDetachedFromWindow()
    }

    /** 只移动视图；传给内核的值没变就不调用。 */
    private fun apply() {
        val p = page ?: return
        // 网页视图跟着顶栏走；底栏盖在网页上面。
        offset = offset.coerceIn(0f, scrollRange())
        val f = fraction()
        p.translationY = topExtra * (1f - f)
        bottomOverlay?.translationY = -(topExtra + bottomExtra) * (1f - f)
        val pageIndex = indexOfChild(p)
        for (i in 0 until childCount) {
            if (i == pageIndex) continue
            val bar = getChildAt(i)
            bar.translationY = if (i < pageIndex) -topExtra * f else bottomExtra * f
            // 顶栏排在网页前面，抬高绘制顺序才能盖在网页上
            bar.translationZ = if (i < pageIndex && topExtra > 0) 1f else 0f
        }
        val view = web ?: return
        val extra = topExtra + bottomExtra
        if (appliedMax != extra) {
            appliedMax = extra
            view.setDynamicToolbarMaxHeight(extra)
            // GeckoView 重设最大高度会把内部 clipping 清零，本地缓存必须同步失效。
            appliedClip = UNKNOWN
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
