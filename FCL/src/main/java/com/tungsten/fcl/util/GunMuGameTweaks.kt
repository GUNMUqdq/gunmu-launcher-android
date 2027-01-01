package com.tungsten.fcl.util

import android.app.ActivityManager
import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mio.minecraft.setResourcePackEnabled
import com.tungsten.fcl.setting.GameOption
import com.tungsten.fcl.setting.VersionSetting
import com.tungsten.fclauncher.utils.FCLPath
import com.tungsten.fclcore.util.Logging
import java.io.File
import java.util.logging.Level

/**
 * 棍木启动器 · 游戏内增强（随启动自动生效）：
 * 1. 清理 v1.8.4 误加的附魔台方块材质包；
 * 2. 帧率上限：每次启动前按菜单设置写入 maxFps，避免 MC 退出时回写 options.txt 覆盖菜单内修改；
 * 3. 稳帧专项（v1.8.8）：
 *    - 默认空 javaArgs 时 JVM 完全无 G1 调优且 Xms 只有 512MB，堆反复扩容产生卡顿尖刺 → 注入低延迟 G1GC 参数并固定 Xms=Xmx；
 *    - 关闭透明树叶（graphics=0 消除多层树叶 alpha 叠加掉帧）、关平滑光照、真正最少粒子（particles=2 而非 0）、关云、
 *      实体渲染倍率恢复合理值（旧 Turbo 误写 50.0 = 50 倍距离，正确范围是 0.5~1.0）；
 *    - 默认原生分辨率渲染（windowScale=1.0）像素量过大 → 一次性降到 0.75，帧率上限一次性设 120 防 GPU 满载热降频振荡。
 */
object GunMuGameTweaks {
    private const val HIM_PACK_NAME = "gunmu_him_pack.zip"
    private const val PREFS = "gunmu_game_tweaks"
    private const val KEY_PERF_RESET_V184 = "perf_reset_v184"
    private const val KEY_BLOCK_PACK_CLEANED_V185 = "block_pack_cleaned_v185"
    private const val KEY_STEADY_MENU_V188 = "steady_menu_v188"
    private const val KEY_STEADY_VIDEO_V1810 = "steady_video_v1810"
    private val LOG = Logging.LOG

    /** 面向手机低延迟稳帧的 G1GC 参数（Java 8 / Java 17 均兼容；堆大小由 -Xms/-Xmx 固定） */
    const val STABLE_JVM_ARGS: String =
        "-XX:+UseG1GC -XX:+UnlockExperimentalVMOptions -XX:+ParallelRefProcEnabled " +
                "-XX:+DisableExplicitGC -XX:+UseStringDeduplication -XX:+AlwaysPreTouch " +
                "-XX:+PerfDisableSharedMem -XX:MaxGCPauseMillis=40 " +
                "-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 " +
                "-XX:G1HeapRegionSize=4M -XX:G1ReservePercent=20 " +
                "-XX:InitiatingHeapOccupancyPercent=20 -XX:G1MixedGCLiveThresholdPercent=90 " +
                "-XX:G1MixedGCCountTarget=6 -XX:SurvivorRatio=32"

    private fun menuSettingFile() = File(FCLPath.FILES_DIR, "menu_setting.json")

    private fun readMenuJson(): JsonObject? {
        val f = menuSettingFile()
        if (!f.isFile) return null
        return runCatching {
            JsonParser.parseString(f.readText()).takeIf { it.isJsonObject }?.asJsonObject
        }.getOrNull()
    }

    private fun totalRamMb(ctx: Context): Int {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        return (info.totalMem / 1024L / 1024L).toInt()
    }

    @JvmStatic
    fun recommendedHeapMb(ctx: Context): Int = (totalRamMb(ctx) / 3).coerceIn(2048, 3072)

    @JvmStatic
    fun readFpsLimit(): Int {
        val v = runCatching {
            val el = readMenuJson()?.get("fpsLimit")
            if (el != null && el.isJsonPrimitive) el.asInt else 120
        }.getOrDefault(120)
        return if (v > 0) v else 120
    }

    fun isModernVersion(gameVersion: String): Boolean {
        val m = Regex("""(\d+)\.(\d+)""").find(gameVersion) ?: return true
        val major = m.groupValues[1].toIntOrNull() ?: 1
        val minor = m.groupValues[2].toIntOrNull() ?: 20
        return major > 1 || (major == 1 && minor >= 14)
    }

    /**
     * 低卡顿视频设置（官方 Wiki「客户端选项文件格式」核实键名与取值范围）。
     * 注意：之前误写的 graphics / clouds / entityDistance 不是官方键名，MC 会忽略；
     * 官方键名是 graphicsMode(0=快速)、renderClouds(false)、entityDistanceScaling(0.5~5.0)，
     * simulationDistance 合法最小值为 5（写 4 越界会回退默认 12）。
     * 不写 maxFps，maxFps 由菜单 fpsLimit 每次启动统一写入。
     */
    fun steadyVideoOptions(gameVersion: String, isTurbo: Boolean): Map<String, String> {
        return mapOf(
            "graphicsMode" to "0",
            "graphics" to "0",
            "fancyGraphics" to "false",
            "renderClouds" to "false",
            "renderDistance" to "6",
            "simulationDistance" to "5",
            "entityDistanceScaling" to "0.5",
            "entityShadows" to "false",
            "ao" to (if (isModernVersion(gameVersion)) "false" else "0"),
            "particles" to "2",
            "mipmapLevels" to "0",
            "biomeBlendRadius" to "0",
            "prioritizeChunkUpdates" to "0",
            "inactivityFpsLimit" to "minimized",
            "enableVsync" to "false",
            "useVbo" to "true",
            // 1.21.11+ 区块淡入与透视树叶开关（低版本不识别会忽略）
            "chunkSectionFadeInTime" to "0.0",
            "cutoutLeaves" to "false"
        )
    }

