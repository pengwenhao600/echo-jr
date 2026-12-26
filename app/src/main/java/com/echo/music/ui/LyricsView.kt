package com.echo.music.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.LyricLine
import com.echo.music.LyricWord
import kotlinx.coroutines.delay
import kotlin.math.abs

/** 繁简转换：用系统 ICU，失败则原样返回 */
object ChineseConv {
    private val tf: android.icu.text.Transliterator? =
        runCatching { android.icu.text.Transliterator.getInstance("Hans-Hant") }.getOrNull()

    fun apply(s: String, traditional: Boolean): String =
        if (!traditional) s else runCatching { tf?.transliterate(s) ?: s }.getOrDefault(s)
}

/** 用户停止滑动多久后自动回到当前行 */
private const val PREVIEW_IDLE_MS = 6000L

// ───────── AMLL (Apple Music-like Lyrics) 灵动效果参数 ─────────
// 取自 AMLL 的歌词播放器：每一行各有一个「位置弹簧」和一个「缩放弹簧」。
//  · 位置弹簧  mass 1 / damping 15 / stiffness 100 → Compose 阻尼比 = 15 / (2·√100) = 0.75
//  · 缩放弹簧  mass 1 / damping 20 / stiffness 100 → 阻尼比 1.0（临界阻尼，无回弹）
//  · 当前行在视口 35% 处居中；非当前行缩放 0.97；当前行之后的行按 50ms 依次错开出发（瀑布式跟随）
//  · 模糊：当前行 0；当前行之前的行 = 距离+1；之后的行 = 距离
private const val ANCHOR = 0.35f
private const val NON_HOT_SCALE = 0.97f
private const val CASCADE_MS = 50L
private const val CASCADE_MAX_MS = 450L
private const val POS_DAMPING = 0.75f
private const val POS_STIFFNESS = 100f
private const val SCALE_DAMPING = 1f
private const val SCALE_STIFFNESS = 100f
private const val MAX_BLUR_DP = 8

fun Modifier.fadingEdges(fraction: Float = 0.12f): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent,
                fraction to Color.Black,
                1f - fraction to Color.Black,
                1f to Color.Transparent
            ),
            blendMode = BlendMode.DstIn
        )
    }

/**
 * AMLL 风格歌词：
 *  · 切歌词行时，列表本身瞬间滚到位，每一行再用自己的弹簧从「旧位置」滑回「新位置」，
 *    当前行及其上方的行立即出发，下方的行按 50ms 依次延迟出发——于是产生一波一波跟上来的灵动感。
 *  · 当前行放大到 1.0 并完全清晰，其余行 0.97 缩放 + 变淡 + 按距离模糊。
 *  · 手指滑动 = 查看模式：所有行取消模糊/位移动画，可自由上下滑动（含惯性）；停止操作 6 秒后自动回到当前行。
 *    点任意一行可跳转播放（同时退出查看模式）。
 */
