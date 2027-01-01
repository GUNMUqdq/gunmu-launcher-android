package com.tungsten.fcl.util

import android.app.ActivityManager
import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.gson.GsonBuilder
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.GameOption
import com.tungsten.fcl.setting.MenuSetting
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fclauncher.utils.FCLPath
import java.io.File

/**
 * 棍木启动器 · 极致性能优化。
 *
 * 手机上运行 Java 版 Minecraft 的瓶颈主要在 GPU 转译层（像素填充率）与 GC 停顿，
 * 因此两档预设统一从「渲染缩放 + options.txt 画质 + G1GC/堆 + 持续性能模式」四处下手。
 * 首次应用前自动备份 menu_setting.json、options.txt 与 fclversion.cfg，支持一键还原。
 */
object GunMuTurbo {
    private const val PREFS = "gunmu_turbo"

    private const val MODE_TURBO = "turbo"
    private const val MODE_BALANCED = "balanced"

    internal const val JVM_ARGS =
        "-XX:+UseG1GC -XX:+UnlockExperimentalVMOptions -XX:+ParallelRefProcEnabled " +
                "-XX:+DisableExplicitGC -XX:+UseStringDeduplication -XX:+AlwaysPreTouch " +
                "-XX:+PerfDisableSharedMem " +
                "-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 " +
                "-XX:G1HeapRegionSize=2M -XX:G1ReservePercent=20 " +
                "-XX:G1MixedGCLiveThresholdPercent=85 -XX:InitiatingHeapOccupancyPercent=15 " +
                "-XX:G1MixedGCCountTarget=4 -XX:SurvivorRatio=32 " +
                "-XX:MaxGCPauseMillis=50"

    private val TURBO_OPTIONS = mapOf(
        "renderDistance" to "6",
        "simulationDistance" to "4",
        "graphics" to "0",
        "smoothLighting" to "false",
        "ao" to "0",
        "particles" to "0",
        "mipmapLevels" to "0",
        "clouds" to "false",
        "entityDistance" to "50.0",
        "biomeBlendRadius" to "0",
        "maxFps" to "260",
        "enableVsync" to "false",
        "useVbo" to "true"
    )

