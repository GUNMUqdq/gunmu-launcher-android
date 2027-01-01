package com.tungsten.fcl.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.service.GameDownloadService
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fclcore.fakefx.beans.value.ChangeListener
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
        val speedBytesPerSec: Long = 0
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
                        if (!taskProgressMap.containsKey(t)) {
                            val initP = runCatching { t.progressProperty().get() }.getOrDefault(0.0)
                            taskProgressMap[t] = if (initP in 0.0..1.0) initP else 0.0
                        }
                    }
                    val pl = ChangeListener<Number?> { _, _, nv ->
                        val pv = nv?.toDouble() ?: -1.0
                        if (pv in 0.0..1.0) {
                            synchronized(progressLock) { taskProgressMap[t] = pv }
                            pushTaskProgress(force = false)
                        }
                    }
                    val ml = ChangeListener<String?> { _, _, _ ->
                        recordDetail(t)
                        pushTaskProgress(force = false)
                    }
                    progressListeners[t] = pl
                    messageListeners[t] = ml
                    t.progressProperty().addListener(pl)
                    t.messageProperty().addListener(ml)
                }

                override fun onRunning(t: Task<*>) {
                    recordDetail(t)
                    pushTaskProgress(force = true)
                }

                override fun onFinished(t: Task<*>) {
                    synchronized(progressLock) { taskProgressMap[t] = 1.0 }
                    progressListeners.remove(t)?.let { t.progressProperty().removeListener(it) }
                    messageListeners.remove(t)?.let { t.messageProperty().removeListener(it) }
                    pushTaskProgress(force = true)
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

    private fun pushTaskProgress(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPushTime < 500L) return
        lastPushTime = now
        if (snapshot.state != State.RUNNING) return

        val fraction = currentFractionLocked()
        val percent = (fraction * 100).toInt().coerceIn(0, 99)
        val pf = (fraction * 100).toFloat().coerceIn(0f, 99.9f)
        val detail = currentDetail
        updateAndNotify {
            if (it.state == State.RUNNING) {
                it.copy(percent = percent, percentFloat = pf, detail = detail)
            } else it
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
                val baseDir: File? = runCatching {
                    Profiles.getSelectedProfile().repository.baseDirectory
                }.getOrNull()
                val dirSize = if (baseDir != null) runCatching { GameDownloadProgress.sizeOfDir(baseDir) }.getOrDefault(lastSampleDirSize) else lastSampleDirSize
                val cacheSize = runCatching { GameDownloadProgress.sizeOfDir(appContext.cacheDir) }.getOrDefault(baselineCacheSize)
                val now = System.currentTimeMillis()
                val dt = now - lastSampleTimeMs
                val deltaTotal = (dirSize - baselineDirSize).coerceAtLeast(0L) +
                        (cacheSize - baselineCacheSize).coerceAtLeast(0L)
                val stepBytes = (dirSize - lastSampleDirSize).coerceAtLeast(0L)
                if (dt > 0L) {
                    val instant = stepBytes * 1000L / dt
                    sampledSpeed = if (stepBytes > 0L) (instant + sampledSpeed) / 2 else sampledSpeed / 2
                }
                lastSampleDirSize = dirSize
                lastSampleTimeMs = now
                sampledBytes = maxOf(sampledBytes, deltaTotal)
                if (snapshot.state == State.RUNNING) {
                    val bytesNow = sampledBytes
                    val speedNow = sampledSpeed
                    updateAndNotify {
                        if (it.state == State.RUNNING) {
                            it.copy(downloadedBytes = bytesNow, speedBytesPerSec = speedNow)
                        } else it
                    }
                }
            } catch (_: Exception) {
            }
        }, 1, 1, TimeUnit.SECONDS)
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
