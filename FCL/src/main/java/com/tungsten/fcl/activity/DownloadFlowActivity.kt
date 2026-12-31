package com.tungsten.fcl.activity

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.util.BackgroundGameDownload
import com.tungsten.fcl.util.GameDownloadProgress
import com.tungsten.fcllibrary.component.FCLActivity

/**
 * 棍木启动器 · 「启动，我的世界」确认页与下载加载页。
 * 没有游戏版本时进入：先展示确认页（大按钮「启动，我的世界」），
 * 点击后转为加载页，底部实时显示字节级进度（已下载 / 共约 / 百分比），
 * 下载完成后自动进入游戏（回主页并触发启动）。
 */
class DownloadFlowActivity : FCLActivity() {

    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var statusView: TextView
    private lateinit var confirmButton: TextView
    private lateinit var stopButton: TextView

    private val listener: (BackgroundGameDownload.Snapshot) -> Unit = { snapshot ->
        if (!isFinishing && !isDestroyed) {
            runCatching { render(snapshot) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_download_flow)
        titleView = findViewById(R.id.flow_title)
        subtitleView = findViewById(R.id.flow_subtitle)
        progressBar = findViewById(R.id.flow_progress_bar)
        progressText = findViewById(R.id.flow_progress_text)
        statusView = findViewById(R.id.flow_status)
        confirmButton = findViewById(R.id.flow_confirm)
        stopButton = findViewById(R.id.flow_stop)

        confirmButton.setOnClickListener {
            val ok = BackgroundGameDownload.requestDownload(this@DownloadFlowActivity, DEFAULT_VERSION)
            if (!ok) {
                // 已有任务在跑：直接进入进度页
                showProgressMode()
            }
            render(BackgroundGameDownload.current())
        }
        stopButton.setOnClickListener {
            BackgroundGameDownload.cancel()
            Toast.makeText(this@DownloadFlowActivity, R.string.bg_download_cancelled, Toast.LENGTH_SHORT).show()
        }
        // 首次进入可以先不下载，直接进启动器
        findViewById<TextView>(R.id.flow_skip).setOnClickListener {
            startActivity(
                Intent(this@DownloadFlowActivity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
            finish()
        }

        BackgroundGameDownload.addListener(listener)
        render(BackgroundGameDownload.current())
    }

    override fun onDestroy() {
        BackgroundGameDownload.removeListener(listener)
        super.onDestroy()
    }

    private fun showProgressMode() {
        progressBar.visibility = View.VISIBLE
        progressText.visibility = View.VISIBLE
        statusView.visibility = View.VISIBLE
        stopButton.visibility = View.VISIBLE
        confirmButton.visibility = View.GONE
        findViewById<TextView>(R.id.flow_skip).visibility = View.GONE
    }

    private fun showConfirmMode(message: String? = null) {
        progressBar.visibility = View.GONE
        progressText.visibility = View.GONE
        statusView.visibility = View.GONE
        stopButton.visibility = View.GONE
        confirmButton.visibility = View.VISIBLE
        findViewById<TextView>(R.id.flow_skip).visibility = View.VISIBLE
        confirmButton.text = getString(R.string.flow_confirm_button)
        subtitleView.text = message ?: getString(R.string.flow_confirm_subtitle)
        titleView.text = getString(R.string.flow_confirm_title)
    }

    private fun render(snapshot: BackgroundGameDownload.Snapshot) {
        when (snapshot.state) {
            BackgroundGameDownload.State.IDLE -> showConfirmMode()

            BackgroundGameDownload.State.RUNNING -> {
                showProgressMode()
                val downloaded = GameDownloadProgress.formatBytes(snapshot.downloadedBytes)
                val total = snapshot.totalBytes
                progressText.text = if (total > 0) {
                    getString(
                        R.string.flow_progress_with_total,
                        downloaded,
                        GameDownloadProgress.formatBytes(total),
                        snapshot.percent
                    )
                } else {
                    getString(R.string.flow_progress_no_total, downloaded)
                }
                statusView.text = getString(R.string.flow_status_downloading)
                progressBar.progress = snapshot.percent
            }

            BackgroundGameDownload.State.SUCCESS -> {
                showProgressMode()
                progressBar.progress = 100
                progressText.text = getString(R.string.flow_progress_with_total,
                    GameDownloadProgress.formatBytes(snapshot.downloadedBytes),
                    GameDownloadProgress.formatBytes(snapshot.totalBytes), 100)
                statusView.text = getString(R.string.flow_status_starting)
                stopButton.visibility = View.GONE
                confirmButton.visibility = View.GONE
                // 短暂展示完成后启动游戏（回主页并自动触发启动）
                confirmButton.postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
                    val intent = Intent(this@DownloadFlowActivity, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra("auto_launch", true)
                    }
                    startActivity(intent)
                    finish()
                }, 700)
            }

            BackgroundGameDownload.State.FAILED -> {
                showConfirmMode(
                    if (snapshot.cancelled) getString(R.string.flow_retry_after_cancel)
                    else getString(
                        R.string.flow_retry_after_fail,
                        snapshot.message ?: getString(R.string.bg_download_unknown_error)
                    )
                )
            }
        }
    }

    companion object {
        const val DEFAULT_VERSION = "26.4.1"
    }
}
