package com.tungsten.fcl.activity

import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fclauncher.utils.FCLPath
import com.tungsten.fcllibrary.component.FCLActivity
import com.tungsten.fcllibrary.component.theme.ThemeEngine
import java.io.File

/**
 * 棍木启动器 · 壁纸中心：内置壁纸一键切换（对当前亮/暗模式生效），支持恢复默认。
 */
class WallpaperActivity : FCLActivity() {
    private data class Wallpaper(val labelRes: Int, val resId: Int)

    private val wallpapers = listOf(
        Wallpaper(R.string.wallpaper_name_ember, R.raw.gunmu_wp_ember),
        Wallpaper(R.string.wallpaper_name_dusk, R.raw.gunmu_wp_dusk),
        Wallpaper(R.string.wallpaper_name_aurora, R.raw.gunmu_wp_aurora),
        Wallpaper(R.string.wallpaper_name_dawn, R.raw.gunmu_wp_dawn),
    )
    private lateinit var btnMute: TextView
    private val imageIds = intArrayOf(R.id.wp_image_1, R.id.wp_image_2, R.id.wp_image_3, R.id.wp_image_4)
    private val cardIds = intArrayOf(R.id.wp_card_1, R.id.wp_card_2, R.id.wp_card_3, R.id.wp_card_4)
    private val labelIds = intArrayOf(R.id.wp_label_1, R.id.wp_label_2, R.id.wp_label_3, R.id.wp_label_4)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wallpaper)
        findViewById<TextView>(R.id.wallpaper_back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.wallpaper_reset).setOnClickListener { resetWallpaper() }
        btnMute = findViewById(R.id.wallpaper_mute)
        updateMuteLabel()
        btnMute.setOnClickListener {
            val main = runCatching { MainActivity.getInstance() }.getOrNull()
            val current = main?.isLiveWallpaperMuted()
                ?: getSharedPreferences("launcher", Context.MODE_PRIVATE).getBoolean("videoBackgroundMuted", true)
            val next = !current
            if (main != null) {
                main.setLiveWallpaperMuted(next)
            } else {
                getSharedPreferences("launcher", Context.MODE_PRIVATE).edit()
                    .putBoolean("videoBackgroundMuted", next).apply()
            }
            updateMuteLabel(next)
        }
        wallpapers.forEachIndexed { index, wp ->
            val card = findViewById<View>(cardIds[index])
            val image = findViewById<ImageView>(imageIds[index])
            val label = findViewById<TextView>(labelIds[index])
            card.clipToOutline = true
            image.setImageResource(wp.resId)
            label.text = getString(wp.labelRes)
            card.setOnClickListener { applyWallpaper(wp.resId) }
        }
    }

    private fun applyWallpaper(resId: Int) {
        val night = ThemeEngine.isNightMode(this)
        Thread {
            try {
                val tmp = File(cacheDir, "gunmu_wallpaper_apply.jpg")
                resources.openRawResource(resId).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                runOnUiThread {
                    if (!isFinishing) applyPath(tmp.absolutePath, night)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, R.string.wallpaper_apply_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun applyPath(path: String?, night: Boolean) {
        try {
            val main = runCatching { MainActivity.getInstance() }.getOrNull()
            val backgroundView = runCatching { main?.binding?.background }.getOrNull()
            ThemeEngine.getInstance().applyAndSave(
                this,
                backgroundView,
                if (night) null else path,
                if (night) path else null
            )
            Toast.makeText(this, R.string.wallpaper_applied, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.wallpaper_apply_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun resetWallpaper() {
        val night = ThemeEngine.isNightMode(this)
        Thread {
            try {
                File(FCLPath.DK_BACKGROUND_PATH).delete()
                File(FCLPath.LT_BACKGROUND_PATH).delete()
            } catch (_: Exception) {
            }
            runOnUiThread {
                if (!isFinishing) {
                    applyPath(null, night)
                    runCatching { MainActivity.getInstance().restoreDefaultLiveWallpaper() }
                }
            }
        }.start()
    }

    private fun updateMuteLabel(mutedOverride: Boolean? = null) {
        val muted = mutedOverride
            ?: runCatching { MainActivity.getInstance().isLiveWallpaperMuted() }.getOrNull()
            ?: getSharedPreferences("launcher", Context.MODE_PRIVATE).getBoolean("videoBackgroundMuted", true)
        btnMute.text = getString(if (muted) R.string.live_mute_muted else R.string.live_mute_sound)
    }
}
