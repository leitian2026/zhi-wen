package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 当前浏览器账号的密码管理页。 */
class PasswordsActivity : Activity() {
    private lateinit var accountId: String
    private lateinit var rows: LinearLayout
    private lateinit var searchInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        accountId = intent.getStringExtra(EXTRA_ACCOUNT_ID) ?: run { finish(); return }
        val account = EnvStore(this).load().firstOrNull { it.id == accountId } ?: run { finish(); return }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
        }
        Ui.applyInsets(root)

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(text("‹", 27f, Color.DKGRAY).apply {
            setPadding(0, 0, Ui.dp(context, 18), 0)
            setOnClickListener { finish() }
            contentDescription = "返回"
        })
        header.addView(text("密码管理 · " + account.name, 19f, Color.DKGRAY, true))
        root.addView(header)

        searchInput = EditText(this).apply {
            hint = "搜索网站或用户名"
            setSingleLine(true)
            textSize = 15f
            setTextColor(Color.rgb(35, 45, 58))
            setPadding(Ui.dp(context, 14), 0, Ui.dp(context, 14), 0)
            setBackgroundColor(Color.WHITE)
        }
        root.addView(searchInput, LinearLayout.LayoutParams(-1, Ui.dp(this, 48)).apply {
            setMargins(Ui.dp(this@PasswordsActivity, 16), Ui.dp(this@PasswordsActivity, 12), Ui.dp(this@PasswordsActivity, 16), 0)
        })

        val scroll = ScrollView(this)
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 16))
        }
        scroll.addView(rows)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(text("＋ 添加密码", 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(context, 15), 0, Ui.dp(context, 15))
            setBackgroundColor(Color.rgb(35, 105, 190))
            setOnClickListener { edit(null) }
        }, LinearLayout.LayoutParams(-1, -2))

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
            override fun afterTextChanged(s: Editable?) = Unit
        })

        setContentView(root)
        Ui.lightSystemBarIcons(window)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (::rows.isInitialized) refresh()
    }

    private fun refresh() {
        rows.removeAllViews()
        val query = if (::searchInput.isInitialized) searchInput.text.toString().trim() else ""
        val data = PasswordVault.list(this, accountId).filter {
            query.isBlank() ||
                it.origin.contains(query, ignoreCase = true) ||
                it.username.contains(query, ignoreCase = true)
        }

        if (data.isEmpty()) {
            val message = if (query.isBlank()) {
                "暂无密码。登录网站并确认保存后，密码会显示在这里。"
            } else {
                "没有找到匹配的登录信息。"
            }
            rows.addView(text(message, 14f, Color.GRAY).apply {
                setPadding(Ui.dp(context, 4), Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 12))
            })
            return
        }

        for (item in data) {
            val host = try {
                java.net.URI(item.origin).host ?: item.origin
            } catch (_: Exception) {
                item.origin
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(context, 14), Ui.dp(context, 12), Ui.dp(context, 14), Ui.dp(context, 10))
                setBackgroundColor(Color.WHITE)
            }
            card.addView(text(host, 15f, Color.rgb(35, 45, 58), true))
            card.addView(text(item.username, 13f, Color.GRAY).apply {
                setPadding(0, Ui.dp(context, 3), 0, Ui.dp(context, 8))
            })

            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
            actions.addView(actionText("查看") { showDetails(item) })
            actions.addView(actionText("复制密码") { copy("password", item.password, "密码已复制") })
            actions.addView(actionText("编辑") { edit(item) })
            actions.addView(actionText("删除") { confirmDelete(item) })
            card.addView(actions)
            rows.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = Ui.dp(this@PasswordsActivity, 8)
            })
        }
    }

    private fun showDetails(item: SavedLogin) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 22), Ui.dp(context, 8), Ui.dp(context, 22), 0)
        }
        content.addView(text("用户名", 12f, Color.GRAY))
        content.addView(text(item.username, 15f, Color.rgb(35, 45, 58)).apply {
            setPadding(0, Ui.dp(context, 3), 0, Ui.dp(context, 12))
        })
        content.addView(text("密码", 12f, Color.GRAY))
        content.addView(text(item.password, 15f, Color.rgb(35, 45, 58)).apply {
            setPadding(0, Ui.dp(context, 3), 0, Ui.dp(context, 8))
        })
        AlertDialog.Builder(this)
            .setTitle(item.origin)
            .setView(content)
            .setPositiveButton("复制用户名") { _, _ -> copy("username", item.username, "用户名已复制") }
            .setNeutralButton("复制密码") { _, _ -> copy("password", item.password, "密码已复制") }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun copy(label: String, value: String, message: String) {
        val manager = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun edit(item: SavedLogin?) {
        val site = EditText(this).apply {
            hint = "网站地址，例如 https://example.com"
            setSingleLine()
            setText(item?.origin ?: "")
        }
        val user = EditText(this).apply {
            hint = "用户名"
            setSingleLine()
            setText(item?.username ?: "")
        }
        val pass = EditText(this).apply {
            hint = "密码"
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(item?.password ?: "")
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0)
            addView(site)
            addView(user)
            addView(pass)
        }
        AlertDialog.Builder(this)
            .setTitle(if (item == null) "添加密码" else "编辑密码")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                try {
                    PasswordVault.save(
                        this,
                        accountId,
                        site.text.toString().trim(),
                        user.text.toString(),
                        pass.text.toString(),
                        item?.guid ?: java.util.UUID.randomUUID().toString()
                    )
                    refresh()
                } catch (_: Exception) {
                    Toast.makeText(this, "保存失败，请检查网站地址、用户名和密码", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(item: SavedLogin) {
        AlertDialog.Builder(this)
            .setTitle("删除密码")
            .setMessage("删除 " + item.origin + " 的登录信息？")
            .setPositiveButton("删除") { _, _ ->
                PasswordVault.delete(this, accountId, item.id)
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun actionText(label: String, onClick: () -> Unit) = text(label, 13f, Color.rgb(35, 105, 190)).apply {
        setPadding(Ui.dp(context, 9), Ui.dp(context, 6), Ui.dp(context, 9), Ui.dp(context, 6))
        setOnClickListener { onClick() }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }

    companion object {
        const val EXTRA_ACCOUNT_ID = "password_account_id"
    }
}
