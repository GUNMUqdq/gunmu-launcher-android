package com.tungsten.fcl.control

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.tungsten.fcl.R
import com.tungsten.fcl.activity.MusicActivity
import com.tungsten.fcl.activity.MusicWebActivity
import com.tungsten.fcl.music.MusicPlayerManager
import com.tungsten.fcl.music.MusicService
import com.tungsten.fcl.music.MusicTrack
import com.tungsten.fcllibrary.component.dialog.FCLDialog
import java.util.Locale

/**
 * 棍木启动器 · 游戏内音乐播放器弹窗：
 * 直接复用进程内 MusicPlayerManager 与 MusicService，玩游戏时无需切到 MusicActivity 即可控制播放。
 * 支持本地歌单（MediaStore）、播放/暂停/切歌/拖动进度、网易云与 QQ 在线音乐入口。
 */
class GameMusicDialog(
    context: Context,
    private val dialogWidth: Int
) : FCLDialog(context), MusicPlayerManager.Listener {

    private val handler = Handler(Looper.getMainLooper())
    private val songTitle: TextView
    private val songArtist: TextView
    private val statusText: TextView
    private val seekBar: SeekBar
    private val timeNow: TextView
    private val timeTotal: TextView
    private val playBtn: TextView
    private val listPanel: LinearLayout
    private val listHint: TextView
    private val trackListView: ListView
    private val trackAdapter = TrackAdapter()

    @Volatile
    private var scanning = false
    private var userDraggingSeek = false

    init {
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(14))
            background = roundedBg(0xF2161B26.toInt(), 16, 0x44FFFFFF)
        }

        // 标题栏
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "音乐播放器"
            textSize = 17f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(makeButton("关闭") { dismiss() }.apply {
            setPadding(dp(12), dp(6), dp(12), dp(6))
        })
        root.addView(header)

        songTitle = TextView(context).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(songTitle)

        songArtist = TextView(context).apply {
            textSize = 12f
            setTextColor(0xFFB0BEC5.toInt())
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(songArtist)

        statusText = TextView(context).apply {
            textSize = 12f
            setTextColor(0xFF9EEFB4.toInt())
            setPadding(0, dp(4), 0, 0)
        }
        root.addView(statusText)

        seekBar = SeekBar(context).apply {
            max = 1000
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = MusicPlayerManager.duration
                        timeNow.text = formatTime(dur * progress / 1000)
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    userDraggingSeek = true
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val dur = MusicPlayerManager.duration
                    if (dur > 0 && seekBar != null) {
                        MusicPlayerManager.seekTo(dur * seekBar.progress / 1000)
                    }
                    userDraggingSeek = false
                }
            })
        }
        root.addView(seekBar)

        val timeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        timeNow = TextView(context).apply { textSize = 11f; setTextColor(0xFF90A4AE.toInt()) }
        timeTotal = TextView(context).apply {
            textSize = 11f; setTextColor(0xFF90A4AE.toInt()); gravity = Gravity.END
        }
        timeRow.addView(timeNow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        timeRow.addView(timeTotal, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(timeRow)

        // 播放控制：上一首 / 播放暂停 / 下一首
        val controlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        controlRow.addView(makeButton("上一首") {
            MusicPlayerManager.previous()
            startServiceIfNeeded()
        }, weightLp(1f, 0))
        playBtn = makeButton("播放", primary = true) {
            MusicPlayerManager.toggle()
            startServiceIfNeeded()
        }
        controlRow.addView(playBtn, weightLp(1f, 8))
        controlRow.addView(makeButton("下一首") {
            MusicPlayerManager.next()
            startServiceIfNeeded()
        }, weightLp(1f, 8))
        root.addView(controlRow)

        // 本地歌单 / 完整音乐页
        val localRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        localRow.addView(makeButton("本地歌单 / 刷新") {
            onLocalPlaylistClicked()
        }, weightLp(1f, 0))
        localRow.addView(makeButton("完整音乐页") {
            openFullMusicActivity()
        }, weightLp(1f, 8))
        root.addView(localRow)

        // 在线音乐：网易云 / QQ
        val webRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        webRow.addView(makeButton("网易云音乐") {
            openWebMusic("https://m.music.163.com/m/", "网易云音乐")
        }, weightLp(1f, 0))
        webRow.addView(makeButton("QQ 音乐") {
            openWebMusic("https://m.y.qq.com/", "QQ 音乐")
        }, weightLp(1f, 8))
        root.addView(webRow)

        root.addView(TextView(context).apply {
            text = "提示：音乐在后台服务播放，关掉本窗口音乐会继续响；系统音量键可随时调音量。"
            textSize = 11f
            setTextColor(0xFF90A4AE.toInt())
            setPadding(0, dp(8), 0, 0)
        })

        // 可展开的本地歌单列表
        listPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        listHint = TextView(context).apply {
            textSize = 11f
            setTextColor(0xFFB0BEC5.toInt())
            setPadding(0, 0, 0, dp(4))
        }
        listPanel.addView(listHint)
        trackListView = ListView(context).apply {
            adapter = trackAdapter
            dividerHeight = dp(1)
            background = roundedBg(0xCC0E121A.toInt(), 10, 0x22FFFFFF)
            onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
                if (position in MusicPlayerManager.tracks.indices) {
                    MusicPlayerManager.playAt(position)
                    startServiceIfNeeded()
                    trackAdapter.notifyDataSetChanged()
                }
            }
        }
        listPanel.addView(trackListView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(160)
        ))
        root.addView(listPanel)

        setContentView(root)
        window?.setLayout(dialogWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        MusicPlayerManager.init(context.applicationContext)
        refreshSongUi()
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(dialogWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        MusicPlayerManager.addListener(this)
        handler.removeCallbacks(progressTick)
        handler.post(progressTick)
        refreshSongUi()
        trackAdapter.notifyDataSetChanged()
        // 若还没加载过本地歌单且权限已授予，后台预载，方便直接点「播放」
        if (MusicPlayerManager.tracks.isEmpty() && hasAudioPermission()) {
            scanLocalMusic(silent = true)
        }
    }

    override fun onStop() {
        MusicPlayerManager.removeListener(this)
        handler.removeCallbacks(progressTick)
        super.onStop()
    }

    override fun onTrackChanged(track: MusicTrack?) {
        refreshSongUi()
        trackAdapter.notifyDataSetChanged()
    }

    override fun onStateChanged(state: MusicPlayerManager.State) {
        refreshSongUi()
        trackAdapter.notifyDataSetChanged()
    }

    override fun onPlaylistChanged() {
        refreshSongUi()
        trackAdapter.notifyDataSetChanged()
    }

    private val progressTick = object : Runnable {
        override fun run() {
            refreshProgressUi()
            handler.postDelayed(this, 500L)
        }
    }

    private fun refreshSongUi() {
        val track = MusicPlayerManager.currentTrack
        if (track != null) {
            songTitle.text = track.title
            songArtist.text = track.artist.ifBlank { "未知歌手" }
        } else {
            songTitle.text = if (MusicPlayerManager.tracks.isNotEmpty()) {
                "已加载 ${MusicPlayerManager.tracks.size} 首本地歌曲，点「播放」开始"
            } else "暂未播放"
            songArtist.text = "本地音乐 或 在线音乐（网易云 / QQ）"
        }
        val st = MusicPlayerManager.state
        statusText.text = when (st) {
            MusicPlayerManager.State.PLAYING -> "正在播放"
            MusicPlayerManager.State.PREPARING -> "正在加载..."
            MusicPlayerManager.State.PAUSED -> "已暂停"
            MusicPlayerManager.State.ERROR -> "播放出错（可换一首或点下一首）"
            else -> "空闲"
        }
        playBtn.text = if (st == MusicPlayerManager.State.PLAYING) "暂停" else "播放"
        refreshProgressUi()
    }

    private fun refreshProgressUi() {
        val dur = MusicPlayerManager.duration
        val pos = MusicPlayerManager.position
        if (!userDraggingSeek) {
            seekBar.progress = if (dur > 0) (pos * 1000 / dur).toInt().coerceIn(0, 1000) else 0
            timeNow.text = formatTime(pos)
        }
        timeTotal.text = formatTime(dur)
    }

    private fun onLocalPlaylistClicked() {
        if (MusicPlayerManager.tracks.isNotEmpty()) {
            listPanel.visibility = if (listPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            trackAdapter.notifyDataSetChanged()
            updateListHint()
        }
        if (!hasAudioPermission()) {
            val perm = audioPermission()
            val act = context as? android.app.Activity
            if (act != null) {
                runCatching { act.requestPermissions(arrayOf(perm), 8702) }
            }
            Toast.makeText(context, "请允许「音乐与音频」权限；允许后会自动读取歌单", Toast.LENGTH_LONG).show()
            // 授权弹窗返回后自动重试两次，无需用户手动再点
            handler.postDelayed({ if (isShowing && hasAudioPermission()) scanLocalMusic() }, 1800L)
            handler.postDelayed({ if (isShowing && hasAudioPermission() && MusicPlayerManager.tracks.isEmpty()) scanLocalMusic() }, 4000L)
            return
        }
        listPanel.visibility = View.VISIBLE
        scanLocalMusic(silent = false)
    }

    private fun scanLocalMusic(silent: Boolean = false) {
        if (scanning) return
        scanning = true
        if (!silent) Toast.makeText(context, "正在扫描本地音乐...", Toast.LENGTH_SHORT).show()
        listPanel.visibility = View.VISIBLE
        listHint.text = "正在扫描手机本地音乐..."
        Thread {
            val result = queryLocalTracks()
            handler.post {
                scanning = false
                if (!isShowing) return@post
                if (result.isNotEmpty() || MusicPlayerManager.tracks.isEmpty()) {
                    MusicPlayerManager.setTracks(result)
                }
                updateListHint()
                trackAdapter.notifyDataSetChanged()
                refreshSongUi()
            }
        }.start()
    }

    private fun updateListHint() {
        val size = MusicPlayerManager.tracks.size
        listHint.text = if (size > 0) {
            "共 $size 首本地音乐（点歌名直接播放，当前曲目已高亮）"
        } else {
            "未扫描到本地歌曲：可把 MP3 放进手机「音乐/Music」文件夹后再点刷新；或用上方网易云/QQ"
        }
    }

    private fun queryLocalTracks(): List<MusicTrack> {
        val list = ArrayList<MusicTrack>()
        try {
            val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION
            )
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 15000"
            val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
            val cursor: Cursor? = context.contentResolver.query(uri, projection, selection, null, sortOrder)
            cursor?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val durationCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val title = c.getString(titleCol) ?: "未知标题"
                    val artist = c.getString(artistCol) ?: "未知歌手"
                    val duration = c.getLong(durationCol)
                    val trackUri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                    list.add(MusicTrack(id, title, artist, duration, trackUri))
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun startServiceIfNeeded() {
        val st = MusicPlayerManager.state
        if (st == MusicPlayerManager.State.PLAYING || st == MusicPlayerManager.State.PREPARING) {
            MusicService.ensureRunning(context)
        }
    }

    private fun openFullMusicActivity() {
        runCatching {
            context.startActivity(Intent(context, MusicActivity::class.java))
            dismiss()
        }.onFailure {
            Toast.makeText(context, "打开音乐页失败，请回启动器设置里打开", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openWebMusic(url: String, title: String) {
        runCatching {
            MusicPlayerManager.pause()
            context.startActivity(
                Intent(context, MusicWebActivity::class.java)
                    .putExtra("url", url)
                    .putExtra("title", title)
            )
            dismiss()
        }.onFailure {
            Toast.makeText(context, "打开在线音乐失败", Toast.LENGTH_SHORT).show()
        }
    }

    private fun audioPermission(): String = if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, audioPermission()) == PackageManager.PERMISSION_GRANTED

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != 0) setStroke(dp(1), strokeColor)
        }
    }

    private fun weightLp(weight: Float, marginStartDp: Int): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
        if (marginStartDp > 0) lp.setMargins(dp(marginStartDp), 0, 0, 0)
        return lp
    }

    private fun makeButton(text: String, primary: Boolean = false, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(9), dp(8), dp(9))
            isSingleLine = true
            background = if (primary) roundedBg(0xFF3B6CE0.toInt(), 9)
                else roundedBg(0xFF2E374B.toInt(), 9, 0x44FFFFFF)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0) / 1000).toInt()
        return String.format(Locale.US, "%d:%02d", totalSec / 60, totalSec % 60)
    }

    private inner class TrackAdapter : BaseAdapter() {
        override fun getCount(): Int = MusicPlayerManager.tracks.size
        override fun getItem(position: Int): Any? = MusicPlayerManager.tracks.getOrNull(position)
        override fun getItemId(position: Int): Long = MusicPlayerManager.tracks.getOrNull(position)?.id ?: 0L

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView as? TextView) ?: TextView(context).apply {
                textSize = 12f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(10), 0)
            }
            val track = MusicPlayerManager.tracks.getOrNull(position)
            if (track != null) {
                val isCurrent = position == MusicPlayerManager.currentIndex
                tv.text = (if (isCurrent) "▶  " else "") + track.title + "  -  " + track.artist
                tv.setTextColor(if (isCurrent) 0xFF80D8FF.toInt() else 0xFFECEFF1.toInt())
            }
            return tv
        }
    }
}
