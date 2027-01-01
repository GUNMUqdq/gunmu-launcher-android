package com.tungsten.fcl.social

import android.content.Context
import com.tungsten.fcl.R
import com.tungsten.fcl.control.MultiplayerDialog
import com.tungsten.fcl.terracotta.Terracotta
import com.tungsten.fcllibrary.component.FCLActivity
import com.tungsten.fcllibrary.component.dialog.FCLAlertDialog

/** 打开 Terracotta 联机窗口：可带房间号自动执行加入，或打开房主面板。 */
object QuickRoomLauncher {
    @Volatile
    private var activeDialog: MultiplayerDialog? = null

    @JvmStatic
    @JvmOverloads
    fun open(activity: FCLActivity, roomCode: String? = null) {
        activity.runOnUiThread {
            val prefs = activity.getSharedPreferences("third_party", Context.MODE_PRIVATE)
            val agreed = prefs.getInt("terracotta_user_notice", 0) >= Terracotta.getUserNoticeVersion()
            if (agreed) {
                prefs.edit().putBoolean("terracotta", true).apply()
                createAndShow(activity, roomCode)
            } else {
                FCLAlertDialog.Builder(activity)
                    .setAlertLevel(FCLAlertDialog.AlertLevel.INFO)
                    .setTitle(activity.getString(R.string.terracotta_menu))
                    .setMessage(activity.getString(R.string.terracotta_status_uninitialized_desc))
                    .setPositiveButton(activity.getString(R.string.dialog_positive)) {
                        prefs.edit()
                            .putInt("terracotta_user_notice", Terracotta.getUserNoticeVersion())
                            .putBoolean("terracotta", true)
                            .apply()
                        createAndShow(activity, roomCode)
                    }
                    .setNegativeButton(null)
                    .create()
                    .show()
            }
        }
    }

    private fun createAndShow(activity: FCLActivity, roomCode: String?) {
        runCatching {
            activeDialog?.let {
                if (it.isShowing) it.dismiss()
            }
            val dm = activity.resources.displayMetrics
            val width = (dm.widthPixels * 0.78f).toInt()
            val height = (dm.heightPixels * 0.88f).toInt()
            val dialog = MultiplayerDialog(activity, activity, width, height, roomCode?.takeIf { it.isNotBlank() })
            activeDialog = dialog
            dialog.setOnDismissListener { if (activeDialog === dialog) activeDialog = null }
            dialog.show()
        }
    }
}
