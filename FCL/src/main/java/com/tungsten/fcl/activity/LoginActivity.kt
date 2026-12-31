package com.tungsten.fcl.activity

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.edit
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.Accounts
import com.tungsten.fcl.util.AuthorConfig
import com.tungsten.fcl.ui.account.CreateAccountDialog
import com.tungsten.fclcore.fakefx.beans.InvalidationListener
import com.tungsten.fcllibrary.component.FCLActivity

/**
 * 棍木启动器 · 登录页（三角洲风格）：视频背景 + 微软正版登录 / 游客登录。
 * 账户创建成功后自动进入主界面。
 */
class LoginActivity : FCLActivity() {
    private var player: MediaPlayer? = null
    private var entered = false
    private lateinit var btnMute: android.widget.TextView

    private val accountListener = InvalidationListener {
        if (Accounts.getSelectedAccount() != null) enterMain()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        btnMute = findViewById(R.id.login_mute)
        findViewById<android.widget.TextView>(R.id.login_brand_title).text = AuthorConfig.title(this)
        findViewById<android.widget.TextView>(R.id.login_brand_subtitle).text = AuthorConfig.subtitle(this)
        setupVideo()
        updateMuteLabel()
        btnMute.setOnClickListener {
            val next = !isMuted()
            getSharedPreferences("launcher", MODE_PRIVATE).edit { putBoolean("videoBackgroundMuted", next) }
            applyMute()
        }
        findViewById<android.view.View>(R.id.login_microsoft).setOnClickListener {
            CreateAccountDialog(this, Accounts.FACTORY_MICROSOFT).show()
        }
        findViewById<android.view.View>(R.id.login_offline).setOnClickListener {
            CreateAccountDialog(this, Accounts.FACTORY_OFFLINE).show()
        }
        findViewById<android.view.View>(R.id.login_skip).setOnClickListener { enterMain() }
        Accounts.selectedAccountProperty().addListener(accountListener)
    }

    override fun onDestroy() {
        runCatching { Accounts.selectedAccountProperty().removeListener(accountListener) }
        super.onDestroy()
    }

    private fun setupVideo() {
        try {
            val video = findViewById<android.widget.VideoView>(R.id.login_video)
            video.setVideoURI(Uri.parse("android.resource://$packageName/${R.raw.gunmu_default_wallpaper}"))
            video.setOnPreparedListener { mp ->
                player = mp
                mp.isLooping = true
                fitVideo(video, mp.videoWidth, mp.videoHeight)
                applyMute()
                video.start()
            }
            video.setOnErrorListener { _, _, _ -> true }
        } catch (_: Exception) {
        }
    }

    private fun fitVideo(video: android.widget.VideoView, videoWidth: Int, videoHeight: Int) {
        if (videoWidth <= 0 || videoHeight <= 0) return
        val dm = resources.displayMetrics
        val pw = dm.widthPixels
        val ph = dm.heightPixels
        val scale = maxOf(pw.toFloat() / videoWidth, ph.toFloat() / videoHeight)
        val lp = video.layoutParams
        lp.width = (videoWidth * scale).toInt()
        lp.height = (videoHeight * scale).toInt()
        video.layoutParams = lp
        video.translationX = (pw - lp.width) / 2f
        video.translationY = (ph - lp.height) / 2f
    }

    private fun isMuted(): Boolean =
        getSharedPreferences("launcher", MODE_PRIVATE).getBoolean("videoBackgroundMuted", true)

    private fun updateMuteLabel() {
        btnMute.text = getString(if (isMuted()) R.string.splash_mute_off else R.string.splash_mute_on)
    }

    private fun applyMute() {
        player?.let {
            try {
                val vol = if (isMuted()) 0f else 0.8f
                it.setVolume(vol, vol)
            } catch (_: Exception) {
                player = null
            }
        }
        updateMuteLabel()
    }

    private fun enterMain() {
        if (entered) return
        entered = true
        startActivity(
            Intent(this, MainActivity::class.java),
            ActivityOptionsCompat.makeCustomAnimation(this, 0, 0).toBundle()
        )
        finish()
    }
}
