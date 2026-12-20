package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 环境首页：每个卡片代表独立的 GeckoView 存储环境。 */
class MainActivity : Activity() {

    private lateinit var store: EnvStore
    private lateinit var listContainer: LinearLayout
    private lateinit var countText: TextView
    private var envs: List<Env> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = EnvStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
        }
        Ui.applyInsets(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 18), Ui.dp(context, 16), Ui.dp(context, 14))
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heading.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.rgb(25, 35, 45))
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        })
        heading.addView(TextView(this).apply {
            text = "独立环境 · 多账号同时在线"
            setTextColor(Color.rgb(115, 125, 137))
            textSize = 13f
        })
        header.addView(heading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val more = actionButton("⋮") {
            // 点击首页右上角菜单后再创建菜单，不在首页常驻扩展管理入口。
        }.apply {
            textSize = 26f
            contentDescription = "更多选项"
            setOnClickListener { anchor ->
                PopupMenu(this@MainActivity, anchor, Gravity.END).apply {
                    menu.add(0, 1, 0, "扩展管理")
                    menu.add(0, 2, 1, "设置")
                    setOnMenuItemClickListener { item ->
                        when (item.itemId) {
                            1 -> startActivity(Intent(this@MainActivity, ExtensionsActivity::class.java))
                            2 -> startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                        }
                        true
                    }
                }.show()
            }
        }
        header.addView(more)
        root.addView(header)

        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), Ui.dp(context, 12))
        }
        summary.addView(TextView(this).apply {
            text = "浏览环境"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(35, 45, 58))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        countText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(100, 110, 122))
        }
        summary.addView(countText)
        root.addView(summary)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 16), Ui.dp(context, 24))
        }
        scroll.addView(listContainer)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 10), Ui.dp(context, 16), Ui.dp(context, 12))
            setBackgroundColor(Color.WHITE)
        }
        bottom.addView(TextView(this).apply {
            text = "每个环境的数据彼此隔离"
            textSize = 12f
            setTextColor(Color.rgb(110, 120, 132))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(actionButton("＋ 新建环境") { onAdd() }.apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(35, 105, 190))
            textSize = 14f
        })
        root.addView(bottom)

        setContentView(root)
        Ui.lightSystemBarIcons(window)
        reload()
    }

    override fun onResume() {
        super.onResume()
        if (::store.isInitialized && ::listContainer.isInitialized) reload()
    }

    private fun reload() {
        envs = store.load()
        listContainer.removeAllViews()
        countText.text = "${envs.size} 个环境"
        if (envs.isEmpty()) {
            val empty = panel()
            empty.gravity = Gravity.CENTER
            empty.addView(TextView(this).apply {
                text = "还没有浏览环境"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(45, 55, 68))
            })
            empty.addView(TextView(this).apply {
                text = "创建一个环境，登录你的第一个账号"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(125, 135, 148))
                setPadding(0, Ui.dp(context, 8), 0, 0)
            })
            listContainer.addView(empty, cardParams())
            return
        }

        envs.forEachIndexed { index, env ->
            val card = panel().apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setOnClickListener { openEnv(env) }
                setOnLongClickListener { showMenu(env); true }
            }
            val badge = TextView(this).apply {
                text = "E${index + 1}"
                gravity = Gravity.CENTER
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(35, 105, 190))
                setBackgroundColor(Color.rgb(230, 240, 252))
            }
            card.addView(badge, LinearLayout.LayoutParams(Ui.dp(this, 46), Ui.dp(this, 46)))
            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 4), 0)
            }
            details.addView(TextView(this).apply {
                text = env.name
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(35, 45, 58))
                maxLines = 1
            })
            details.addView(TextView(this).apply {
                text = env.lastUrl ?: "尚未访问网站"
                textSize = 12f
                setTextColor(Color.rgb(125, 135, 148))
                maxLines = 1
            })
            card.addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(TextView(this).apply {
                text = "›"
                textSize = 26f
                setTextColor(Color.rgb(150, 160, 172))
            })
            listContainer.addView(card, cardParams())
        }
    }

    private fun cardParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = Ui.dp(this@MainActivity, 10) }

    private fun panel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 16), Ui.dp(context, 16), Ui.dp(context, 16), Ui.dp(context, 16))
        setBackgroundColor(Color.WHITE)
        elevation = Ui.dp(context, 2).toFloat()
    }

    private fun actionButton(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 20f
        setTextColor(Color.rgb(45, 55, 68))
        setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 12), Ui.dp(context, 8))
        setOnClickListener { action() }
    }

    private fun onAdd() {
        promptName("新建环境", "环境 ${envs.size + 1}") { name ->
            store.add(name)
            reload()
        }
    }

    private fun openEnv(env: Env) {
        startActivity(Intent(this, BrowserActivity::class.java)
            .putExtra(BrowserActivity.EXTRA_ID, env.id)
            .putExtra(BrowserActivity.EXTRA_NAME, env.name))
    }

    private fun showMenu(env: Env) {
        AlertDialog.Builder(this)
            .setTitle(env.name)
            .setItems(arrayOf("重命名", "删除")) { _, which ->
                if (which == 0) promptName("重命名", env.name) { name ->
                    store.rename(env.id, name)
                    reload()
                } else confirmDelete(env)
            }
            .show()
    }

    private fun confirmDelete(env: Env) {
        AlertDialog.Builder(this)
            .setTitle("删除环境")
            .setMessage("删除“${env.name}”会清除该环境里所有登录状态和网站数据，且无法恢复。")
            .setPositiveButton("删除") { _, _ ->
                store.remove(env.id)
                Gecko.runtime(this).storageController.clearDataForSessionContext(env.id)
                reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptName(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply { setText(initial); setSelection(text.length) }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("确定") { _, _ ->
                input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk)
            }
            .setNegativeButton("取消", null).show()
    }
}
