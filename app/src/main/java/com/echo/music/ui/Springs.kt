package com.echo.music.ui

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import android.provider.Settings

/** 全局苹果物理弹簧参数（无弹簧，不交互） */
object Springs {
    fun <T> press(): SpringSpec<T> = spring(dampingRatio = 0.35f, stiffness = 700f)      // 按压回弹
    fun <T> cardExpand(): SpringSpec<T> = spring(dampingRatio = 0.75f, stiffness = 250f) // 卡片舒展
    fun <T> stretch(): SpringSpec<T> = spring(dampingRatio = 0.5f, stiffness = 400f)     // 水滴形变
    fun <T> snap(): SpringSpec<T> = spring(dampingRatio = 0.6f, stiffness = 600f)        // 水滴吸附
    fun <T> fall(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 150f)        // 3D 陷落
    fun <T> drawer(): SpringSpec<T> = spring(dampingRatio = 0.85f, stiffness = 300f)     // 侧边栏
    fun <T> smooth(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 300f)        // 零回弹（颜色/布局）
}

object Palette {
    val heart = Color(0xFFFF4D6D)
}

fun mix(a: Color, b: Color, f: Float): Color = lerp(a, b, f.coerceIn(0f, 1f))
fun lerpF(a: Float, b: Float, f: Float): Float = a + (b - a) * f
fun Color.lighten(f: Float) = mix(this, Color.White, f)
fun Color.darken(f: Float) = mix(this, Color.Black, f)

/**
 * 无涟漪、弹簧缩放的点击：按下缩到 pressedScale，松开用 spring(0.35, 700) 回弹。
 * 绝不使用任何 Indication。
 */
fun Modifier.pressable(
    pressedScale: Float = 0.95f,
    haptic: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = Springs.press(),
        label = "press"
    )
    val feedback = LocalHapticFeedback.current
    Modifier
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(interactionSource = source, indication = null, enabled = enabled) {
            if (haptic) feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }
}

/** 同 pressable，另外支持长按 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.pressableLong(
    pressedScale: Float = 0.95f,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) pressedScale else 1f, Springs.press(), label = "pressLong")
    val feedback = LocalHapticFeedback.current
    Modifier
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .combinedClickable(
            interactionSource = source, indication = null,
            onLongClick = { feedback.performHapticFeedback(HapticFeedbackType.LongPress); onLongClick() },
            onClick = onClick
        )
}

/** 吞掉点击，防止浮层下面的兄弟节点（如 Scrim）被误触发 */
fun Modifier.blockTouches(): Modifier = composed {
    Modifier.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null
    ) { }
}

/** 系统「移除动画」(animator scale = 0) 时，帧驱动的装饰性动画（粒子/波浪相位/音频跳动/封面旋转/色散）一律关闭 */
@Composable
fun rememberReduceMotion(): Boolean {
    val ctx = LocalContext.current
    return remember {
        runCatching {
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}

@Composable
fun rememberTick(): () -> Unit {
    val h = LocalHapticFeedback.current
    return remember(h) { { h.performHapticFeedback(HapticFeedbackType.TextHandleMove) } }
}
