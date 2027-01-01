package com.mio.ui.view

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mio.download.DownloadTaskInfo
import com.tungsten.fcl.databinding.ViewDownloadPanelBinding
import com.tungsten.fcl.util.DownloadEta
import com.tungsten.fclcore.task.DownloadStats
import com.tungsten.fcllibrary.util.ConvertUtils

/** 右菜单列内的下载管理内容视图：标题/速度/任务列表；列内容的展开收起动画由持有方（MainActivity）编排 */
class DownloadSlidePanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private val binding: ViewDownloadPanelBinding =
        ViewDownloadPanelBinding.inflate(LayoutInflater.from(context), this, true)
    private val closeButton: ImageView = binding.close
    private val speedText = binding.speed

    /** ✕ 点击请求收起（由持有方决定是否/如何收起面板） */
    var onCloseRequest: (() -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val speedRunnable = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            val bps = DownloadStats.getSpeedBps()
            val speedStr = if (bps > 0) DownloadEta.formatSpeed(bps) else ""
            val etaStr = DownloadEta.globalEtaText(context)
            speedText.string = if (speedStr.isEmpty()) etaStr else "$speedStr · $etaStr"
            handler.postDelayed(this, 1000L)
        }
    }
    private val adapter = DownloadListAdapter()

    init {
        val list = binding.list
        list.layoutManager = LinearLayoutManager(context)
        // item 之间的垂直间隔
        val itemGap = ConvertUtils.dip2px(context, 8f)
        list.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: android.graphics.Rect,
                view: View,
                parent: RecyclerView,
                state: RecyclerView.State
            ) {
                outRect.top = itemGap
            }
        })
        list.adapter = adapter
        closeButton.setOnClickListener { onCloseRequest?.invoke() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.removeCallbacks(speedRunnable)
        handler.post(speedRunnable)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(speedRunnable)
        super.onDetachedFromWindow()
    }

    fun updateTasks(tasks: List<DownloadTaskInfo>) {
        adapter.submitList(tasks)
    }
}
