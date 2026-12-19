package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/** 环境列表：点击进入，长按重命名/删除，右上角新建。全部由点击触发，没有后台工作。 */
class MainActivity : Activity() {

    private lateinit var store: EnvStore
    private lateinit var adapter: ArrayAdapter<String>
    private var envs: List<Env> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = EnvStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BAR_COLOR)
        }
        Ui.applyInsets(root)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8))
        }
        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            textSize = 18f
        }
        bar.addView(
            title,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val addButton = Button(this).apply {
            text = "新建环境"
            setOnClickListener { onAdd() }
        }
        bar.addView(addButton)
        root.addView(
            bar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val content = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        val list = ListView(this)
        adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, ArrayList<String>())
        list.adapter = adapter
        val empty = TextView(this).apply {
            text = "还没有环境，点右上角“新建环境”"
            gravity = Gravity.CENTER
            setTextColor(Color.DKGRAY)
        }
        content.addView(
            list,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        content.addView(
            empty,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        list.emptyView = empty
        list.setOnItemClickListener { _, _, position, _ -> openEnv(envs[position]) }
        list.setOnItemLongClickListener { _, _, position, _ ->
            showMenu(envs[position])
            true
        }
        root.addView(
            content,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        setContentView(root)
        Ui.lightSystemBarIcons(window)
        reload()
    }

    private fun reload() {
        envs = store.load()
        adapter.clear()
        adapter.addAll(envs.map { it.name })
    }

    private fun onAdd() {
        promptName("新建环境", "环境 ${envs.size + 1}") { name ->
            store.add(name)
            reload()
        }
    }

    private fun openEnv(env: Env) {
        val intent = Intent(this, BrowserActivity::class.java)
            .putExtra(BrowserActivity.EXTRA_ID, env.id)
            .putExtra(BrowserActivity.EXTRA_NAME, env.name)
        startActivity(intent)
    }

    private fun showMenu(env: Env) {
        AlertDialog.Builder(this)
            .setTitle(env.name)
            .setItems(arrayOf("重命名", "删除")) { _, which ->
                if (which == 0) {
                    promptName("重命名", env.name) { name ->
                        store.rename(env.id, name)
                        reload()
                    }
                } else {
                    confirmDelete(env)
                }
            }
            .show()
    }

    private fun confirmDelete(env: Env) {
        AlertDialog.Builder(this)
            .setTitle("删除环境")
            .setMessage("删除“${env.name}”会清除该环境里所有登录状态和网站数据，且无法恢复。")
            .setPositiveButton("删除") { _, _ -> deleteEnv(env) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deleteEnv(env: Env) {
        store.remove(env.id)
        Gecko.runtime(this).storageController.clearDataForSessionContext(env.id)
        reload()
    }

    private fun promptName(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this)
        input.setText(initial)
        input.setSelection(input.text.length)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("确定") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onOk(name)
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