    /**
     * 必须在 repository.getLaunchOptions(...) 与 FCLGameLauncher 构造之前调用，
     * 否则旧 JVM 参数已经固化进 LaunchOptions。
     */
    @JvmStatic
    fun prepareBeforeLaunch(context: Context, setting: VersionSetting) {
        // 1. JVM GC 参数 + 固定堆（只在 javaArgs 为空或仍是 GunMu 预设时接管，不覆盖玩家自己写的特殊参数）
        runCatching {
            val javaArgs = setting.javaArgs
            val ownedByGunMu = javaArgs.isBlank() ||
                    javaArgs.contains("MaxGCPauseMillis=100") ||
                    javaArgs.contains("MaxGCPauseMillis=50") ||
                    javaArgs.contains("MaxGCPauseMillis=40") ||
                    javaArgs.contains("G1MixedGCLiveThresholdPercent") ||
                    javaArgs.contains("UseStringDeduplication")
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (ownedByGunMu && !prefs.getBoolean("user_restored_jvm", false)) {
                val heap = recommendedHeapMb(context)
                val fixedArgs = STABLE_JVM_ARGS + " -Xms${heap}m -Xmx${heap}m"
                if (setting.javaArgs != fixedArgs || setting.isAutoMemory || setting.maxMemory != heap) {
                    setting.javaArgs = fixedArgs
                    setting.isAutoMemory = false
                    setting.maxMemory = heap
                    LOG.info("GunMuGameTweaks: applied stable G1GC args with fixed heap ${heap}m")
                }
            }
        }.onFailure { LOG.log(Level.WARNING, "GunMuGameTweaks JVM args setup failed", it) }

        // 2. 旧版持续性能模式关闭迁移
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_PERF_RESET_V184, false)) return@runCatching
            val f = menuSettingFile()
            val root = readMenuJson()
            if (root != null) {
                val perf = root.get("performanceMode")
                if (perf != null && perf.isJsonPrimitive && perf.asBoolean) {
                    root.addProperty("performanceMode", false)
                    root.addProperty("requestMaxRefreshRate", true)
                    f.parentFile?.mkdirs()
                    f.writeText(root.toString())
                }
            }
            prefs.edit().putBoolean(KEY_PERF_RESET_V184, true).apply()
        }.onFailure { LOG.log(Level.WARNING, "GunMuGameTweaks performanceMode reset failed", it) }

        // 3. v1.8.8 一次性菜单稳帧迁移：渲染缩放 1.0→0.75（若仍是默认原生分辨率），帧率上限默认锁 120 防热降频振荡
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_STEADY_MENU_V188, false)) return@runCatching
            val f = menuSettingFile()
            val root = readMenuJson() ?: JsonObject()
            val scaleEl = root.get("windowScale")
            val scale = if (scaleEl != null && scaleEl.isJsonPrimitive) scaleEl.asDouble else 1.0
            if (scale >= 0.98) {
                root.addProperty("windowScale", 0.75)
            }
            root.addProperty("fpsLimit", 120)
            root.addProperty("performanceMode", false)
            root.addProperty("requestMaxRefreshRate", true)
            f.parentFile?.mkdirs()
            f.writeText(root.toString())
            prefs.edit().putBoolean(KEY_STEADY_MENU_V188, true).apply()
            LOG.info("GunMuGameTweaks: applied v1.8.8 steady menu settings")
        }.onFailure { LOG.log(Level.WARNING, "GunMuGameTweaks menu steady migration failed", it) }
    }

    /**
     * 一次性把正确的低卡顿画质选项写入 options.txt（v1.8.10 起改用官方 graphicsMode/renderClouds/entityDistanceScaling 键）。
     * 调用一次后不再强制覆盖，玩家后续在游戏内自行调整画质仍会保留（除菜单同步的 maxFps 与 inactivityFpsLimit）。
     * 必须在常规 gameOption.save() 之后调用。
     */
    @JvmStatic
    fun applySteadyVideoOptionsOnce(context: Context, runDir: File, gameVersion: String) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_STEADY_VIDEO_V1810, false)) return
            val gameOption = GameOption(runDir.absolutePath)
            steadyVideoOptions(gameVersion, isTurbo = false).forEach { (k, v) -> gameOption.set(k, v) }
            gameOption.save()
            prefs.edit().putBoolean(KEY_STEADY_VIDEO_V1810, true).apply()
            LOG.info("GunMuGameTweaks: applied v1.8.10 official-key steady video options to $runDir")
        }.onFailure { LOG.log(Level.WARNING, "GunMuGameTweaks steady video options failed", it) }
    }

    /** 必须在 options.txt 的常规 gameOption.save() 之后调用（内部会重新读盘并保存） */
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
}
