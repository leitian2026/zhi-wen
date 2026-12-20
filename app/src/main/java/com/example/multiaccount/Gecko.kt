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
