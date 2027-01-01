package com.tungsten.fcl.util

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.tungsten.fcl.FCLApp
import com.tungsten.fcl.R
import com.tungsten.fcllibrary.component.theme.ThemeEngine
import com.tungsten.fcllibrary.component.theme.ThemePreference
import com.tungsten.fcllibrary.component.theme.themeDataStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.InternalSerializationApi

/**
 * 棍木启动器 · 视觉风格切换器。
 *
 * 4 套风格共用同一批 drawable，背景/描边/圆角全部走 ?attr/gunmu*，
 * 由 FCLActivity.onCreate 在 super.onCreate 之前 setTheme，因此所有页面一次生效。
 */
object GunMuStyle {
    private const val PREF = "gunmu_visual_style"
    private const val PREF_INITIALIZED = "gunmu_visual_style_initialized"
    private const val PREF_MIGRATED_AMETHYST = "gunmu_visual_style_migrated_amethyst"

    const val AMETHYST = "amethyst"
    const val INK = "ink"
    const val VERMILION = "vermilion"
    const val ARCADE = "arcade"
    const val GLASS = "glass"

    data class Style(
        val id: String,
        val nameRes: Int,
        val descRes: Int,
        val themeRes: Int,
        val accentLight: Int,
        val accentDark: Int
    )

    val styles: List<Style> = listOf(
        Style(
            AMETHYST, R.string.style_amethyst, R.string.style_amethyst_desc,
            R.style.Theme_GunMu_Amethyst, 0xFF7C4DFF.toInt(), 0xFF9E7BFF.toInt()
        ),
        Style(
            INK, R.string.style_ink, R.string.style_ink_desc,
            R.style.Theme_GunMu_Ink, 0xFF8BE04E.toInt(), 0xFFA3F267.toInt()
        ),
        Style(
            VERMILION, R.string.style_vermilion, R.string.style_vermilion_desc,
            R.style.Theme_GunMu_Vermilion, 0xFFD94332.toInt(), 0xFFEE5B47.toInt()
        ),
        Style(
            ARCADE, R.string.style_arcade, R.string.style_arcade_desc,
            R.style.Theme_GunMu_Arcade, 0xFF22E6F5.toInt(), 0xFF4DF2FF.toInt()
        ),
        Style(
            GLASS, R.string.style_glass, R.string.style_glass_desc,
            R.style.Theme_GunMu_Glass, 0xFFE06A1F.toInt(), 0xFFF07A2A.toInt()
        )
    )

    @JvmStatic
    fun getStyleId(context: Context): String {
        val saved = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("id", AMETHYST) ?: AMETHYST
        return styles.firstOrNull { it.id == saved }?.id ?: AMETHYST
    }

    @JvmStatic
    fun getStyle(context: Context): Style =
        styles.first { it.id == getStyleId(context) }

    @JvmStatic
    fun getThemeRes(context: Context): Int = getStyle(context).themeRes

    /**
     * 首次启动时把主题主色对齐到默认风格（不覆盖用户之后用调色板自定义的配色）。
     * 必须在 ThemeEngine.setupThemeEngine 之后调用。
     */
    /**
     * v1.8.13 一次性迁移：仍停留在旧默认风格（墨木机能）的用户切到「暗夜紫晶」品牌风格，
     * 并把主题强调色同步为紫晶色；用户手动选过的其他风格与自定义调色不动。
     * 必须在 ThemeEngine.setupThemeEngine 之后、setTheme 之前调用。
     */
    @JvmStatic
    fun migrateToAmethyst(context: Context) {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (prefs.getBoolean(PREF_MIGRATED_AMETHYST, false)) return
        prefs.edit().putBoolean(PREF_MIGRATED_AMETHYST, true).apply()
        val saved = prefs.getString("id", INK) ?: INK
        if (saved == INK && prefs.getBoolean(PREF_INITIALIZED, false)) {
            val style = styles.first { it.id == AMETHYST }
            prefs.edit().putString("id", AMETHYST).apply()
            ThemeEngine.getInstance().applyAndSave(context, style.accentLight)
            ThemeEngine.getInstance().applyAndSaveDark(context, style.accentDark)
        }
    }

    @JvmStatic
    fun ensureInitialAccent(context: Context) {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (prefs.getBoolean(PREF_INITIALIZED, false)) return
        prefs.edit().putBoolean(PREF_INITIALIZED, true).apply()
        val style = getStyle(context)
        ThemeEngine.getInstance().applyAndSave(context, style.accentLight)
        ThemeEngine.getInstance().applyAndSaveDark(context, style.accentDark)
    }

    /** 用户主动切换风格：保存并同步强调色，随后由调用方 recreate Activity 让主题属性生效 */
    @OptIn(InternalSerializationApi::class)
    @JvmStatic
    fun apply(context: Context, styleId: String) {
        val style = styles.firstOrNull { it.id == styleId } ?: return
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("id", style.id)
            .putBoolean(PREF_INITIALIZED, true)
            .apply()
        ThemeEngine.getInstance().applyColor(style.accentLight)
        ThemeEngine.getInstance().applyColorDark(style.accentDark)
        // 同步落盘：紧接着会 recreate Activity，异步写 DataStore 可能被新 Activity 读到旧配色
        runBlocking {
            context.themeDataStore.updateData { pref ->
                ThemePreference(
                    color = style.accentLight,
                    colorDark = style.accentDark,
                    color2 = pref.color2,
                    color2Dark = pref.color2Dark,
                    fullscreen = pref.fullscreen,
                    closeSkinModel = pref.closeSkinModel,
                    animationSpeed = pref.animationSpeed,
                    colorAlpha = pref.colorAlpha
                )
            }
        }
    }

    @JvmStatic
    fun showPicker(context: Context) {
        val current = getStyleId(context)
        val labels = styles.map { "${context.getString(it.nameRes)}  ·  ${context.getString(it.descRes)}" }
            .toTypedArray()
        val checked = styles.indexOfFirst { it.id == current }.coerceAtLeast(0)
        AlertDialog.Builder(context)
            .setTitle(R.string.style_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val target = styles[which]
                if (target.id == current) {
                    dialog.dismiss()
                } else {
                    dialog.dismiss()
                    apply(context, target.id)
                    Toast.makeText(context, R.string.style_applied, Toast.LENGTH_SHORT).show()
                    FCLApp.getActivity()?.recreate()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
