package com.tungsten.fcl.util

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.view.RoundedCorner
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.core.content.edit
import androidx.core.view.WindowInsetsCompat

/**
 * 棍木启动器 · 异形屏适配核心：
 * 支持刘海、水滴屏、左右/上下挖孔、折叠屏内屏摄像头、圆角及平板长边摄像头。
 *
 * 三种模式（launcher prefs: notchMode）：
 * - [MODE_SMART] 智能避让（默认）：窗口穿透挖孔铺满无黑边，交互控件按真实挖孔区域自动内缩；
 *   旋转 180°（sensorLandscape 换向）挖孔从左边换到右边时自动换边。
 * - [MODE_FULL] 全屏铺满：内容不做安全区内缩，与旧版「全屏/忽略刘海」一致（API 30+ 用 ALWAYS 覆盖长边挖孔）。
 * - [MODE_LETTERBOX] 避让留边：由系统把窗口限制在挖孔安全区内（黑边避让），不再叠加错误的手动尺寸扣减。
 */
object NotchAdapter {
    const val MODE_SMART = 0
    const val MODE_FULL = 1
    const val MODE_LETTERBOX = 2

    private const val PREFS = "launcher"
    private const val KEY_MODE = "notchMode"

    private val listeners = ArrayList<Runnable>()

    @JvmStatic
    fun getMode(context: Context): Int {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val v = sp.getInt(KEY_MODE, -1)
        if (v in 0..2) return v
        // 首次升级默认启用「智能避让」；若老用户曾手动开启过全屏（fullscreen=true），保持全屏铺满习惯
        val legacyFullscreen = try {
            com.tungsten.fcllibrary.component.theme.ThemeEngine.getInstance().getTheme().fullscreen
        } catch (_: Throwable) {
            false
        }
        return if (legacyFullscreen) MODE_FULL else MODE_SMART
    }

