package com.tungsten.fcl.util

import android.content.Context
import com.tungsten.fcl.R
import com.tungsten.fclcore.task.DownloadStats
import java.util.Locale

/**
 * 下载预计剩余时间（ETA）统一格式化工具。
 * 速度/剩余字节取自 [DownloadStats] 的全局网络埋点，任意下载任务（游戏、整合包、模组、启动器更新）通用。
 */
object DownloadEta {

    @JvmStatic
    fun formatDuration(context: Context, seconds: Long): String {
        val s = seconds.coerceIn(0L, 86399L)
        val hours = s / 3600
        val minutes = (s % 3600) / 60
        val secs = s % 60
        return when {
            hours > 0 -> context.getString(R.string.flow_eta_hours, hours, minutes)
            minutes > 0 -> context.getString(R.string.flow_eta_minutes, minutes, secs)
            else -> context.getString(R.string.flow_eta_seconds, secs.coerceAtLeast(1L))
        }
    }

    /** 由秒数生成「剩余约 X」文案；seconds < 0 时返回估算中文案 */
    @JvmStatic
    fun etaText(context: Context, seconds: Long): String {
        if (seconds < 0L) return context.getString(R.string.download_eta_estimating)
        return context.getString(R.string.flow_eta_remaining, formatDuration(context, seconds))
    }

    /** 全局预计剩余时间文案（基于 DownloadStats 的平滑速度与在途剩余字节） */
    @JvmStatic
    fun globalEtaText(context: Context): String = etaText(context, DownloadStats.estimateEtaSeconds())

    @JvmStatic
    fun formatSpeed(bps: Double): String {
        return when {
            bps >= 1024 * 1024 -> String.format(Locale.US, "%.2f MB/s", bps / 1024.0 / 1024.0)
            bps >= 1024 -> String.format(Locale.US, "%.0f KB/s", bps / 1024.0)
            else -> String.format(Locale.US, "%.0f B/s", bps)
        }
    }
}
