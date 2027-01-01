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

    private const val DEFAULT_ANN_TITLE = "棍木启动器 1.8.7｜AI 游戏助手上线"
    private const val DEFAULT_ANN_CONTENT =
        "1.8.7 新增「AI 游戏助手」，填入 API 即可让 AI 帮你在 MC 里省事：\n\n" +
                "一、三大核心模式：\n" +
                "1. 找整合包：按玩法和 MC 版本推荐真实整合包，点按钮直接跳到启动器「整合包下载」搜索并安装。\n" +
                "2. 写指令：按游戏版本写 /give、附魔、传送、召唤等指令，一键复制（游戏内调用还能一键「复制并返回游戏」）。超长指令自动提醒命令方块执行，支持逐条分批复制。\n" +
                "3. 做建筑：给建材清单和分层彩色蓝图（可切上一页/下一页图层），自动生成 /fill、/setblock 建造指令（合并横向相同方块），支持分批复制与导出 .mcfunction 文件。\n\n" +
                "二、入口位置：\n" +
                "- 启动器内：设置 → 启动器设置 → AI 游戏助手\n" +
                "- 游戏内：按悬浮球 → 右菜单 → 功能 → AI 游戏助手\n\n" +
                "三、API 说明：兼容 OpenAI /chat/completions 格式（DeepSeek、Kimi、智谱、通义千问、硅基流动、OpenAI、OpenRouter 均可）。右上角「API 设置」里选服务商预设、填 API Key 后点「测试连接」确认可用。API Key 只保存在你自己手机本地。\n\n" +
                "—— 棍木"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @JvmStatic
    fun title(ctx: Context): String =
        prefs(ctx).getString("title", null)?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.app_name)

    @JvmStatic
    fun subtitle(ctx: Context): String =
        prefs(ctx).getString("subtitle", null)?.takeIf { it.isNotBlank() } ?: "棍木 · 为帧率而生"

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
