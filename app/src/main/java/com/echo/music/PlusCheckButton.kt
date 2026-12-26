package com.echo.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.echo.music.ui.mix
import com.echo.music.ui.pressable
import kotlinx.coroutines.delay

private val AddGreen = Color(0xFF30D158)

/**
 * 播放页收藏爱心旁边的「加入歌单」按钮。
 *  - 十字 → 对勾：横线和竖线的端点直接弹簧位移，横线的右端和竖线的下端一起滑到对勾的拐点，十字自己长成对勾（不是淡入淡出）
 *  - 加入歌单成功（flash +1）时：对勾变绿 → 停一下 → 慢慢变灰
 *  - 已经在某个自建歌单里：保持灰色对勾；从所有歌单里都移除后：对勾再变回十字
 */
@Composable
fun PlusCheckButton(
    added: Boolean,
    flash: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    idle: Color,
    boxSize: Dp = 44.dp,
) {
    val gray = idle.copy(alpha = idle.alpha * 0.55f)
    val morph = remember { Animatable(if (added) 1f else 0f) }
    val green = remember { Animatable(0f) }
    var lastFlash by remember { mutableIntStateOf(flash) }

    LaunchedEffect(added) {
        morph.animateTo(if (added) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 220f))
    }
    LaunchedEffect(flash) {
        if (flash == lastFlash) return@LaunchedEffect        // 刚进入页面时不播
        lastFlash = flash
        green.snapTo(0f)
        delay(170)                                            // 先让十字变成对勾
        green.animateTo(1f, tween(260))                       // 对勾变绿
        delay(750)
        green.animateTo(0f, tween(650))                       // 再慢慢变灰
    }

    Box(
        modifier.size(boxSize).pressable(0.92f, haptic = true) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(24.dp)) {
            val u = size.minDimension / 24f
            val p = morph.value
            fun l(a: Float, b: Float) = a + (b - a) * p
            val col = mix(mix(idle, gray, p.coerceIn(0f, 1f)), AddGreen, green.value)
            val sw = 2f * u
            // 横线 (5,12)→(19,12)  变成  对勾短边 (5,12.5)→(10,17.5)
            drawLine(
                col, Offset(l(5f, 5f) * u, l(12f, 12.5f) * u), Offset(l(19f, 10f) * u, l(12f, 17.5f) * u),
                sw, StrokeCap.Round
            )
            // 竖线 (12,5)→(12,19)  变成  对勾长边 (19,7.5)→(10,17.5)
            drawLine(
                col, Offset(l(12f, 19f) * u, l(5f, 7.5f) * u), Offset(l(12f, 10f) * u, l(19f, 17.5f) * u),
                sw, StrokeCap.Round
            )
        }
    }
}
