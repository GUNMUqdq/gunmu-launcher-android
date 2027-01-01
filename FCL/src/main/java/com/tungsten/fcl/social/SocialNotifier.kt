package com.tungsten.fcl.social

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.tungsten.fcl.R
import com.tungsten.fcl.activity.MainActivity
import com.tungsten.fcl.activity.SplashActivity
import com.tungsten.fcl.util.NotchAdapter
import com.tungsten.fcllibrary.component.FCLActivity
import com.tungsten.fcllibrary.component.dialog.FCLAlertDialog
import java.lang.ref.WeakReference

/**
 * 全局好友/组队提醒器：监听 FriendManager 事件，在「当前前台 Activity」（主界面或游戏内 JVMActivity）
 * 顶部弹出非阻塞横幅，可点击直达聊天、处理好友申请、一键加入联机房间或加入队伍。
 */
object SocialNotifier : FriendManager.Callback {

    @Volatile
    private var initialized = false

    @Volatile
    private var foregroundRef: WeakReference<Activity>? = null

    private val handler = Handler(Looper.getMainLooper())
    private var currentBanner: View? = null
    private var currentDismiss: Runnable? = null

    @JvmStatic
    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
        }
        val app = context.applicationContext as Application
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {
                foregroundRef = WeakReference(activity)
            }

            override fun onActivityPaused(activity: Activity) {
                if (foregroundRef?.get() === activity) foregroundRef = null
            }

            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                if (foregroundRef?.get() === activity) foregroundRef = null
            }
        })
        val fm = FriendManager.getInstance(context)
        fm.addCallback(this)
        fm.start()
    }

    override fun onBanner(title: String, message: String, kind: String, targetId: String, extra: String) {
        // 若好友面板正打开且用户已经在看对应会话/申请页，不重复弹横幅打扰
        val activeView = FriendsView.currentlyVisibleInstance()
        if (activeView != null) {
            when (kind) {
                "chat", "room" -> if (activeView.isViewingChat(targetId)) return
                "invite" -> if (activeView.isViewingParty()) return
                "request" -> if (activeView.isViewingRequests()) return
            }
        }
        val activity = foregroundRef?.get()
        if (activity == null || activity.isFinishing || activity is SplashActivity) return
        showBannerView(activity, title, message, kind, targetId, extra)
    }

    private fun showBannerView(activity: Activity, title: String, message: String, kind: String, targetId: String, extra: String) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        dismissCurrent()

        val view = LayoutInflater.from(activity).inflate(R.layout.view_social_banner, null, false)
        view.findViewById<TextView>(R.id.banner_title).text = title
        view.findViewById<TextView>(R.id.banner_msg).text = message
        view.findViewById<TextView>(R.id.banner_action).text = when (kind) {
            "invite" -> "加入队伍"
            "room" -> "一键加入"
            "request" -> "去处理"
            else -> "查看"
        }

        val dm = activity.resources.displayMetrics
        val ins = NotchAdapter.safeInsetsForView(decor, NotchAdapter.getMode(activity))
        val marginH = (16 * dm.density).toInt() + maxOf(ins[0], ins[2])
        val maxWidth = (520 * dm.density).toInt()
        val lp = FrameLayout.LayoutParams(
            minOf(dm.widthPixels - marginH * 2, maxWidth),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        )
        lp.topMargin = (12 * dm.density).toInt() + ins[1]
        lp.leftMargin = ins[0] + (16 * dm.density).toInt()
        lp.rightMargin = ins[2] + (16 * dm.density).toInt()

        view.alpha = 0f
        view.translationY = -30 * dm.density
        decor.addView(view, lp)
        currentBanner = view

        val dismissRunnable = Runnable { dismissView(view) }
        currentDismiss = dismissRunnable
        view.setOnClickListener {
            dismissView(view)
            handleBannerClick(activity, kind, targetId, extra, title, message)
        }
        view.findViewById<TextView>(R.id.banner_action).setOnClickListener {
            dismissView(view)
            handleBannerClick(activity, kind, targetId, extra, title, message)
        }
        view.animate().alpha(1f).translationY(0f).setDuration(200).start()
        handler.postDelayed(dismissRunnable, 5200)
    }

    private fun dismissView(view: View) {
        currentDismiss?.let { handler.removeCallbacks(it) }
        if (currentBanner === view) currentBanner = null
        runCatching {
            view.animate().cancel()
            (view.parent as? ViewGroup)?.removeView(view)
        }
    }

    private fun dismissCurrent() {
        currentDismiss?.let { handler.removeCallbacks(it) }
        currentDismiss = null
        currentBanner?.let { view ->
            runCatching { (view.parent as? ViewGroup)?.removeView(view) }
        }
        currentBanner = null
    }

    private fun openFriendsScreen(activity: Activity, peer: String, tab: String) {
        if (activity is MainActivity) {
            activity.openFriends(peer, tab)
        } else if (activity is FCLActivity) {
            val dlg = FriendsDialog(activity, activity, peer, tab)
            dlg.show()
        }
    }

    private fun handleBannerClick(activity: Activity, kind: String, targetId: String, extra: String, title: String, message: String) {
        val fm = FriendManager.getInstance(activity)
        when (kind) {
            "request" -> openFriendsScreen(activity, "", "requests")
            "invite" -> {
                val parts = extra.split('|')
                val pCode = parts.getOrElse(0) { "" }.trim()
                val room = parts.getOrElse(1) { "" }.trim()
                if (pCode.isEmpty()) return
                val builder = FCLAlertDialog.Builder(activity)
                    .setAlertLevel(FCLAlertDialog.AlertLevel.INFO)
                    .setTitle("组队邀请")
                    .setMessage("$message\n队伍码：$pCode" + if (room.isNotEmpty()) "\n联机房间号：$room" else "")
                builder.setPositiveButton(if (room.isNotEmpty()) "加入队伍并进房" else "加入队伍") {
                    fm.joinParty(pCode, pCode)
                    if (room.isNotEmpty() && activity is FCLActivity) {
                        QuickRoomLauncher.open(activity, room)
                    } else {
                        openFriendsScreen(activity, "", "party")
                    }
                }
                if (room.isNotEmpty()) {
                    builder.setNegativeButton("只加队伍") {
                        fm.joinParty(pCode, pCode)
                        openFriendsScreen(activity, "", "party")
                    }
                } else {
                    builder.setNegativeButton(null)
                }
                builder.create().show()
            }
            "room" -> {
                val builder = FCLAlertDialog.Builder(activity)
                    .setAlertLevel(FCLAlertDialog.AlertLevel.INFO)
                    .setTitle("联机邀请")
                    .setMessage("联机房间号：$extra")
                builder.setPositiveButton("一键加入联机") {
                    if (activity is FCLActivity) QuickRoomLauncher.open(activity, extra)
                }
                builder.setNegativeButton("去聊天") {
                    openFriendsScreen(activity, targetId, "private")
                }
                builder.create().show()
            }
            else -> openFriendsScreen(activity, targetId, "private")
        }
    }
}
