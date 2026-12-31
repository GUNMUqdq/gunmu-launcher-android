package com.tungsten.fcl.music

import android.net.Uri

/** 本地音乐曲目。 */
data class MusicTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val duration: Long,
    val uri: Uri,
)
