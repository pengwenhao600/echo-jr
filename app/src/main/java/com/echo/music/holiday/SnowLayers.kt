package com.echo.music.holiday

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.echo.music.ui.rememberReduceMotion
import kotlin.math.cos
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.sin

/** 当前节日的雪：模拟 + 帧计数（画布读帧计数，所以每帧重画） */
class Snow(val holiday: Holiday, val sim: SnowSim, val frame: MutableLongState)

/** 没有节日（或系统关了动画）时返回 null。bar 为 null = 底栏不在（横屏） */
@Composable
fun rememberSnow(holiday: Holiday?, bar: Rect?): Snow? {
    val density = LocalDensity.current.density
    val reduce = rememberReduceMotion()
    val snow = remember(holiday, density) {
        holiday?.let { Snow(it, SnowSim(it.snow, density), mutableLongStateOf(0L)) }
    }
    if (snow == null || reduce) return null
    if (bar != null) snow.sim.setBar(bar.left, bar.top, bar.right, bar.bottom) else snow.sim.clearBar()
    LaunchedEffect(snow) {
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            snow.sim.step(((now - last) / 1e9f).coerceIn(0f, 0.05f))
            snow.frame.longValue = now
            last = now
        }
    }
    return snow
}

val LocalSnow = compositionLocalOf<Snow?> { null }

/** 底栏按压时的实时形状（px，x 相对底栏左边）：整体缩放、平移、放大的玻璃滑块 */
class BarDeform(val scale: Float, val shift: Float, val lensX: Float, val lensHalfW: Float, val lensHalfH: Float)
class BarShape { var read: (() -> BarDeform)? = null }

/** 画在页面背景色之上、内容之下。只有根背景负责设定模拟区域 */
fun Modifier.snowBackground(root: Boolean = false): Modifier = composed {
    val snow = LocalSnow.current
    if (snow == null) Modifier else Modifier.drawBehind {
        snow.frame.longValue
        if (root) snow.sim.resize(size.width, size.height)
        val colors = snow.holiday.flakeColors
        val cfg = snow.holiday.snow
        val branchFrom = cfg.dotBelow.dp.toPx()
        val line = cfg.lineWidth.dp.toPx()
        val total = (cfg.hex + cfg.heart + cfg.irregular).coerceAtLeast(0.001f)
        for (f in snow.sim.flakes) {
            val c = Color(colors[f.color % colors.size]).copy(alpha = cfg.opacity)
            val o = Offset(f.x, f.y)
            // 每片雪花固定一种样子：0..2 爱心，3..5 不规则雪花，其余是原来的六角雪花
            val u = (f.color * 0.618034f % 1f) * total
            fun arm(a: Float, len: Float) {
                drawLine(c, o, Offset(f.x + cos(a) * len, f.y + sin(a) * len), line, StrokeCap.Round)
            }
            fun twig(a: Float, at: Float, side: Int, len: Float) {
                val m = Offset(f.x + cos(a) * at, f.y + sin(a) * at)
                val b = a + side * 0.8f
                drawLine(c, m, Offset(m.x + cos(b) * len, m.y + sin(b) * len), line, StrokeCap.Round)
            }
            when {
                u < cfg.heart -> translate(f.x, f.y) {
                    rotate(f.rot * 57.3f, Offset.Zero) {
                        val size = f.r * cfg.heartScale
                        val wide = 0.8f + (f.color % 5) * 0.1f      // 胖瘦不一
                        scale(size * wide, size, Offset.Zero) { drawPath(HEART, c) }
                    }
                }
                f.r < branchFrom -> drawCircle(c, f.r * 0.8f, o)
                u < cfg.heart + cfg.irregular -> for (k in 0 until 6) {
                    // 不规则：角度、长短、分叉都不一样
                    val h = (f.color + 1) * (k + 3)
                    val a = f.rot + k * 1.0472f + (h % 7 - 3) * 0.09f
                    val len = f.r * (0.55f + (h % 11) * 0.06f)
                    arm(a, len)
                    twig(a, len * (0.4f + (h % 4) * 0.1f), if (h % 2 == 0) 1 else -1, len * 0.4f)
                }
                else -> for (k in 0 until 6) {
                    val a = f.rot + k * 1.0472f
                    arm(a, f.r)
                    twig(a, f.r * 0.55f, -1, f.r * 0.32f)
                    twig(a, f.r * 0.55f, 1, f.r * 0.32f)
                }
            }
        }
    }
}

