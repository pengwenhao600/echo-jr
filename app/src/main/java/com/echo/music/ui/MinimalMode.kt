package com.echo.music.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** 极简模式：手离开屏幕这么久之后，下半部分（进度条、播放控制、底部胶囊）开始淡出；上半部分（封面、歌名、歌手、喜欢、加入歌单）和歌词保持原样 */
const val MINIMAL_IDLE_MS = 6000L
private const val FADE_OUT_MS = 2400      // 淡出：慢慢淡到没有
private const val FADE_IN_MS = 600        // 恢复：手一碰屏幕就慢慢回来

/**
 * 极简模式的「淡出程度」。
 *
 * 为了一点卡顿都没有：
 *  · alpha 只在 graphicsLayer / 绘制阶段读取，整个淡入淡出期间界面不会重组、不会重新布局，
 *    GPU 只是在合成时改一个透明度；
 *  · 手指按下 / 抬起用不消耗事件的监听（Initial 阶段只看不拿），所以不影响歌词滑动，也不会抢按钮的点击；
 *  · 计时、动画都在协程里用 snapshotFlow 读状态，不在组合阶段读，EchoApp 不会因为手指的每一次按下而重组。
 */
@Stable
class MinimalChrome {
    /** 1 = 全部显示，0 = 全部淡没（只剩歌词） */
    val alpha = Animatable(1f)

    /** 手指正按在屏幕上 */
    var touching by mutableStateOf(false)

    /** 弹出菜单之类的时候别开始倒计时 */
    var hold by mutableStateOf(false)
    /** 「更多选项」面板还在画面里（包括正在收起的动画）——底栏胶囊要等它完全离开再回来 */
    var sheetUp by mutableStateOf(false)

    /** 每次手指抬起 +1（触发重新数 6 秒） */
    var stamp by mutableIntStateOf(0)

    /** 已经淡到几乎看不见：这时候按钮不接收点击（第一下只负责「唤醒」） */
    val hidden by derivedStateOf { alpha.value < 0.08f }
}

/**
 * active = 现在在播放页、开着极简模式、没有别的浮层盖着。
 * 手一抬起数 6 秒，没有任何操作就慢慢淡出；手一碰屏幕就慢慢回来；关掉极简模式时马上恢复。
 */
@Composable
fun rememberMinimalChrome(active: Boolean): MinimalChrome {
    val c = remember { MinimalChrome() }
    LaunchedEffect(active) {
        if (!active) {
            if (c.alpha.value < 1f) c.alpha.animateTo(1f, tween(FADE_IN_MS, easing = FastOutSlowInEasing))
            return@LaunchedEffect
        }
        snapshotFlow { Triple(c.touching, c.hold, c.stamp) }.collectLatest { (touching, hold, _) ->
            // collectLatest：状态一变，上一次还没跑完的「倒计时 / 淡出」立刻取消，从当前透明度接着往回淡入，不会跳
            if (c.alpha.value < 1f) c.alpha.animateTo(1f, tween(FADE_IN_MS, easing = FastOutSlowInEasing))
            if (touching || hold) return@collectLatest
            delay(MINIMAL_IDLE_MS)
            c.alpha.animateTo(0f, tween(FADE_OUT_MS, easing = FastOutSlowInEasing))
        }
    }
    return c
}

/** 只看不拿：记录手指有没有按在屏幕上。放在最外层，底栏、抽屉上的触摸也算「有操作」 */
fun Modifier.trackMinimalTouch(c: MinimalChrome): Modifier = pointerInput(c) {
    awaitPointerEventScope {
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val down = ev.changes.any { it.pressed }
            if (down != c.touching) {
                c.touching = down
                if (!down) c.stamp++
            }
        }
    }
}

/**
 * 给「极简模式下会淡掉的东西」用：透明度跟着 chrome 走；
 * 淡到几乎看不见的时候先把触摸吃掉——第一下只是唤醒，不会误点到看不见的按钮。
 * 只要还能看见一点（正在淡出 / 正在恢复），按钮照常能点。
 */
fun Modifier.minimalFade(c: MinimalChrome, enabled: Boolean = true): Modifier =
    if (!enabled) this
    else this
        .graphicsLayer { alpha = c.alpha.value }
        .pointerInput(c) {
            awaitPointerEventScope {
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    if (c.hidden) ev.changes.forEach { it.consume() }
                }
            }
        }
