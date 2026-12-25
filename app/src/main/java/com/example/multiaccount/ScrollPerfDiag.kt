package com.example.multiaccount

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.ViewConfiguration
import android.view.Window
import android.widget.AbsListView
import android.widget.ScrollView
import org.mozilla.geckoview.GeckoView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 用户主动开启诊断后，对浏览器主窗口的纵向滑动做短时采样。
 *
 * 不创建常驻监听：只有手指越过 touch slop、确认是纵向拖动后才注册帧 / 滚动监听；
 * 松手后观察短暂惯性滚动，稳定后立即清理。
 */
internal class ScrollPerfDiag(
    private val activity: Activity,
    private val pageScrollPosition: () -> Int?,
    private val onLine: (String) -> Unit
) {
    // Activity 构造时尚未 attach；首次真实触摸时再读取系统配置。
    private val touchSlop by lazy { ViewConfiguration.get(activity).scaledTouchSlop.toFloat() }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var target: View? = null
    private var active = false
    private var fingerDown = false
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var startedAtMs = 0L
    private var releasedAtNanos = 0L

    private var lastFrameNanos = 0L
    private var frameIntervals = 0
    private var slowFrameIntervals = 0
    private var estimatedMissedFrames = 0
    private var longestFrameIntervalNanos = 0L
    private var totalFrameIntervalNanos = 0L

    private var windowFrames = 0
    private var slowWindowFrames = 0
    private var windowCallbackDrops = 0
    private var longestWindowFrameNanos = 0L
    private var totalWindowFrameNanos = 0L

    private var pendingFrameInputNanos = 0L
    private var touchFrameSamples = 0
    private var totalTouchFrameLatencyNanos = 0L
    private var maxTouchFrameLatencyNanos = 0L

    private var pendingScrollInputNanos = 0L
    private var touchScrollSamples = 0
    private var totalTouchScrollLatencyNanos = 0L
    private var maxTouchScrollLatencyNanos = 0L

    private var fingerDistancePx = 0f
    private var contentDistance = 0L
    private var scrollChanges = 0
    private var lastScrollOffset: Long? = null
    private var scrollChangedSinceFrame = false
    private var stableFrames = 0

    private var observedTree: ViewTreeObserver? = null
    private val treeScrollListener = ViewTreeObserver.OnScrollChangedListener {
        if (active && target !is GeckoView) sampleScroll(SystemClock.uptimeMillis() * 1_000_000L)
    }

    private val frameMetricsListener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        if (active) {
            val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (duration > 0L) {
                windowFrames++
                totalWindowFrameNanos += duration
                if (duration > longestWindowFrameNanos) longestWindowFrameNanos = duration
                if (duration > frameBudgetNanos() * 1.5) slowWindowFrames++
            }
            windowCallbackDrops += max(0, dropped)
        }
    }
    private var frameMetricsRegistered = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!active) return

            if (lastFrameNanos != 0L) {
                val interval = frameTimeNanos - lastFrameNanos
                if (interval > 0L) {
                    frameIntervals++
                    totalFrameIntervalNanos += interval
                    if (interval > longestFrameIntervalNanos) longestFrameIntervalNanos = interval
                    val budget = frameBudgetNanos()
                    if (interval > budget * 1.5) {
                        slowFrameIntervals++
                        estimatedMissedFrames += max(0, (interval.toDouble() / budget).roundToInt() - 1)
                    }
                }
            }
            lastFrameNanos = frameTimeNanos

            if (pendingFrameInputNanos != 0L) {
                val latency = frameTimeNanos - pendingFrameInputNanos
                if (latency >= 0L) {
                    touchFrameSamples++
                    totalTouchFrameLatencyNanos += latency
                    if (latency > maxTouchFrameLatencyNanos) maxTouchFrameLatencyNanos = latency
                }
                pendingFrameInputNanos = 0L
            }

            sampleScroll(frameTimeNanos)
            if (pendingScrollInputNanos != 0L &&
                frameTimeNanos - pendingScrollInputNanos > MAX_SCROLL_RESPONSE_NANOS
            ) {
                pendingScrollInputNanos = 0L
            }

            if (!fingerDown) {
                if (scrollChangedSinceFrame) stableFrames = 0 else stableFrames++
                if (stableFrames >= STABLE_FRAME_LIMIT ||
                    frameTimeNanos - releasedAtNanos >= MAX_AFTER_RELEASE_NANOS
                ) {
                    finish("完成")
                    return
                }
            }
            scrollChangedSinceFrame = false
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun onTouchEvent(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (active) finish("新手势打断")
                clearGesture()
                downX = event.rawX
                downY = event.rawY
                lastY = event.rawY
                target = findScrollable(activity.window.decorView, event.rawX, event.rawY)
            }

            MotionEvent.ACTION_MOVE -> {
                if (target == null) return
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (!active && abs(dy) > touchSlop && abs(dy) > abs(dx)) begin()
                if (active) {
                    fingerDistancePx += abs(event.rawY - lastY)
                    lastY = event.rawY
                    val eventNanos = event.eventTime * 1_000_000L
                    if (pendingFrameInputNanos == 0L) pendingFrameInputNanos = eventNanos
                    if (pendingScrollInputNanos == 0L ||
                        eventNanos - pendingScrollInputNanos > MAX_SCROLL_RESPONSE_NANOS
                    ) {
                        pendingScrollInputNanos = eventNanos
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                if (active) {
                    fingerDown = false
                    releasedAtNanos = event.eventTime * 1_000_000L
                } else {
                    clearGesture()
                }
            }

            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                if (active) finish(if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) "多指手势取消" else "触摸取消")
                else clearGesture()
            }
        }
    }

    /** GeckoView 的滚动回调比主窗口视图树回调更适合识别网页实际滚动位置。 */
    fun onWebScrollChanged(scrollY: Int) {
        if (active && target is GeckoView) recordScrollOffset(scrollY.toLong(), SystemClock.uptimeMillis() * 1_000_000L)
    }

    /** 界面离开前台或 Activity 销毁时不输出不完整手势，只清理所有临时监听；之后仍可重新采样。 */
    fun release() {
        if (active) cleanup()
        clearGesture()
    }

    private fun begin() {
        if (target == null) return
        active = true
        fingerDown = true
        startedAtMs = SystemClock.uptimeMillis()
        lastFrameNanos = 0L
        releasedAtNanos = 0L
        frameIntervals = 0
        slowFrameIntervals = 0
        estimatedMissedFrames = 0
        longestFrameIntervalNanos = 0L
        totalFrameIntervalNanos = 0L
        windowFrames = 0
        slowWindowFrames = 0
        windowCallbackDrops = 0
        longestWindowFrameNanos = 0L
        totalWindowFrameNanos = 0L
        pendingFrameInputNanos = 0L
        touchFrameSamples = 0
        totalTouchFrameLatencyNanos = 0L
        maxTouchFrameLatencyNanos = 0L
        pendingScrollInputNanos = 0L
        touchScrollSamples = 0
        totalTouchScrollLatencyNanos = 0L
        maxTouchScrollLatencyNanos = 0L
        fingerDistancePx = 0f
        contentDistance = 0L
        scrollChanges = 0
        lastScrollOffset = readScrollOffset()
        scrollChangedSinceFrame = false
        stableFrames = 0

        val tree = activity.window.decorView.viewTreeObserver
        if (tree.isAlive) {
            tree.addOnScrollChangedListener(treeScrollListener)
            observedTree = tree
        }
        try {
            activity.window.addOnFrameMetricsAvailableListener(frameMetricsListener, mainHandler)
            frameMetricsRegistered = true
        } catch (_: Exception) {
            frameMetricsRegistered = false
        }
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun sampleScroll(nowNanos: Long) {
        val offset = readScrollOffset() ?: return
        recordScrollOffset(offset, nowNanos)
    }

    private fun recordScrollOffset(offset: Long, nowNanos: Long) {
        val previous = lastScrollOffset
        if (previous != null && previous != offset) {
            contentDistance += abs(offset - previous)
            scrollChanges++
            scrollChangedSinceFrame = true
            val pending = pendingScrollInputNanos
            if (pending != 0L) {
                val latency = nowNanos - pending
                if (latency in 0L..MAX_SCROLL_RESPONSE_NANOS) {
                    touchScrollSamples++
                    totalTouchScrollLatencyNanos += latency
                    if (latency > maxTouchScrollLatencyNanos) maxTouchScrollLatencyNanos = latency
                }
                pendingScrollInputNanos = 0L
            }
        }
        lastScrollOffset = offset
    }

    private fun readScrollOffset(): Long? {
        val view = target ?: return null
        return when (view) {
            is GeckoView -> pageScrollPosition()?.toLong()
            is AbsListView -> {
                val first = view.getChildAt(0) ?: return view.firstVisiblePosition.toLong() * LIST_POSITION_UNIT
                view.firstVisiblePosition.toLong() * LIST_POSITION_UNIT - first.top
            }
            else -> view.scrollY.toLong()
        }
    }

    private fun findScrollable(view: View, x: Float, y: Float): View? {
        if (view.visibility != View.VISIBLE || !view.isShown || view.width <= 0 || view.height <= 0) return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        if (x < location[0] || x >= location[0] + view.width ||
            y < location[1] || y >= location[1] + view.height
        ) return null

        if (view is ViewGroup) {
            for (index in view.childCount - 1 downTo 0) {
                findScrollable(view.getChildAt(index), x, y)?.let { return it }
            }
        }
        return if (view is GeckoView || view.canScrollVertically(-1) || view.canScrollVertically(1)) view else null
    }

    private fun frameBudgetNanos(): Long {
        val rate = (target?.display?.refreshRate ?: activity.window.decorView.display?.refreshRate ?: 60f)
            .takeIf { it > 0f } ?: 60f
        return (1_000_000_000.0 / rate).toLong().coerceAtLeast(1L)
    }

    private fun targetName(): String {
        val view = target ?: return "未知区域"
        return when (view) {
            is GeckoView -> "网页(GeckoView)"
            is AbsListView -> "列表(" + view.javaClass.simpleName + ")"
            is ScrollView -> "滚动页"
            else -> view.javaClass.simpleName
        }
    }

    private fun finish(reason: String) {
        if (!active) {
            clearGesture()
            return
        }
        val duration = (SystemClock.uptimeMillis() - startedAtMs).coerceAtLeast(0L)
        val rate = 1_000_000_000.0 / frameBudgetNanos()
        val avgInterval = if (frameIntervals == 0) 0L else totalFrameIntervalNanos / frameIntervals
        val avgWindow = if (windowFrames == 0) 0L else totalWindowFrameNanos / windowFrames
        val avgTouchFrame = if (touchFrameSamples == 0) 0L else totalTouchFrameLatencyNanos / touchFrameSamples
        val avgTouchScroll = if (touchScrollSamples == 0) 0L else totalTouchScrollLatencyNanos / touchScrollSamples
        val line = buildString {
            append("滑动诊断[").append(targetName()).append("] ").append(reason)
            append("，时长 ").append(duration).append("ms，刷新率 ").append(String.format(Locale.US, "%.1f", rate)).append("Hz")
            append("，手指位移 ").append(fingerDistancePx.roundToInt()).append("px")
            append("，内容位移 ").append(contentDistance).append("（滚动更新 ").append(scrollChanges).append(" 次）")
            append("，触摸→下一帧 ").append(if (touchFrameSamples == 0) "无数据" else
                String.format(Locale.US, "平均 %.1f / 最大 %.1fms", avgTouchFrame / 1_000_000.0, maxTouchFrameLatencyNanos / 1_000_000.0))
            append("，触摸→滚动更新 ").append(if (touchScrollSamples == 0) "无数据" else
                String.format(Locale.US, "平均 %.1f / 最大 %.1fms", avgTouchScroll / 1_000_000.0, maxTouchScrollLatencyNanos / 1_000_000.0))
            append("，帧间隔 ").append(frameIntervals).append(" 帧，平均 ")
                .append(String.format(Locale.US, "%.1fms", avgInterval / 1_000_000.0))
                .append("，超预算 ").append(slowFrameIntervals)
            append("，估算漏帧 ").append(estimatedMissedFrames)
            append("，最长 ").append(String.format(Locale.US, "%.1fms", longestFrameIntervalNanos / 1_000_000.0))
            append("，窗口帧 ").append(windowFrames).append("（平均 ")
                .append(String.format(Locale.US, "%.1fms", avgWindow / 1_000_000.0))
                .append("，超预算 ").append(slowWindowFrames)
            append("，回调丢失 ").append(windowCallbackDrops)
            append("，最长 ").append(String.format(Locale.US, "%.1fms", longestWindowFrameNanos / 1_000_000.0)).append("）")
        }
        cleanup()
        clearGesture()
        onLine(line)
    }

    private fun cleanup() {
        active = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        observedTree?.let { if (it.isAlive) it.removeOnScrollChangedListener(treeScrollListener) }
        observedTree = null
        if (frameMetricsRegistered) {
            try { activity.window.removeOnFrameMetricsAvailableListener(frameMetricsListener) } catch (_: Exception) { }
            frameMetricsRegistered = false
        }
    }

    private fun clearGesture() {
        target = null
        active = false
        fingerDown = false
        pendingFrameInputNanos = 0L
        pendingScrollInputNanos = 0L
        lastScrollOffset = null
        scrollChangedSinceFrame = false
    }

    companion object {
        private const val MAX_SCROLL_RESPONSE_NANOS = 750_000_000L
        private const val MAX_AFTER_RELEASE_NANOS = 1_200_000_000L
        private const val STABLE_FRAME_LIMIT = 3
        private const val LIST_POSITION_UNIT = 1_000_000L
    }
}