private val HEART by lazy {
    Path().apply {
        moveTo(0.1f, 1f)
        cubicTo(-0.5f, 0.55f, -1.15f, 0f, -0.85f, -0.55f)
        cubicTo(-0.6f, -0.95f, -0.15f, -0.8f, 0f, -0.35f)
        cubicTo(0.2f, -0.75f, 0.65f, -0.8f, 0.85f, -0.45f)
        cubicTo(1.05f, 0f, 0.55f, 0.5f, 0.1f, 1f)
        close()
    }
}

/** 胶囊上的积雪：一整条圆润的雪盖，跟着底栏的缩放、平移和放大的滑块一起动 */
@Composable
fun SnowPile(snow: Snow, shape: BarShape) {
    Canvas(Modifier.fillMaxSize()) {
        snow.frame.longValue
        val sim = snow.sim
        val fill = Color(snow.holiday.pileColor)
        if (sim.hasBar && sim.pile.any { it > 0.3f }) {
            val n = SnowSim.COLS
            // 画之前把厚度抹三遍，去掉尖角和小锯齿
            var soft = sim.pile.copyOf()
            repeat(3) {
                val src = soft
                soft = FloatArray(n) { i ->
                    var sum = 0f
                    for (k in -4..4) sum += src[(i + k).coerceIn(0, n - 1)]
                    sum / 9f
                }
            }
            val bar = shape.read?.invoke()
            val scale = bar?.scale ?: 1f
            val shift = bar?.shift ?: 0f
            val cx = (sim.barLeft + sim.barRight) / 2f
            val cy = (sim.barTop + sim.barBottom) / 2f
            val inset = (sim.barBottom - sim.barTop) * 0.15f
            val start = sim.barLeft + inset
            val span = sim.barRight - inset - start
            val m = 120
            val xs = FloatArray(m + 1)
            val ys = FloatArray(m + 1)
            val th = FloatArray(m + 1)
            for (i in 0..m) {
                val x = start + span * i / m
                xs[i] = cx + (x - cx) * scale + shift
                var y = cy + (sim.surface(x) - cy) * scale
                if (bar != null) {
                    val r = min(bar.lensHalfH, bar.lensHalfW)
                    val d = bar.lensHalfW - abs(xs[i] - (sim.barLeft + bar.lensX))
                    if (d > 0f) {
                        val u = r - min(d, r)
                        val lens = cy - bar.lensHalfH + r - sqrt(max(0f, r * r - u * u))
                        // 圆滑地取较高者，滑块和胶囊交界处不出折角
                        val k = 8.dp.toPx()
                        val h = max(k - abs(y - lens), 0f) / k
                        y = min(y, lens) - h * h * k / 4f
                    }
                }
                ys[i] = y
                val pos = ((x - sim.barLeft) / (sim.barRight - sim.barLeft) * n - 0.5f).coerceIn(0f, n - 1f)
                val a = pos.toInt()
                val t = soft[a] + (soft[min(a + 1, n - 1)] - soft[a]) * (pos - a)
                // 两端收成圆头
                val e = (min(x - start, start + span - x) / 18.dp.toPx()).coerceIn(0f, 1f)
                th[i] = t * sqrt(e * (2f - e))
            }
            val path = Path()
            fun curve(order: IntProgression, y: (Int) -> Float) {
                var prev = order.first
                for (i in order) {
                    path.quadraticBezierTo(xs[prev], y(prev), (xs[prev] + xs[i]) / 2f, (y(prev) + y(i)) / 2f)
                    prev = i
                }
                path.lineTo(xs[prev], y(prev))
            }
            path.moveTo(xs[0], ys[0])
            curve(0..m) { ys[it] - th[it] }
            curve(m downTo 0) { ys[it] + min(th[it] * 0.5f, 2.dp.toPx()) }
            path.close()
            drawPath(path, fill)
        }
        for (d in sim.debris) drawCircle(fill.copy(alpha = (d.life * 2f).coerceIn(0f, 1f)), d.r * 0.6f, Offset(d.x, d.y))
    }
}

/**
 * 扫雪手势，挂在整屏的父节点上（Initial 阶段观察，不挡下面的按钮）。
 * 只有按下时就按在积雪上才把这次手势吃掉，免得顺带拖动了底栏。
 */
fun Modifier.sweepSnow(snow: Snow?): Modifier = composed {
    val haptic = LocalHapticFeedback.current
    if (snow == null) Modifier else Modifier.pointerInput(snow) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val own = snow.sim.isSnowAt(down.position.x, down.position.y)
            if (own) down.consume()
            var lastTick = 0L
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                if (own) ch.consume()
                if (!ch.pressed) break
                val removed = snow.sim.sweep(ch.previousPosition.x, ch.previousPosition.y, ch.position.x, ch.position.y)
                if (removed > 0f && ch.uptimeMillis - lastTick > 70L) {
                    lastTick = ch.uptimeMillis
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            }
        }
    }
}
