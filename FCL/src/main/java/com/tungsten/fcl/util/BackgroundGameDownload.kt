package com.tungsten.fcl.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.service.GameDownloadService
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fclcore.fakefx.beans.value.ChangeListener
import com.tungsten.fclcore.task.DownloadStats
import com.tungsten.fclcore.task.FetchTask
import com.tungsten.fclcore.task.FileDownloadTask
import com.tungsten.fclcore.task.Schedulers
import com.tungsten.fclcore.task.Task
import com.tungsten.fclcore.task.TaskExecutor
import com.tungsten.fclcore.task.TaskListener
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * 棍木启动器 · 后台游戏下载管理。
 * 进度百分比来自任务框架实时进度；字节与速度来自目录大小差值每秒采样（实测在真机有效）。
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
        val percent: Int = 0,
        val percentFloat: Float = 0f,
        val detail: String? = null,
        val speedBytesPerSec: Long = 0,
        val activeCount: Long = 0,
        val host: String = "",
        val connectingMs: Long = 0,
        /** 剩余秒数；-1 表示总量或速度尚不可信，UI 应隐藏剩余时间 */
        val etaSeconds: Long = -1L
    )

    private const val DEFAULT_VERSION = "26.4.1"
    const val PREF_SKIP_AUTO_DOWNLOAD = "gunmu_skip_auto_download"

    @Volatile
    private var executor: TaskExecutor? = null

    @Volatile
    private var snapshot = Snapshot(State.IDLE, null, null)

    private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()
    private var sampler: java.util.concurrent.ScheduledExecutorService? = null

    private val taskProgressMap = ConcurrentHashMap<Task<*>, Double>()
    private val progressListeners = ConcurrentHashMap<Task<*>, ChangeListener<Number?>>()
    private val messageListeners = ConcurrentHashMap<Task<*>, ChangeListener<String?>>()
    private val progressLock = Any()

    @Volatile private var currentDetail: String? = null
    @Volatile private var lastPushTime = 0L
    @Volatile private var trustedTotalBytes = 0L
    @Volatile private var nextEstimateTimeMs = 0L
    /** 5 秒滑动窗口内的 (时间戳, 累计字节)，用于计算稳定速度；不再读取全局 DownloadStats.totalBytes */
    private val speedWindow = ArrayDeque<Pair<Long, Long>>()
    private var lastProgressMs = 0L
    private var smoothedSpeed = 0.0
    private var smoothedEta = -1.0
    private var lastEstimateValue = 0L
    private var stableEstimateCount = 0
    private var maxOverallFraction = 0.0

    @Volatile private var sampledBytes = 0L
    @Volatile private var sampledSpeed = 0L

    @Volatile
    private var currentTaskFactory: Supplier<Task<*>>? = null
    @Volatile
    private var selectAfterVersion: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())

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
        val snap = snapshot
        mainHandler.post {
            listeners.forEach { runCatching { it(snap) } }
        }
    }

    private fun buildVanillaTask(versionId: String): Task<*> {
        val profile = Profiles.getSelectedProfile()
        val builder = profile.getDependency().gameBuilder()
        builder.name(versionId)
        builder.gameVersion(versionId)
        return builder.buildAsync()
    }

    fun requestDownload(context: Context, versionId: String): Boolean {
        return startDownloadTask(context, Supplier { buildVanillaTask(versionId) }, versionId, versionId)
    }

    @JvmOverloads
    fun startDownloadTask(
        context: Context,
        taskFactory: Supplier<Task<*>>,
        versionId: String,
        selectAfter: String? = versionId
    ): Boolean {
        if (snapshot.state == State.RUNNING) return false
        context.getSharedPreferences("launcher", Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_SKIP_AUTO_DOWNLOAD, false).apply()
        currentTaskFactory = taskFactory
        selectAfterVersion = selectAfter
        return try {
            runTaskInternal(context, taskFactory.get(), versionId)
        } catch (e: Exception) {
            com.tungsten.fclcore.util.Logging.LOG.warning("BackgroundGameDownload: start failed: $e")
            markStartFailure(versionId, e)
            true
        }
    }

    fun retry(context: Context): Boolean {
        if (snapshot.state == State.RUNNING) return false
        val factory = currentTaskFactory ?: Supplier { buildVanillaTask(snapshot.versionId ?: DEFAULT_VERSION) }
        val target = snapshot.versionId ?: DEFAULT_VERSION
        return startDownloadTask(context, factory, target, selectAfterVersion ?: target)
    }

    private fun markStartFailure(versionId: String, e: Exception) {
        executor = null
        stopSampling()
        updateAndNotify {
            it.copy(
                state = State.FAILED,
                versionId = versionId,
                message = e.javaClass.simpleName + (e.message?.let { m -> ": $m" } ?: ""),
                percentFloat = 0f,
                percent = 0
            )
        }
    }

    private fun clearTaskListeners() {
        progressListeners.forEach { (t, l) -> runCatching { t.progressProperty().removeListener(l) } }
        messageListeners.forEach { (t, l) -> runCatching { t.messageProperty().removeListener(l) } }
        progressListeners.clear()
        messageListeners.clear()
    }

    private fun resetProgressTracking(context: Context) {
        clearTaskListeners()
        synchronized(progressLock) {
            taskProgressMap.clear()
        }
        trustedTotalBytes = 0L
        nextEstimateTimeMs = 0L
        speedWindow.clear()
        lastProgressMs = System.currentTimeMillis()
        smoothedSpeed = 0.0
        smoothedEta = -1.0
        lastEstimateValue = 0L
        stableEstimateCount = 0
        maxOverallFraction = 0.0
        currentDetail = null
        lastPushTime = 0L
        sampledBytes = 0L
        sampledSpeed = 0L
        lastProgressMs = System.currentTimeMillis()
    }

    private fun runTaskInternal(context: Context, task: Task<*>, versionId: String): Boolean {
        val appContext = context.applicationContext ?: context
        resetProgressTracking(appContext)
        snapshot = Snapshot(State.RUNNING, versionId, null, percentFloat = 0f)
        notifyListeners()
        GameDownloadService.ensureRunning(appContext)
        startSampling(appContext)

        Schedulers.androidUIThread().execute {
            val ex = task.executor(object : TaskListener() {
                override fun onReady(t: Task<*>) {
                    synchronized(progressLock) {
                        if (!taskProgressMap.containsKey(t)) taskProgressMap[t] = 0.0
                    }
                }

                override fun onRunning(t: Task<*>) {
                    recordDetail(t)
                }

                override fun onFinished(t: Task<*>) {
                    synchronized(progressLock) { taskProgressMap[t] = 1.0 }
                }

                override fun onStop(success: Boolean, finished: TaskExecutor) {
                    executor = null
                    stopSampling()
                    clearTaskListeners()
                    if (success) {
                        val toSelect = selectAfterVersion ?: versionId
                        runCatching {
                            Profiles.getSelectedProfile().repository.refreshVersions()
                            Profiles.getSelectedProfile().selectedVersion = toSelect
                        }
                        val total = sampledBytes.coerceAtLeast(snapshot.downloadedBytes)
                        updateAndNotify {
                            it.copy(
                                state = State.SUCCESS,
                                percent = 100,
                                percentFloat = 100f,
                                detail = null,
                                downloadedBytes = total,
                                speedBytesPerSec = 0
                            )
                        }
                    } else {
                        if (snapshot.state == State.RUNNING || !snapshot.cancelled) {
                            val err = finished.exception
                            val cancelled = snapshot.cancelled || finished.isCancelled ||
                                    err is java.util.concurrent.CancellationException
                            val msg = when {
                                cancelled -> null
                                err != null -> err.javaClass.simpleName +
                                        (err.message?.let { ": $it" } ?: "")
                                else -> "unknown"
                            }
                            updateAndNotify {
                                it.copy(
                                    state = State.FAILED,
                                    message = msg,
                                    cancelled = cancelled,
                                    speedBytesPerSec = 0
                                )
                            }
                        }
                    }
                }
            })
            executor = ex
            ex.start()
        }
        return true
    }

    /** 汇总当前任务树内所有 FetchTask 的真实写入字节，与其他下载完全隔离 */
    private fun sumTrackedBytes(): Long {
        var sum = 0L
        for (task in taskProgressMap.keys) {
            if (task is FetchTask) sum += task.getDownloadedBytes().coerceAtLeast(0L)
        }
        return sum
    }

    private fun currentFractionLocked(): Double {
        synchronized(progressLock) {
            if (taskProgressMap.isEmpty()) return 0.0
            var sum = 0.0
            for (v in taskProgressMap.values) sum += v
            return (sum / taskProgressMap.size).coerceIn(0.0, 0.999)
        }
    }

    private fun recordDetail(t: Task<*>) {
        try {
            if (t is FileDownloadTask) {
                val name = t.file?.name
                if (!name.isNullOrBlank()) {
                    currentDetail = if (name.length > 48) name.substring(0, 48) + "…" else name
                    return
                }
            }
            val msg = t.messageProperty().get()
            val candidate = if (!msg.isNullOrBlank()) {
                val clean = msg.substringBefore("?").substringAfterLast('/')
                if (clean.length >= 4) clean else msg
            } else null
            if (!candidate.isNullOrBlank()) {
                currentDetail = if (candidate.length > 48) candidate.substring(0, 48) + "…" else candidate
            }
        } catch (_: Exception) {
        }
    }

    private fun startSampling(appContext: Context) {
        stopSampling()
        val pool = Executors.newSingleThreadScheduledExecutor()
        sampler = pool
        pool.scheduleWithFixedDelay({
            try {
                if (snapshot.state != State.RUNNING) return@scheduleWithFixedDelay
                val now = System.currentTimeMillis()
                // 只统计当前游戏下载任务树自身的字节，避免其他并发下载污染速度与进度
                val bytes = sumTrackedBytes()
                val active = DownloadStats.getActiveCount()
                val before = sampledBytes
                if (bytes > sampledBytes) {
                    sampledBytes = bytes
                    lastProgressMs = now
                }
                val hadProgress = sampledBytes > before

                // 总大小估算：仅资产索引完整且连续两次一致时，才锁定为可信总量
                val versionId = snapshot.versionId
                if (versionId != null && now >= nextEstimateTimeMs) {
                    nextEstimateTimeMs = now + 8000L
                    runCatching {
                        val repo = Profiles.getSelectedProfile().repository
                        val est = GameDownloadProgress.estimateVersionBytesDetailed(repo, versionId)
                        if (est != null && est.assetsReady && est.total > 0L) {
                            stableEstimateCount = if (est.total == lastEstimateValue) stableEstimateCount + 1 else 1
                            lastEstimateValue = est.total
                            if (stableEstimateCount >= 2 && est.total > trustedTotalBytes) {
                                trustedTotalBytes = est.total
                            }
                        }
                    }
                }

                // 速度：5 秒滑动窗口内的实际字节增量 + EMA，避免 500ms 网络抖动被放大成乱跳
                speedWindow.addLast(now to sampledBytes)
                while (speedWindow.size > 2 && now - speedWindow.first().first > 5000L) {
                    speedWindow.removeFirst()
                }
                val oldest = speedWindow.first()
                val spanMs = now - oldest.first
                val windowReady = spanMs >= 2000L && speedWindow.size >= 2
                val instantSpeed = if (windowReady && sampledBytes > oldest.second) {
                    (sampledBytes - oldest.second) * 1000.0 / spanMs
                } else 0.0
                val recentlyActive = now - lastProgressMs <= 2500L
                if (recentlyActive && instantSpeed > 0.0) {
                    smoothedSpeed = if (smoothedSpeed <= 0.0) instantSpeed
                    else smoothedSpeed * 0.65 + instantSpeed * 0.35
                } else {
                    smoothedSpeed *= 0.3
                    if (smoothedSpeed < 8192.0) smoothedSpeed = 0.0
                }
                sampledSpeed = smoothedSpeed.toLong().coerceAtLeast(0L)

                // 剩余时间：总量可信 + 速度稳定 + 持续有进展时才给出，否则 -1 由 UI 隐藏
                val remaining = trustedTotalBytes - sampledBytes
                val eta = if (trustedTotalBytes > 0L && remaining > 0L &&
                    sampledSpeed >= 64L * 1024L && recentlyActive && windowReady
                ) {
                    val raw = remaining.toDouble() / sampledSpeed
                    smoothedEta = if (smoothedEta <= 0.0) raw else smoothedEta * 0.7 + raw * 0.3
                    smoothedEta.toLong().coerceIn(0L, 86399L)
                } else {
                    smoothedEta = -1.0
                    -1L
                }

                val taskFraction = currentFractionLocked()
                val est = trustedTotalBytes
                val rawFraction = if (est > 0L && sampledBytes > 0L) {
                    (sampledBytes.toDouble() / est).coerceIn(0.0, 0.99)
                } else {
                    // 总大小未就绪前，用已完成任务占比小幅推进
                    taskFraction * 0.3
                }.coerceIn(0.0, 0.99)
                if (rawFraction > maxOverallFraction) maxOverallFraction = rawFraction
                val fraction = maxOverallFraction.coerceIn(0.0, 0.99)

                val dsName = DownloadStats.getCurrentFileName()
                val detail = if (active > 0L && dsName.isNotBlank()) dsName else currentDetail
                val host = DownloadStats.getCurrentHost()
                val lastByteMs = DownloadStats.getLastByteMs()
                val connectStartMs = DownloadStats.getConnectStartMs()
                val connectRef = maxOf(connectStartMs, if (lastByteMs > 0L) lastByteMs else 0L)
                val connectingMs = if (connectRef > 0L && !hadProgress) (now - connectRef).coerceAtLeast(0L) else 0L

                val percent = (fraction * 100).toInt().coerceIn(0, 99)
                val pf = (fraction * 100).toFloat().coerceIn(0f, 99.9f)
                val speedNow = sampledSpeed
                updateAndNotify {
                    if (it.state == State.RUNNING) {
                        it.copy(
                            downloadedBytes = sampledBytes,
                            totalBytes = est,
                            percent = percent,
                            percentFloat = pf,
                            detail = detail,
                            speedBytesPerSec = speedNow,
                            activeCount = active,
                            host = host,
                            connectingMs = connectingMs,
                            etaSeconds = eta
                        )
                    } else it
                }
            } catch (_: Exception) {
            }
        }, 200, 500, TimeUnit.MILLISECONDS)
    }

    private fun stopSampling() {
        runCatching { sampler?.shutdownNow() }
        sampler = null
    }

    @JvmOverloads
    fun cancel(context: Context? = null) {
        runCatching { executor?.cancel() }
        executor = null
        context?.let { ctx ->
            runCatching { ctx.stopService(android.content.Intent(ctx, GameDownloadService::class.java)) }
        }
        stopSampling()
        clearTaskListeners()
        if (snapshot.state == State.RUNNING) {
            updateAndNotify {
                it.copy(
                    state = State.FAILED,
                    message = null,
                    cancelled = true,
                    speedBytesPerSec = 0
                )
            }
        }
    }

    fun openDownloadFlow(activity: android.app.Activity) {
        val intent = android.content.Intent(activity, com.tungsten.fcl.activity.DownloadFlowActivity::class.java)
        activity.startActivity(intent)
    }

    fun requestOrToast(activity: android.app.Activity, versionId: String) {
        val ok = requestDownload(activity, versionId)
        val res = if (ok) R.string.bg_download_started else R.string.bg_download_already
        Toast.makeText(
            activity,
            activity.getString(res, versionId),
            Toast.LENGTH_SHORT
        ).show()
    }

    fun formatSpeed(bytesPerSec: Long): String {
        val b = bytesPerSec.coerceAtLeast(0L)
        return if (b < 1024 * 1024) {
            String.format(Locale.US, "%.0f KB/s", b / 1024.0)
        } else {
            String.format(Locale.US, "%.1f MB/s", b / (1024.0 * 1024.0))
        }
    }
}
