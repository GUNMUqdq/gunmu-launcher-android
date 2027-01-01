package com.tungsten.fcl.activity

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tungsten.fcl.R
import com.tungsten.fclauncher.utils.FCLPath
import com.tungsten.fcllibrary.component.FCLActivity
import com.tungsten.fcllibrary.component.theme.ThemeEngine
import java.io.File

/**
 * 棍木启动器 · 壁纸中心：内置壁纸一键切换（同时应用到亮/暗模式），支持恢复默认动态壁纸。
 * 选择静态壁纸时暂停并隐藏默认动态壁纸层，避免视频盖在静态背景上方看不见效果。
 */
class WallpaperActivity : FCLActivity() {
    private data class Wallpaper(val labelRes: Int, val resId: Int)

    private val wallpapers = listOf(
        Wallpaper(R.string.wallpaper_name_him1, R.raw.gunmu_wp_him_1),
        Wallpaper(R.string.wallpaper_name_him2, R.raw.gunmu_wp_him_2),
        Wallpaper(R.string.wallpaper_name_him3, R.raw.gunmu_wp_him_3),
        Wallpaper(R.string.wallpaper_name_him4, R.raw.gunmu_wp_him_4),
        Wallpaper(R.string.wallpaper_name_him5, R.raw.gunmu_wp_him_5),
        Wallpaper(R.string.wallpaper_name_ember, R.raw.gunmu_wp_ember),
        Wallpaper(R.string.wallpaper_name_dusk, R.raw.gunmu_wp_dusk),
        Wallpaper(R.string.wallpaper_name_aurora, R.raw.gunmu_wp_aurora),
        Wallpaper(R.string.wallpaper_name_dawn, R.raw.gunmu_wp_dawn),
    )

    private lateinit var btnMute: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wallpaper)
        findViewById<TextView>(R.id.wallpaper_back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.wallpaper_reset).setOnClickListener { resetWallpaper() }

        val grid = findViewById<RecyclerView>(R.id.wallpaper_grid)
        grid.layoutManager = GridLayoutManager(this, 3)
        grid.adapter = WallpaperAdapter(wallpapers) { wp -> applyWallpaper(wp.resId) }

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
    }

    private class WallpaperAdapter(
        private val items: List<Wallpaper>,
        private val onClick: (Wallpaper) -> Unit
    ) : RecyclerView.Adapter<WallpaperAdapter.Holder>() {
        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val card: View = view.findViewById(R.id.wp_item_card)
            val image: ImageView = view.findViewById(R.id.wp_item_image)
            val label: TextView = view.findViewById(R.id.wp_item_label)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_wallpaper, parent, false)
            return Holder(view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val wp = items[position]
            holder.card.clipToOutline = true
            holder.image.setImageResource(wp.resId)
            holder.label.text = holder.itemView.context.getString(wp.labelRes)
            holder.card.setOnClickListener { onClick(wp) }
        }

        override fun getItemCount(): Int = items.size
    }

    private fun applyWallpaper(resId: Int) {
        Thread {
            try {
                val tmp = File(cacheDir, "gunmu_wallpaper_apply_${System.currentTimeMillis()}.jpg")
                resources.openRawResource(resId).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                runOnUiThread {
                    if (!isFinishing) applyPath(tmp.absolutePath)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, R.string.wallpaper_apply_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun applyPath(path: String?) {
        try {
            val main = runCatching { MainActivity.getInstance() }.getOrNull()
            val backgroundView = runCatching { main?.binding?.background }.getOrNull()
            if (path != null) {
                // 选静态壁纸时关闭动态壁纸显示，防止 VideoView 盖在静态背景上面
                getSharedPreferences("launcher", Context.MODE_PRIVATE).edit()
                    .putBoolean("live_wallpaper_disabled", true).apply()
                runCatching { main?.setupLiveBackground() }
            }
            ThemeEngine.getInstance().applyAndSave(
                this,
                backgroundView,
                path,
                path
            )
            if (path != null) {
                Toast.makeText(this, R.string.wallpaper_applied, Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            if (path != null) {
                Toast.makeText(this, R.string.wallpaper_apply_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun resetWallpaper() {
        Thread {
            try {
                getSharedPreferences("launcher", Context.MODE_PRIVATE).edit()
                    .putBoolean("live_wallpaper_disabled", false).apply()
                File(FCLPath.DK_BACKGROUND_PATH).delete()
                File(FCLPath.LT_BACKGROUND_PATH).delete()
            } catch (_: Exception) {
            }
            runOnUiThread {
                if (!isFinishing) {
                    applyPath(null)
                    runCatching { MainActivity.getInstance().restoreDefaultLiveWallpaper() }
                    Toast.makeText(this, R.string.wallpaper_applied, Toast.LENGTH_SHORT).show()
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
