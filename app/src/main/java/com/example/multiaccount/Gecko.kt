package com.example.multiaccount

import android.content.Context
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtensionController

/**
 * GeckoRuntime 每个进程只能创建一次，这里按需懒创建：
 * 只有打开某个环境，或删除环境要清数据时才会创建。
 */
object Gecko {
    @Volatile
    private var runtime: GeckoRuntime? = null

    fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        synchronized(this) {
            runtime?.let { return it }
            val created = GeckoRuntime.create(context.applicationContext)
            PasswordVault.initialize(context.applicationContext)
            created.settings.setLoginAutofillEnabled(true)
            // 忽略网站 viewport 中的 user-scalable=no，允许用户在所有网站双指缩放。
            created.settings.setForceUserScalableEnabled(true)
            created.setAutocompleteStorageDelegate(PasswordVault.storageDelegate)
            // 诊断模式开着时，网页控制台信息写进系统日志（默认关，关时没有任何额外开销）
            if (BrowserPrefs.diagnostics(context.applicationContext)) {
                created.settings.setConsoleOutputEnabled(true)
            }
            runtime = created
            return created
        }
    }
}

/** 全浏览器共用的 WebExtension 管理器；不要按账号创建独立 controller。 */
object BrowserExtensions {
    fun controller(context: Context): WebExtensionController =
        Gecko.runtime(context.applicationContext).webExtensionController
}
