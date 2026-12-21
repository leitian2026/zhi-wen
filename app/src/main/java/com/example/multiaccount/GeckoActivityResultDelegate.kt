package com.example.multiaccount

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentSender
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import java.lang.ref.WeakReference

/**
 * 将 GeckoView 的 FIDO2 PendingIntent 交给当前 Activity 启动，并把系统结果返回 GeckoView。
 * 不持有 Activity 强引用；认证只在用户触发 WebAuthn 时发生。
 */
internal class GeckoActivityResultDelegate(activity: Activity) : GeckoRuntime.ActivityDelegate {
    private val activityRef = WeakReference(activity)
    private var pendingRequestCode = INVALID_REQUEST_CODE
    private var pendingResult: GeckoResult<Intent>? = null
    private var nextRequestCode = FIRST_REQUEST_CODE

    override fun onStartActivityForResult(intent: PendingIntent): GeckoResult<Intent> {
        val activity = activityRef.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            return failedResult(IllegalStateException("Browser activity is unavailable"))
        }
        if (pendingResult != null) {
            return failedResult(IllegalStateException("A FIDO authentication request is already pending"))
        }

        val requestCode = nextRequestCode
        nextRequestCode = if (nextRequestCode >= LAST_REQUEST_CODE) FIRST_REQUEST_CODE else nextRequestCode + 1
        val result = GeckoResult<Intent>()
        pendingRequestCode = requestCode
        pendingResult = result

        try {
            activity.startIntentSenderForResult(intent.intentSender, requestCode, null, 0, 0, 0)
        } catch (error: ActivityNotFoundException) {
            clearPending()
            result.completeExceptionally(error)
        } catch (error: IntentSender.SendIntentException) {
            clearPending()
            result.completeExceptionally(error)
        }
        return result
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != pendingRequestCode) return false

        val result = pendingResult
        clearPending()
        if (resultCode == Activity.RESULT_OK && data != null) {
            result?.complete(data)
        } else {
            result?.completeExceptionally(
                IllegalStateException("FIDO authentication activity did not return a successful result")
            )
        }
        return true
    }

    private fun clearPending() {
        pendingRequestCode = INVALID_REQUEST_CODE
        pendingResult = null
    }

    private fun failedResult(error: Throwable): GeckoResult<Intent> =
        GeckoResult<Intent>().also { it.completeExceptionally(error) }

    private companion object {
        const val INVALID_REQUEST_CODE = -1
        const val FIRST_REQUEST_CODE = 0x5A00
        const val LAST_REQUEST_CODE = 0x5AFF
    }
}
