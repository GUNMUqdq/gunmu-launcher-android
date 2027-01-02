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

    private const val DEFAULT_ANN_TITLE = "棍木启动器 1.8.18｜修复模组加载器安装卡死假象与品牌清理"
    private const val DEFAULT_ANN_CONTENT =
        "1.8.18 更新：修复 Forge/NeoForge 等模组加载器安装时误用游戏下载模板导致 0 B/s、百分比倒退卡死的假象，改为清晰的分步安装进度；安装器 JVM 补充堆内存参数避免反编译失败；通知栏与界面中的 FCL 字样已统一替换为棍木。\n\n" +
        "历史更新记录：\n\n" +
                "一、游戏内菜单新增快捷入口：点 HIM 悬浮球拉开左侧菜单，第一行就是「音乐播放器」和「快捷联机」。音乐播放器可直接在游戏里播放手机本地歌曲（上一首/暂停/下一首/拖进度），关掉窗口音乐继续响，也能直接开网易云/QQ 音乐网页；快捷联机一键直达联机窗口（首次需同意合规提示）。右菜单「功能」里也加了音乐播放器按钮。\n\n" +
                "二、跑图/移动掉帧的真正根源修复：之前版本写的画质键名（graphics、clouds、entityDistance）不是 MC 官方键名被游戏忽略了！这次按官方规范改成 graphicsMode=0（关闭高品质镂空树叶）、renderClouds=false（关云）、entityDistanceScaling=0.5、关闭实体阴影；模拟距离改到合法最小值 5（之前写 4 越界会回退到默认 12 导致 CPU 跑图算模拟压力暴增）；视距默认 6。\n\n" +
                "三、修复触屏被误判挂机锁 30 帧：MC 默认「1 分钟无键鼠操作自动降到 30 帧、9 分钟降到 10 帧」，触屏按住方向键跑图不触发键鼠回调会被误判挂机！现默认设为仅在最小化时限制帧率。\n\n" +
                "以上画质选项在升级后第一次进游戏自动生效一次，之后你仍可去游戏视频设置里自己微调。\n\n" +
                "—— 以下为历史版本说明 ——\n\n" +
                "1.8.9 修复：AI 游戏助手一打开就闪退的问题（聊天气泡容器传给了 RecyclerView 错误的 View），并优化蓝图卡片滚动流畅度、游戏内一键跳整合包搜索。\n\n" +
                "—— 以下为 1.8.8 稳帧优化说明（本版完整保留）——\n\n" +
                "1.8.8 根据实机录屏逐帧排查，针对帧率在 20~118 之间大幅跳水做了专项修复（升级后首次启动游戏自动生效，不用手动设置）：\n\n" +
                "一、关掉多层镂空树叶（掉帧头号元凶）：录屏里仰视树冠从 111 帧直接掉到 10~16 帧，是透明树叶多层叠加渲染过耗。现默认切换为快速不透明树叶并关云、关平滑光照、粒子调到真正的「最少」、实体渲染距离恢复正常倍率。\n\n" +
                "二、修掉旧性能预设参数错误：旧预设写的 entityDistance=50 实际是 50 倍实体渲染距离、particles=0 实际是粒子全开，已全部纠正。\n\n" +
                "三、JVM 默认零调优与堆扩容尖刺：此前默认 javaArgs 为空、初始堆只有 512MB，跑图时堆边玩边扩容导致突然卡顿。现默认启用低延迟 G1GC 参数（停顿目标 40ms），并固定堆内存 2~3GB 不再反复扩缩。\n\n" +
                "四、渲染缩放与帧率上限：默认原生分辨率（缩放 1.0）像素量太大，首次升级自动降到 0.75；帧率上限默认设为 120（匹配高刷屏，避免 GPU 长时间满载发热后撞温度墙忽高忽低），想改可在右菜单「调试 → 帧率上限」里选。\n\n" +
                "五、修正 FPS 显示假抖动：原计数器在 UI 线程延迟读取，统计窗口漂移造成 10% 以上假波动；现改为后台精确 1 秒窗口计数，并加深色底方便看清。\n\n" +
                "保留 AI 游戏助手（设置里或游戏内右菜单可打开）。\n\n" +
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