    @JvmStatic
    @JvmOverloads
    fun setMode(context: Context, mode: Int, window: Window? = null) {
        val safeMode = mode.coerceIn(0, 2)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putInt(KEY_MODE, safeMode)
        }
        // 同步旧的 fullscreen 字段，保证设置页「全屏」开关与旧主题逻辑一致
        try {
            val te = com.tungsten.fcllibrary.component.theme.ThemeEngine.getInstance()
            te.setFullscreenOnly(safeMode == MODE_FULL)
            com.tungsten.fcllibrary.component.theme.ThemeData.saveTheme(context, te.getTheme())
        } catch (_: Throwable) {
        }
        applyWindow(window, context)
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { runCatching { it.run() } }
    }

    @JvmStatic
    fun addModeListener(listener: Runnable) {
        synchronized(listeners) {
            if (!listeners.contains(listener)) listeners.add(listener)
        }
    }

    @JvmStatic
    fun removeModeListener(listener: Runnable) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }

    /** 将当前异形屏模式的窗口参数应用到指定 Window（Activity 与 Dialog 通用） */
    @JvmStatic
    fun applyWindow(window: Window?, context: Context) {
        if (window == null) return
        applyWindowForMode(window, getMode(context))
    }

    fun applyWindowForMode(window: Window, mode: Int) {
        val params = window.attributes
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = if (mode == MODE_LETTERBOX) Color.BLACK else Color.TRANSPARENT

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode = when (mode) {
                MODE_LETTERBOX -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                MODE_FULL -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                else -> {
                    // 智能避让：铺满所有挖孔区域由应用内安全区控制，彻底消除单边黑条
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }

        if (mode == MODE_LETTERBOX) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            window.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            window.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        }
        window.attributes = params
    }

    /**
     * 计算某个视图收到的挖孔安全内边距（px，基于该视图自身坐标系）。
     * 非智能避让模式返回全 0。兼容 API 28+ safeInset 与 API 31+ 圆角叠加。
     */
    @JvmStatic
    fun safeInsetsForView(view: View, mode: Int): IntArray {
        if (mode != MODE_SMART) return intArrayOf(0, 0, 0, 0)
        val rootInsets = view.rootWindowInsets ?: return intArrayOf(0, 0, 0, 0)
        val wc = WindowInsetsCompat.toWindowInsetsCompat(rootInsets, view)
        val cutout = wc.getInsets(WindowInsetsCompat.Type.displayCutout())
        var left = cutout.left
        var top = cutout.top
        var right = cutout.right
        var bottom = cutout.bottom

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && rootInsets.displayCutout != null) {
            val rects: List<Rect> = rootInsets.displayCutout!!.boundingRects
            for (r in rects) {
                // 与视图左/右边缘相交的挖孔矩形，精确累加侵入深度
                if (r.right > 0 && r.left < view.width) {
                    if (r.left <= 0) left = maxOf(left, r.right.coerceAtMost(view.width / 3))
                    if (r.right >= view.width) right = maxOf(right, (view.width - r.left).coerceAtMost(view.width / 3))
                }
                if (r.top <= 0 && r.bottom > 0) {
                    if (r.right > 0 && r.left < view.width) {
                        top = maxOf(top, r.bottom.coerceAtMost(view.height / 3))
                    }
                }
                if (r.bottom >= view.height && r.top < view.height && r.right > 0 && r.left < view.width) {
                    bottom = maxOf(bottom, (view.height - r.top).coerceAtMost(view.height / 3))
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val corners = listOf(
                RoundedCorner.POSITION_TOP_LEFT to RoundedCorner.POSITION_BOTTOM_LEFT,
                RoundedCorner.POSITION_TOP_RIGHT to RoundedCorner.POSITION_BOTTOM_RIGHT
            )
            for ((a, b) in corners) {
                val r1 = rootInsets.getRoundedCorner(a)
                val r2 = rootInsets.getRoundedCorner(b)
                if (r1 != null || r2 != null) {
                    // 圆角弧度较大时给边缘交互按钮额外 4dp 呼吸空间
                    val extra = (4 * view.resources.displayMetrics.density).toInt()
                    if (a == RoundedCorner.POSITION_TOP_LEFT) left = maxOf(left, extra)
                    else right = maxOf(right, extra)
                }
            }
        }
        return intArrayOf(left, top, right, bottom)
    }

    /**
     * 为任意内容容器绑定「按安全区设置 padding（保留原 padding 基数）」的自动适配。
     * 旋转、挖孔切换、窗口模式切换时自动重算。
     */
    @JvmStatic
    fun attachSafePadding(container: View, baseLeft: Int, baseTop: Int, baseRight: Int, baseBottom: Int) {
        val refresh = object : Runnable {
            override fun run() {
                val mode = getMode(container.context)
                val ins = safeInsetsForView(container, mode)
                container.setPadding(baseLeft + ins[0], baseTop + ins[1], baseRight + ins[2], baseBottom + ins[3])
            }
        }
        container.setOnApplyWindowInsetsListener { v, insets ->
            val ctx = v.context
            val m = getMode(ctx)
            if (m == MODE_SMART) {
                val wc = WindowInsetsCompat.toWindowInsetsCompat(insets, v)
                val c = wc.getInsets(WindowInsetsCompat.Type.displayCutout())
                container.setPadding(baseLeft + c.left, baseTop + c.top, baseRight + c.right, baseBottom + c.bottom)
            } else {
                container.setPadding(baseLeft, baseTop, baseRight, baseBottom)
            }
            insets
        }
        val modeListener = Runnable { container.post(refresh) }
        addModeListener(modeListener)
        container.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.post(refresh)
                runCatching { v.requestApplyInsets() }
            }

            override fun onViewDetachedFromWindow(v: View) {
                removeModeListener(modeListener)
            }
        })
        container.post(refresh)
    }

    /**
     * 游戏内 DrawerLayout 抽屉侧栏安全区：只调整抽屉面板的 margin，不改动触控板 touch_pad 的几何位置，
     * 避免影响触控坐标映射。
     */
    @JvmStatic
    fun attachDrawerSafeArea(root: View) {
        if (root !is androidx.drawerlayout.widget.DrawerLayout) return
        val original = java.util.WeakHashMap<View, IntArray>()
        val refresh = {
            val mode = getMode(root.context)
            val ins = safeInsetsForView(root, mode)
            for (i in 0 until root.childCount) {
                val child = root.getChildAt(i)
                val lp = child.layoutParams as? androidx.drawerlayout.widget.DrawerLayout.LayoutParams ?: continue
                if (lp.gravity == 0) continue
                val orig = original[child] ?: intArrayOf(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin).also {
                    original[child] = it
                }
                lp.leftMargin = orig[0] + ins[0]
                lp.topMargin = orig[1] + ins[1]
                lp.rightMargin = orig[2] + ins[2]
                lp.bottomMargin = orig[3] + ins[3]
                child.layoutParams = lp
            }
        }
        val modeListener = Runnable { root.post(refresh) }
        addModeListener(modeListener)
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.post(refresh)
                runCatching { v.requestApplyInsets() }
            }

            override fun onViewDetachedFromWindow(v: View) {
                removeModeListener(modeListener)
            }
        })
        root.setOnApplyWindowInsetsListener { v, insets ->
            refresh()
            insets
        }
        root.post(refresh)
    }

    /**
     * 全出血容器（含全屏视频/壁纸背景）专用：背景不缩，子控件在原始 margin 基础上叠加安全区 margin。
     * 子视图 tag 为 "no_safe_margin" 时跳过（如视频、遮罩、底部进度条）。
     */
    @JvmStatic
    fun attachChildMarginSafeArea(container: android.view.ViewGroup) {
        val originalMargins = java.util.WeakHashMap<View, IntArray>()
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                originalMargins[child] = intArrayOf(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin)
            }
        }
        val refresh = {
            val mode = getMode(container.context)
            val ins = safeInsetsForView(container, mode)
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child.tag == "no_safe_margin") continue
                val lp = child.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                val orig = originalMargins[child] ?: intArrayOf(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin).also {
                    originalMargins[child] = it
                }
                lp.leftMargin = orig[0] + ins[0]
                lp.topMargin = orig[1] + ins[1]
                lp.rightMargin = orig[2] + ins[2]
                lp.bottomMargin = orig[3] + ins[3]
                child.layoutParams = lp
            }
        }
        container.setOnApplyWindowInsetsListener { v, insets ->
            if (getMode(container.context) == MODE_SMART) {
                val c = WindowInsetsCompat.toWindowInsetsCompat(insets, v)
                    .getInsets(WindowInsetsCompat.Type.displayCutout())
                for (i in 0 until container.childCount) {
                    val child = container.getChildAt(i)
                    if (child.tag == "no_safe_margin") continue
                    val lp = child.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                    val orig = originalMargins[child] ?: continue
                    lp.leftMargin = orig[0] + c.left
                    lp.topMargin = orig[1] + c.top
                    lp.rightMargin = orig[2] + c.right
                    lp.bottomMargin = orig[3] + c.bottom
                    child.layoutParams = lp
                }
            } else {
                refresh()
            }
            insets
        }
        val modeListener = Runnable { container.post(refresh) }
        addModeListener(modeListener)
        container.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.post(refresh)
                runCatching { v.requestApplyInsets() }
            }

            override fun onViewDetachedFromWindow(v: View) {
                removeModeListener(modeListener)
            }
        })
        container.post(refresh)
    }
}
