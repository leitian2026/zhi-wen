package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.Autocomplete
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt
import java.io.File
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 网页的 alert / confirm / prompt、下拉选择框、文件选择、离开页面确认、
 * 日期时间选择、颜色选择、HTTP 认证（用户名密码）、POST 重新提交确认、
 * 网页分享、被拦截弹窗的放行确认。
 * 全部由网页触发，弹出系统对话框；没有后台工作。每个提示只回答一次。
 */
class Prompts(private val activity: Activity) {

    private class Reply(private val result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>) {
        private var done = false
        fun send(make: () -> GeckoSession.PromptDelegate.PromptResponse) {
            if (done) return
            done = true
            try {
                result.complete(make())
            } catch (e: Exception) {
                // 提示已经被网页那边取消了，没有可回答的了
            }
        }
    }

    private class PendingFile(
        val session: GeckoSession,
        val prompt: GeckoSession.PromptDelegate.FilePrompt,
        val reply: Reply,
        /** 发起上传的标签自己的缓存目录。 */
        val dir: File
    ) {
        val cancelled = AtomicBoolean(false)
        @Volatile var outputFiles: List<File> = emptyList()
    }

    private class Leaf(val choice: GeckoSession.PromptDelegate.ChoicePrompt.Choice, val label: String)

    private var pendingFile: PendingFile? = null
    /** 上个进程遗留的上传缓存在第一次选文件时清一次，启动时不做。 */
    private var leftoversCleared = false
    /** 同一时间只显示一个弹窗放行确认框，防止网页连续弹。 */
    private var popupAsking = false

    /** Activity 销毁或上传流程失效时，尽快停止临时文件复制并回收已生成文件。 */
    fun cancelPendingFile(session: GeckoSession? = null) {
        val pending = pendingFile ?: return
        if (session != null && pending.session !== session) return
        pending.cancelled.set(true)
        pending.outputFiles.forEach { file ->
            try { file.delete() } catch (_: Exception) { }
        }
        pending.dir.deleteRecursively()
        pendingFile = null
        pending.reply.send { pending.prompt.dismiss() }
    }

    /** 每个标签一个上传缓存目录：一个标签选文件不会删掉或覆盖别的标签（别的账号）已选的文件。 */
    private fun uploadDir(key: String) = File(File(activity.cacheDir, UPLOAD_DIR), key)

    /** 标签的会话关闭时调用：停掉它还没完成的复制，删掉它的缓存文件。 */
    fun releaseUploads(key: String) {
        if (pendingFile?.dir?.parentFile?.name == key) cancelPendingFile()
        uploadDir(key).deleteRecursively()
    }

    private fun usable() = !activity.isFinishing && !activity.isDestroyed

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private fun newResult() = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()

    private fun titleOf(prompt: GeckoSession.PromptDelegate.BasePrompt, fallback: String): String =
        prompt.title?.takeIf { it.isNotBlank() } ?: fallback

    /** titleOf：没有标题时对话框用的标题（一般是当前网站的域名）。 */
    fun delegate(
        fallbackTitle: () -> String,
        isCurrent: (GeckoSession) -> Boolean,
        accountId: () -> String,
        uploadKey: String
    ): GeckoSession.PromptDelegate =
        object : GeckoSession.PromptDelegate {

            /** 本会话里用户拒绝过的弹窗网址，不再重复问。 */
            private val deniedPopups = HashSet<String>()

