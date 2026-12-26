package com.echo.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.echo.music.ui.LyricsView

/** 状态1（半屏）里的景深模糊歌词区：随卡片舒展渐显，自动滚动 */
@Composable
fun ExpandedLyricCard(
    track: Track,
    lyricIndex: Int,
    traditional: Boolean,
    visibility: Float,
    textColor: Color = Color.White,
    onSeekMs: (Long) -> Unit,
    modifier: Modifier = Modifier,
    positionMs: Long = 0L,
) {
    Box(modifier.graphicsLayer { alpha = visibility.coerceIn(0f, 1f) }) {
        LyricsView(
            lines = track.lyrics,
            currentIndex = lyricIndex,
            textColor = textColor,
            currentSp = 22f,
            basePadding = 20.dp,
            traditional = traditional,
            positionMs = positionMs,
            onSeek = onSeekMs,
            modifier = Modifier.fillMaxSize()
        )
    }
}
