package com.echo.music

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.ui.CircleButton
import com.echo.music.ui.ContinuousRoundedShape
import com.echo.music.ui.CoverArt
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.PlayPauseIcon
import com.echo.music.ui.mix
import com.echo.music.ui.rememberReduceMotion
import com.echo.music.ui.LineSeekBar
import com.echo.music.ui.Springs
import com.echo.music.ui.darken
import com.echo.music.ui.lighten
import com.echo.music.ui.pressable

/**
 * 三级延伸卡：状态0 小卡（跟下面的底栏胶囊同高同宽：64dp、80% 屏宽）→ 点空白 → 状态1 半屏歌词卡（最高 480dp，宽度同时展开到 92%）
 * → 再点 → 状态2 全屏播放器。形状是苹果那种连续曲率的圆角矩形。
 * 内部按钮/进度条各自消费手势，绝不触发卡片本身的展开。
 */
/** 小播放卡高度：和底栏胶囊（BottomBarHeight）一样高 */
val MiniCardHeight = BottomBarHeight

@Composable
fun MiniPlayerCard(
    ui: AppUiState,
    track: Track,
    frac: Animatable<Float, AnimationVector1D>,
    maxExpandedHeight: Dp,
    vm: AppViewModel,
    modifier: Modifier = Modifier,
) {
    val f = frac.value
    val miniH = MiniCardHeight
    val fullH = minOf(480.dp, maxExpandedHeight)
    val height = miniH + (fullH - miniH) * f.coerceAtLeast(0f)
    val shape = ContinuousRoundedShape(22.dp)
    val widthFrac = BAR_WIDTH_FRACTION + (0.92f - BAR_WIDTH_FRACTION) * f.coerceIn(0f, 1f)
    val seed by animateColorAsState(track.seed, Springs.smooth(), label = "miniSeed")
    // 深浅色：背景取封面主色（和播放页同一套：重度模糊封面 + 黑/白遮罩），文字/按钮随之变色
    val dark = LocalEcho.current.dark
    val lf by animateFloatAsState(if (dark) 0f else 1f, Springs.smooth(), label = "miniLight")
    val ink = mix(Color.White, Color(0xFF111114), lf)

    var angle by remember { mutableFloatStateOf(0f) }
    val reduce = rememberReduceMotion()
    LaunchedEffect(ui.isPlaying, reduce) {
        if (!ui.isPlaying || reduce) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            angle = (angle + (now - last) / 1e9f * 36f) % 360f
            last = now
        }
    }

    Box(
        modifier
            .fillMaxWidth(widthFrac)
            .height(height)
            .pressable(0.97f) { if (ui.cardExpanded) vm.openPlayerFromCard() else vm.expandCard() }
            .shadow(
                20.dp, shape,
                ambientColor = Color.Black.copy(alpha = 1f - 0.55f * lf),
                spotColor = Color.Black.copy(alpha = 1f - 0.55f * lf)
            )
            .clip(shape)
            .background(seed)
            .border(1.dp, ink.copy(alpha = 0.08f * lf), shape)
    ) {
        // ---------- 背景：封面主色 ----------
        // 先铺一层主色渐变（API 31 以下没有模糊时也是彩色的），再叠重度模糊的封面，最后罩黑/白遮罩保证文字可读
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(seed, seed.darken(0.35f)))))
        if (Build.VERSION.SDK_INT >= 31) {
            CoverArt(
                track,
                Modifier.fillMaxSize()
                    .graphicsLayer { scaleX = 1.5f; scaleY = 1.5f }
                    .blur(60.dp, BlurredEdgeTreatment.Unbounded),
                RectangleShape
            )
        }
        Box(Modifier.fillMaxSize().background(mix(Color.Black.copy(alpha = 0.40f), Color.White.copy(alpha = 0.62f), lf)))
        // 展开时底部再压暗/提亮一点，歌词更清楚
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(
                        Color.Transparent,
                        mix(Color.Black.copy(alpha = 0.28f * f.coerceIn(0f, 1f)), Color.White.copy(alpha = 0.10f * f.coerceIn(0f, 1f)), lf)
                    )
                )
            )
        )

        Column(Modifier.fillMaxSize()) {
            // 小卡 64dp 高：封面（正圆）46dp，上下各留 9dp
            Row(
                Modifier.fillMaxWidth().height(miniH).padding(start = 10.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CoverArt(track, Modifier.size(46.dp).graphicsLayer { rotationZ = angle }, CircleShape)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    Text(
                        track.title, color = ink, fontSize = 14.sp, lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        track.artist, color = ink.copy(alpha = 0.62f), fontSize = 11.sp, lineHeight = 14.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(1.dp))
                    LineSeekBar(
                        progress = ui.progress,
                        onSeek = { vm.seekTo(it) },
                        fill = mix(seed.lighten(0.55f), seed.darken(0.30f), lf),
                        track = ink.copy(alpha = 0.2f),
                    )
                }
                CircleButton(Ic.Prev, { vm.prev() }, size = 34.dp, iconSize = 16.dp, bg = Color.Transparent, tint = ink)
                Box(
                    Modifier.size(40.dp).pressable(0.92f, haptic = true) { vm.togglePlay() }
                        .clip(CircleShape).background(ink.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) { PlayPauseIcon(ui.isPlaying, ink, 18.dp) }
                CircleButton(Ic.Next, { vm.next() }, size = 34.dp, iconSize = 16.dp, bg = Color.Transparent, tint = ink)
            }
            if (f > 0.02f) {
                ExpandedLyricCard(
                    track = track,
                    lyricIndex = ui.lyricIndex,
                    traditional = ui.traditional,
                    visibility = f,
                    textColor = ink,
                    onSeekMs = { vm.seekToMs(it) },
                    positionMs = ui.positionMs,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            }
        }
    }
}
