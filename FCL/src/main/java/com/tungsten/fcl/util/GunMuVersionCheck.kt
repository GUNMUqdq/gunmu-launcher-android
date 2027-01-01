package com.tungsten.fcl.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.gson.JsonParser
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.Profiles
import java.net.HttpURLConnection
import java.net.URL

/**
 * 棍木启动器 · 版本检查：
 * 1. 检查棍木启动器自身在 GitHub Releases 的最新版本（优先走 releases/latest 302 跳转，避开 API 限流）；
 * 2. 检查当前选择的 MC 游戏版本对比官方正式版清单中的 latest.release（优先 BMCLAPI，失败回退 Mojang）。
 */
object GunMuVersionCheck {
    private const val RELEASES_LATEST_PAGE = "https://github.com/GUNMUqdq/gunmu-launcher-android/releases/latest"
    private const val RELEASES_LATEST_API = "https://api.github.com/repos/GUNMUqdq/gunmu-launcher-android/releases/latest"

    private class Result {
        var currentLauncher: String = ""
        var latestLauncher: String? = null
        var mcVersion: String? = null
        var latestMcRelease: String? = null
    }

    @JvmStatic
    fun check(ctx: Context) {
        if ((ctx as? Activity)?.isFinishing == true) return
        val progress = try {
            AlertDialog.Builder(ctx)
                .setTitle(R.string.version_check_title)
                .setMessage(R.string.version_check_checking)
                .setCancelable(false)
                .create()
                .also { it.show() }
        } catch (_: Exception) {
            null
        }

        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            val result = Result()
            result.currentLauncher = runCatching { ctx.getString(R.string.app_version) }.getOrDefault("1.8.4")

            result.latestLauncher = runCatching { fetchLatestLauncherTag() }.getOrNull()
            runCatching {
                val profile = Profiles.getSelectedProfile()
                val versionId = profile.selectedVersion
                if (!versionId.isNullOrBlank()) {
                    result.mcVersion = runCatching {
                        profile.repository.getGameVersion(versionId).orElse(versionId)
                    }.getOrDefault(versionId)
                }
            }
            result.latestMcRelease = runCatching { fetchLatestMcRelease() }.getOrNull()

            mainHandler.post {
                try {
                    progress?.dismiss()
                } catch (_: Exception) {
                }
                if (ctx is Activity && ctx.isFinishing) return@post
                showResult(ctx, result)
            }
        }.start()
    }

    private fun showResult(ctx: Context, r: Result) {
        val lines = mutableListOf<String>()
        val latestLauncher = r.latestLauncher
        val launcherNew = latestLauncher != null && isNewerVersion(latestLauncher, r.currentLauncher)

        if (latestLauncher == null) {
            lines.add(ctx.getString(R.string.version_check_failed))
        } else if (launcherNew) {
            lines.add(ctx.getString(R.string.version_check_launcher_new, r.currentLauncher, latestLauncher))
        } else {
            lines.add(ctx.getString(R.string.version_check_launcher_latest, r.currentLauncher, latestLauncher))
        }

        val mcVer = r.mcVersion
        val latestMc = r.latestMcRelease
        if (mcVer.isNullOrBlank()) {
            lines.add(ctx.getString(R.string.version_check_mc_none))
        } else if (latestMc == null) {
            lines.add(ctx.getString(R.string.version_check_failed))
        } else if (mcVer == latestMc) {
            lines.add(ctx.getString(R.string.version_check_mc_latest, mcVer))
        } else {
            lines.add(ctx.getString(R.string.version_check_mc_new, mcVer, latestMc))
        }

        try {
            val builder = AlertDialog.Builder(ctx)
                .setTitle(R.string.version_check_title)
                .setMessage(lines.joinToString("\n\n"))
                .setNegativeButton(android.R.string.ok, null)
            if (launcherNew) {
                builder.setPositiveButton(R.string.version_check_go_download) { _, _ ->
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_LATEST_PAGE)))
                    } catch (_: Exception) {
                        Toast.makeText(ctx, RELEASES_LATEST_PAGE, Toast.LENGTH_LONG).show()
                    }
                }
            }
            builder.show()
        } catch (_: Exception) {
            Toast.makeText(ctx, lines.joinToString(" "), Toast.LENGTH_LONG).show()
        }
    }

    private fun fetchLatestLauncherTag(): String? {
        val pageConn = open(RELEASES_LATEST_PAGE, followRedirects = false)
        try {
            val code = pageConn.responseCode
            if (code in 300..399) {
                val location = pageConn.getHeaderField("Location")
                if (!location.isNullOrBlank()) {
                    val tag = location.substringAfterLast('/').substringBefore('?').trim()
                    if (tag.isNotEmpty()) return tag
                }
            }
        } finally {
            pageConn.disconnect()
        }

        val apiConn = open(RELEASES_LATEST_API, followRedirects = true)
        try {
            if (apiConn.responseCode == 200) {
                val body = apiConn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                val tag = JsonParser.parseString(body).asJsonObject.get("tag_name")?.asString
                if (!tag.isNullOrBlank()) return tag
            }
        } finally {
            apiConn.disconnect()
        }
        return null
    }

    private fun fetchLatestMcRelease(): String? {
        val urls = listOf(
            "https://bmclapi2.bangbang93.com/mc/game/version_manifest.json",
            "https://launchermeta.mojang.com/mc/game/version_manifest.json"
        )
        for (u in urls) {
            val conn = open(u, followRedirects = true)
            try {
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                    val release = JsonParser.parseString(body).asJsonObject
                        .getAsJsonObject("latest")?.get("release")?.asString
                    if (!release.isNullOrBlank()) return release
                }
            } catch (_: Exception) {
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun open(url: String, followRedirects: Boolean): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = followRedirects
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", "GunMuLauncher")
        conn.setRequestProperty("Accept", "application/vnd.github+json, application/json, text/html;q=0.8")
        return conn
    }

    private fun isNewerVersion(latest: String, current: String): Boolean {
        fun parts(s: String): List<Int> =
            s.trim().removePrefix("v").removePrefix("V")
                .substringBefore('-')
                .split('.')
                .map { part -> part.filter { it.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(latest)
        val b = parts(current)
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
