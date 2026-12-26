package com.echo.music.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

@Composable
fun CircleButton(
    icon: Ic,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    iconSize: Dp = 22.dp,
    bg: Color = Color.Unspecified,
    tint: Color = Color.Unspecified,
    haptic: Boolean = false,
) {
    val e = LocalEcho.current
    val b = if (bg == Color.Unspecified) e.text.copy(alpha = 0.08f) else bg
    val t = if (tint == Color.Unspecified) e.text else tint
    Box(
        modifier
            .size(size)
            .pressable(0.92f, haptic) { onClick() }
            .clip(CircleShape)
            .background(b),
        contentAlignment = Alignment.Center
    ) { EIcon(icon, t, size = iconSize) }
}

/** 通用可拖动/可点按进度条：拖动时跟手显示，松手时一次性 seek */
@Composable
fun Seekable(
    progress: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    draw: DrawScope.(Float, Float) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragP by remember { mutableFloatStateOf(0f) }
    val shown = if (dragging) dragP else progress
    // 拖动时进度条弹簧加粗 + 出现拇指
    val press by animateFloatAsState(if (dragging) 1f else 0f, Springs.press(), label = "seekPress")
    Canvas(
        modifier
            .pointerInput(Unit) {
                detectTapGestures { off -> onSeek((off.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true; dragP = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging = false; onSeek(dragP) },
                    onDragCancel = { dragging = false },
                    onHorizontalDrag = { change, _ -> dragP = (change.position.x / size.width).coerceIn(0f, 1f) }
                )
            }
    ) { draw(shown, press) }
}

@Composable
fun LineSeekBar(
    progress: Float,
    onSeek: (Float) -> Unit,
    fill: Color,
    track: Color,
    modifier: Modifier = Modifier,
    barHeight: Dp = 3.dp,
    hitHeight: Dp = 28.dp,
) {
    Seekable(progress, onSeek, modifier.fillMaxWidth().height(hitHeight)) { p, pr ->
        val h = barHeight.toPx() * (1f + 1.1f * pr)
        val y = size.height / 2f
        drawLine(track, Offset(h / 2, y), Offset(size.width - h / 2, y), h, StrokeCap.Round)
        val x = maxOf(size.width * p, h / 2)
        if (p > 0.004f) drawLine(fill, Offset(h / 2, y), Offset(x, y), h, StrokeCap.Round)
        if (pr > 0.01f) drawCircle(fill, 5.dp.toPx() * pr, Offset(x, y))
    }
}

/** 波浪线进度条（quadraticBezierTo）。waveFrac=1 为波浪，0 为直线，可被弹簧平滑过渡 */
@Composable
fun WaveSeekBar(
    progress: Float,
    waveFrac: Float,
    playing: Boolean,
    fill: Color,
    track: Color,
    dot: Color,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var phase by remember { mutableFloatStateOf(0f) }
    val reduce = rememberReduceMotion()
    LaunchedEffect(playing, reduce) {
        if (!playing || reduce) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            phase += (now - last) / 1e9f * 5f
            last = now
        }
    }
    Seekable(progress, onSeek, modifier.fillMaxWidth().height(44.dp)) { p, pr ->
        val cy = size.height / 2f
        val sw = 4.dp.toPx() * (1f + 0.5f * pr)
        val endX = (size.width * p).coerceAtLeast(sw / 2)
        val rightX = size.width - 3.dp.toPx()
        // 未播放部分：直线 + 末端圆点
        drawLine(track, Offset(endX, cy), Offset(rightX, cy), sw, StrokeCap.Round)
        drawCircle(dot, 3.dp.toPx(), Offset(rightX, cy))
        // 已播放部分：波浪。
        // 两端都有包络：起点和波头的振幅都收到 0，所以波头永远落在灰色直线的同一高度上（和直线无缝相接），
        // 只有中间那段在上下起伏，波头本身不上下动，只是随进度向前推进。
        val amp = 7.dp.toPx() * waveFrac
        val waveLen = 56.dp.toPx()
        val ramp = 22.dp.toPx()
        val step = 4.dp.toPx()
        fun smooth(t: Float) = t * t * (3f - 2f * t)
        fun env(x: Float): Float =
            smooth((x / ramp).coerceIn(0f, 1f)) * smooth(((endX - x) / ramp).coerceIn(0f, 1f))
        val pts = ArrayList<Offset>()
        pts.add(Offset(sw / 2, cy))
        var x = sw / 2 + step
        while (x < endX - step * 0.5f) {
            pts.add(Offset(x, cy + amp * env(x) * sin((x / waveLen * 2 * PI).toFloat() - phase)))
            x += step
        }
        pts.add(Offset(endX, cy))
        val path = Path()
        path.moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            path.quadraticBezierTo(a.x, a.y, (a.x + b.x) / 2f, (a.y + b.y) / 2f)
        }
        path.lineTo(pts.last().x, pts.last().y)
        drawPath(path, fill, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (pr > 0.01f) drawCircle(fill, 7.dp.toPx() * pr, pts.last())
    }
}

