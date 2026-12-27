package com.example.multiaccount

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * 有下载在进行时的前台服务：只为降低切到后台后进程被系统杀掉的可能，本身不做任何工作。
 * 由 DownloadCenter 在下载开始 / 结束 / 暂停 / 继续时调用 sync。通知内容固定，不随进度刷新。
 */
class DownloadService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "下载", NotificationManager.IMPORTANCE_LOW)
            )
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, BrowserActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("正在下载")
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(ID, notification)
            }
        } catch (e: Exception) {
            stopSelf()
        }
        // 启动期间下载可能已经结束
        if (!DownloadCenter.hasActive()) stopSelf()
        return START_NOT_STICKY
    }

    /** Android 15 起 dataSync 类型有时长上限，到时间必须停；下载线程不受影响。 */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 7301
        private var instance: DownloadService? = null

        /** 主线程。按当前有没有进行中的下载启动或停止服务。 */
        fun sync(app: Context) {
            if (DownloadCenter.hasActive()) {
                // 应用在后台时系统可能不允许启动，忽略即可
                try { app.startForegroundService(Intent(app, DownloadService::class.java)) } catch (e: Exception) { }
            } else {
                // 还没走到 onStartCommand 时不能 stopService，那边会自己停
                instance?.stopSelf()
            }
        }
    }
}
