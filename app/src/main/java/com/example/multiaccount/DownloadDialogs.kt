package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 下载相关的两个对话框，都只在用户操作 / 网页触发下载时弹出，没有后台工作：
 * - confirm：网页要下载文件时的确认窗（可改文件名、显示保存位置、“不再显示”勾选框）。
 * - askRename：给已下载的文件改名。
 */
object DownloadDialogs {
    private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val BLUE = Color.rgb(35, 105, 190)
    private val INK = Color.rgb(35, 45, 58)
    private val MUTED = Color.rgb(125, 135, 148)

    /**
     * exists 为 true 时标题是“再次下载文件？”并提示“文件名已存在”。
     * onDownload(文件名, 是否勾了不再显示)；onCancel 在点“取消”、点窗外或按返回键时调用。
     */
    fun confirm(
        activity: Activity,
        name: String,
        exists: Boolean,
        onDownload: (String, Boolean) -> Unit,
        onCancel: () -> Unit
    ) {
        val dp = { v: Int -> Ui.dp(activity, v) }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(22), dp(24), dp(4))
        }
        box.addView(TextView(activity).apply {
            text = if (exists) "再次下载文件？" else "下载文件？"
            textSize = 22f
            setTextColor(INK)
        })
        if (exists) {
            box.addView(
                TextView(activity).apply {
                    text = "文件名已存在"
                    textSize = 14f
                    setTextColor(MUTED)
                },
                LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) }
            )
        }

        val nameInput = EditText(activity).apply {
            setText(name)
            textSize = 17f
            setTextColor(INK)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        box.addView(row(activity, Icon.Kind.FILE, nameInput), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(18) })

        // 保存位置：固定是系统“下载”文件夹（只显示，不能改）
        val folder = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        folder.addView(TextView(activity).apply {
            text = if (Build.VERSION.SDK_INT >= 29) "手机存储 / 下载" else "应用的下载目录"
            textSize = 17f
            setTextColor(INK)
            setPadding(dp(4), dp(12), dp(4), dp(10))
        })
        folder.addView(View(activity).apply { setBackgroundColor(INK) }, LinearLayout.LayoutParams(MATCH, dp(1)))
        box.addView(row(activity, Icon.Kind.FOLDER, folder), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        val dontAsk = CheckBox(activity).apply {
            text = "不再显示"
            textSize = 15f
            setTextColor(MUTED)
        }
        box.addView(dontAsk, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(14) })

        val dialog = AlertDialog.Builder(activity)
            .setView(box)
            .setPositiveButton("下载") { _, _ ->
                onDownload(Downloads.cleanName(nameInput.text.toString(), name), dontAsk.isChecked)
            }
            .setNegativeButton("取消") { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                setTextColor(BLUE)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(BLUE)
        }
        dialog.show()
    }

    /** 重命名对话框：输入框预填当前文件名，并选中扩展名前面的部分。onOk 收到用户输入的原始文本。 */
    fun askRename(activity: Activity, current: String, onOk: (String) -> Unit) {
        val dp = { v: Int -> Ui.dp(activity, v) }
        val input = EditText(activity).apply {
            setText(current)
            textSize = 17f
            setTextColor(INK)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            val dot = current.lastIndexOf('.')
            setSelection(0, if (dot > 0) dot else current.length)
        }
        val box = LinearLayout(activity).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("重命名")
            .setView(box)
            .setPositiveButton("确定") { _, _ -> onOk(input.text.toString()) }
            .setNegativeButton("取消", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    /** 左边一个图标，右边 content（占满剩下的宽度）。 */
    private fun row(activity: Activity, kind: Icon.Kind, content: View): View {
        val dp = { v: Int -> Ui.dp(activity, v) }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                ImageView(activity).apply {
                    setImageDrawable(Icon(kind, INK, dp(24)))
                    scaleType = ImageView.ScaleType.CENTER
                },
                LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(18) }
            )
            addView(content, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
    }
}
