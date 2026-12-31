package com.tungsten.fcl.util

import android.content.Context
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.service.GameDownloadService
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fclcore.task.Schedulers
import com.tungsten.fclcore.task.TaskExecutor
import com.tungsten.fclcore.task.TaskListener
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 棍木启动器 · 后台游戏下载管理。
 * 让「下载 26.4」等原版下载脱离弹窗阻塞：任务在应用进程内继续跑，
 * 前台服务负责常驻通知（显示状态 + 一键停止），用户可以继续使用启动器。
 */
object BackgroundGameDownload {

    enum class State { IDLE, RUNNING, SUCCESS, FAILED }

    data class Snapshot(
        val state: State,
        val versionId: String?,
        val message: String?,
        val cancelled: Boolean = false
    )

    @Volatile
    private var executor: TaskExecutor? = null

    @Volatile
    private var snapshot = Snapshot(State.IDLE, null, null)

    private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()

    fun current(): Snapshot = snapshot

    fun addListener(listener: (Snapshot) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Snapshot) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.forEach { runCatching { it(snapshot) } }
    }

    /**
     * 请求后台下载原版 Minecraft。返回 false 表示已有任务在跑。
     */
    fun requestDownload(context: Context, versionId: String): Boolean {
        if (snapshot.state == State.RUNNING) return false
        val profile = Profiles.getSelectedProfile()
        val builder = profile.getDependency().gameBuilder()
        builder.name(versionId)
        builder.gameVersion(versionId)
        val task = builder.buildAsync()
        snapshot = Snapshot(State.RUNNING, versionId, null)
        notifyListeners()
        GameDownloadService.ensureRunning(context)
        Schedulers.androidUIThread().execute {
            val ex = task.executor(object : TaskListener() {
                override fun onStop(success: Boolean, finished: TaskExecutor) {
                    executor = null
                    if (success) {
                        runCatching {
                            Profiles.getSelectedProfile().repository.refreshVersions()
                            Profiles.getSelectedProfile().selectedVersion = versionId
                        }
                        snapshot = Snapshot(State.SUCCESS, versionId, null)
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
                        snapshot = Snapshot(State.FAILED, versionId, msg, cancelled)
                    }
                    notifyListeners()
                }
            })
            executor = ex
            ex.start()
        }
        return true
    }

    fun cancel() {
        runCatching { executor?.cancel() }
    }

    /** 主界面空状态按钮入口：占用中提示，不弹阻塞对话框。 */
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
