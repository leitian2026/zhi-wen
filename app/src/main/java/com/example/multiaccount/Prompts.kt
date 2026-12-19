package com.example.multiaccount

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import java.io.File

/**
 * 网页的 alert / confirm / prompt、下拉选择框、文件选择、离开页面确认。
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
        val prompt: GeckoSession.PromptDelegate.FilePrompt,
        val reply: Reply
    )

    private class Leaf(val choice: GeckoSession.PromptDelegate.ChoicePrompt.Choice, val label: String)

    private var pendingFile: PendingFile? = null

    private fun usable() = !activity.isFinishing && !activity.isDestroyed

    private fun newResult() = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()

    private fun titleOf(prompt: GeckoSession.PromptDelegate.BasePrompt, fallback: String): String =
        prompt.title?.takeIf { it.isNotBlank() } ?: fallback

    /** titleOf：没有标题时对话框用的标题（一般是当前网站的域名）。 */
    fun delegate(fallbackTitle: () -> String): GeckoSession.PromptDelegate =
        object : GeckoSession.PromptDelegate {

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

            override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (!usable() || pendingFile != null) return null
                // 上一次选的文件拷贝在缓存里，网页早已读完，这里清掉
                File(activity.cacheDir, UPLOAD_DIR).deleteRecursively()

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
                pendingFile = PendingFile(prompt, Reply(result))
                return result
            }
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
        val pending = pendingFile ?: return true
        pendingFile = null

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
            pending.reply.send { pending.prompt.dismiss() }
            return true
        }

        // GeckoView 读不了 content:// 地址（官方 bug 1875732 的做法：先拷成缓存文件，再给 file:// 地址）。
        // 拷贝放后台线程，只在用户选了文件之后做一次。
        val app = activity.applicationContext
        Thread {
            val files = copyToCache(app, uris)
            Handler(Looper.getMainLooper()).post {
                if (files.isEmpty()) {
                    pending.reply.send { pending.prompt.dismiss() }
                } else {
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

    private fun copyToCache(app: android.content.Context, uris: List<Uri>): List<File> {
        val files = ArrayList<File>()
        for ((i, uri) in uris.withIndex()) {
            try {
                var name: String? = null
                app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) name = c.getString(0) }
                val safe = (name ?: uri.lastPathSegment ?: "file")
                    .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    .ifBlank { "file" }
                // 每个文件放在自己的子目录里，保证网页看到的文件名就是原名
                val dir = File(File(app.cacheDir, UPLOAD_DIR), i.toString())
                dir.mkdirs()
                val out = File(dir, safe)
                app.contentResolver.openInputStream(uri)?.use { input ->
                    out.outputStream().use { input.copyTo(it) }
                } ?: continue
                files.add(out)
            } catch (e: Exception) {
                // 这个文件读不了就跳过
            }
        }
        return files
    }

    companion object {
        const val REQ_FILE = 4711
        private const val UPLOAD_DIR = "uploads"
    }
}
