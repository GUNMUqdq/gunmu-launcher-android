package com.tungsten.fcl.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tungsten.fcl.R
import com.tungsten.fcl.activity.MusicActivity

/**
 * 音乐前台服务：负责后台播放时的常驻通知与通知栏控制（上一首 / 播放暂停 / 下一首 / 关闭）。
 * 实际播放逻辑在 [MusicPlayerManager] 中，与本服务同进程共享。
 */
class MusicService : Service(), MusicPlayerManager.Listener {
    companion object {
        private const val CHANNEL_ID = "gunmu_music"
        private const val NOTIFICATION_ID = 0x4D55
        const val ACTION_TOGGLE = "com.tungsten.fcl.music.TOGGLE"
        const val ACTION_NEXT = "com.tungsten.fcl.music.NEXT"
        const val ACTION_PREVIOUS = "com.tungsten.fcl.music.PREVIOUS"
        const val ACTION_STOP = "com.tungsten.fcl.music.STOP"

        /** 播放开始后调用，把服务拉成前台服务以保证后台不被系统回收。 */
        fun ensureRunning(context: Context) {
            val intent = Intent(context, MusicService::class.java)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
            }
        }
    }

    private var foreground = false
    private var notificationManager: NotificationManager? = null

    override fun onCreate() {
        super.onCreate()
        MusicPlayerManager.init(this)
        MusicPlayerManager.addListener(this)
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> MusicPlayerManager.toggle()
            ACTION_NEXT -> MusicPlayerManager.next()
            ACTION_PREVIOUS -> MusicPlayerManager.previous()
            ACTION_STOP -> {
                MusicPlayerManager.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val state = MusicPlayerManager.state
        if (state == MusicPlayerManager.State.IDLE || state == MusicPlayerManager.State.ERROR) {
            // 没有可播放内容：仍按前台服务契约启动再退出，避免 5 秒超时崩溃。
            startForeground(NOTIFICATION_ID, buildNotification())
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
            stopSelf()
            return START_NOT_STICKY
        }
        updateNotification()
        return START_NOT_STICKY
    }

    override fun onTrackChanged(track: MusicTrack?) {
        updateNotification()
    }

    override fun onStateChanged(state: MusicPlayerManager.State) {
        updateNotification()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        MusicPlayerManager.removeListener(this)
        super.onDestroy()
    }

    private fun updateNotification() {
        val nm = notificationManager ?: return
        val state = MusicPlayerManager.state
        val notification = buildNotification()
        if (state == MusicPlayerManager.State.PLAYING || state == MusicPlayerManager.State.PREPARING) {
            if (!foreground) {
                startForeground(NOTIFICATION_ID, notification)
                foreground = true
            } else {
                nm.notify(NOTIFICATION_ID, notification)
            }
        } else {
            if (foreground) {
                stopForeground(STOP_FOREGROUND_DETACH)
                foreground = false
            }
            nm.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val track = MusicPlayerManager.currentTrack
        val playing = MusicPlayerManager.state == MusicPlayerManager.State.PLAYING ||
                MusicPlayerManager.state == MusicPlayerManager.State.PREPARING
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MusicActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(track?.title ?: getString(R.string.music_title))
            .setContentText(track?.artist ?: "")
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(playing)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(R.drawable.ic_music_prev, getString(R.string.music_previous), actionIntent(ACTION_PREVIOUS, 1))
            .addAction(
                if (playing) R.drawable.ic_music_pause else R.drawable.ic_music_play,
                getString(if (playing) R.string.music_pause else R.string.music_play),
                actionIntent(ACTION_TOGGLE, 2)
            )
            .addAction(R.drawable.ic_music_next, getString(R.string.music_next), actionIntent(ACTION_NEXT, 3))
            .addAction(R.drawable.ic_music_close, getString(R.string.music_stop), actionIntent(ACTION_STOP, 4))
        return builder.build()
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent {
        return PendingIntent.getService(
            this,
            requestCode,
            Intent(this, MusicService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createChannel() {
        val nm = notificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.music_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        channel.description = getString(R.string.music_channel_desc)
        channel.setShowBadge(false)
        nm.createNotificationChannel(channel)
    }
}
