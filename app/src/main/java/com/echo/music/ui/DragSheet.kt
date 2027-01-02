package com.echo.music.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// 下滑/上滑的速度超过这个值（像素/秒）就算"甩"，直接去下一个停靠点
private const val FLING_SPEED = 900f

private val OPEN_SPEC = spring<Float>(dampingRatio = 0.86f, stiffness = 380f, visibilityThreshold = 0.5f)
private val SETTLE_SPEC = spring<Float>(dampingRatio = 0.9f, stiffness = 420f, visibilityThreshold = 0.5f)
private val CLOSE_SPEC = spring<Float>(dampingRatio = 1f, stiffness = 450f, visibilityThreshold = 0.5f)

/**
 * 面板的状态：只有一个数字 [visible] = 面板现在露出来的高度（像素）。
 * 0 = 收起，[half] = 半屏，[full] = 几乎全屏。手指拖动、松手后的弹簧、外部关闭都改这一个数字。
 * 它只在「布局」和「绘制」阶段被读取，所以拖动过程中完全不会触发重组，不会卡。
 */
@Stable
private class DragSheetState(private val scope: CoroutineScope) {
    var visible by mutableFloatStateOf(0f)
    var present by mutableStateOf(false)   // 面板是否还在画面里（关闭动画播完才变 false）
    var full = 1f
    var half = 1f
    var closing = false                    // 已经由手势发起了关闭：别再被外部的 open=false 重复触发
    var onDismiss: () -> Unit = {}
    private var job: Job? = null

    fun set(x: Float) { visible = x.coerceIn(0f, full) }

    /** 手指按住的时候，先停掉正在播放的弹簧 */
    fun grab() { job?.cancel() }

    private fun animateTo(target: Float, velocity: Float, spec: AnimationSpec<Float>) {
        job?.cancel()
        job = scope.launch {
            animate(visible, target, velocity, spec) { x, _ -> set(x) }
            if (target <= 0f) present = false
        }
    }

    fun open() {
        closing = false
        present = true
        animateTo(half, 0f, OPEN_SPEC)
    }

    fun requestClose(velocity: Float) {
        closing = true
        animateTo(0f, velocity, CLOSE_SPEC)
    }

    /** 手指松开：根据位置和速度，吸附到 收起 / 半屏 / 全屏 三个位置之一 */
    fun release(vy: Float) {   // vy：手指速度，向下为正
        val target = when {
            vy > FLING_SPEED -> if (visible > half + 1f) half else 0f
            vy < -FLING_SPEED -> if (visible < half - 1f) half else full
            else -> listOf(0f, half, full).minByOrNull { abs(it - visible) } ?: half
        }
        if (target <= 0f) {
            closing = true
            onDismiss()
            animateTo(0f, -vy, CLOSE_SPEC)
        } else {
            animateTo(target, -vy, SETTLE_SPEC)
        }
    }

    fun scrimAlpha(): Float {
        val h = half.coerceAtLeast(1f)
        return if (visible <= h) 0.5f * visible / h
        else 0.5f + 0.14f * ((visible - h) / (full - h).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    /** 让面板里的列表和面板本身"接力"：列表在顶部时继续往下拉 = 拉面板；面板没到全屏时往上推 = 先把面板拉高 */
    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            val dy = available.y
            if (dy < 0f && visible < full - 0.5f) {
                grab()
                val next = (visible - dy).coerceAtMost(full)
                val used = next - visible
                set(next)
                return Offset(0f, -used)
            }
            return Offset.Zero
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            val dy = available.y
            if (dy > 0f && source == NestedScrollSource.UserInput) {
                grab()
                val next = (visible - dy).coerceAtLeast(0f)
                val used = visible - next
                set(next)
                return Offset(0f, used)
            }
            return Offset.Zero
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (visible < full - 0.5f) {
                release(available.y)
                return available
            }
            return Velocity.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (available.y > 0f) {
                release(available.y)
                return available
            }
            return Velocity.Zero
        }
    }
}

/**
 * 可拖动的底部面板（像系统的 BottomSheet）：
 *  - 打开时从底部弹到半屏，背景压暗；
 *  - 手指拖把手/标题/列表都能上下拉：松手后吸附到 半屏 / 近全屏；往下拉到底或快速下甩 = 关闭；
 *  - 压暗的背景压暗程度跟着面板高度变；点背景关闭。
 *
 * 要放在一个铺满屏幕的 Box 里（盖在页面最上面）。[open] 由外面控制，手势关闭时会回调 [onDismiss]。
 * [onPresentChange]：面板是否还在画面里（关闭动画播完才是 false），给外面用来决定底栏什么时候回来。
 */
@Composable
fun DragSheet(
    open: Boolean,
    onDismiss: () -> Unit,
    maxHeight: Dp,
    topGap: Dp,
    color: Color,
    ink: Color,
    title: String,
    onPresentChange: (Boolean) -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val st = remember { DragSheetState(scope) }
    val maxPx = with(density) { maxHeight.toPx() }
    st.full = (maxPx - with(density) { topGap.toPx() }).coerceAtLeast(1f)
    st.half = (maxPx * 0.52f).coerceIn(1f, st.full)
    st.onDismiss = onDismiss

    val presentCb by rememberUpdatedState(onPresentChange)
    LaunchedEffect(st.present) { presentCb(st.present) }
    DisposableEffect(Unit) { onDispose { presentCb(false) } }

    LaunchedEffect(open) {
        if (open) st.open()
        else if (st.present && !st.closing) st.requestClose(0f)
    }

    if (!st.present) return

    val shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
    // 面板缩得很矮的时候，里面的内容仍然按这个高度排版，只是被裁掉，这样往下收起时内容不会被挤扁
    val minMeasure = with(density) { 240.dp.roundToPx() }

    Box(Modifier.fillMaxSize()) {
        // 压暗的背景：亮度跟着面板高度走；点一下关闭
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = st.scrimAlpha() }
                .background(Color.Black)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() }
        )

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(shape)
                .background(color)
                // 面板的高度 = 当前露出来的高度。只在布局阶段读取，拖动时每帧只重新排版，不重组
                .layout { measurable, constraints ->
                    val h = st.visible.roundToInt().coerceAtLeast(0)
                    val mh = maxOf(h, minMeasure)
                    val p = measurable.measure(constraints.copy(minHeight = mh, maxHeight = mh))
                    layout(p.width, h) { p.place(0, 0) }
                }
                .nestedScroll(st.connection)
                // 面板盖住了整个手势区域，点面板空白处不要穿透到压暗的背景（否则会被当成"点背景"而关闭）
                .pointerInput(Unit) { detectTapGestures { } }
        ) {
            // 顶部把手 + 标题：按住上下拖
            val dragState = rememberDraggableState { dy ->
                st.grab()
                st.set(st.visible - dy)
            }
            Column(
                Modifier.fillMaxWidth().draggable(
                    state = dragState,
                    orientation = Orientation.Vertical,
                    onDragStarted = { st.grab() },
                    onDragStopped = { vy -> st.release(vy) }
                ),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(10.dp))
                Box(Modifier.width(40.dp).height(5.dp).clip(RoundedCornerShape(50)).background(ink.copy(alpha = 0.25f)))
                Spacer(Modifier.height(14.dp))
                Text(title, color = ink.copy(alpha = 0.55f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
            }
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp)
            ) {
                content()
                Spacer(Modifier.navigationBarsPadding().height(12.dp))
            }
        }
    }
}
