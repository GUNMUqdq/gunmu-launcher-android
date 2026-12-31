package com.tungsten.fcl.util

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fclcore.util.platform.MemoryUtils

/**
 * 棍木启动器 · 一键配置：为当前选中的版本快速套用内存 / JVM 参数 / 版本隔离预设（整合包推荐）。
 */
object OneClickConfig {
    private const val ARGS_G1 =
        "-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:+UnlockExperimentalVMOptions " +
                "-XX:+DisableExplicitGC -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 " +
                "-XX:G1HeapRegionSize=8M -XX:G1ReservePercent=20 -XX:MaxGCPauseMillis=200"

    @JvmStatic
    fun show(ctx: Context) {
        val profile = try {
            Profiles.getSelectedProfile()
        } catch (_: Exception) {
            null
        }
        if (profile == null || profile.selectedVersion.isNullOrBlank()) {
            Toast.makeText(ctx, R.string.oneclick_no_version, Toast.LENGTH_LONG).show()
            return
        }
        val items = arrayOf(
            ctx.getString(R.string.oneclick_balanced),
            ctx.getString(R.string.oneclick_perf),
            ctx.getString(R.string.oneclick_low),
            ctx.getString(R.string.oneclick_default),
        )
        AlertDialog.Builder(ctx)
            .setTitle(R.string.oneclick_title)
            .setItems(items) { _, which ->
                try {
                    val vs = profile.versionSetting
                    when (which) {
                        0 -> {
                            vs.isUsesGlobal = true
                            vs.isAutoMemory = true
                            vs.minMemory = null
                            vs.javaArgs = ""
                        }
                        1 -> {
                            vs.isUsesGlobal = true
                            vs.isAutoMemory = false
                            vs.maxMemory = 4096
                            vs.minMemory = null
                            vs.javaArgs = ARGS_G1
                        }
                        2 -> {
                            vs.isUsesGlobal = true
                            vs.isAutoMemory = false
                            vs.maxMemory = 1024
                            vs.minMemory = null
                            vs.javaArgs = ""
                        }
                        else -> {
                            vs.isUsesGlobal = true
                            vs.isAutoMemory = true
                            vs.maxMemory = MemoryUtils.findBestRAMAllocation(ctx)
                            vs.minMemory = null
                            vs.javaArgs = ""
                        }
                    }
                    Toast.makeText(ctx, R.string.oneclick_applied, Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(ctx, e.message ?: "failed", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }
}
