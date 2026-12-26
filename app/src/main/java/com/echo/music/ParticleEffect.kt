package com.echo.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.Palette
import com.echo.music.ui.Springs
import com.echo.music.ui.pressable
import com.echo.music.ui.rememberReduceMotion
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private class Particle(val angle: Float, val dist: Float)

/** 4–6 个半径 1.5dp 的小圆点，withFrameNanos 驱动坐标，400ms 内渐隐 */
@Composable
fun ParticleBurst(trigger: Int, color: Color, modifier: Modifier = Modifier) {
    var particles by remember { mutableStateOf<List<Particle>>(emptyList()) }
    var t by remember { mutableFloatStateOf(1f) }
    val reduce = rememberReduceMotion()
    LaunchedEffect(trigger) {
        if (trigger == 0 || reduce) return@LaunchedEffect
        val n = Random.nextInt(4, 7)
        val base = Random.nextFloat() * 6.2832f
        particles = List(n) { i ->
            Particle(
                angle = base + i * 6.2832f / n + (Random.nextFloat() - 0.5f) * 0.6f,
                dist = 0.7f + Random.nextFloat() * 0.3f
            )
        }
        t = 0f
        val start = withFrameNanos { it }
        while (t < 1f) {
            val now = withFrameNanos { it }
            t = ((now - start) / 1e9f / 0.4f).coerceAtMost(1f)
        }
        particles = emptyList()
    }
    Canvas(modifier) {
        if (particles.isEmpty()) return@Canvas
        val maxR = size.minDimension / 2f
        val eased = 1f - (1f - t) * (1f - t) * (1f - t)
        val c = Color(color.red, color.green, color.blue, (1f - t).coerceIn(0f, 1f))
        particles.forEach { p ->
            val r = maxR * p.dist * eased
            drawCircle(c, 1.5.dp.toPx(), center + Offset(cos(p.angle) * r, sin(p.angle) * r))
        }
    }
}

/** 爱心：先 scale 1.15 脉冲，再向四周散射粒子 */
@Composable
fun FavoriteButton(
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    idle: Color = Color.Unspecified,
    boxSize: Dp = 44.dp,
    star: Boolean = false,                          // 横屏播放页用星标（和 Apple Music 一致），功能一样 = 收藏
    checkedColor: Color = Palette.heart,
    iconSize: Dp = 24.dp,
) {
    val idleColor = if (idle == Color.Unspecified) LocalEcho.current.text.copy(alpha = 0.6f) else idle
    val pulse = remember { Animatable(1f) }
    var burst by remember { mutableIntStateOf(0) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(checked) {
        if (first) { first = false; return@LaunchedEffect }
        if (checked) {
            burst++
            pulse.animateTo(1.15f, spring(dampingRatio = 0.5f, stiffness = 900f))
            pulse.animateTo(1f, Springs.press())
        }
    }
    Box(
        modifier.size(boxSize).pressable(0.92f, haptic = true) { onToggle() },
        contentAlignment = Alignment.Center
    ) {
        ParticleBurst(burst, checkedColor, Modifier.requiredSize(boxSize * 2.4f))
        EIcon(
            if (star) (if (checked) Ic.Star else Ic.StarOutline) else (if (checked) Ic.Heart else Ic.HeartOutline),
            if (checked) checkedColor else idleColor,
            Modifier.graphicsLayer { scaleX = pulse.value; scaleY = pulse.value },
            size = iconSize
        )
    }
}
