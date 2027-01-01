package com.tungsten.fcl.util

import android.app.ActivityManager
import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mio.minecraft.setResourcePackEnabled
import com.tungsten.fcl.setting.VersionSetting
import com.tungsten.fclauncher.utils.FCLPath
import com.tungsten.fclcore.util.Logging
import java.io.File
import java.util.logging.Level

/**
 * 棍木启动器 · 游戏内增强（随启动自动生效）：
 * 1. 清理 v1.8.4 误加的附魔台方块材质包（用户要改的是悬浮球图标，不是方块材质）；
 * 2. 帧率上限：每次启动前按菜单设置写入 maxFps，避免 MC 退出时回写 options.txt 覆盖菜单内修改；
 * 3. 旧版 Turbo 修复：升级 MaxGCPauseMillis=100 等旧 JVM 参数，一次性关闭旧预设留下的持续性能限频。
 */
object GunMuGameTweaks {
    private const val HIM_PACK_NAME = "gunmu_him_pack.zip"
    private const val PREFS = "gunmu_game_tweaks"
    private const val KEY_PERF_RESET_V184 = "perf_reset_v184"
    private const val KEY_BLOCK_PACK_CLEANED_V185 = "block_pack_cleaned_v185"
    private val LOG = Logging.LOG

    private fun menuSettingFile() = File(FCLPath.FILES_DIR, "menu_setting.json")

    private fun readMenuJson(): JsonObject? {
        val f = menuSettingFile()
        if (!f.isFile) return null
        return runCatching {
            JsonParser.parseString(f.readText()).takeIf { it.isJsonObject }?.asJsonObject
        }.getOrNull()
    }

    @JvmStatic
    fun readFpsLimit(): Int {
        val v = runCatching {
            val el = readMenuJson()?.get("fpsLimit")
            if (el != null && el.isJsonPrimitive) el.asInt else 260
        }.getOrDefault(260)
        return if (v > 0) v else 260
    }

    /**
     * 必须在 repository.getLaunchOptions(...) 与 FCLGameLauncher 构造之前调用，
     * 否则旧 JVM 参数已经固化进 LaunchOptions。
     */
    @JvmStatic
    fun prepareBeforeLaunch(context: Context, setting: VersionSetting) {
        runCatching {
            val javaArgs = setting.javaArgs
            val isLegacyTurboArgs = javaArgs.contains("MaxGCPauseMillis=100") &&
                    javaArgs.contains("G1MixedGCLiveThresholdPercent=85")
            if (isLegacyTurboArgs) {
                setting.javaArgs = GunMuTurbo.JVM_ARGS
                if (setting.isAutoMemory || setting.maxMemory <= 2560) {
                    setting.isAutoMemory = false
                    setting.maxMemory = minOf(3584, deviceHeapCap(context))
                }
                LOG.info("GunMuGameTweaks: upgraded legacy Turbo JVM args")
            }
        }.onFailure { LOG.log(Level.WARNING, "GunMuGameTweaks JVM args upgrade failed", it) }

        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_PERF_RESET_V184, false)) return
            val f = menuSettingFile()
            val root = readMenuJson()
            if (root != null) {
                val perf = root.get("performanceMode")
                if (perf != null && perf.isJsonPrimitive && perf.asBoolean) {
                    root.addProperty("performanceMode", false)
                    root.addProperty("requestMaxRefreshRate", true)
                    f.parentFile?.mkdirs()
                    f.writeText(root.toString())
                    LOG.info("GunMuGameTweaks: disabled legacy sustained performance mode")
                }
            }
            prefs.edit().putBoolean(KEY_PERF_RESET_V184, true).apply()
        }.onFailure { LOG.log(Level.WARNING, "GunMuGameTweaks performanceMode reset failed", it) }
    }

    /** 必须在 options.txt 的常规 gameOption.save() 之后调用（setResourcePackEnabled 内部会重读盘并保存） */
    @JvmStatic
    fun cleanupHimBlockPackOnce(context: Context, runDir: File) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_BLOCK_PACK_CLEANED_V185, false)) return
        runCatching {
            setResourcePackEnabled(runDir, HIM_PACK_NAME, false)
            val target = File(File(runDir, "resourcepacks"), HIM_PACK_NAME)
            if (target.isFile) target.delete()
            prefs.edit().putBoolean(KEY_BLOCK_PACK_CLEANED_V185, true).apply()
            LOG.info("GunMuGameTweaks: cleaned v1.8.4 HIM block resource pack")
        }.onFailure { LOG.log(Level.WARNING, "Failed to clean HIM block resource pack", it) }
    }

    private fun deviceHeapCap(ctx: Context): Int {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        val totalMb = (info.totalMem / 1024L / 1024L).toInt()
        return (totalMb / 3).coerceIn(2048, 4096)
    }
}
