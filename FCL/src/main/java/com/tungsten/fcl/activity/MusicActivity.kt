package com.tungsten.fcl.activity

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageButton
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.tungsten.fcl.R
import com.tungsten.fcl.music.MusicPlayerManager
import com.tungsten.fcl.music.MusicService
import com.tungsten.fcl.music.MusicTrack
import com.tungsten.fcllibrary.component.FCLActivity
import java.util.Locale

/**
 * 棍木启动器内置音乐播放器。
 * 读取手机本地音乐（MediaStore），支持播放 / 暂停 / 上一首 / 下一首 / 拖动进度，
 * 并通过 [MusicService] 在后台继续播放。
 */
class MusicActivity : FCLActivity(), MusicPlayerManager.Listener {
    private lateinit var btnBack: TextView
    private lateinit var tvSongTitle: TextView
    private lateinit var tvSongArtist: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var tvTimePosition: TextView
    private lateinit var tvTimeDuration: TextView
    private lateinit var btnPlay: ImageButton
    private lateinit var btnPrevious: ImageButton
    private lateinit var btnNext: ImageButton
    private lateinit var listView: ListView
    private lateinit var tvEmpty: TextView
    private lateinit var tvPlaylistTitle: TextView

    private val adapter = TrackAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private var scanning = false

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            loadLocalMusic()
        } else {
            Toast.makeText(this, R.string.music_permission_needed, Toast.LENGTH_LONG).show()
            updatePlaylistUi()
        }
    }

    private val progressTick = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MusicPlayerManager.init(applicationContext)
        setContentView(R.layout.activity_music)
        bindViews()

        btnBack.setOnClickListener { finish() }
        findViewById<TextView>(R.id.music_netease).setOnClickListener {
            openMusicWeb("https://m.music.163.com/m/", getString(R.string.music_web_netease))
        }
        findViewById<TextView>(R.id.music_qq).setOnClickListener {
            openMusicWeb("https://m.y.qq.com/", getString(R.string.music_web_qq))
        }
        btnPlay.setOnClickListener {
            MusicPlayerManager.toggle()
            startServiceIfPlaying()
        }
        btnPrevious.setOnClickListener {
            MusicPlayerManager.previous()
            startServiceIfPlaying()
        }
        btnNext.setOnClickListener {
            MusicPlayerManager.next()
            startServiceIfPlaying()
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            MusicPlayerManager.playAt(position)
            startServiceIfPlaying()
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val max = seekBar?.max ?: 0
                    val dur = MusicPlayerManager.duration
                    if (max > 0 && dur > 0) {
                        tvTimePosition.text = formatTime(dur * progress / max)
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val max = seekBar?.max ?: 0
                val dur = MusicPlayerManager.duration
                if (max > 0 && dur > 0) {
                    MusicPlayerManager.seekTo(dur * (seekBar?.progress ?: 0) / max)
                }
            }
        })

        updateTrackUi(MusicPlayerManager.currentTrack)
        updatePlayIcon()
        updatePlaylistUi()
        requestPermissionOrLoad()
    }

    override fun onStart() {
        super.onStart()
        MusicPlayerManager.addListener(this)
        updateTrackUi(MusicPlayerManager.currentTrack)
        updatePlayIcon()
        adapter.notifyDataSetChanged()
        handler.post(progressTick)
    }

    override fun onStop() {
        super.onStop()
        MusicPlayerManager.removeListener(this)
        handler.removeCallbacks(progressTick)
    }

    private fun bindViews() {
        btnBack = findViewById(R.id.music_back)
        tvSongTitle = findViewById(R.id.music_song_title)
        tvSongArtist = findViewById(R.id.music_song_artist)
        seekBar = findViewById(R.id.music_seek)
        tvTimePosition = findViewById(R.id.music_time_position)
        tvTimeDuration = findViewById(R.id.music_time_duration)
        btnPlay = findViewById(R.id.music_play)
        btnPrevious = findViewById(R.id.music_previous)
        btnNext = findViewById(R.id.music_next)
        listView = findViewById(R.id.music_list)
        tvEmpty = findViewById(R.id.music_empty)
        tvPlaylistTitle = findViewById(R.id.music_playlist_title)
    }

    private fun openMusicWeb(url: String, title: String) {
        MusicPlayerManager.pause()
        startActivity(
            Intent(this, MusicWebActivity::class.java)
                .putExtra("url", url)
                .putExtra("title", title)
        )
    }

    private fun startServiceIfPlaying() {
        val state = MusicPlayerManager.state
        if (state == MusicPlayerManager.State.PLAYING || state == MusicPlayerManager.State.PREPARING) {
            MusicService.ensureRunning(this)
        }
    }

    private fun requestPermissionOrLoad() {
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
            loadLocalMusic()
        } else {
            audioPermissionLauncher.launch(permission)
        }
    }

    private fun loadLocalMusic() {
        if (scanning) return
        scanning = true
        tvEmpty.text = getString(R.string.music_scanning)
        tvEmpty.visibility = View.VISIBLE
        listView.visibility = View.GONE
        Thread {
            val result = queryTracks()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                scanning = false
                if (result.isNotEmpty() || MusicPlayerManager.tracks.isEmpty()) {
                    MusicPlayerManager.setTracks(result)
                }
                adapter.notifyDataSetChanged()
                updatePlaylistUi()
            }
        }.start()
    }

    private fun queryTracks(): List<MusicTrack> {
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
            val cursor: Cursor? = contentResolver.query(uri, projection, selection, null, sortOrder)
            cursor?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val durationCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val title = c.getString(titleCol) ?: getString(R.string.music_unknown_title)
                    val artist = c.getString(artistCol) ?: getString(R.string.music_unknown_artist)
                    val duration = c.getLong(durationCol)
                    val trackUri = Uri.withAppendedPath(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString()
                    )
                    list.add(MusicTrack(id, title, artist, duration, trackUri))
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun updateTrackUi(track: MusicTrack?) {
        if (track == null) {
            tvSongTitle.text = getString(R.string.music_not_playing)
            tvSongArtist.text = ""
            seekBar.progress = 0
            tvTimePosition.text = formatTime(0)
            tvTimeDuration.text = formatTime(0)
        } else {
            tvSongTitle.text = track.title
            tvSongArtist.text = track.artist.ifBlank { getString(R.string.music_unknown_artist) }
            tvTimeDuration.text = formatTime(track.duration)
            seekBar.max = 1000
        }
    }

    private fun updatePlayIcon() {
        val state = MusicPlayerManager.state
        val playing = state == MusicPlayerManager.State.PLAYING || state == MusicPlayerManager.State.PREPARING
        btnPlay.setImageResource(if (playing) R.drawable.ic_music_pause else R.drawable.ic_music_play)
    }

    private fun updatePlaylistUi() {
        if (scanning) return
        val count = MusicPlayerManager.tracks.size
        tvPlaylistTitle.text = getString(R.string.music_playlist_count, count)
        if (count == 0) {
            tvEmpty.text = getString(R.string.music_empty)
            tvEmpty.visibility = View.VISIBLE
            listView.visibility = View.GONE
        } else {
            tvEmpty.visibility = View.GONE
            listView.visibility = View.VISIBLE
        }
        adapter.notifyDataSetChanged()
    }

    private fun updateProgress() {
        if (seekBar.isPressed) return
        val dur = MusicPlayerManager.duration
        val pos = MusicPlayerManager.position
        if (dur > 0) {
            seekBar.max = 1000
            seekBar.progress = ((pos * 1000) / dur).toInt().coerceIn(0, 1000)
            tvTimePosition.text = formatTime(pos)
            tvTimeDuration.text = formatTime(dur)
        } else {
            seekBar.progress = 0
            tvTimePosition.text = formatTime(0)
        }
    }

    private fun formatTime(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        return String.format(Locale.US, "%d:%02d", total / 60, total % 60)
    }

    override fun onTrackChanged(track: MusicTrack?) {
        updateTrackUi(track)
        adapter.notifyDataSetChanged()
    }

    override fun onStateChanged(state: MusicPlayerManager.State) {
        updatePlayIcon()
    }

    override fun onPlaylistChanged() {
        updatePlaylistUi()
    }

    private inner class TrackAdapter : BaseAdapter() {
        override fun getCount(): Int = MusicPlayerManager.tracks.size

        override fun getItem(position: Int): Any = MusicPlayerManager.tracks[position]

        override fun getItemId(position: Int): Long = MusicPlayerManager.tracks[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_music_track, parent, false)
            val title = view.findViewById<TextView>(R.id.music_item_title)
            val artist = view.findViewById<TextView>(R.id.music_item_artist)
            val duration = view.findViewById<TextView>(R.id.music_item_duration)
            val track = MusicPlayerManager.tracks[position]
            val current = position == MusicPlayerManager.currentIndex
            title.text = track.title
            title.setTextColor(if (current) 0xFFFFA95C.toInt() else 0xFFFFFFFF.toInt())
            artist.text = track.artist.ifBlank { getString(R.string.music_unknown_artist) }
            artist.setTextColor(if (current) 0xFFFFC08A.toInt() else 0x99FFFFFF.toInt())
            duration.text = formatTime(track.duration)
            duration.setTextColor(0x99FFFFFF.toInt())
            return view
        }
    }
}
