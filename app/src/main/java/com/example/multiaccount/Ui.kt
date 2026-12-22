package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText

/** 界面小工具：dp 换算、边到边适配、深色栏上的浅色系统图标。只在创建界面时各调用一次。 */
@Suppress("DEPRECATION")
object Ui {
    val BAR_COLOR: Int = Color.parseColor("#263238")

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    /** 账号颜色的淡色版本（和白色按比例混合），用作标签、卡片的底色。ratio 越小越淡。 */
    fun tint(color: Int, ratio: Float): Int {
        val r = 255 - ((255 - Color.red(color)) * ratio).toInt()
        val g = 255 - ((255 - Color.green(color)) * ratio).toInt()
        val b = 255 - ((255 - Color.blue(color)) * ratio).toInt()
        return Color.rgb(r, g, b)
    }

    /** 账号颜色的小圆点。 */
    fun dot(context: Context, color: Int, sizeDp: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setSize(dp(context, sizeDp), dp(context, sizeDp))
    }

    /** 弹出一个带输入框的对话框，用于给账号起名 / 重命名。 */
    fun promptName(
        activity: Activity, title: String, initial: String,
        onDismiss: (() -> Unit)? = null, onOk: (String) -> Unit
    ) {
        val input = EditText(activity).apply { setText(initial); setSelection(text.length) }
        AlertDialog.Builder(activity).setTitle(title).setView(input)
            .setPositiveButton("确定") { _, _ ->
                input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk)
            }
            .setNegativeButton("取消", null)
            .setOnDismissListener { onDismiss?.invoke() }
            .show()
    }

    /** targetSdk 36 下界面会铺到状态栏/导航栏/输入法下面，这里用 padding 把内容让开。 */
    fun applyInsets(root: View) {
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            } else {
                v.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom
                )
                insets.consumeSystemWindowInsets()
            }
        }
    }

    /** 顶栏/底栏是浅色，系统栏图标要用深色才看得清。 */
    fun darkSystemBarIcons(window: Window) {
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(mask, mask)
        } else {
            window.decorView.systemUiVisibility =
                window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }

    /** 顶栏是深色，系统栏图标要用浅色才看得清。 */
    fun lightSystemBarIcons(window: Window) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        } else {
            window.decorView.systemUiVisibility =
                window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }
    }
}

/**
 * 水纹波的遮罩：控件正中一个固定直径的圆（直径不超过控件自己的宽高）。
 * 有遮罩的水纹波只在遮罩范围内扩散，所以反馈不会超出图标本身的大小。
 */
class CircleMask(private val diameter: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val r = minOf(diameter, b.width(), b.height()) / 2f
        canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), r, paint)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
