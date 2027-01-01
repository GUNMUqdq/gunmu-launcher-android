package com.tungsten.fcllibrary.component.dialog

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatDialog
import com.tungsten.fcl.R
import com.tungsten.fcl.util.NotchAdapter
import com.tungsten.fcllibrary.component.theme.ThemeEngine

open class FCLDialog(context: Context) : AppCompatDialog(context) {

    private fun applyFullscreen() {
        ThemeEngine.getInstance()
            .applyFullscreen(window, ThemeEngine.getInstance().getTheme().fullscreen)
    }

    init {
        applyFullscreen()
        window?.setBackgroundDrawableResource(R.drawable.dialog_background)
    }

    /**
     * 异形屏适配：给所有弹窗内容包一层安全区容器，避免按钮/输入框落在挖孔或圆角下。
     * 带 tag="full_bleed_safe_margins" 的全屏背景弹窗（如下载启动页模板）保留视频满铺，只内缩子控件边距。
     */
    private fun wrapWithSafeArea(view: View, params: ViewGroup.LayoutParams? = null): View {
        val w = params?.width ?: view.layoutParams?.width ?: ViewGroup.LayoutParams.MATCH_PARENT
        val h = params?.height ?: view.layoutParams?.height ?: ViewGroup.LayoutParams.MATCH_PARENT
        val wrapper = FrameLayout(view.context)
        wrapper.layoutParams = FrameLayout.LayoutParams(w, h)
        wrapper.addView(view, ViewGroup.LayoutParams(w, h))
        if (view.tag == "full_bleed_safe_margins") {
            NotchAdapter.attachChildMarginSafeArea(view as ViewGroup)
        } else {
            val d = view.resources.displayMetrics.density
            NotchAdapter.attachSafePadding(wrapper, (8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
        }
        return wrapper
    }

    override fun setContentView(layoutResId: Int) {
        val view = LayoutInflater.from(context).inflate(layoutResId, null, false)
        super.setContentView(wrapWithSafeArea(view))
    }

    override fun setContentView(view: View) {
        super.setContentView(wrapWithSafeArea(view))
    }

    override fun setContentView(view: View, params: ViewGroup.LayoutParams?) {
        super.setContentView(wrapWithSafeArea(view, params))
    }

    /**
     * 窗口失焦（返回主屏、切多任务）后系统会清除隐藏导航栏的沉浸标志，
     * 且此时持有焦点的是对话框窗口而非宿主 Activity，Activity 侧的重新应用不会触发，
     * 须在此重获焦点时自行恢复，否则导航栏保持显示并遮挡对话框底部
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyFullscreen()
        }
    }
}
