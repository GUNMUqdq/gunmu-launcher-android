package com.tungsten.fcl.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.tungsten.fcl.R
import com.tungsten.fcl.util.BackgroundGameDownload

/**
 * 棍木启动器 · 后台游戏下载前台服务。
 * 下载期间保持常驻通知（状态 + 停止按钮），结束后发出完成/失败通知并自动退出。
 * 实际任务在 [BackgroundGameDownload] 中执行，与本服务同进程。
 */
class GameDownloadService : Service() {

    companion object {
        private const val CHANNEL_ID = "gunmu_download"
        private const val ONGOING_NOTIFICATION_ID = 0x4D56
        private const val SUMMARY_NOTIFICATION_ID = 0x4D57
        private const val ACTION_CANCEL = "com.tungsten.fcl.download.CANCEL"

        /** 下载开始后调用，把服务拉成前台服务以保证下载期间不被系统回收。 */
        fun ensureRunning(context: Context) {
            val intent = Intent(context, GameDownloadService::class.java)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
            }
        }
    }

    private var notificationManager: NotificationManager? = null
    private var foreground = false
    private val stateListener: (BackgroundGameDownload.Snapshot) -> Unit = { snapshot ->
        runCatching { onUpdate(snapshot) }
    }

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        createChannel()
        BackgroundGameDownload.addListener(stateListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            BackgroundGameDownload.cancel()
        }
        // 前台服务契约：先展示通知再判断内容，避免 5 秒超时崩溃。
        // Android 14+ 要求声明类型（manifest 中为 dataSync）；若系统仍拒绝，则退化为普通进程内下载，
        // 不能让启动服务失败把整个流程带崩。
        try {
            ServiceCompat.startForeground(
                this,
                ONGOING_NOTIFICATION_ID,
                buildOngoingNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
            foreground = true
        } catch (e: Exception) {
            com.tungsten.fclcore.util.Logging.LOG.warning(
                "GameDownloadService: foreground start failed, continue in-process: " + e
            )
            foreground = false
        }
        onUpdate(BackgroundGameDownload.current())
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        BackgroundGameDownload.removeListener(stateListener)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onUpdate(snapshot: BackgroundGameDownload.Snapshot) {
        when (snapshot.state) {
            BackgroundGameDownload.State.RUNNING ->
                if (foreground) {
                    notificationManager?.notify(ONGOING_NOTIFICATION_ID, buildOngoingNotification())
                }
            BackgroundGameDownload.State.SUCCESS -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
                postSummaryNotification(
                    getString(R.string.bg_download_success_title),
                    getString(R.string.bg_download_success, snapshot.versionId ?: ""),
                    false
                )
                stopSelf()
            }
            BackgroundGameDownload.State.FAILED -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
                val text = if (snapshot.cancelled) {
                    getString(R.string.bg_download_cancelled)
                } else {
                    getString(
                        R.string.bg_download_failed,
                        snapshot.message ?: getString(R.string.bg_download_unknown_error)
                    )
                }
                postSummaryNotification(
                    getString(R.string.bg_download_failed_title),
                    text,
                    !snapshot.cancelled
                )
                stopSelf()
            }
            BackgroundGameDownload.State.IDLE -> { }
        }
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.bg_download_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        notificationManager?.createNotificationChannel(channel)
    }

    private fun buildOngoingNotification(): Notification {
        val cancelIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, GameDownloadService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snapshot = BackgroundGameDownload.current()
        val downloaded = com.tungsten.fcl.util.GameDownloadProgress.formatBytes(snapshot.downloadedBytes)
        val text = if (snapshot.totalBytes > 0) {
            getString(
                R.string.flow_progress_with_total,
                downloaded,
                com.tungsten.fcl.util.GameDownloadProgress.formatBytes(snapshot.totalBytes),
                snapshot.percent
            )
        } else {
            getString(R.string.flow_progress_no_total, downloaded)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.bg_download_title, snapshot.versionId ?: ""))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, snapshot.percent.coerceIn(0, 100), snapshot.totalBytes <= 0)
            .addAction(0, getString(R.string.bg_download_action_cancel), cancelIntent)
            .build()
    }

    private fun postSummaryNotification(title: String, text: String, highPriority: Boolean) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(
                if (highPriority) android.R.drawable.stat_notify_error
                else android.R.drawable.stat_sys_download_done
            )
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(if (highPriority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching {
            notificationManager?.notify(SUMMARY_NOTIFICATION_ID, notification)
        }
    }
}
