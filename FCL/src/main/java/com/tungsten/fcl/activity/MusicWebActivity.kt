package com.tungsten.fcl.activity

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import com.tungsten.fcl.R
import com.tungsten.fcllibrary.component.FCLActivity

/**
 * 内置网页版音乐（网易云音乐 / QQ音乐）：在 WebView 里登录自己的账号，
 * 打开「我的歌单」直接播放。属于网页版登录，不走官方 OAuth。
 */
class MusicWebActivity : FCLActivity() {
    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_music_web)
        val url = intent.getStringExtra("url") ?: "https://m.music.163.com/m/"
        val title = intent.getStringExtra("title") ?: getString(R.string.music_title)

        findViewById<TextView>(R.id.music_web_back).setOnClickListener {
            if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else finish()
        }
        findViewById<TextView>(R.id.music_web_title).text = title

        webView = findViewById(R.id.music_web_view)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        webView.webViewClient = WebViewClient()
        webView.loadUrl(url)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }
}
