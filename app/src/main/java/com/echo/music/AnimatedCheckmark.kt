package com.echo.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** PathMeasure.getSegment 从 0→1 描出圆润对勾，端点圆头；spring(stiffness=800) 带轻微回弹收笔 */
@Composable
fun AnimatedCheckmark(
    trigger: Int,
    color: Color,
    modifier: Modifier = Modifier,
    strokeWidth: Dp = 2.5.dp,
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(trigger) {
        progress.snapTo(0f)
        progress.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 800f))
    }
    val measure = remember { PathMeasure() }
    Canvas(modifier) {
        val s = size.minDimension / 24f
        val full = Path().apply {
            moveTo(5f * s, 12.5f * s)
            lineTo(10f * s, 17.5f * s)
            lineTo(19f * s, 7.5f * s)
        }
        measure.setPath(full, false)
        val seg = Path()
        measure.getSegment(0f, measure.length * progress.value.coerceIn(0f, 1f), seg, true)
        drawPath(seg, color, style = Stroke(strokeWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
