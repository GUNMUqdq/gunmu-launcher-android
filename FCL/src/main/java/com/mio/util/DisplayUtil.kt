package com.mio.util

import android.app.Activity
import android.os.Build
import android.util.DisplayMetrics
import com.tungsten.fcl.util.NotchAdapter

object DisplayUtil {
    @JvmField
    var screenWidth = -1
    @JvmField
    var screenHeight = -1

    lateinit var currentDisplayMetrics: DisplayMetrics

    @JvmField
    var notchSize = -1

    @JvmStatic
    fun getDisplayMetrics(activity: Activity): DisplayMetrics {
        val displayMetrics = DisplayMetrics()
        if (activity.isInMultiWindowMode || activity.isInPictureInPictureMode) {
            displayMetrics.setTo(activity.resources.displayMetrics)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display.getRealMetrics(displayMetrics)
            } else {
                @Suppress("DEPRECATION")
                activity.windowManager.defaultDisplay.getRealMetrics(displayMetrics)
            }
            val mode = NotchAdapter.getMode(activity)
            val decor = activity.window.decorView
            // 系统黑边避让（NEVER）下窗口尺寸已被系统缩减，不能再手动扣一次挖孔导致双重缩小；
            // 智能避让下窗口铺满挖孔区域，交互控件走安全区 margin，也不扣减画面尺寸。
            if (mode == NotchAdapter.MODE_LETTERBOX && decor.width > 0 && decor.height > 0) {
                displayMetrics.widthPixels = decor.width
                displayMetrics.heightPixels = decor.height
            }
        }
        return displayMetrics
    }

    @JvmStatic
    fun refreshDisplayMetrics(activity: Activity) {
        computeNotchSize(activity)
        currentDisplayMetrics = getDisplayMetrics(activity)
    }

    @JvmStatic
    fun updateWindowSize(activity: Activity) {
        computeNotchSize(activity)
        refreshDisplayMetrics(activity)
    }

    private fun computeNotchSize(activity: Activity) {
        notchSize = 0
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        runCatching {
            val cutout = activity.window.decorView.rootWindowInsets?.displayCutout
                ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    activity.windowManager.currentWindowMetrics.windowInsets.displayCutout
                } else null
            if (cutout != null) {
                // 取当前方向四侧挖孔安全边距最大值，旋转换边后也会更新，不再只读 boundingRects[0]
                notchSize = maxOf(
                    cutout.safeInsetLeft,
                    cutout.safeInsetRight,
                    cutout.safeInsetTop,
                    cutout.safeInsetBottom
                )
            }
        }
    }
}
