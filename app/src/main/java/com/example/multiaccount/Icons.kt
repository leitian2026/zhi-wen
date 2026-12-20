package com.example.multiaccount

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.cos
import kotlin.math.sin

/** 用 Canvas 画的线条图标（按 24×24 网格缩放），不依赖字体和图片资源。只在视图重绘时才画。 */
class Icon(private val kind: Kind, color: Int, private val sizePx: Int) : Drawable() {

    enum class Kind { BACK, FORWARD, HOME, REFRESH, MORE, SEARCH, ADD, CLOSE, STAR, HISTORY, DOWNLOAD, FILE, FOLDER, STAR_FILLED, SORT, FOLDER_ADD, CHECK }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2f
        this.color = color
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }
    private val path = Path()
    private val arcBox = RectF(5f, 5f, 19f, 19f)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val s = minOf(b.width(), b.height()) / 24f
        canvas.save()
        canvas.translate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f)
        canvas.scale(s, s)
        path.reset()
        when (kind) {
            Kind.BACK -> {
                path.moveTo(15f, 5f); path.lineTo(8f, 12f); path.lineTo(15f, 19f)
                canvas.drawPath(path, stroke)
            }
            Kind.FORWARD -> {
                path.moveTo(9f, 5f); path.lineTo(16f, 12f); path.lineTo(9f, 19f)
                canvas.drawPath(path, stroke)
            }
            Kind.HOME -> {
                path.moveTo(3.5f, 11.5f); path.lineTo(12f, 4f); path.lineTo(20.5f, 11.5f)
                path.moveTo(6f, 10f); path.lineTo(6f, 20f); path.lineTo(18f, 20f); path.lineTo(18f, 10f)
                canvas.drawPath(path, stroke)
            }
            Kind.REFRESH -> {
                canvas.drawArc(arcBox, 30f, 300f, false, stroke)
                path.moveTo(19.7f, 11.3f); path.lineTo(20.6f, 6.1f); path.lineTo(14.7f, 9.5f); path.close()
                canvas.drawPath(path, fill)
            }
            Kind.MORE -> {
                canvas.drawCircle(12f, 5.5f, 1.9f, fill)
                canvas.drawCircle(12f, 12f, 1.9f, fill)
                canvas.drawCircle(12f, 18.5f, 1.9f, fill)
            }
            Kind.SEARCH -> {
                canvas.drawCircle(10.5f, 10.5f, 6f, stroke)
                canvas.drawLine(15f, 15f, 20f, 20f, stroke)
            }
            Kind.ADD -> {
                canvas.drawLine(12f, 5f, 12f, 19f, stroke)
                canvas.drawLine(5f, 12f, 19f, 12f, stroke)
            }
            Kind.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, stroke)
                canvas.drawLine(18f, 6f, 6f, 18f, stroke)
            }
            Kind.STAR, Kind.STAR_FILLED -> {
                // 五角星轮廓：外圈半径 9、内圈半径 3.9，从正上方开始
                for (i in 0 until 10) {
                    val r = if (i % 2 == 0) 9f else 3.9f
                    val a = Math.PI / 5.0 * i - Math.PI / 2.0
                    val x = 12f + r * cos(a).toFloat()
                    val y = 12.8f + r * sin(a).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                if (kind == Kind.STAR_FILLED) canvas.drawPath(path, fill)
                canvas.drawPath(path, stroke)
            }
            Kind.HISTORY -> {
                canvas.drawCircle(12f, 12f, 8.5f, stroke)
                path.moveTo(12f, 7f); path.lineTo(12f, 12f); path.lineTo(15.5f, 14f)
                canvas.drawPath(path, stroke)
            }
            Kind.DOWNLOAD -> {
                canvas.drawLine(12f, 4f, 12f, 15f, stroke)
                path.moveTo(7.5f, 10.5f); path.lineTo(12f, 15f); path.lineTo(16.5f, 10.5f)
                canvas.drawPath(path, stroke)
                canvas.drawLine(5f, 19.5f, 19f, 19.5f, stroke)
            }
            Kind.FOLDER -> {
                path.moveTo(3.5f, 6f); path.lineTo(9.5f, 6f); path.lineTo(11.5f, 8.5f)
                path.lineTo(20.5f, 8.5f); path.lineTo(20.5f, 19f); path.lineTo(3.5f, 19f); path.close()
                canvas.drawPath(path, fill)
            }
            Kind.SORT -> {
                canvas.drawLine(5f, 7f, 19f, 7f, stroke)
                canvas.drawLine(8f, 12f, 16f, 12f, stroke)
                canvas.drawLine(10.5f, 17f, 13.5f, 17f, stroke)
            }
            Kind.FOLDER_ADD -> {
                path.moveTo(3.5f, 6f); path.lineTo(9.5f, 6f); path.lineTo(11.5f, 8.5f)
                path.lineTo(20.5f, 8.5f); path.lineTo(20.5f, 19f); path.lineTo(3.5f, 19f); path.close()
                canvas.drawPath(path, stroke)
                canvas.drawLine(12f, 11.2f, 12f, 16.2f, stroke)
                canvas.drawLine(9.5f, 13.7f, 14.5f, 13.7f, stroke)
            }
            Kind.CHECK -> {
                path.moveTo(5f, 12.5f); path.lineTo(10f, 17.5f); path.lineTo(19f, 7f)
                canvas.drawPath(path, stroke)
            }
            Kind.FILE -> {
                path.moveTo(7f, 3.5f); path.lineTo(14f, 3.5f); path.lineTo(18f, 7.5f)
                path.lineTo(18f, 20.5f); path.lineTo(7f, 20.5f); path.close()
                path.moveTo(14f, 3.5f); path.lineTo(14f, 7.5f); path.lineTo(18f, 7.5f)
                canvas.drawPath(path, stroke)
            }
        }
        canvas.restore()
    }

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun setAlpha(alpha: Int) {
        stroke.alpha = alpha
        fill.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        stroke.colorFilter = colorFilter
        fill.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