/** 当前播放项的细微音频跳动动画 */
@Composable
fun EqBars(playing: Boolean, color: Color, modifier: Modifier = Modifier.size(18.dp)) {
    var t by remember { mutableFloatStateOf(0f) }
    val reduce = rememberReduceMotion()
    LaunchedEffect(playing, reduce) {
        if (!playing || reduce) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            t += (now - last) / 1e9f
            last = now
        }
    }
    Canvas(modifier) {
        val bw = size.width / 5f
        for (i in 0..2) {
            val f = if (playing) 0.35f + 0.65f * abs(sin(t * (3.2f + i * 1.1f) + i * 1.7f)) else 0.3f
            val h = size.height * f
            drawRoundRect(
                color,
                topLeft = Offset(i * bw * 2f, size.height - h),
                size = Size(bw, h),
                cornerRadius = CornerRadius(bw / 2f)
            )
        }
    }
}

@Composable
fun Spinner(color: Color, modifier: Modifier = Modifier.size(24.dp)) {
    var angle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            angle = (angle + (now - last) / 1e9f * 400f) % 360f
            last = now
        }
    }
    Canvas(modifier) {
        val sw = size.minDimension * 0.12f
        drawArc(
            color, startAngle = angle, sweepAngle = 100f, useCenter = false,
            topLeft = Offset(sw / 2, sw / 2),
            size = Size(size.width - sw, size.height - sw),
            style = Stroke(sw, cap = StrokeCap.Round)
        )
    }
}

/** 播放/暂停图标：弹簧缩放 + 淡入淡出的形变切换 */
@Composable
fun PlayPauseIcon(playing: Boolean, tint: Color, size: Dp = 24.dp) {
    AnimatedContent(
        targetState = playing,
        transitionSpec = {
            (scaleIn(spring(0.6f, 500f), initialScale = 0.5f) + fadeIn(spring(stiffness = 600f))) togetherWith
                (scaleOut(spring(1f, 600f), targetScale = 0.5f) + fadeOut(spring(stiffness = 600f)))
        },
        label = "playPause"
    ) { p -> EIcon(if (p) Ic.Pause else Ic.Play, tint, size = size) }
}

/** iOS 风格开关：弹簧滑动，按下时旋钮拉宽，无 Ripple */
@Composable
fun EchoSwitch(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val e = LocalEcho.current
    val x by animateFloatAsState(if (checked) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 500f), label = "swX")
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val knobW by animateDpAsState(if (pressed) 30.dp else 26.dp, Springs.press(), label = "swKnob")
    val density = LocalDensity.current
    Box(
        modifier.size(56.dp, 44.dp).clickable(interactionSource = src, indication = null) { onChange(!checked) },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(52.dp, 32.dp).clip(RoundedCornerShape(16.dp))
                .background(mix(e.text.copy(alpha = 0.18f), e.accent, x.coerceIn(0f, 1f)))
                .padding(3.dp)
        ) {
            Box(
                Modifier
                    .offset { IntOffset((with(density) { (46.dp - knobW).toPx() } * x).roundToInt(), 0) }
                    .size(knobW, 26.dp).clip(RoundedCornerShape(13.dp)).background(Color.White)
            )
        }
    }
}

/** 分段选择器：选中块用弹簧滑动 */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val e = LocalEcho.current
    val x by animateFloatAsState(selected.toFloat(), spring(dampingRatio = 0.7f, stiffness = 500f), label = "seg")
    BoxWithConstraints(
        modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(22.dp)).background(e.surface2).padding(3.dp)
    ) {
        val w = maxWidth / options.size
        Box(
            Modifier.offset { IntOffset((x * w.toPx()).roundToInt(), 0) }
                .width(w).fillMaxHeight().clip(RoundedCornerShape(19.dp))
                .background(if (e.dark) Color(0xFF48484A) else Color.White)
        )
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, t ->
                Box(
                    Modifier.weight(1f).fillMaxHeight().pressable(0.95f, haptic = true) { onSelect(i) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(t, color = e.text, fontSize = 13.sp, maxLines = 1,
                        fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Medium)
                }
            }
        }
    }
}
