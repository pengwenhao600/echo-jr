package com.echo.music.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import com.echo.music.R
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.echo.music.Track

/** 封面：优先用已有封面；本地/在线曲目按需懒加载；加载中或没有封面时显示应用图标里的音符 */
@Composable
fun CoverArt(
    track: Track?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
) {
    val ctx = LocalContext.current
    var loaded by remember(track?.id) { mutableStateOf(track?.id?.let { CoverLoader.cached(it) }) }
    if (track != null && track.artwork == null && loaded == null && (track.local || track.coverUrl != null)) {
        LaunchedEffect(track.id) { loaded = CoverLoader.load(ctx, track) }
    }
    val art = track?.artwork ?: loaded
    // 第一帧就有封面（内存缓存）= 直接显示；封面是稍后才读出来的（磁盘 / 网络）= 从占位图淡入，不会「啪」地跳出来
    val fade by animateFloatAsState(if (art != null) 1f else 0f, tween(220), label = "coverFade")
    Box(modifier.clip(shape)) {
        if (fade < 0.999f) {
            // 封面还没加载出来 / 没有封面：统一显示应用图标里的音符
            Box(Modifier.fillMaxSize().background(Color(0xFFEDEDF0)), contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.ic_note_glyph), null, Modifier.fillMaxSize(0.5f), contentScale = ContentScale.Fit)
            }
        }
        if (art != null) {
            Image(art, null, Modifier.fillMaxSize().graphicsLayer { alpha = fade }, contentScale = ContentScale.Crop)
        }
    }
}
