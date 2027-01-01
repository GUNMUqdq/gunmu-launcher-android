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

    private const val DEFAULT_ANN_TITLE = "棍木启动器 1.8.4｜帧率解锁 + 趣味彩蛋"
    private const val DEFAULT_ANN_CONTENT =
        "1.8.4 针对卡顿掉帧做了根源修复，并加了几个新东西：\n\n" +
                "一、修复掉帧：移除旧性能预设写死的 60 帧上限，关闭会触发华为/鸿蒙温控限频的「持续性能模式」，JVM GC 停顿目标从 100ms 收紧到 50ms，堆内存扩大到最高 3.5GB。老用户升级后下次启动自动生效。\n\n" +
                "二、游戏内右菜单「调试」分类新增「帧率上限」下拉框（30~240 及无限制），每次启动自动写入游戏。\n\n" +
                "三、附魔台顶面和侧面换成 HIM 梗图材质（自动挂载启用）；进入游戏主界面前的加载背景换成默认动态壁纸。\n\n" +
                "四、默认触屏按键改为中文名称（轮盘方向不变）；启动器设置新增「检查版本是否最新」。\n\n" +
                "提示：建议在游戏设置里关闭垂直同步、渲染分辨率缩放调到 75%~85%。\n\n" +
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
