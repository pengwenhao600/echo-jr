package com.echo.music

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.compose.ui.graphics.Color

/** 扫描手机里的本地音乐（MediaStore），返回 Track 列表（url 为 content:// URI，ExoPlayer 可直接播放） */
object LocalMusic {

    fun scan(ctx: Context): List<Track> {
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DISPLAY_NAME,
        )
        val out = ArrayList<Track>()
        ctx.contentResolver.query(uri, proj, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val iName = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            while (c.moveToNext()) {
                if (c.getLong(iDur) in 1..14_999) continue          // 过滤过短的提示音
                val id = c.getLong(iId)
                val title = c.getString(iTitle)?.takeIf { it.isNotBlank() }
                    ?: c.getString(iName)?.substringBeforeLast('.')
                    ?: "未知歌曲"
                val artist = c.getString(iArtist)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "未知歌手"
                out += Track(
                    id = "local:$id",
                    title = title,
                    artist = artist,
                    url = ContentUris.withAppendedId(uri, id).toString(),
                    seed = Color.hsv((id % 360).toFloat(), 0.5f, 0.72f),
                    local = true,
                    localAlbumId = c.getLong(iAlbum),
                )
            }
        }
        return out.sortedBy { it.title.lowercase() }
    }
}
