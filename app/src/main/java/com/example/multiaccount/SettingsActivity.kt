package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 浏览器设置页。 */
class SettingsActivity : Activity() {

    private lateinit var searchValue: TextView
    private lateinit var homeValue: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
        }
        Ui.applyInsets(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(itemText("‹", 26f, Color.rgb(35, 45, 58)).apply {
            setPadding(0, 0, Ui.dp(context, 16), 0)
            setOnClickListener { finish() }
        })
        header.addView(itemText("设置", 21f, Color.rgb(35, 45, 58), true))
        root.addView(header)

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 18), Ui.dp(context, 16), Ui.dp(context, 24))
        }
        content.addView(sectionTitle("常规"))
        searchValue = itemText("", 13f, Color.rgb(120, 130, 142))
        content.addView(settingRow("默认搜索引擎", "选择在地址栏搜索时使用的服务", searchValue) {
            chooseSearchEngine()
        })
        homeValue = itemText("", 13f, Color.rgb(120, 130, 142))
        content.addView(settingRow("新环境的起始页", "新建环境首次打开时显示的页面", homeValue) {
            chooseHome()
        })
        content.addView(sectionTitle("隐私与隔离"))
        content.addView(infoCard(
            "独立存储环境",
            "每个环境使用独立的 GeckoView contextId，Cookie、网站存储和缓存互相隔离。"
        ))
        content.addView(infoCard(
            "删除环境",
            "在首页长按环境卡片并选择“删除”，该环境的登录状态和网站数据会一并清除。"
        ))
        content.addView(sectionTitle("关于"))
        content.addView(infoCard("多账号浏览器", "基于 GeckoView（Firefox 内核）构建。"))
        content.addView(TextView(this).apply {
            text = "版本 0.1.1"
            textSize = 12f
            setTextColor(Color.rgb(135, 145, 157))
            setPadding(Ui.dp(context, 4), Ui.dp(context, 10), 0, 0)
        })
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        Ui.lightSystemBarIcons(window)
        refreshValues()
    }

    private fun refreshValues() {
        searchValue.text = when (BrowserPrefs.searchEngine(this)) {
            "google" -> "Google"
            "duckduckgo" -> "DuckDuckGo"
            else -> "Bing"
        }
        homeValue.text = if (BrowserPrefs.openHome(this)) "搜索引擎首页" else "空白页"
    }

    private fun chooseSearchEngine() {
        val labels = arrayOf("Bing", "Google", "DuckDuckGo")
        val values = arrayOf("bing", "google", "duckduckgo")
        val selected = values.indexOf(BrowserPrefs.searchEngine(this)).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("默认搜索引擎")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setSearchEngine(this, values[which])
                dialog.dismiss()
                refreshValues()
            }.setNegativeButton("取消", null).show()
    }

    private fun chooseHome() {
        val labels = arrayOf("空白页", "搜索引擎首页")
        val selected = if (BrowserPrefs.openHome(this)) 1 else 0
        AlertDialog.Builder(this).setTitle("新环境的起始页")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                BrowserPrefs.setOpenHome(this, which == 1)
                dialog.dismiss()
                refreshValues()
            }.setNegativeButton("取消", null).show()
    }

    private fun sectionTitle(title: String) = TextView(this).apply {
        text = title
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(90, 105, 122))
        setPadding(Ui.dp(context, 4), Ui.dp(context, 18), 0, Ui.dp(context, 8))
    }

    private fun settingRow(title: String, subtitle: String, value: TextView, action: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
            setBackgroundColor(Color.WHITE)
            isClickable = true
            isFocusable = true
            addView(itemText(title, 16f, Color.rgb(35, 45, 58), true))
            addView(itemText(subtitle, 12f, Color.rgb(125, 135, 148)).apply {
                setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 6))
            })
            addView(value)
            setOnClickListener { action() }
        }.also { it.layoutParams = cardParams() }

    private fun infoCard(title: String, body: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 14))
        setBackgroundColor(Color.WHITE)
        addView(itemText(title, 15f, Color.rgb(35, 45, 58), true))
        addView(itemText(body, 12f, Color.rgb(120, 130, 142)).apply {
            setPadding(0, Ui.dp(context, 6), 0, 0)
        })
        layoutParams = cardParams()
    }

    private fun cardParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = Ui.dp(this@SettingsActivity, 10) }

    private fun itemText(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }
}
