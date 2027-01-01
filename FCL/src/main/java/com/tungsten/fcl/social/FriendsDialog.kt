package com.tungsten.fcl.social

import android.content.Context
import com.tungsten.fcllibrary.component.FCLActivity
import com.tungsten.fcllibrary.component.dialog.FCLDialog

/** 游戏内（或非主界面页面）打开好友与组队的全屏居中弹窗容器。 */
class FriendsDialog(
    context: Context,
    private val hostActivity: FCLActivity,
    initialPeer: String = "",
    initialTab: String = "private"
) : FCLDialog(context) {

    private val friendsView: FriendsView

    init {
        setCancelable(true)
        friendsView = FriendsView(context, hostActivity, { dismiss() })
        setContentView(friendsView)
        friendsView.navigateTo(initialPeer, initialTab)
    }

    override fun onStart() {
        super.onStart()
        val dm = hostActivity.resources.displayMetrics
        window?.setLayout((dm.widthPixels * 0.92f).toInt(), (dm.heightPixels * 0.88f).toInt())
    }
}
