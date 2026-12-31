package com.tungsten.fcl.util

import android.content.Context
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.service.GameDownloadService
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fclcore.task.Schedulers
import com.tungsten.fclcore.task.TaskExecutor
import com.tungsten.fclcore.task.TaskListener
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 棍木启动器 · 后台游戏下载管理。
 * 下载任务在应用进程内独立运行，前台服务负责常驻通知（状态 + 一键停止）。
 * 采样线程每 2 秒统计一次 .minecraft 增量字节与估算总量，通过监听器推给加载页与通知。
 */
object BackgroundGameDownload {

    enum class State { IDLE, RUNNING, SUCCESS, FAILED }

    data class Snapshot(
        val state: State,
        val versionId: String?,
        val message: String?,
        val cancelled: Boolean = false,
        val downloadedBytes: Long = 0,
        val totalBytes: Long = 0,
        val percent: Int = 0
    )

    @Volatile
    private var executor: TaskExecutor? = null

    @Volatile
    private var snapshot = Snapshot(State.IDLE, null, null)

    private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()
    private var sampler: java.util.concurrent.ScheduledExecutorService? = null

    fun current(): Snapshot = snapshot

    fun addListener(listener: (Snapshot) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Snapshot) -> Unit) {
        listeners.remove(listener)
    }

    private fun updateAndNotify(update: (Snapshot) -> Snapshot) {
        snapshot = update(snapshot)
        notifyListeners()
    }

    private fun notifyListeners() {
        listeners.forEach { runCatching { it(snapshot) } }
    }

    /**
     * 请求后台下载原版 Minecraft。返回 false 表示已有任务在跑。
     */
    fun requestDownload(context: Context, versionId: String): Boolean {
        if (snapshot.state == State.RUNNING) return false
        try {
            return startDownloadInternal(context, versionId)
        } catch (e: Exception) {
            // 构建任务或启动服务失败：转为失败状态，由界面提示重试，绝不让流程崩溃
            com.tungsten.fclcore.util.Logging.LOG.warning("BackgroundGameDownload: start failed: $e")
            executor = null
            stopSampling()
            updateAndNotify {
                it.copy(
                    state = State.FAILED,
                    versionId = versionId,
                    message = e.javaClass.simpleName + (e.message?.let { m -> ": $m" } ?: "")
                )
            }
            return true
        }
    }

    private fun startDownloadInternal(context: Context, versionId: String): Boolean {
        val profile = Profiles.getSelectedProfile()
        val repo = profile.getDependency().getGameRepository()
                as? com.tungsten.fclcore.game.DefaultGameRepository
                ?: throw IllegalStateException("game repository unavailable")
        val builder = profile.getDependency().gameBuilder()
        builder.name(versionId)
        builder.gameVersion(versionId)
        val task = builder.buildAsync()
        val baseline = GameDownloadProgress.sizeOfDir(repo.getBaseDirectory())
        snapshot = Snapshot(State.RUNNING, versionId, null)
        notifyListeners()
        GameDownloadService.ensureRunning(context)
        startSampling(repo, baseline)
        Schedulers.androidUIThread().execute {
            val ex = task.executor(object : TaskListener() {
                override fun onStop(success: Boolean, finished: TaskExecutor) {
                    executor = null
                    stopSampling()
                    if (success) {
                        runCatching {
                            Profiles.getSelectedProfile().repository.refreshVersions()
                            Profiles.getSelectedProfile().selectedVersion = versionId
                        }
                        updateAndNotify { it.copy(state = State.SUCCESS, percent = 100) }
                    } else {
                        val err = finished.exception
                        val cancelled = finished.isCancelled ||
                                err is java.util.concurrent.CancellationException
                        val msg = when {
                            cancelled -> null
                            err != null -> err.javaClass.simpleName +
                                    (err.message?.let { ": $it" } ?: "")
                            else -> "unknown"
                        }
                        updateAndNotify { it.copy(state = State.FAILED, message = msg, cancelled = cancelled) }
                    }
                }
            })
            executor = ex
            ex.start()
        }
        return true
    }

    private fun startSampling(repo: com.tungsten.fclcore.game.DefaultGameRepository, baseline: Long) {
        stopSampling()
        val pool = Executors.newSingleThreadScheduledExecutor()
        sampler = pool
        pool.scheduleWithFixedDelay({
            try {
                val downloaded = (GameDownloadProgress.sizeOfDir(repo.getBaseDirectory()) - baseline).coerceAtLeast(0)
                var total = 0L
                var percent = 0
                val versionId = snapshot.versionId ?: return@scheduleWithFixedDelay
                GameDownloadProgress.estimateVersionBytes(repo, versionId)?.let {
                    total = it
                    percent = ((downloaded * 100) / it).toInt().coerceIn(0, 99)
                }
                updateAndNotify { it.copy(downloadedBytes = downloaded, totalBytes = total, percent = percent) }
            } catch (_: Exception) {
                // 采样失败不影响下载本身
            }
        }, 2, 2, TimeUnit.SECONDS)
    }

    private fun stopSampling() {
        runCatching { sampler?.shutdownNow() }
        sampler = null
    }

    fun cancel() {
        runCatching { executor?.cancel() }
    }

    /** 主界面空状态按钮入口：跳转到「启动，我的世界」确认页。 */
    fun openDownloadFlow(activity: android.app.Activity) {
        val intent = android.content.Intent(activity, com.tungsten.fcl.activity.DownloadFlowActivity::class.java)
        activity.startActivity(intent)
    }

    /** 兼容入口：后台开始下载并提示（不再阻塞界面）。 */
    fun requestOrToast(activity: android.app.Activity, versionId: String) {
        val ok = requestDownload(activity, versionId)
        val res = if (ok) R.string.bg_download_started else R.string.bg_download_already
        Toast.makeText(
            activity,
            activity.getString(res, versionId),
            Toast.LENGTH_SHORT
        ).show()
    }
}
