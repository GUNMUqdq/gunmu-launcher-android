package com.tungsten.fcl.util

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.Window
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fclauncher.utils.FCLPath
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 棍木启动器 · 一键汉化：
 * 1) 把当前选中实例的 options.txt 设为简体中文（lang:zh_cn + forceUnicodeFont:true）
 * 2) 从 CFPA（Minecraft-Mod-Language-Package）自动构建下载模组汉化资源包
 * 3) 下载完成后放入 resourcepacks/ 并在 options.txt 中自动启用
 *
 * 说明：资源包在线下载，不随 APK 打包；需要联网。若下载失败，语言仍会被设为简体中文。
 */
object GameTranslator {
    private const val API_URL =
        "https://api.github.com/repos/CFPAOrg/Minecraft-Mod-Language-Package/releases/tags/autobuild"
    private const val DL_BASE =
        "https://github.com/CFPAOrg/Minecraft-Mod-Language-Package/releases/download/autobuild/"
    private const val PACK_PREFIX = "Minecraft-Mod-Language-Modpack"

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private data class PackAsset(val name: String, val url: String)

    @JvmStatic
    fun show(ctx: Context) {
        val profile = try {
            Profiles.getSelectedProfile()
        } catch (_: Exception) {
            null
        }
        val version = profile?.selectedVersion
        if (profile == null || version.isNullOrBlank()) {
            Toast.makeText(ctx, R.string.translate_no_version, Toast.LENGTH_LONG).show()
            return
        }
        val runDir = try {
            profile.repository.getRunDirectory(version)
        } catch (_: Exception) {
            null
        }
        if (runDir == null) {
            Toast.makeText(ctx, R.string.translate_failed, Toast.LENGTH_LONG).show()
            return
        }
        showDialog(ctx, version, runDir)
    }

