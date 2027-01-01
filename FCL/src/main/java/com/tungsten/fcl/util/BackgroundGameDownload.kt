package com.tungsten.fcl.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.service.GameDownloadService
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fclcore.fakefx.beans.value.ChangeListener
import com.tungsten.fclcore.task.FetchTask
import com.tungsten.fclcore.task.FileDownloadTask
import com.tungsten.fclcore.task.Schedulers
import com.tungsten.fclcore.task.Task
import com.tungsten.fclcore.task.TaskExecutor
import com.tungsten.fclcore.task.TaskListener
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * 棍木启动器 · 后台游戏下载管理。
 * 统一下载原版或原版详情页构建的安装任务，由视频加载页展示真实进度。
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

    @Volatile
    private var executor: TaskExecutor? = null

    @Volatile
    private var snapshot = Snapshot(State.IDLE, null, null)

    private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()
    private var sampler: java.util.concurrent.ScheduledExecutorService? = null

    private val taskProgressMap = ConcurrentHashMap<Task<*>, Double>()
    private val downloadedBytesMap = ConcurrentHashMap<Task<*>, Long>()
    private val progressListeners = ConcurrentHashMap<Task<*>, ChangeListener<Number?>>()
    private val messageListeners = ConcurrentHashMap<Task<*>, ChangeListener<String?>>()
    private val progressLock = Any()
    @Volatile private var overallFraction: Double = 0.0
    @Volatile private var currentDetail: String? = null
    @Volatile private var lastPushTime = 0L
    @Volatile private var lastSpeedSampleTime = 0L
    @Volatile private var lastSpeedSampleBytes = 0L
    @Volatile private var smoothedSpeed = 0.0

    @Volatile
    private var currentTaskFactory: Supplier<Task<*>>? = null
    @Volatile
    private var selectAfterVersion: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val totalNetworkBytes = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var speedHandlerRegistered = false
    private val speedEventHandler = java.util.function.Consumer<FetchTask.SpeedEvent> { ev ->
        // 全局事件总线每秒回调一次，speed 即这一秒内所有下载连接实际传输的字节数
        val bytesThisTick = ev.speed.toLong().coerceAtLeast(0L)
        val total = totalNetworkBytes.addAndGet(bytesThisTick)
        if (snapshot.state == State.RUNNING) {
            val fraction = currentFractionLocked()
            val percent = (fraction * 100).toInt().coerceIn(0, 99)
            val pf = (fraction * 100).toFloat().coerceIn(0f, 99.9f)
            val detail = currentDetail
            updateAndNotify {
                if (it.state == State.RUNNING) {
                    it.copy(
                        downloadedBytes = total,
                        percent = percent,
                        percentFloat = pf,
                        detail = detail,
                        speedBytesPerSec = bytesThisTick
                    )
                } else it
            }
        }
    }

    private fun registerSpeedHandler() {
        if (!speedHandlerRegistered) {
            runCatching {
                FetchTask.speedEvent.channel(FetchTask.SpeedEvent::class.java).register(speedEventHandler)
                speedHandlerRegistered = true
            }
        }
    }

    private fun unregisterSpeedHandler() {
        if (speedHandlerRegistered) {
            runCatching {
                FetchTask.speedEvent.channel(FetchTask.SpeedEvent::class.java).unregister(speedEventHandler)
            }
            speedHandlerRegistered = false
        }
    }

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

    /** 默认原版一键下载入口 */
    fun requestDownload(context: Context, versionId: String): Boolean {
        return startDownloadTask(context, Supplier { buildVanillaTask(versionId) }, versionId, versionId)
    }

    /**
     * 通用安装任务入口：供原版详情页传入已配置好加载器的任务工厂。
     * 立即同步置 RUNNING 状态再启动执行器，调用方随后打开 DownloadFlowActivity 不会重复触发下载。
     */
    @JvmOverloads
    fun startDownloadTask(
        context: Context,
        taskFactory: Supplier<Task<*>>,
        versionId: String,
        selectAfter: String? = versionId
    ): Boolean {
        if (snapshot.state == State.RUNNING) return false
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

    /** 重试当前类型的任务（重新走工厂构建全新 Task） */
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
                message = e.javaClass.simpleName + (e.message?.let { m -> ": $m" } ?: "")
            )
        }
    }

    private fun clearListenersAndMaps() {
        unregisterSpeedHandler()
        totalNetworkBytes.set(0L)
        progressListeners.forEach { (t, l) -> runCatching { t.progressProperty().removeListener(l) } }
        messageListeners.forEach { (t, l) -> runCatching { t.messageProperty().removeListener(l) } }
        progressListeners.clear()
        messageListeners.clear()
        synchronized(progressLock) {
            taskProgressMap.clear()
            downloadedBytesMap.clear()
            overallFraction = 0.0
            currentDetail = null
            lastPushTime = 0L
            lastSpeedSampleTime = 0L
            lastSpeedSampleBytes = 0L
            smoothedSpeed = 0.0
        }
    }

    private fun runTaskInternal(context: Context, task: Task<*>, versionId: String): Boolean {
        clearListenersAndMaps()
        snapshot = Snapshot(State.RUNNING, versionId, null, percentFloat = 0f)
        notifyListeners()
        GameDownloadService.ensureRunning(context)
        registerSpeedHandler()
        startSampling()
        Schedulers.androidUIThread().execute {
            val ex = task.executor(object : TaskListener() {
                override fun onReady(t: Task<*>) {
                    synchronized(progressLock) {
                        if (!taskProgressMap.containsKey(t)) taskProgressMap[t] = overallFraction
                    }
                    sampleTaskBytes(t)
                    val pl = ChangeListener<Number?> { _, _, nv ->
                        val pv = nv?.toDouble() ?: -1.0
                        if (pv in 0.0..1.0) {
                            synchronized(progressLock) { taskProgressMap[t] = pv }
                        }
                        sampleTaskBytes(t)
                        pushTaskProgress(force = false)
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
                    sampleTaskBytes(t)
                    progressListeners.remove(t)?.let { t.progressProperty().removeListener(it) }
                    messageListeners.remove(t)?.let { t.messageProperty().removeListener(it) }
                    pushTaskProgress(force = true)
                }

                override fun onStop(success: Boolean, finished: TaskExecutor) {
                    executor = null
                    stopSampling()
                    unregisterSpeedHandler()
                    clearAllTaskViewListenersOnly()
                    if (success) {
                        val toSelect = selectAfterVersion ?: versionId
                        runCatching {
                            Profiles.getSelectedProfile().repository.refreshVersions()
                            Profiles.getSelectedProfile().selectedVersion = toSelect
                        }
                        val total = totalNetworkBytes.get().coerceAtLeast(snapshot.downloadedBytes)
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
                        val err = finished.exception
                        val cancelled = finished.isCancelled ||
                                err is java.util.concurrent.CancellationException
                        val msg = when {
                            cancelled -> null
                            err != null -> err.javaClass.simpleName +
                                    (err.message?.let { ": $it" } ?: "")
                            else -> "unknown"
                        }
                        updateAndNotify { it.copy(state = State.FAILED, message = msg, cancelled = cancelled, speedBytesPerSec = 0) }
                    }
                }
            })
            executor = ex
            ex.start()
        }
        return true
    }

    private fun clearAllTaskViewListenersOnly() {
        progressListeners.forEach { (t, l) -> runCatching { t.progressProperty().removeListener(l) } }
        messageListeners.forEach { (t, l) -> runCatching { t.messageProperty().removeListener(l) } }
        progressListeners.clear()
        messageListeners.clear()
    }

    private fun sampleTaskBytes(t: Task<*>) {
        if (t is FetchTask) {
            runCatching {
                val b = t.downloadedBytes
                val prev = downloadedBytesMap[t] ?: 0L
                downloadedBytesMap[t] = if (b > prev) b else prev
            }
        }
    }

    private fun currentFractionLocked(): Double {
        synchronized(progressLock) {
            if (taskProgressMap.isNotEmpty()) {
                var sum = 0.0
                for (v in taskProgressMap.values) sum += v
                val avg = sum / taskProgressMap.size
                if (avg > overallFraction) overallFraction = minOf(avg, 0.99)
            }
            return overallFraction
        }
    }

    private fun pushTaskProgress(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPushTime < 400L) return
        lastPushTime = now
        if (snapshot.state != State.RUNNING) return

        val fraction = currentFractionLocked()
        val percent = (fraction * 100).toInt().coerceIn(0, 99)
        val pf = (fraction * 100).toFloat().coerceIn(0f, 99.9f)
        val detail = currentDetail
        updateAndNotify {
            if (it.state == State.RUNNING) {
                it.copy(
                    percent = percent,
                    percentFloat = pf,
                    detail = detail
                )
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

    private fun startSampling() {
        stopSampling()
        val pool = Executors.newSingleThreadScheduledExecutor()
        sampler = pool
        pool.scheduleWithFixedDelay({
            try {
                pushTaskProgress(force = true)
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
        // 先停服务（注销其监听器），避免发出「下载失败/已取消」汇总通知残留
        context?.let { ctx ->
            runCatching { ctx.stopService(android.content.Intent(ctx, GameDownloadService::class.java)) }
        }
        stopSampling()
        unregisterSpeedHandler()
        if (snapshot.state == State.RUNNING) {
            updateAndNotify {
                it.copy(state = State.FAILED, message = null, cancelled = true, speedBytesPerSec = 0)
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