@Composable
fun LyricsView(
    lines: List<LyricLine>,
    currentIndex: Int,
    textColor: Color,
    modifier: Modifier = Modifier,
    currentSp: Float = 26f,
    basePadding: Dp = 20.dp,
    showTranslation: Boolean = false,
    traditional: Boolean = false,
    positionMs: Long = 0L,                 // 当前播放位置：只传给「当前行」，用来做逐字/整行进度填充
    onSeek: ((Long) -> Unit)? = null,
) {
    if (lines.isEmpty()) {
        Box(modifier.padding(horizontal = basePadding), contentAlignment = Alignment.CenterStart) {
            Text("暂无歌词", color = textColor.copy(alpha = 0.5f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        return
    }
    // 纯文本歌词（没有时间轴）：不模糊、不缩放、不能点击跳转，也不跟随播放
    val plain = lines.all { it.timeMs < 0 }
    BoxWithConstraints(modifier.fadingEdges()) {
        val listState = rememberLazyListState()
        val h = maxHeight
        val hPx = with(LocalDensity.current) { maxHeight.toPx() }
        val anchorPx = hPx * ANCHOR
        // preview = 用户正在自己滑动查看歌词（所有行不模糊）
        var preview by remember { mutableStateOf(false) }
        // 我们自己触发的自动滚动不算"用户操作"
        var autoScrolling by remember { mutableStateOf(false) }
        // 每一行的位置偏移弹簧（行滚动后从旧位置滑回 0）
        val offsets = remember(lines) { HashMap<Int, Animatable<Float, AnimationVector1D>>() }
        var kickId by remember(lines) { mutableIntStateOf(0) }
        var kickCur by remember(lines) { mutableIntStateOf(0) }
        var placed by remember(lines) { mutableStateOf(false) }

        // 只要滚动是用户引起的（拖动或惯性），就进入查看模式
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress && !autoScrolling }.collect { byUser ->
                if (byUser) preview = true
            }
        }
        // 查看模式下：最后一次操作（含惯性停止）之后静止 6 秒，自动退出
        LaunchedEffect(preview, listState.isScrollInProgress) {
            if (preview && !listState.isScrollInProgress) {
                delay(PREVIEW_IDLE_MS)
                preview = false
            }
        }
        // 非查看模式：当前行居中到 35% 处。列表瞬间滚到位，再给每一行一个「+delta → 0」的弹簧偏移（AMLL 式瀑布跟随）
        LaunchedEffect(currentIndex, lines.size, preview) {
            if (preview) return@LaunchedEffect
            autoScrolling = true
            try {
                if (currentIndex < 0) {
                    listState.scrollToItem(0)
                    return@LaunchedEffect
                }
                var far = false
                var item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == currentIndex }
                if (item == null) {
                    far = true
                    listState.scrollToItem(currentIndex)
                    withFrameNanos { }
                    item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == currentIndex }
                        ?: return@LaunchedEffect
                }
                val delta = item.offset + item.size / 2f - anchorPx
                if (abs(delta) > 1f) {
                    val consumed = listState.scrollBy(delta)
                    if (placed && !far && abs(consumed) > 0.5f) {
                        // 滚动后每一行的实际位置都变了 consumed；用偏移把它们"留"在旧位置，再各自弹回
                        offsets.values.toList().forEach { it.snapTo(it.value + consumed) }
                        kickCur = currentIndex
                        kickId += 1
                    }
                }
                placed = true
            } finally {
                autoScrolling = false
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = if (plain) PaddingValues(top = 24.dp, bottom = 48.dp)
            else PaddingValues(top = h * ANCHOR, bottom = h * (1f - ANCHOR)),
        ) {
            itemsIndexed(lines) { i, line ->
                val off = remember(offsets, i) { offsets.getOrPut(i) { Animatable(0f) } }
                DisposableEffect(offsets, i) { onDispose { offsets.remove(i) } }
                val hot = !plain && i == currentIndex
                // 这一行唱到什么时候：优先用歌词自带的结束时间，否则用下一行的开始时间
                val endMs = when {
                    line.endMs > line.timeMs -> line.endMs
                    i + 1 < lines.size && lines[i + 1].timeMs > line.timeMs -> lines[i + 1].timeMs
                    else -> line.timeMs + 4000L
                }
                LyricRow(
                    line = line, index = i, distance = i - currentIndex, off = off,
                    plain = plain, endMs = endMs, positionMs = if (hot) positionMs else 0L,
                    kickId = kickId, kickCur = kickCur, preview = preview,
                    textColor = textColor, sizeSp = currentSp, basePadding = basePadding,
                    showTranslation = showTranslation, traditional = traditional,
                    onSeek = if (onSeek != null && !plain) ({ ms: Long -> onSeek(ms); preview = false }) else null
                )
            }
        }
    }
}

