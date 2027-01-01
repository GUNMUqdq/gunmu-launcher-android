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
        val connectingMs: Long = 0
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
    @Volatile private var estimatedTotalBytes = 0L
    @Volatile private var nextEstimateTimeMs = 0L
    private var lastSampleBytes = 0L
    private var smoothedSpeed = 0.0
    private var maxOverallFraction = 0.0

    // 目录差值采样基准
    private var baselineDirSize = 0L
    private var baselineCacheSize = 0L
    private var lastSampleDirSize = 0L
    private var lastSampleTimeMs = 0L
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
        DownloadStats.resetSession()
        estimatedTotalBytes = 0L
        nextEstimateTimeMs = 0L
        lastSampleBytes = 0L
        smoothedSpeed = 0.0
        maxOverallFraction = 0.0
        currentDetail = null
        lastPushTime = 0L
        sampledBytes = 0L
        sampledSpeed = 0L
        val baseDir = runCatching {
            Profiles.getSelectedProfile().repository.baseDirectory
        }.getOrNull()
        baselineDirSize = if (baseDir != null) runCatching { GameDownloadProgress.sizeOfDir(baseDir) }.getOrDefault(0L) else 0L
        lastSampleDirSize = baselineDirSize
        baselineCacheSize = runCatching { GameDownloadProgress.sizeOfDir(context.cacheDir) }.getOrDefault(0L)
        lastSampleTimeMs = System.currentTimeMillis()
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
                val bytes = DownloadStats.getTotalBytes()
                val active = DownloadStats.getActiveCount()

                // 速度：按两次采样字节差计算并平滑；长时间无新字节则衰减到 0
                val dtMs = if (lastSampleTimeMs > 0L) (now - lastSampleTimeMs).coerceAtLeast(1L) else 500L
                val delta = (bytes - lastSampleBytes).coerceAtLeast(0L)
                val instantSpeed = delta * 1000.0 / dtMs
                smoothedSpeed = if (delta > 0L) smoothedSpeed * 0.4 + instantSpeed * 0.6 else smoothedSpeed * 0.25
                if (smoothedSpeed < 1024 && delta == 0L) smoothedSpeed = 0.0
                lastSampleBytes = bytes
                lastSampleTimeMs = now
                sampledBytes = maxOf(sampledBytes, bytes)
                sampledSpeed = smoothedSpeed.toLong().coerceAtLeast(0L)

                // 总大小估算（每 8 秒在后台重试直到拿到较完整的估算，仅读已落盘的版本 JSON 与资产索引）
                val versionId = snapshot.versionId
                if (versionId != null && now >= nextEstimateTimeMs) {
                    nextEstimateTimeMs = now + 8000L
                    runCatching {
                        val repo = Profiles.getSelectedProfile().repository
                        val est = GameDownloadProgress.estimateVersionBytes(repo, versionId)
                        if (est != null && est > estimatedTotalBytes) estimatedTotalBytes = est
                    }
                }

                val taskFraction = currentFractionLocked()
                val est = estimatedTotalBytes
                val rawFraction = if (est > 0L && bytes > 0L) {
                    (bytes.toDouble() / est).coerceIn(0.0, 0.99)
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
                val connectingMs = if (connectRef > 0L && delta == 0L) (now - connectRef).coerceAtLeast(0L) else 0L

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
                            connectingMs = connectingMs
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
