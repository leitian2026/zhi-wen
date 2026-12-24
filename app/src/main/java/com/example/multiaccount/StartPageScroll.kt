package com.example.multiaccount

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * 起始页的滚动容器。手机上让搜索框固定在网页区域中间偏下半个快捷方式的位置，
 * 不随快捷方式数量移动；平板保持整块居中。只在系统测量布局时计算。
 */
class StartPageScroll(
    context: Context,
    private val page: LinearLayout,
    private val search: View,
    private val isTablet: () -> Boolean
) : ScrollView(context) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        arrange(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun arrange(width: Int, height: Int) {
        val side = dp(24)
        if (isTablet()) {
            page.gravity = Gravity.CENTER
            page.setPadding(side, 0, side, dp(56))
            return
        }
        // 搜索框以上的内容（账号名、说明、间距）有多高
        var above = (search.layoutParams as LinearLayout.LayoutParams).topMargin
        val widthSpec = MeasureSpec.makeMeasureSpec(maxOf(0, width - side * 2), MeasureSpec.AT_MOST)
        val heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until page.indexOfChild(search)) {
            val child = page.getChildAt(i)
            child.measure(widthSpec, heightSpec)
            above += child.measuredHeight
        }
        val top = height / 2 + dp(HALF_TILE_DP) - search.layoutParams.height / 2 - above
        page.gravity = Gravity.CENTER_HORIZONTAL
        page.setPadding(side, maxOf(dp(16), top), side, dp(24))
    }

    private fun dp(value: Int) = Ui.dp(context, value)

    private companion object {
        /** 一格快捷方式（图标、名称、下边距）约 90dp 高。 */
        const val HALF_TILE_DP = 45
    }
}