    private val BALANCED_OPTIONS = mapOf(
        "renderDistance" to "8",
        "simulationDistance" to "5",
        "graphics" to "1",
        "smoothLighting" to "true",
        "ao" to "1",
        "particles" to "1",
        "mipmapLevels" to "2",
        "clouds" to "true",
        "entityDistance" to "75.0",
        "biomeBlendRadius" to "2",
        "maxFps" to "260",
        "enableVsync" to "false",
        "useVbo" to "true"
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun menuSettingFile() = File(FCLPath.FILES_DIR, "menu_setting.json")

    private fun readMenuSetting(): MenuSetting {
        val f = menuSettingFile()
        if (!f.isFile) return MenuSetting()
        return runCatching {
            GsonBuilder().setPrettyPrinting().create()
                .fromJson(f.readText(), MenuSetting::class.java) ?: MenuSetting()
        }.getOrDefault(MenuSetting())
    }

    private fun writeMenuSetting(ms: MenuSetting) {
        val f = menuSettingFile()
        f.parentFile?.mkdirs()
        f.writeText(GsonBuilder().setPrettyPrinting().create().toJson(ms))
    }

    /** 备份三个会被改动的文件；已备份过则不覆盖原始备份 */
    private fun backupOnce(ctx: Context, versionId: String, cfg: File, options: File) {
        val key = "bak_$versionId"
        if (prefs(ctx).getBoolean(key, false)) return
        val menu = menuSettingFile()
        listOf(cfg to File(cfg.parentFile, cfg.name + ".gunmu.bak"),
            options to File(options.parentFile, options.name + ".gunmu.bak"),
            menu to File(menu.parentFile, menu.name + ".gunmu.bak")).forEach { (src, dst) ->
            if (src.isFile && !dst.isFile) {
                runCatching { src.copyTo(dst, overwrite = false) }
            }
        }
        prefs(ctx).edit().putBoolean(key, true).apply()
    }

    private fun deviceHeapCap(ctx: Context): Int {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        val totalMb = (info.totalMem / 1024L / 1024L).toInt()
        return (totalMb / 3).coerceIn(2048, 4096)
    }

    @JvmStatic
    fun show(ctx: Context) {
        val profile = runCatching { Profiles.getSelectedProfile() }.getOrNull()
        val versionId = profile?.selectedVersion
        if (versionId.isNullOrBlank()) {
            Toast.makeText(ctx, R.string.turbo_no_version, Toast.LENGTH_LONG).show()
            return
        }
        val items = arrayOf(
            ctx.getString(R.string.turbo_turbo),
            ctx.getString(R.string.turbo_detail_turbo),
            ctx.getString(R.string.turbo_balanced),
            ctx.getString(R.string.turbo_detail_balanced),
            ctx.getString(R.string.turbo_restore)
        )
        val labels = items.mapIndexed { i, s ->
            if (i % 2 == 0) s else "    $s"
        }.toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle(R.string.turbo_title)
            .setItems(labels) { _, which ->
                runCatching {
                    when (which) {
                        0, 1 -> apply(ctx, versionId, MODE_TURBO)
                        2, 3 -> apply(ctx, versionId, MODE_BALANCED)
                        4 -> restore(ctx, versionId)
                    }
                }.onFailure { e ->
                    Toast.makeText(ctx, e.message ?: "failed", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun apply(ctx: Context, versionId: String, mode: String) {
        val profile = Profiles.getSelectedProfile()
        val repository = profile.repository
        val isTurbo = mode == MODE_TURBO
        val scale = if (isTurbo) 0.75 else 0.85
        val heap = minOf(3584, deviceHeapCap(ctx))
        val opts = if (isTurbo) TURBO_OPTIONS else BALANCED_OPTIONS

        val cfg = File(repository.getVersionRoot(versionId), "fclversion.cfg")
        val preOptions = File(repository.getRunDirectory(versionId), "options.txt")
        // 必须在写入任何版本设置前备份，否则会把新建的本地配置误当成「原始配置」备份
        if (!preOptions.parentFile.isDirectory) preOptions.parentFile?.mkdirs()
        backupOnce(ctx, versionId, cfg, preOptions)

        // 1. 当前版本独立的 JVM 参数与堆：先完整继承原生效设置，只覆盖性能相关项，
        //    否则新建的本地配置会把用户选好的渲染器 / Java / 版本隔离等重置掉
        val effective = profile.versionSetting
        val vs = repository.createLocalVersionSetting(versionId)
            ?: throw IllegalStateException(ctx.getString(R.string.turbo_no_version))
        vs.isUsesGlobal = false
        vs.java = effective.java
        vs.renderer = effective.renderer
        vs.driver = effective.driver
        vs.graphicsBackend = effective.graphicsBackend
        vs.isVKDriverSystem = effective.isVKDriverSystem
        vs.controller = effective.controller
        vs.isIsolateGameDir = effective.isIsolateGameDir
        vs.isNotCheckGame = effective.isNotCheckGame
        vs.isNotCheckMod = effective.isNotCheckMod
        vs.isNotCheckVulkan = effective.isNotCheckVulkan
        vs.isDebugLog = effective.isDebugLog
        vs.serverIp = effective.serverIp
        vs.minecraftArgs = effective.minecraftArgs
        vs.isAutoMemory = false
        vs.maxMemory = heap
        vs.javaArgs = JVM_ARGS

        val runDir = repository.getRunDirectory(versionId)
        val options = File(runDir, "options.txt")
        if (!options.parentFile.isDirectory) options.parentFile?.mkdirs()

        // 2. 渲染缩放 + 帧率上限（持续性能模式在鸿蒙/华为机型上会限制峰值频率导致帧率回落抖动，故关闭）
        val ms = readMenuSetting()
        ms.windowScale = scale
        ms.isForceResolution = false
        ms.isPerformanceMode = false
        ms.isRequestMaxRefreshRate = true
        ms.fpsLimit = 260
        writeMenuSetting(ms)

        // 3. 游戏内画质选项
        val gameOption = GameOption(runDir.absolutePath)
        opts.forEach { (k, v) -> gameOption.set(k, v) }
        gameOption.save()

        prefs(ctx).edit().putString("mode_$versionId", mode).apply()
        val label = ctx.getString(if (isTurbo) R.string.turbo_turbo else R.string.turbo_balanced)
        Toast.makeText(ctx, ctx.getString(R.string.turbo_applied, label), Toast.LENGTH_LONG).show()
    }

    private fun restore(ctx: Context, versionId: String) {
        val repository = Profiles.getSelectedProfile().repository
        val cfg = File(repository.getVersionRoot(versionId), "fclversion.cfg")
        val options = File(repository.getRunDirectory(versionId), "options.txt")
        val menu = menuSettingFile()

        // 1. 先让内存中的版本设置回到全局，避免后续保存又覆盖备份
        runCatching {
            repository.getLocalVersionSetting(versionId)?.let {
                it.isUsesGlobal = true
                it.javaArgs = ""
            }
        }
        // 2. 还原三份文件（原本不存在则删除我们生成的）
        listOf(cfg, options, menu).forEach { target ->
            val bak = File(target.parentFile, target.name + ".gunmu.bak")
            if (bak.isFile) {
                runCatching { bak.copyTo(target, overwrite = true) }
            } else if (target.isFile) {
                runCatching { target.delete() }
            }
        }
        prefs(ctx).edit().remove("mode_$versionId").remove("bak_$versionId").apply()
        Toast.makeText(ctx, R.string.turbo_restored, Toast.LENGTH_LONG).show()
    }
}
