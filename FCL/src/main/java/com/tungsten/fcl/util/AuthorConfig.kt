package com.tungsten.fcl.util

import android.content.Context
import androidx.core.content.edit
import com.tungsten.fcl.R

/**
 * 棍木启动器 · 作者专属配置：标题、副标题、版本号显示、作者名、公告内容与进入口令。
 * 由「设置 → 启动器设置 → 作者专属」进入控制台修改。
 */
object AuthorConfig {
    private const val PREFS = "gunmu_author"
    const val DEFAULT_CODE = "gunmu2027"

    private const val DEFAULT_ANN_TITLE = "棍木启动器 v1.5.0 反馈中心上线"
    private const val DEFAULT_ANN_CONTENT =
        "棍木启动器 v1.5.0：\n\n" +
                "· 新增「反馈中心」：功能建议 / Bug 反馈一键直达作者，自动附带设备信息\n" +
                "· 支持附带最近启动器与游戏日志、复制或分享到群聊、提交 GitHub Issues\n" +
                "· 深色玻璃质感延续 v1.4.0：压暗遮罩、统一圆角与橙色点缀\n" +
                "· 保留音乐、壁纸、作者专属、一键配置、一键汉化与一键下载\n\n" +
                "由 棍木 (GunMu) 制作维护，基于 Fold Craft Launcher（GPL-3.0）。\n" +
                "感谢使用，祝你玩得开心！"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @JvmStatic
    fun title(ctx: Context): String =
        prefs(ctx).getString("title", null)?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.app_name)

    @JvmStatic
    fun subtitle(ctx: Context): String =
        prefs(ctx).getString("subtitle", null)?.takeIf { it.isNotBlank() } ?: "GUNMU LAUNCHER"

    @JvmStatic
    fun version(ctx: Context): String =
        prefs(ctx).getString("version", null)?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.app_version)

    @JvmStatic
    fun author(ctx: Context): String =
        prefs(ctx).getString("author", null)?.takeIf { it.isNotBlank() } ?: "棍木 (GunMu)"

    @JvmStatic
    fun announcementTitle(ctx: Context): String =
        prefs(ctx).getString("ann_title", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_ANN_TITLE

    @JvmStatic
    fun announcementContent(ctx: Context): String =
        prefs(ctx).getString("ann_content", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_ANN_CONTENT

    @JvmStatic
    fun announcementDate(ctx: Context): String =
        prefs(ctx).getString("ann_date", null)?.takeIf { it.isNotBlank() } ?: "2027-01-01"

    @JvmStatic
    fun code(ctx: Context): String =
        prefs(ctx).getString("code", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_CODE

    @JvmStatic
    fun raw(ctx: Context, key: String, def: String): String = prefs(ctx).getString(key, def) ?: def

    @JvmStatic
    fun save(ctx: Context, value: String, key: String) {
        prefs(ctx).edit { putString(key, value.trim()) }
        // 公告变更后重新显示
        ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit {
            putInt("ignore_announcement", 0)
        }
    }

    @JvmStatic
    fun reset(ctx: Context) {
        prefs(ctx).edit { clear() }
        ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit {
            putInt("ignore_announcement", 0)
        }
    }
}