            override fun onSharePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.SharePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable() || !isCurrent(session)) return null
                val body = listOfNotNull(prompt.text, prompt.uri)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString("\n")
                    .ifBlank { prompt.title.orEmpty() }
                if (body.isBlank()) {
                    return GeckoResult.fromValue(
                        prompt.confirm(GeckoSession.PromptDelegate.SharePrompt.Result.FAILURE)
                    )
                }
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, body)
                prompt.title?.takeIf { it.isNotBlank() }?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
                // 系统分享面板不回报用户最后有没有发出去，能打开就算成功
                val code = try {
                    activity.startActivity(Intent.createChooser(send, "分享"))
                    GeckoSession.PromptDelegate.SharePrompt.Result.SUCCESS
                } catch (e: Exception) {
                    GeckoSession.PromptDelegate.SharePrompt.Result.FAILURE
                }
                return GeckoResult.fromValue(prompt.confirm(code))
            }

            override fun onPopupPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.PopupPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                val target = prompt.targetUri.orEmpty()
                if (!usable() || !isCurrent(session) || popupAsking || target in deniedPopups) {
                    return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY))
                }
                val result = newResult()
                val reply = Reply(result)
                popupAsking = true
                val deny = {
                    deniedPopups.add(target)
                    reply.send { prompt.confirm(AllowOrDeny.DENY) }
                }
                AlertDialog.Builder(activity)
                    .setTitle("已拦截弹出窗口")
                    .setMessage(
                        "${fallbackTitle()} 想打开新窗口" +
                            if (target.isBlank()) "。" else "：\n${target.take(200)}"
                    )
                    .setPositiveButton("允许打开") { _, _ -> reply.send { prompt.confirm(AllowOrDeny.ALLOW) } }
                    .setNegativeButton("拦截") { _, _ -> deny() }
                    .setOnCancelListener { deny() }
                    .setOnDismissListener { popupAsking = false }
                    .show()
                return result
            }

            override fun onAlertPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable()) return null
                val result = newResult()
                val reply = Reply(result)
                AlertDialog.Builder(activity)
                    .setTitle(titleOf(prompt, fallbackTitle()))
                    .setMessage(prompt.message ?: "")
                    .setPositiveButton("确定") { _, _ -> reply.send { prompt.dismiss() } }
                    .setOnCancelListener { reply.send { prompt.dismiss() } }
                    .show()
                return result
            }

            override fun onButtonPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ButtonPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable()) return null
                val result = newResult()
                val reply = Reply(result)
                AlertDialog.Builder(activity)
                    .setTitle(titleOf(prompt, fallbackTitle()))
                    .setMessage(prompt.message ?: "")
                    .setPositiveButton("确定") { _, _ ->
                        reply.send { prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE) }
                    }
                    .setNegativeButton("取消") { _, _ ->
                        reply.send { prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE) }
                    }
                    .setOnCancelListener { reply.send { prompt.dismiss() } }
                    .show()
                return result
            }

            override fun onTextPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.TextPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable()) return null
                val result = newResult()
                val reply = Reply(result)
                val input = EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    setText(prompt.defaultValue ?: "")
                    setSelection(text.length)
                }
                val box = FrameLayout(activity)
                val pad = (activity.resources.displayMetrics.density * 20).toInt()
                box.setPadding(pad, pad / 2, pad, 0)
                box.addView(input)
                AlertDialog.Builder(activity)
                    .setTitle(titleOf(prompt, fallbackTitle()))
                    .setMessage(prompt.message ?: "")
                    .setView(box)
                    .setPositiveButton("确定") { _, _ ->
                        reply.send { prompt.confirm(input.text.toString()) }
                    }
                    .setNegativeButton("取消") { _, _ -> reply.send { prompt.dismiss() } }
                    .setOnCancelListener { reply.send { prompt.dismiss() } }
                    .show()
                return result
            }

            override fun onBeforeUnloadPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.BeforeUnloadPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable()) return null
                val result = newResult()
                val reply = Reply(result)
                AlertDialog.Builder(activity)
                    .setTitle("离开此页面？")
                    .setMessage("你所做的更改可能不会保存。")
                    .setPositiveButton("离开") { _, _ -> reply.send { prompt.confirm(AllowOrDeny.ALLOW) } }
                    .setNegativeButton("留下") { _, _ -> reply.send { prompt.confirm(AllowOrDeny.DENY) } }
                    .setOnCancelListener { reply.send { prompt.confirm(AllowOrDeny.DENY) } }
                    .show()
                return result
            }

            override fun onChoicePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ChoicePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable()) return null
                val leaves = ArrayList<Leaf>()
                flatten(prompt.choices, "", leaves)
                if (leaves.isEmpty()) return null
                val result = newResult()
                val reply = Reply(result)
                val labels = Array(leaves.size) { leaves[it].label }
                val builder = AlertDialog.Builder(activity)
                    .setTitle(prompt.message?.takeIf { it.isNotBlank() } ?: fallbackTitle())
                    .setOnCancelListener { reply.send { prompt.dismiss() } }
                if (prompt.type == GeckoSession.PromptDelegate.ChoicePrompt.Type.MULTIPLE) {
                    val checked = BooleanArray(leaves.size) { leaves[it].choice.selected }
                    builder
                        .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                            checked[which] = isChecked
                        }
                        .setPositiveButton("确定") { _, _ ->
                            val ids = ArrayList<String>()
                            for (i in leaves.indices) if (checked[i]) ids.add(leaves[i].choice.id)
                            reply.send { prompt.confirm(ids.toTypedArray()) }
                        }
                        .setNegativeButton("取消") { _, _ -> reply.send { prompt.dismiss() } }
                } else {
                    val selected = leaves.indexOfFirst { it.choice.selected }
                    builder.setSingleChoiceItems(labels, selected) { dialog, which ->
                        reply.send { prompt.confirm(leaves[which].choice.id) }
                        dialog.dismiss()
                    }
                }
                builder.show()
                return result
            }

            override fun onRepostConfirmPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.RepostConfirmPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable()) return null
                val result = newResult()
                val reply = Reply(result)
                AlertDialog.Builder(activity)
                    .setTitle("重新提交表单？")
                    .setMessage("刷新或返回这个页面会再次发送你之前提交的数据（比如再次下单、再次发帖）。")
                    .setPositiveButton("重新提交") { _, _ -> reply.send { prompt.confirm(AllowOrDeny.ALLOW) } }
                    .setNegativeButton("取消") { _, _ -> reply.send { prompt.confirm(AllowOrDeny.DENY) } }
                    .setOnCancelListener { reply.send { prompt.confirm(AllowOrDeny.DENY) } }
                    .show()
                return result
            }


            override fun onLoginSave(
                session: GeckoSession,
                request: GeckoSession.PromptDelegate.AutocompleteRequest<Autocomplete.LoginSaveOption>
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable() || request.options.isEmpty()) return null
                val saveAccountId = accountId().takeIf { it.isNotBlank() } ?: return null
                val result = newResult()
                val reply = Reply(result)
                val options = request.options
                val labels = Array(options.size) { i ->
                    val login = options[i].value
                    if (login.username.isBlank()) login.origin else "${login.username} · ${login.origin}"
                }
                val builder = AlertDialog.Builder(activity)
                    .setTitle(if (options.size == 1 && PasswordVault.hasGuid(activity, saveAccountId, options[0].value.guid)) "更新网站密码" else "保存网站密码")
                    .setMessage(if (options.size == 1) {
                        val login = options[0].value
                        buildString {
                            append("网站：").append(login.origin)
                            append("\n账号：").append(login.username.ifBlank { "未识别" })
                            if (PasswordVault.hasGuid(activity, saveAccountId, login.guid)) {
                                append("\n确认后将更新该账号已保存的密码。")
                            } else {
                                append("\n是否将登录信息加密保存在当前浏览器账号中？")
                            }
                            if (options[0].hint == Autocomplete.SaveOption.Hint.LOW_CONFIDENCE) {
                                append("\n注意：此表单可能不是登录表单，请确认账号信息无误。")
                            }
                            if (options[0].hint == Autocomplete.SaveOption.Hint.GENERATED) {
                                append("\n这是网站生成的密码，请确认后保存。")
                            }
                        }
                    } else {
                        "选择要保存的登录信息；确认后会加密保存在当前浏览器账号中。"
                    })
                    .setOnCancelListener { reply.send { request.dismiss() } }
                fun confirmSave(option: Autocomplete.LoginSaveOption) {
                    reply.send {
                        // 绑定来源标签的账号；StorageDelegate 只认这次确认产生的绑定。
                        PasswordVault.associateSaveAccount(option.value, saveAccountId)
                        request.confirm(option)
                    }
                }
                if (options.size == 1) {
                    builder.setPositiveButton("保存") { _, _ -> confirmSave(options[0]) }
                        .setNegativeButton("不保存") { _, _ -> reply.send { request.dismiss() } }
                } else {
                    builder.setItems(labels) { _, which -> confirmSave(options[which]) }
                        .setNegativeButton("不保存") { _, _ -> reply.send { request.dismiss() } }
                }
                builder.show()
                return result
            }

            override fun onLoginSelect(
                session: GeckoSession,
                request: GeckoSession.PromptDelegate.AutocompleteRequest<Autocomplete.LoginSelectOption>
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable() || request.options.isEmpty()) return null
                val result = newResult()
                val reply = Reply(result)
                val options = request.options
                val labels = Array(options.size) { i ->
                    val login = options[i].value
                    val user = login.username.ifBlank { "未识别用户名" }
                    val host = try { java.net.URI(login.origin).host ?: login.origin } catch (_: Exception) { login.origin }
                    val realm = login.httpRealm?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                    "$user · $host$realm"
                }
                AlertDialog.Builder(activity)
                    .setTitle("选择要填入的账号")
                    .setMessage("此网站保存了多组登录信息。选择后会同时填入对应的用户名和密码。")
                    .setItems(labels) { _, which -> reply.send { request.confirm(options[which]) } }
                    .setNegativeButton("取消") { _, _ -> reply.send { request.dismiss() } }
                    .setOnCancelListener { reply.send { request.dismiss() } }
                    .show()
                return result
            }

            override fun onAuthPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AuthPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable()) return null
                val result = newResult()
                val reply = Reply(result)
                val opts = prompt.authOptions
                val onlyPassword =
                    (opts.flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD) != 0
                val user = EditText(activity).apply {
                    hint = "用户名"
                    inputType = InputType.TYPE_CLASS_TEXT
                    setText(opts.username ?: "")
                }
                val pass = EditText(activity).apply {
                    hint = "密码"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    setText(opts.password ?: "")
                }
                val box = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(10), dp(20), 0)
                    if (!onlyPassword) addView(user)
                    addView(pass)
                }
                val unencrypted =
                    opts.level == GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Level.NONE
                val message = listOfNotNull(
                    prompt.message?.takeIf { it.isNotBlank() },
                    if (unencrypted) "注意：这个连接没有加密，用户名和密码可能被他人看到。" else null
                ).joinToString("\n\n")
                val builder = AlertDialog.Builder(activity)
                    .setTitle(titleOf(prompt, fallbackTitle()))
                    .setView(box)
                    .setPositiveButton("登录") { _, _ ->
                        reply.send {
                            if (onlyPassword) prompt.confirm(pass.text.toString())
                            else prompt.confirm(user.text.toString(), pass.text.toString())
                        }
                    }
                    .setNegativeButton("取消") { _, _ -> reply.send { prompt.dismiss() } }
                    .setOnCancelListener { reply.send { prompt.dismiss() } }
                if (message.isNotEmpty()) builder.setMessage(message)
                builder.show()
                return result
            }

            override fun onColorPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ColorPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable()) return null
                val result = newResult()
                val reply = Reply(result)
                var picked = normalizeColor(prompt.defaultValue) ?: "#000000"
                val preview = View(activity).apply { setBackgroundColor(Color.parseColor(picked)) }
                val hex = EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    setText(picked)
                    setSelection(text.length)
                }
                hex.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        val c = normalizeColor(s?.toString()) ?: return
                        picked = c
                        preview.setBackgroundColor(Color.parseColor(c))
                    }
                })
                val swatches = prompt.predefinedValues
                    ?.mapNotNull { normalizeColor(it) }
                    ?.distinct()
                    ?.take(16)
                    ?.takeIf { it.isNotEmpty() }
                    ?: COLOR_CHOICES
                val box = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(10), dp(20), 0)
                }
                box.addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)))
                for (rowColors in swatches.chunked(8)) {
                    val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                    for (c in rowColors) {
                        line.addView(
                            swatch(c) {
                                hex.setText(c)
                                hex.setSelection(hex.text.length)
                            },
                            LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                                setMargins(dp(2), dp(6), dp(2), 0)
                            }
                        )
                    }
                    box.addView(line)
                }
                box.addView(hex)
                AlertDialog.Builder(activity)
                    .setTitle(titleOf(prompt, "选择颜色"))
                    .setView(box)
                    .setPositiveButton("确定") { _, _ -> reply.send { prompt.confirm(picked) } }
                    .setNegativeButton("取消") { _, _ -> reply.send { prompt.dismiss() } }
                    .setOnCancelListener { reply.send { prompt.dismiss() } }
                    .show()
                return result
            }

            override fun onDateTimePrompt(
                session: GeckoSession,
                prompt: DateTimePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable()) return null
                val result = newResult()
                val reply = Reply(result)
                val cal = initialCalendar(prompt.defaultValue)
                val y = cal.get(Calendar.YEAR)
                val m0 = cal.get(Calendar.MONTH)
                val d = cal.get(Calendar.DAY_OF_MONTH)
                val h = cal.get(Calendar.HOUR_OF_DAY)
                val mi = cal.get(Calendar.MINUTE)
                val cancel = { reply.send { prompt.dismiss() } }
                when (prompt.type) {
                    DateTimePrompt.Type.TIME ->
                        pickTime(h, mi, { hh, mm ->
                            reply.send { prompt.confirm(String.format(Locale.US, "%02d:%02d", hh, mm)) }
                        }, cancel)
                    DateTimePrompt.Type.DATETIME_LOCAL ->
                        pickDate(prompt, y, m0, d, { yy, mm, dd ->
                            pickTime(h, mi, { hh, mn ->
                                reply.send {
                                    prompt.confirm(
                                        String.format(Locale.US, "%04d-%02d-%02dT%02d:%02d", yy, mm + 1, dd, hh, mn)
                                    )
                                }
                            }, cancel)
                        }, cancel)
                    DateTimePrompt.Type.MONTH ->
                        pickDate(prompt, y, m0, d, { yy, mm, _ ->
                            reply.send { prompt.confirm(String.format(Locale.US, "%04d-%02d", yy, mm + 1)) }
                        }, cancel)
                    DateTimePrompt.Type.WEEK ->
                        pickDate(prompt, y, m0, d, { yy, mm, dd ->
                            reply.send { prompt.confirm(weekValue(yy, mm, dd)) }
                        }, cancel)
                    else ->
                        pickDate(prompt, y, m0, d, { yy, mm, dd ->
                            reply.send {
                                prompt.confirm(String.format(Locale.US, "%04d-%02d-%02d", yy, mm + 1, dd))
                            }
                        }, cancel)
                }
                return result
            }

            override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable() || pendingFile != null) return null
                if (!leftoversCleared) {
                    leftoversCleared = true
                    File(activity.cacheDir, UPLOAD_DIR).deleteRecursively()
                }
                // 每次选择用单独目录：网页有多个上传框时，之前选的文件还要能读到；会话关闭时整个标签目录一起删
                val dir = File(uploadDir(uploadKey), System.nanoTime().toString())

                val intent = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                val types = prompt.mimeTypes?.filter { it.contains('/') } ?: emptyList()
                when {
                    types.isEmpty() -> intent.type = "*/*"
                    types.size == 1 -> intent.type = types[0]
                    else -> {
                        intent.type = "*/*"
                        intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
                    }
                }
                if (prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE) {
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                val result = newResult()
                try {
                    activity.startActivityForResult(intent, REQ_FILE)
                } catch (e: Exception) {
                    return null
                }
                pendingFile = PendingFile(session, prompt, Reply(result), dir)
                return result
            }
        }

    private fun dp(value: Int) = Ui.dp(activity, value)

    private fun swatch(color: String, onClick: () -> Unit): View = View(activity).apply {
        background = GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(6).toFloat()
            setStroke(dp(1), Color.rgb(190, 195, 202))
        }
        setOnClickListener { onClick() }
    }

    /** 只认 #rrggbb（可以不带 #），统一成小写的 #rrggbb；不合格返回 null。 */
    private fun normalizeColor(text: String?): String? {
        val t = text?.trim() ?: return null
        return if (Regex("#?[0-9a-fA-F]{6}").matches(t)) "#" + t.removePrefix("#").lowercase() else null
    }

    /** 从网页给的默认值（日期 / 月 / 周 / 时间 / 日期时间）里读出初始日期和时间，读不出来就用现在。 */
    private fun initialCalendar(value: String?): Calendar {
        val cal = GregorianCalendar()
        val v = value?.trim() ?: return cal
        try {
            Regex("(\\d{4,})-(\\d{2})-(\\d{2})").find(v)?.let {
                cal.set(it.groupValues[1].toInt(), it.groupValues[2].toInt() - 1, it.groupValues[3].toInt())
            }
            Regex("(\\d{2}):(\\d{2})").find(v)?.let {
                cal.set(Calendar.HOUR_OF_DAY, it.groupValues[1].toInt())
                cal.set(Calendar.MINUTE, it.groupValues[2].toInt())
            }
            Regex("^(\\d{4,})-(\\d{2})$").find(v)?.let {
                cal.set(it.groupValues[1].toInt(), it.groupValues[2].toInt() - 1, 1)
            }
            Regex("^(\\d{4,})-W(\\d{2})$").find(v)?.let {
                cal.setWeekDate(it.groupValues[1].toInt(), it.groupValues[2].toInt(), Calendar.MONDAY)
            }
        } catch (e: Exception) {
            // 默认值读不出来就用现在
        }
        return cal
    }

    private fun dateMillis(text: String?): Long? {
        val m = Regex("(\\d{4,})-(\\d{2})-(\\d{2})").find(text ?: return null) ?: return null
        return try {
            GregorianCalendar(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt())
                .timeInMillis
        } catch (e: Exception) {
            null
        }
    }

    /** 周的格式是 yyyy-Www（ISO 周：周一开始，第一周至少 4 天）。 */
    private fun weekValue(y: Int, m0: Int, d: Int): String {
        val c = GregorianCalendar(y, m0, d)
        c.firstDayOfWeek = Calendar.MONDAY
        c.minimalDaysInFirstWeek = 4
        return String.format(Locale.US, "%04d-W%02d", c.weekYear, c.get(Calendar.WEEK_OF_YEAR))
    }

    /** 选日期。点“确定”走 onPicked，其他方式关掉走 onCancel；两者只会有一个被调用。 */
    private fun pickDate(
        prompt: DateTimePrompt,
        y: Int,
        m0: Int,
        d: Int,
        onPicked: (Int, Int, Int) -> Unit,
        onCancel: () -> Unit
    ) {
        var done = false
        val dialog = DatePickerDialog(activity, { _, yy, mm, dd ->
            done = true
            onPicked(yy, mm, dd)
        }, y, m0, d)
        if (prompt.type == DateTimePrompt.Type.DATE || prompt.type == DateTimePrompt.Type.DATETIME_LOCAL) {
            try {
                dateMillis(prompt.minValue)?.let { dialog.datePicker.minDate = it }
                dateMillis(prompt.maxValue)?.let { dialog.datePicker.maxDate = it }
            } catch (e: Exception) {
                // 范围不合法就不限制，网页自己会校验
            }
        }
        dialog.setOnDismissListener { if (!done) onCancel() }
        dialog.show()
    }

    private fun pickTime(h: Int, mi: Int, onPicked: (Int, Int) -> Unit, onCancel: () -> Unit) {
        var done = false
        val dialog = TimePickerDialog(activity, { _, hh, mm ->
            done = true
            onPicked(hh, mm)
        }, h, mi, DateFormat.is24HourFormat(activity))
        dialog.setOnDismissListener { if (!done) onCancel() }
        dialog.show()
    }

    /** 下拉框的选项展开成一层列表：分组标题拼在前面，分隔线和不可选项不显示。 */
    private fun flatten(
        choices: Array<GeckoSession.PromptDelegate.ChoicePrompt.Choice>?,
        prefix: String,
        out: MutableList<Leaf>
    ) {
        if (choices == null) return
        for (c in choices) {
            if (c.separator) continue
            val items = c.items
            if (items != null) {
                flatten(items, prefix + c.label + " · ", out)
                continue
            }
            if (c.disabled) continue
            out.add(Leaf(c, prefix + c.label))
        }
    }

    /** Activity.onActivityResult 转进来：文件选择器返回。 */
    fun onFileResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQ_FILE) return false
        // 复制结束前 pendingFile 要保留：换页面时靠它取消，复制完靠它确认这次上传还有效
        val pending = pendingFile ?: return true

        val uris = ArrayList<Uri>()
        if (resultCode == Activity.RESULT_OK && data != null) {
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
            } else {
                data.data?.let { uris.add(it) }
            }
        }
        if (uris.isEmpty()) {
            pendingFile = null
            pending.reply.send { pending.prompt.dismiss() }
            return true
        }

        // GeckoView 读不了 content:// 地址（官方 bug 1875732 的做法：先拷成缓存文件，再给 file:// 地址）。
        // 拷贝放后台线程，只在用户选了文件之后做一次。
        val app = activity.applicationContext
        Thread {
            val files = copyToCache(app, uris, pending)
            pending.outputFiles = files
            Handler(Looper.getMainLooper()).post {
                val current = !pending.cancelled.get() && pendingFile === pending
                if (current) pendingFile = null
                if (!current || !usable() || files.isEmpty()) {
                    files.forEach { try { it.delete() } catch (_: Exception) { } }
                    pending.reply.send { pending.prompt.dismiss() }
                    if (current && usable()) toast("文件读取失败（可能存储空间不足），未选择任何文件")
                } else {
                    if (files.size < uris.size) toast("${uris.size - files.size} 个文件读取失败，未添加")
                    pending.reply.send {
                        if (files.size == 1) {
                            pending.prompt.confirm(app, Uri.fromFile(files[0]))
                        } else {
                            pending.prompt.confirm(app, Array(files.size) { Uri.fromFile(files[it]) })
                        }
                    }
                }
            }
        }.start()
        return true
    }

    private fun copyToCache(
        app: android.content.Context,
        uris: List<Uri>,
        pending: PendingFile
    ): List<File> {
        val files = ArrayList<File>()
        val buffer = ByteArray(64 * 1024)
        var noticed = false
        for ((i, uri) in uris.withIndex()) {
            if (pending.cancelled.get()) break
            var partial: File? = null
            try {
                var name: String? = null
                var size = 0L
                app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                    ?.use { c ->
                        if (c.moveToFirst()) {
                            name = c.getString(0)
                            if (!c.isNull(1)) size = c.getLong(1)
                        }
                    }
                // 大文件复制要等一会儿：提示一次
                if (!noticed && size >= LARGE_UPLOAD_BYTES) {
                    noticed = true
                    Handler(Looper.getMainLooper()).post {
                        if (!pending.cancelled.get() && usable()) toast("正在准备大文件，请稍候…")
                    }
                }
                val safe = (name ?: uri.lastPathSegment ?: "file")
                    .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    .ifBlank { "file" }
                // 每个文件放在自己的子目录里，保证网页看到的文件名就是原名
                val dir = File(pending.dir, i.toString())
                dir.mkdirs()
                val out = File(dir, safe)
                partial = out
                app.contentResolver.openInputStream(uri)?.use { input ->
                    out.outputStream().use { output ->
                        while (true) {
                            if (pending.cancelled.get()) throw java.io.IOException("upload cancelled")
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                } ?: continue
                if (pending.cancelled.get()) {
                    out.delete()
                    break
                }
                files.add(out)
            } catch (e: Exception) {
                try { partial?.delete() } catch (_: Exception) { }
                // 这个文件读不了就跳过；取消时也删除尚未完成的部分文件。
            }
        }
        return files
    }

    companion object {
        const val REQ_FILE = 4711
        private const val UPLOAD_DIR = "uploads"
        private const val LARGE_UPLOAD_BYTES = 20L * 1024 * 1024
        private val COLOR_CHOICES = listOf(
            "#000000", "#ffffff", "#808080", "#c0c0c0", "#ff0000", "#ff8000", "#ffff00", "#80ff00",
            "#00ff00", "#00ff80", "#00ffff", "#0080ff", "#0000ff", "#8000ff", "#ff00ff", "#ff0080"
        )
    }
}
