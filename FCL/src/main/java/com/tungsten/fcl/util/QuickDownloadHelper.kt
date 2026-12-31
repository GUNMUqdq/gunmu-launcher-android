package com.tungsten.fcl.util

import android.app.Activity
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fcl.ui.TaskDialog
import com.tungsten.fclcore.task.Schedulers
import com.tungsten.fclcore.task.TaskExecutor
import com.tungsten.fclcore.task.TaskListener
import com.tungsten.fclcore.util.Logging
import com.tungsten.fcllibrary.component.dialog.FCLAlertDialog
import java.util.concurrent.CancellationException
import java.util.logging.Level

/**
 * 棍木启动器：一键安装原版 Minecraft 的公共入口。
 * 启动页「选择版本」与主界面空状态「下载 26.4」共用，避免重复维护下载任务链。
 */
object QuickDownloadHelper {
    private const val DEFAULT_VERSION = "26.4.1"

    fun download264(activity: Activity, onDone: () -> Unit = {}) {
        installVanillaVersion(activity, DEFAULT_VERSION, onDone = onDone)
    }

    fun installVanillaVersion(
        activity: Activity,
        versionId: String,
        onStatus: (String) -> Unit = {},
        onDone: () -> Unit = {}
    ) {
        try {
            val profile = Profiles.getSelectedProfile()
            val builder = profile.getDependency().gameBuilder()
            builder.name(versionId)
            builder.gameVersion(versionId)
            val task = builder.buildAsync()
            onStatus(activity.getString(R.string.splash_download_installing))
            val pane = TaskDialog(activity, TaskCancellationAction { dlg -> dlg.dismiss() })
            pane.setTitle(activity.getString(R.string.splash_download_installing))
            Schedulers.androidUIThread().execute {
                val executor = task.executor(object : TaskListener() {
                    override fun onStop(success: Boolean, executor: TaskExecutor) {
                        Schedulers.androidUIThread().execute {
                            runCatching { pane.dismiss() }
                            if (activity.isFinishing || activity.isDestroyed) return@execute
                            if (success) {
                                runCatching {
                                    Profiles.getSelectedProfile().repository.refreshVersions()
                                    Profiles.getSelectedProfile().selectedVersion = versionId
                                }
                                FCLAlertDialog.Builder(activity).apply {
                                    setAlertLevel(FCLAlertDialog.AlertLevel.INFO)
                                    setCancelable(false)
                                    setMessage(activity.getString(R.string.splash_download_done))
                                    setPositiveButton(activity.getString(com.tungsten.fcl.R.string.dialog_positive)) { onDone() }
                                    create().show()
                                }
                            } else {
                                val e = executor.exception
                                if (e == null || e is CancellationException) {
                                    Toast.makeText(activity, R.string.splash_download_cancelled, Toast.LENGTH_SHORT).show()
                                    onDone()
                                } else {
                                    runCatching {
                                        Logging.LOG.log(Level.WARNING, "GunMu download Minecraft failed", e)
                                    }
                                    val detail = buildString {
                                        append(activity.getString(R.string.splash_download_failed))
                                        append("\n")
                                        append(e.javaClass.name)
                                        if (e.message != null) append(": ").append(e.message)
                                        var cause = e.cause
                                        var depth = 0
                                        while (cause != null && depth < 2) {
                                            append("\nCaused by: ").append(cause.javaClass.name)
                                            if (cause.message != null) append(": ").append(cause.message)
                                            cause = cause.cause
                                            depth++
                                        }
                                        append("\n")
                                        append(e.stackTrace.take(6).joinToString("\n") { "  at $it" })
                                    }
                                    FCLAlertDialog.Builder(activity).apply {
                                        setAlertLevel(FCLAlertDialog.AlertLevel.ALERT)
                                        setCancelable(false)
                                        setMessage(detail + "\n\n" + activity.getString(R.string.splash_download_retry_hint))
                                        setPositiveButton(activity.getString(R.string.splash_download_retry)) {
                                            installVanillaVersion(activity, versionId, onStatus, onDone)
                                        }
                                        setNegativeButton(activity.getString(R.string.splash_download_later)) { onDone() }
                                        create().show()
                                    }
                                }
                            }
                        }
                    }
                })
                pane.setExecutor(executor)
                pane.show()
                executor.start()
            }
        } catch (e: Exception) {
            Toast.makeText(
                activity,
                activity.getString(R.string.splash_download_failed) + ": " + e.message,
                Toast.LENGTH_LONG
            ).show()
            onDone()
        }
    }
}