    private fun showDialog(ctx: Context, version: String, runDir: File) {
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_translate)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val width = (ctx.resources.displayMetrics.widthPixels * 0.56f).toInt().coerceAtLeast(480)
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)

        val status = dialog.findViewById<TextView>(R.id.translate_status)
        val progress = dialog.findViewById<ProgressBar>(R.id.translate_progress)
        val btnStart = dialog.findViewById<TextView>(R.id.translate_start)
        val btnClose = dialog.findViewById<TextView>(R.id.translate_close)

        var running = false
        var finished = false

        fun ui(block: () -> Unit) {
            main.post {
                try {
                    if (dialog.isShowing) block()
                } catch (_: Exception) {
                }
            }
        }

        val setStatus: (String) -> Unit = { text -> ui { status.text = text } }
        val reportProgress: (Long, Long) -> Unit = { done, total ->
            ui {
                if (total > 0) {
                    progress.progress = ((done * 100) / total).toInt().coerceIn(0, 100)
                } else {
                    progress.progress = 0
                }
            }
        }

        fun start() {
            if (running) return
            running = true
            finished = false
            ui {
                btnStart.isEnabled = false
                btnStart.alpha = 0.5f
                btnStart.text = ctx.getString(R.string.translate_start)
                progress.progress = 0
                status.text = ctx.getString(R.string.translate_step_lang)
            }
            executor.execute {
                try {
                    // ---- 1. 先写入中文语言 ----
                    try {
                        applyLanguage(runDir)
                    } catch (_: Exception) {
                    }
                    setStatus(ctx.getString(R.string.translate_step_fetch))

                    // ---- 2. 找到合适的汉化资源包 ----
                    val fabric = isFabricInstance(version, runDir)
                    var assets = fetchAssets()
                    var asset = pickAsset(version, fabric, assets)
                    var directTried = false

                    // ---- 3. 下载资源包（失败时按直接链接再试） ----
                    val resourcePacks = File(runDir, "resourcepacks")
                    if (!resourcePacks.exists()) resourcePacks.mkdirs()
                    var lastError = "unknown"

                    if (asset != null) {
                        try {
                            downloadAsset(ctx, asset, resourcePacks, setStatus, reportProgress)
                            applyPack(runDir, asset.name)
                            ui { progress.progress = 100 }
                            ui {
                                status.text = ctx.getString(R.string.translate_done)
                                finished = true
                                running = false
                                btnStart.isEnabled = true
                                btnStart.alpha = 1f
                                btnStart.text = ctx.getString(R.string.translate_done_btn)
                            }
                            return@execute
                        } catch (e: Exception) {
                            lastError = e.message ?: e.javaClass.simpleName
                        }
                    }

                    // API 失败或下载失败：按已知版本命名规则直接拼接下载链接尝试
                    if (!directTried) {
                        directTried = true
                        for (cand in fallbackCandidates(version, fabric)) {
                            try {
                                setStatus(ctx.getString(R.string.translate_step_download_unknown, "0 B"))
                                downloadAsset(ctx, cand, resourcePacks, setStatus, reportProgress)
                                applyPack(runDir, cand.name)
                                ui { progress.progress = 100 }
                                ui {
                                    status.text = ctx.getString(R.string.translate_done)
                                    finished = true
                                    running = false
                                    btnStart.isEnabled = true
                                    btnStart.alpha = 1f
                                    btnStart.text = ctx.getString(R.string.translate_done_btn)
                                }
                                return@execute
                            } catch (e: Exception) {
                                lastError = e.message ?: e.javaClass.simpleName
                            }
                        }
                    }

                    // ---- 4. 全部失败：语言已改，提示可重试 ----
                    running = false
                    ui {
                        status.text = ctx.getString(R.string.translate_failed, lastError)
                        btnStart.isEnabled = true
                        btnStart.alpha = 1f
                        btnStart.text = ctx.getString(R.string.translate_retry)
                    }
                } catch (e: Exception) {
                    running = false
                    ui {
                        status.text = ctx.getString(R.string.translate_failed, e.message ?: e.javaClass.simpleName)
                        btnStart.isEnabled = true
                        btnStart.alpha = 1f
                        btnStart.text = ctx.getString(R.string.translate_retry)
                    }
                }
            }
        }

        btnStart.setOnClickListener {
            if (finished) {
                dialog.dismiss()
            } else {
                start()
            }
        }
        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    // ---------------- 资源包列表 / 匹配 ----------------

    private fun fetchAssets(): List<PackAsset> {
        val conn = httpGet(API_URL, 12000, 20000)
        try {
            if (conn.responseCode != 200) return emptyList()
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            val arr = json.optJSONArray("assets") ?: return emptyList()
            val out = ArrayList<PackAsset>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name")
                val url = o.optString("browser_download_url")
                if (!name.endsWith(".zip", true)) continue
                if (!name.startsWith(PACK_PREFIX, true)) continue
                if (url.isBlank()) continue
                out.add(PackAsset(name, url))
            }
            return out
        } catch (_: Exception) {
            return emptyList()
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun versionKeys(version: String): List<String> {
        val m = Regex("(\\d+)\\.(\\d+)").find(version) ?: return emptyList()
        val major = m.groupValues[1]
        val minor = m.groupValues[2]
        val keys = ArrayList<String>()
        keys.add("$major-$minor")
        // 1.10.2 这类三段版本
        val m3 = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(version)
        if (m3 != null) {
            keys.add(0, "${m3.groupValues[1]}-${m3.groupValues[2]}-${m3.groupValues[3]}")
        }
        keys.add(major)
        return keys.distinct()
    }

    private fun pickAsset(version: String, fabric: Boolean, assets: List<PackAsset>): PackAsset? {
        if (assets.isEmpty()) return null
        val pool = assets.filter { it.name.endsWith(".zip", true) }

        fun toFabricValid(name: String): Boolean = name.contains("-Fabric", true)

        // 1) 精确匹配版本键（如 26-1 / 1-21 / 1-10-2）
        for (key in versionKeys(version)) {
            val exact = pool.filter {
                val base = it.name.removeSuffix(".zip").removePrefix("$PACK_PREFIX-")
                base.equals(key, true) || base.equals("$key-Fabric", true)
            }
            if (exact.isNotEmpty()) {
                return exact.firstOrNull { toFabricValid(it.name) == fabric } ?: exact.firstOrNull()
            }
        }

        // 2) 同主版本、次版本不高于当前版本里取最新的（如 26.4.1 -> 26-1）
        val req = Regex("(\\d+)\\.(\\d+)").find(version)
        if (req != null) {
            val major = req.groupValues[1].toIntOrNull()
            val minor = req.groupValues[2].toIntOrNull()
            if (major != null && minor != null) {
                data class K(val major: Int, val minor: Int, val fabric: Boolean, val asset: PackAsset)
                val list = pool.mapNotNull {
                    val base = it.name.removeSuffix(".zip").removePrefix("$PACK_PREFIX-")
                    val mm = Regex("^(\\d+)-(\\d+)(-Fabric)?$").find(base) ?: return@mapNotNull null
                    K(
                        mm.groupValues[1].toIntOrNull() ?: return@mapNotNull null,
                        mm.groupValues[2].toIntOrNull() ?: return@mapNotNull null,
                        mm.groupValues[3].isNotEmpty(),
                        it
                    )
                }
                val sameMajor = list.filter { it.major == major && it.minor <= minor }
                if (sameMajor.isNotEmpty()) {
                    val best = sameMajor.sortedByDescending { it.minor }.first()
                    val sameMinorList = sameMajor.filter { it.minor == best.minor }
                    return sameMinorList.firstOrNull { it.fabric == fabric }?.asset
                        ?: sameMinorList.first().asset
                }
            }
        }

        // 3) 通用包
        pool.firstOrNull { it.name.equals("$PACK_PREFIX.zip", true) }?.let { return it }
        // 4) 兜底：任意包（优先匹配加载器类型）
        return pool.firstOrNull { toFabricValid(it.name) == fabric } ?: pool.firstOrNull()
    }

    private fun fallbackCandidates(version: String, fabric: Boolean): List<PackAsset> {
        val names = ArrayList<String>()
        for (key in versionKeys(version)) {
            if (fabric) names.add("$PACK_PREFIX-$key-Fabric.zip")
            names.add("$PACK_PREFIX-$key.zip")
        }
        // 常见历史版本兜底
        for (key in listOf("26-1", "1-21", "1-20", "1-19", "1-18", "1-16")) {
            if (fabric) names.add("$PACK_PREFIX-$key-Fabric.zip")
            names.add("$PACK_PREFIX-$key.zip")
        }
        names.add("$PACK_PREFIX.zip")
        return names.distinct().map { PackAsset(it, DL_BASE + it) }
    }

    private fun isFabricInstance(version: String, runDir: File): Boolean {
        if (version.contains("fabric", true)) return true
        return try {
            val json = File(FCLPath.SHARED_COMMON_DIR, "versions/$version/$version.json")
            json.exists() && json.readText().contains("fabric", true)
        } catch (_: Exception) {
            false
        }
    }

    // ---------------- 下载 ----------------

    private fun httpGet(url: String, connectTimeout: Int, readTimeout: Int): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = connectTimeout
        conn.readTimeout = readTimeout
        conn.setRequestProperty("User-Agent", "GunMuLauncher")
        conn.setRequestProperty("Accept", "*/*")
        return conn
    }

    private fun downloadAsset(
        ctx: Context,
        asset: PackAsset,
        resourcePacksDir: File,
        setStatus: (String) -> Unit,
        onProgress: (Long, Long) -> Unit
    ) {
        val dest = File(resourcePacksDir, asset.name)
        if (dest.exists() && dest.length() > 1024 * 1024) {
            // 已下载过：直接复用
            setStatus(ctx.getString(R.string.translate_step_apply))
            return
        }
        val tmp = File(resourcePacksDir, asset.name + ".part")
        val conn = httpGet(asset.url, 20000, 60000)
        try {
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code")
            val total = conn.contentLengthLong
            var lastUpdate = 0L
            var lastProgress = -1
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        done += read
                        val pct = if (total > 0) ((done * 100) / total).toInt() else -1
                        val now = System.currentTimeMillis()
                        if (pct != lastProgress || now - lastUpdate > 250) {
                            lastProgress = pct
                            lastUpdate = now
                            onProgress(done, total)
                            if (total > 0) {
                                setStatus(
                                    ctx.getString(
                                        R.string.translate_step_download, pct,
                                        mb(done), mb(total)
                                    )
                                )
                            } else {
                                setStatus(ctx.getString(R.string.translate_step_download_unknown, mb(done)))
                            }
                        }
                    }
                    output.flush()
                    if (total > 0 && done < total) throw IOException("download incomplete")
                }
            }
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw e
        } finally {
            runCatching { conn.disconnect() }
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) throw IOException("rename failed")
        setStatus(ctx.getString(R.string.translate_step_apply))
    }

    private fun mb(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes / 1048576f)

    // ---------------- options.txt ----------------

    private fun optionsFile(runDir: File): File = File(runDir, "options.txt")

    private fun applyLanguage(runDir: File) {
        val f = optionsFile(runDir)
        val lines = if (f.exists()) f.readLines().toMutableList() else mutableListOf()
        setOrAdd(lines, "lang", "zh_cn")
        setOrAdd(lines, "forceUnicodeFont", "true")
        f.parentFile?.mkdirs()
        f.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    private fun applyPack(runDir: File, packFileName: String) {
        val f = optionsFile(runDir)
        val lines = if (f.exists()) f.readLines().toMutableList() else mutableListOf()
        setOrAdd(lines, "lang", "zh_cn")
        setOrAdd(lines, "forceUnicodeFont", "true")
        val entry = "file/$packFileName"
        addToJsonList(lines, "resourcePacks", entry)
        // MC 会提示资源包版本不匹配；写入 incompatibleResourcePacks 表示已确认兼容
        addToJsonList(lines, "incompatibleResourcePacks", entry)
        f.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    private fun setOrAdd(lines: MutableList<String>, key: String, value: String) {
        val idx = lines.indexOfFirst { it.startsWith("$key:") }
        if (idx >= 0) lines[idx] = "$key:$value" else lines.add("$key:$value")
    }

    private fun addToJsonList(lines: MutableList<String>, key: String, item: String) {
        val idx = lines.indexOfFirst { it.startsWith("$key:") }
        val raw = if (idx >= 0) lines[idx].substringAfter("$key:").trim() else "[]"
        val items = ArrayList<String>()
        val body = raw.trim().removePrefix("[").removeSuffix("]").trim()
        if (body.isNotEmpty()) {
            // options.txt 里是 JSON 字符串数组，简单按逗号拆分并去引号
            body.split(",").forEach { part ->
                val v = part.trim().trim('"')
                if (v.isNotEmpty()) items.add(v)
            }
        }
        if (item !in items) items.add(item)
        val json = items.joinToString(",", "[", "]") {
            "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }
        if (idx >= 0) lines[idx] = "$key:$json" else lines.add("$key:$json")
    }
}