@Composable
private fun LyricRow(
    line: LyricLine,
    index: Int,
    distance: Int,
    off: Animatable<Float, AnimationVector1D>,
    plain: Boolean,
    endMs: Long,
    positionMs: Long,
    kickId: Int,
    kickCur: Int,
    preview: Boolean,
    textColor: Color,
    sizeSp: Float,
    basePadding: Dp,
    showTranslation: Boolean,
    traditional: Boolean,
    onSeek: ((Long) -> Unit)?,
) {
    // 位置弹簧：当前行及其上方立即出发，下方的行每行再延迟 50ms
    LaunchedEffect(kickId) {
        if (kickId == 0) return@LaunchedEffect
        val d = index - kickCur
        if (d > 0) delay((d * CASCADE_MS).coerceAtMost(CASCADE_MAX_MS))
        off.animateTo(0f, spring(dampingRatio = POS_DAMPING, stiffness = POS_STIFFNESS))
    }
    // 进入查看模式：位移动画立刻收掉，保证手指拖动时所有行跟手
    LaunchedEffect(preview) { if (preview) off.snapTo(0f) }

    val hot = !plain && distance == 0
    // 缩放弹簧：当前行 1.0，其余 0.97（以左侧中点为原点）
    val scale by animateFloatAsState(
        if (hot || plain) 1f else NON_HOT_SCALE,
        spring(dampingRatio = SCALE_DAMPING, stiffness = SCALE_STIFFNESS), label = "lscale"
    )
    // 模糊：AMLL — 当前行之前 = 距离+1，之后 = 距离
    val blurTarget = if (preview || hot || plain) 0 else {
        val level = if (distance < 0) -distance + 1 else distance
        level.coerceAtMost(MAX_BLUR_DP)
    }
    val blur by animateDpAsState(blurTarget.dp, Springs.smooth(), label = "lblur")
    val a by animateFloatAsState(
        if (plain) 0.92f else if (preview) (if (hot) 1f else 0.85f) else if (hot) 1f else 0.38f,
        Springs.smooth(), label = "lalpha"
    )

    val text = remember(line.text, traditional) { ChineseConv.apply(line.text, traditional) }
    val trans = remember(line.translation, traditional) { line.translation?.let { ChineseConv.apply(it, traditional) } }
    // 逐字歌词：每个字单独转繁体，保证「字的位置」和整行文字对得上
    val words = remember(line.words, traditional) {
        line.words.map { LyricWord(it.startMs, it.endMs, ChineseConv.apply(it.text, traditional)) }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationY = off.value
                scaleX = scale
                scaleY = scale
                alpha = a
                transformOrigin = TransformOrigin(0f, 0.5f)
            }
            .then(if (onSeek != null) Modifier.pressable(0.97f) { onSeek(line.timeMs) } else Modifier)
            .padding(start = basePadding, end = 24.dp, top = 9.dp, bottom = 9.dp)
            .then(if (blur > 0.1.dp) Modifier.blur(blur, BlurredEdgeTreatment.Unbounded) else Modifier)
    ) {
        if (hot) {
            // 当前行：逐字歌词 = 卡拉 OK 式逐字填充；整行歌词 = 整行进度填充
            KaraokeText(
                text = if (words.isNotEmpty()) words.joinToString("") { it.text } else text,
                words = words, startMs = line.timeMs, endMs = endMs, positionMs = positionMs,
                color = textColor, sizeSp = sizeSp
            )
        } else {
            Text(
                text, color = textColor, fontSize = sizeSp.sp, lineHeight = (sizeSp * 1.25f).sp,
                fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis
            )
        }
        if (line.roman != null) {
            Text(
                line.roman, color = textColor.copy(alpha = 0.7f), fontSize = (sizeSp * 0.5f).sp,
                lineHeight = (sizeSp * 0.68f).sp, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
        if (showTranslation && trans != null) {
            Text(
                trans, color = textColor.copy(alpha = 0.85f), fontSize = (sizeSp * 0.62f).sp,
                lineHeight = (sizeSp * 0.8f).sp, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 当前行的填充效果：底层是暗色整行文字，上层是亮色文字，只显示「已唱到」的部分。
 *  · 有逐字时间（words 不为空）：每个字内部再按字符平滑填充（一个字里的多个字符依次点亮）。
 *  · 没有逐字时间：整行从左到右按 (现在 - 行开始) / (行结束 - 行开始) 填充，换行时按每行宽度接着填。
 * 填充范围是在绘制阶段用 TextLayoutResult 算出来的，所以文字本身不用重新排版。
 */
@Composable
private fun KaraokeText(
    text: String,
    words: List<LyricWord>,
    startMs: Long,
    endMs: Long,
    positionMs: Long,
    color: Color,
    sizeSp: Float,
) {
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    val style = remember(sizeSp) {
        TextStyle(fontSize = sizeSp.sp, lineHeight = (sizeSp * 1.25f).sp, fontWeight = FontWeight.Bold)
    }
    Box {
        Text(text, color = color.copy(alpha = 0.38f), style = style, maxLines = 3, overflow = TextOverflow.Clip)
        Text(
            text, color = color, style = style, maxLines = 3, overflow = TextOverflow.Clip,
            onTextLayout = { layout = it },
            modifier = Modifier.drawWithContent {
                val l = layout ?: return@drawWithContent
                val path = Path()
                if (words.isNotEmpty()) {
                    var idx = 0
                    for (w in words) {
                        val n = w.text.length
                        val span = (w.endMs - w.startMs).coerceAtLeast(1L)
                        val p = ((positionMs - w.startMs).toFloat() / span).coerceIn(0f, 1f)
                        for (i in 0 until n) {
                            val ci = idx + i
                            if (ci >= l.layoutInput.text.length) break
                            val pc = (p * n - i).coerceIn(0f, 1f)
                            if (pc <= 0f) continue
                            val b = runCatching { l.getBoundingBox(ci) }.getOrNull() ?: continue
                            path.addRect(Rect(b.left, b.top, b.left + b.width * pc, b.bottom))
                        }
                        idx += n
                    }
                } else {
                    val span = (endMs - startMs).coerceAtLeast(1L)
                    val p = ((positionMs - startMs).toFloat() / span).coerceIn(0f, 1f)
                    var total = 0f
                    for (i in 0 until l.lineCount) total += l.getLineRight(i) - l.getLineLeft(i)
                    var left = p * total
                    for (i in 0 until l.lineCount) {
                        val x0 = l.getLineLeft(i)
                        val w = l.getLineRight(i) - x0
                        val f = left.coerceIn(0f, w)
                        if (f > 0f) path.addRect(Rect(x0, l.getLineTop(i), x0 + f, l.getLineBottom(i)))
                        left -= w
                        if (left <= 0f) break
                    }
                }
                val content = this@drawWithContent
                clipPath(path) { content.drawContent() }
            }
        )
    }
}
