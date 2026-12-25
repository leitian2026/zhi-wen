package com.example.multiaccount

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoWebExecutor
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 只保存应用 Context，给后台线程里的联网代码读设置用。 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: App
            private set
    }
}

/**
 * 应用自己发起的请求（图标、翻译、扩展商店、内核更新说明、坚果云）统一走这里。
 * 安全 DNS 开启时用内核解析（和网页同一套 DoH 设置），失败不回退系统 DNS；关闭时用系统 DNS。
 * 这里不缓存解析结果。
 */
object AppNet {
    private const val RESOLVE_TIMEOUT_MS = 6_000L

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = resolve(hostname)
            })
            .connectionPool(ConnectionPool(2, 30, TimeUnit.SECONDS))
            .followSslRedirects(false)
            .build()
    }

    /** 只在后台线程调用（OkHttp 在执行请求的线程上解析）。 */
    private fun resolve(host: String): List<InetAddress> {
        val context = App.instance
        if (!BrowserPrefs.dohEnabled(context)) return Dns.SYSTEM.lookup(host)
        val addresses = try {
            GeckoWebExecutor(runtime(context)).resolve(host).poll(RESOLVE_TIMEOUT_MS)
        } catch (e: Throwable) {
            throw UnknownHostException("安全 DNS 解析失败：$host").apply { initCause(e) }
        }
        if (addresses == null || addresses.isEmpty()) throw UnknownHostException("安全 DNS 解析失败：$host")
        return addresses.toList()
    }

    /** 进程直接恢复到设置等页面时内核可能还没建：内核只能在主线程创建，投递一次并等它。 */
    private fun runtime(context: Context): GeckoRuntime {
        Gecko.existing()?.let { return it }
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                Gecko.runtime(context)
            } finally {
                latch.countDown()
            }
        }
        latch.await(10, TimeUnit.SECONDS)
        return Gecko.existing() ?: throw IllegalStateException("内核未启动")
    }
}
