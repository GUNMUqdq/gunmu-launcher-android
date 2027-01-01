package com.tungsten.fcl.activity

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import com.tungsten.fcl.R
import com.tungsten.fcl.util.AuthorConfig
import com.tungsten.fcl.util.BackgroundGameDownload
import com.tungsten.fcl.util.GameDownloadProgress
import com.tungsten.fcllibrary.component.FCLActivity

/**
 * 棍木启动器 · 三角洲风格游戏下载加载页。
 * 点击「下载」后直接进入本页：全屏视频背景 + 左下状态与字节进度 + 右下大百分比 + 底部进度条。
 * 下载完成后自动进入游戏；右上角「先不下载」会停止后台下载任务并返回启动器。
 */
class DownloadFlowActivity : FCLActivity() {

    private var mediaPlayer: MediaPlayer? = null
    private var launched = false

    private val prefs by lazy { getSharedPreferences("launcher", Context.MODE_PRIVATE) }

    private val listener: (BackgroundGameDownload.Snapshot) -> Unit = { snapshot ->
        if (!isFinishing && !isDestroyed) {
            runCatching { render(snapshot) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_download_flow)
        findViewById<TextView>(R.id.flow_brand_title).text = AuthorConfig.title(this)

        setupVideo()
        updateMuteLabel()
        findViewById<TextView>(R.id.flow_mute).setOnClickListener {
            val next = !isMuted()
            prefs.edit().putBoolean("videoBackgroundMuted", next).apply()
            applyMute()
        }
        findViewById<TextView>(R.id.flow_skip).setOnClickListener {
            // 记住用户「先不下载」的选择：后续启动页不再强制拉回下载页
            prefs.edit().putBoolean(BackgroundGameDownload.PREF_SKIP_AUTO_DOWNLOAD, true).apply()
            if (BackgroundGameDownload.current().state == BackgroundGameDownload.State.RUNNING) {
                BackgroundGameDownload.cancel(this)
            }
            openMain(autoLaunch = false)
        }
        findViewById<TextView>(R.id.flow_retry).setOnClickListener {
            findViewById<TextView>(R.id.flow_retry).visibility = View.GONE
            prefs.edit().putBoolean(BackgroundGameDownload.PREF_SKIP_AUTO_DOWNLOAD, false).apply()
            findViewById<ProgressBar>(R.id.flow_bar).progress = 0
            findViewById<TextView>(R.id.flow_percent).text = "0.0%"
            if (!BackgroundGameDownload.retry(this@DownloadFlowActivity)) {
                render(BackgroundGameDownload.current())
            }
        }

        BackgroundGameDownload.addListener(listener)
        if (BackgroundGameDownload.current().state == BackgroundGameDownload.State.IDLE) {
            // 首次进入自动开始下载；若已被用户取消或失败，则停留在当前状态由用户选择重试或离开，不自动重下
            BackgroundGameDownload.requestDownload(this, DEFAULT_VERSION)
        }
        render(BackgroundGameDownload.current())
    }

    override fun onResume() {
        super.onResume()
        try {
            if (mediaPlayer == null) setupVideo()
            else if (mediaPlayer?.isPlaying == false) mediaPlayer?.start()
        } catch (_: Exception) {
            mediaPlayer = null
        }
    }

    override fun onDestroy() {
        BackgroundGameDownload.removeListener(listener)
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        super.onDestroy()
    }

    private fun render(snapshot: BackgroundGameDownload.Snapshot) {
        val status = findViewById<TextView>(R.id.flow_status)
        val bytesView = findViewById<TextView>(R.id.flow_bytes)
        val etaView = findViewById<TextView>(R.id.flow_eta)
        val percentView = findViewById<TextView>(R.id.flow_percent)
        val bar = findViewById<ProgressBar>(R.id.flow_bar)
        val retry = findViewById<TextView>(R.id.flow_retry)
        val skip = findViewById<TextView>(R.id.flow_skip)
        etaView.visibility = View.GONE

        when (snapshot.state) {
            BackgroundGameDownload.State.RUNNING -> {
                skip.text = getString(R.string.flow_skip_short)
                retry.visibility = View.GONE
                val pct = snapshot.percentFloat.coerceIn(0f, 100f)
                percentView.text = String.format(java.util.Locale.US, "%.1f%%", pct)
                bar.progress = (pct * 10f).toInt().coerceIn(0, 1000)
                status.text = when {
                    !snapshot.detail.isNullOrBlank() ->
                        getString(R.string.flow_status_downloading_detail, snapshot.detail)
                    snapshot.connectingMs > 500L && snapshot.host.isNotBlank() ->
                        getString(
                            R.string.flow_status_connecting,
                            snapshot.host,
                            (snapshot.connectingMs / 1000L).toString()
                        )
                    else -> getString(R.string.flow_status_downloading)
                }
                val d = GameDownloadProgress.formatBytes(snapshot.downloadedBytes)
                val speed = BackgroundGameDownload.formatSpeed(snapshot.speedBytesPerSec)
                bytesView.text = if (snapshot.totalBytes > 0L) {
                    getString(
                        R.string.flow_bytes_total_speed,
                        d,
                        GameDownloadProgress.formatBytes(snapshot.totalBytes),
                        speed
                    )
                } else {
                    getString(R.string.flow_bytes_speed, d, speed)
                }
                if (snapshot.etaSeconds >= 0L) {
                    etaView.text = getString(R.string.flow_eta_remaining, formatEta(snapshot.etaSeconds))
                    etaView.visibility = View.VISIBLE
                }
            }

            BackgroundGameDownload.State.SUCCESS -> {
                skip.text = getString(R.string.flow_back_launcher)
                retry.visibility = View.GONE
                percentView.text = "100.0%"
                bar.progress = 1000
                status.text = getString(R.string.flow_status_starting)
                bytesView.text = getString(
                    R.string.flow_bytes_done,
                    GameDownloadProgress.formatBytes(snapshot.downloadedBytes)
                )
                if (!launched) {
                    launched = true
                    percentView.postDelayed({
                        if (!isFinishing && !isDestroyed) openMain(autoLaunch = true)
                    }, 700)
                }
            }

            BackgroundGameDownload.State.FAILED -> {
                skip.text = getString(R.string.flow_back_launcher)
                launched = false
                percentView.text = "0.0%"
                bar.progress = 0
                retry.text = getString(R.string.flow_retry_button)
                retry.visibility = View.VISIBLE
                status.text = if (snapshot.cancelled) {
                    getString(R.string.flow_retry_after_cancel)
                } else {
                    getString(
                        R.string.flow_retry_after_fail,
                        snapshot.message ?: getString(R.string.bg_download_unknown_error)
                    )
                }
                bytesView.text = getString(
                    R.string.flow_bytes_partial,
                    GameDownloadProgress.formatBytes(snapshot.downloadedBytes)
                )
            }

            BackgroundGameDownload.State.IDLE -> {
                skip.text = getString(R.string.flow_back_launcher)
                percentView.text = "0.0%"
                bar.progress = 0
                status.text = getString(R.string.flow_status_downloading)
                retry.visibility = View.VISIBLE
            }
        }
    }

    private fun formatEta(seconds: Long): String {
        val s = seconds.coerceIn(0L, 86399L)
        val hours = s / 3600
        val minutes = (s % 3600) / 60
        val secs = s % 60
        return when {
            hours > 0 -> getString(R.string.flow_eta_hours, hours, minutes)
            minutes > 0 -> getString(R.string.flow_eta_minutes, minutes, secs)
            else -> getString(R.string.flow_eta_seconds, secs.coerceAtLeast(1L))
        }
    }

    private fun openMain(autoLaunch: Boolean) {
        val intent = Intent(this@DownloadFlowActivity, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (autoLaunch) putExtra("auto_launch", true)
        }
        startActivity(intent)
        finish()
    }

    private fun setupVideo() {
        try {
            val video = findViewById<VideoView>(R.id.flow_video)
            video.setVideoURI(
                Uri.parse("android.resource://$packageName/${R.raw.gunmu_default_wallpaper}")
            )
            video.setOnPreparedListener { mp ->
                mediaPlayer = mp
                mp.isLooping = true
                fitVideo(mp.videoWidth, mp.videoHeight)
                applyMute()
                video.start()
            }
            video.setOnErrorListener { _, _, _ -> true }
        } catch (_: Exception) {
        }
    }

    private fun fitVideo(vw: Int, vh: Int) {
        if (vw <= 0 || vh <= 0) return
        val dm = resources.displayMetrics
        val scale = maxOf(dm.widthPixels.toFloat() / vw, dm.heightPixels.toFloat() / vh)
        val video = findViewById<VideoView>(R.id.flow_video)
        val lp = video.layoutParams
        lp.width = (vw * scale).toInt()
        lp.height = (vh * scale).toInt()
        video.layoutParams = lp
        video.translationX = (dm.widthPixels - lp.width) / 2f
        video.translationY = (dm.heightPixels - lp.height) / 2f
    }

    private fun isMuted(): Boolean = prefs.getBoolean("videoBackgroundMuted", true)

    private fun applyMute() {
        mediaPlayer?.let {
            try {
                val vol = if (isMuted()) 0f else 0.8f
                it.setVolume(vol, vol)
            } catch (_: Exception) {
                mediaPlayer = null
            }
        }
        updateMuteLabel()
    }

    private fun updateMuteLabel() {
        findViewById<TextView>(R.id.flow_mute).text =
            getString(if (isMuted()) R.string.splash_mute_off else R.string.splash_mute_on)
    }

    companion object {
        const val DEFAULT_VERSION = "26.4.1"
    }
}
