package com.echo.music.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** 一个流光光斑：相对位置的中心 / 摆动幅度 / 速度倍数（整数 → 整圈回到原点，循环时没有接缝）/ 相位 / 半径 */
private class Blob(
    val cx: Float, val cy: Float,
    val ax: Float, val ay: Float,
    val kx: Int, val ky: Int,
    val px: Float, val py: Float,
    val radius: Float,
    val alpha: Float,
)

private val BLOBS = listOf(
    Blob(0.25f, 0.20f, 0.22f, 0.16f, 1, 2, 0.0f, 1.3f, 0.95f, 0.95f),
    Blob(0.78f, 0.35f, 0.20f, 0.20f, 2, 1, 2.1f, 0.4f, 0.85f, 0.90f),
    Blob(0.30f, 0.78f, 0.24f, 0.16f, 1, 3, 4.0f, 2.2f, 0.90f, 0.90f),
    Blob(0.75f, 0.85f, 0.20f, 0.14f, 3, 1, 1.0f, 3.3f, 0.75f, 0.85f),
    Blob(0.50f, 0.50f, 0.28f, 0.22f, 2, 2, 5.2f, 0.9f, 0.60f, 0.40f),
)

/** HSV 里挪一下：色相加 dh 度，饱和度 / 明度乘上去 */
private fun shift(c: Color, dh: Float, sMul: Float, vMul: Float): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(c.toArgb(), hsv)
    hsv[0] = ((hsv[0] + dh) % 360f + 360f) % 360f
    hsv[1] = (hsv[1] * sMul).coerceIn(0f, 1f)
    hsv[2] = (hsv[2] * vMul).coerceIn(0f, 1f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/**
 * 背景流光：底色取封面主色，上面叠几团同色系的大光斑，各自沿着很慢的轨道飘（一整圈 30～90 秒）。
 * 位置只在绘制阶段读动画值 → 动画期间不重组、不重新布局，只有一层 Canvas 在重画；
 * 系统关了动画（reduce motion）时就是静止的渐变。
 */
@Composable
fun FlowBackground(seed: Color, modifier: Modifier = Modifier) {
    val reduce = rememberReduceMotion()
    val colors = remember(seed) {
        // 主色保证有点饱和度和亮度：灰蒙蒙的封面也能看出光
        val base = shift(seed, 0f, 1.05f, 1f)
        listOf(
            shift(base, 0f, 1f, 1.15f),
            shift(base, 38f, 0.95f, 1.20f),
            shift(base, -38f, 1.0f, 1.10f),
            shift(base, 12f, 0.55f, 1.45f),        // 亮一点、淡一点的高光
            shift(base, 70f, 0.8f, 1.1f),          // 远一点的色相，让光看起来有层次（不用互补色，避免中间发灰发脏）
        )
    }
    val bg = remember(seed) { shift(seed, 0f, 1f, 0.38f) }
    val tr = rememberInfiniteTransition(label = "flow")
    val t by tr.animateFloat(
        0f, (2 * PI).toFloat(),
        infiniteRepeatable(tween(90_000, easing = LinearEasing)), label = "flowT"
    )
    Canvas(modifier) {
        drawRect(bg)
        val time = if (reduce) 0f else t
        val big = max(size.width, size.height)
        BLOBS.forEachIndexed { i, b ->
            val center = Offset(
                size.width * (b.cx + b.ax * sin(time * b.kx + b.px)),
                size.height * (b.cy + b.ay * cos(time * b.ky + b.py)),
            )
            val r = big * b.radius * 0.62f
            val c = colors[i % colors.size]
            drawCircle(
                brush = Brush.radialGradient(
                    0f to c.copy(alpha = b.alpha),
                    0.55f to c.copy(alpha = b.alpha * 0.45f),
                    1f to c.copy(alpha = 0f),
                    center = center, radius = r
                ),
                radius = r, center = center
            )
        }
    }
}
