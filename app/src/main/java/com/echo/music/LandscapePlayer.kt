package com.echo.music

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.echo.music.ui.ChineseConv
import com.echo.music.ui.CoverArt
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.LineSeekBar
import com.echo.music.ui.LyricsView
import com.echo.music.ui.PlayPauseIcon
import com.echo.music.ui.Spinner
import com.echo.music.ui.Springs
import com.echo.music.ui.fmt
import com.echo.music.ui.mix
import com.echo.music.ui.pressable
import com.echo.music.ui.rememberReduceMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// 歌词"凹陷"角度：和竖屏播放页一致，菜单里切到"平面"后 = 0（和参考图完全一样）
private const val LS_RECESS_Y = -20f

/**
 * 横屏播放页 —— 严格按 iPad「音乐」横屏截图排版：
 *  左：方形封面 → 标题/歌手 + 星标 + ⋯ → 细进度条 + 时间 → 随机/上一首/播放/下一首/循环 → 音量条 → 左下角输出设备
 *  右：大号歌词（当前行最亮、其余按距离模糊，当前行在 35% 高度处）；右上角翻译(繁简)按钮；右下角 歌词 / 队列 按钮
 * 竖屏页的功能这里都有：深浅色、繁简、歌词凹陷/平面、播放模式、加入歌单、收藏、查看歌词/点歌词跳转、队列。
 */
@Composable
fun LandscapePlayerScreen(ui: AppUiState, vm: AppViewModel) {
    val track = ui.currentTrack ?: return
    val dark = ui.darkTheme
    val ctx = LocalContext.current
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current

    // 横屏时隐藏状态栏/导航栏（沉浸式，从边缘滑一下可临时呼出），给封面和控制区多留高度；退出时恢复
    DisposableEffect(Unit) {
        val window = ctx.findActivity()?.window
        val ctrl = window?.let { WindowCompat.getInsetsController(it, view) }
        ctrl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctrl?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { ctrl?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    // ---- 深浅色切换：和竖屏页相同的 3D 陷落动画 ----
    val fall = remember { Animatable(0f) }
    val lightAnim = remember { Animatable(if (dark) 0f else 1f) }
    var prevDark by remember { mutableStateOf(dark) }
    val reduce = rememberReduceMotion()
    LaunchedEffect(dark) {
        if (dark != prevDark) {
            prevDark = dark
            if (!reduce) launch {
                fall.animateTo(1f, Springs.fall())
                fall.animateTo(0f, Springs.fall())
            }
        }
        lightAnim.animateTo(if (dark) 0f else 1f, Springs.fall())
    }
    val lf = lightAnim.value

    val seed by animateColorAsState(track.seed, Springs.smooth(), label = "lsSeed")
    val shown = track.copy(seed = seed)
    val ink = mix(Color.White, Color(0xFF111114), lf)
    val onActive = mix(Color(0xFF111114), Color.White, lf)      // 高亮圆底上的图标色

    val recess by animateFloatAsState(if (ui.lyricFlat) 0f else LS_RECESS_Y, Springs.fall(), label = "lsRecess")

    var menuOpen by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(true) }
    val lyricsFrac by animateFloatAsState(
        if (showLyrics) 1f else 0f, spring(dampingRatio = 0.8f, stiffness = 220f), label = "lsLyrics"
    )

    BackHandler { if (menuOpen) menuOpen = false else vm.setLandscape(false) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val p = fall.value
                rotationX = 15f * p
                cameraDistance = (8f + 4f * p) * density
                val s = 1f - 0.15f * p
                scaleX = s
                scaleY = s
            }
        ) {
            // ---------- 背景：和竖屏页完全一样（封面取色 + 重度模糊 + 遮罩） ----------
            Box(Modifier.fillMaxSize()) {
                if (ui.flowBg) {
                    com.echo.music.ui.FlowBackground(shown.seed, Modifier.fillMaxSize())
                } else {
                    CoverArt(
                        shown,
                        Modifier.fillMaxSize()
                            .graphicsLayer { scaleX = 1.35f; scaleY = 1.35f }
                            .blur(80.dp, BlurredEdgeTreatment.Unbounded),
                        RectangleShape
                    )
                }
                Box(Modifier.fillMaxSize().background(mix(Color.Black.copy(alpha = 0.4f), Color.White.copy(alpha = 0.66f), lf)))
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, mix(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.16f), lf))
                        )
                    )
                )
            }

            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                val w = maxWidth
                val h = maxHeight
                val compact = h < 480.dp

                // ---------- 尺寸：按截图比例，矮屏（手机横屏）自动收紧 ----------
                val padH = (w * 0.045f).coerceIn(14.dp, 56.dp)
                val padTop = if (compact) 10.dp else (h * 0.07f).coerceAtMost(48.dp)
                val padBottom = 6.dp
                val titleH = if (compact) 38.dp else 48.dp
                val barH = if (compact) 16.dp else 22.dp
                val timeH = if (compact) 14.dp else 18.dp
                val ctrlH = if (compact) 46.dp else 64.dp
                val volH = if (compact) 20.dp else 26.dp
                val bottomRowH = if (compact) 36.dp else 48.dp
                val gapCover = if (compact) 6.dp else 12.dp
                val below = gapCover + titleH + barH + timeH + ctrlH + volH
                val coverSize = minOf(w * 0.385f, h - padTop - padBottom - bottomRowH - below).coerceAtLeast(96.dp)
                val corner = coverSize * 0.04f
                val btn = if (compact) 32.dp else 44.dp
                // 左列比封面再宽一点（矮屏手机横屏时封面只有 ~170dp，标题/歌手会被右边三个按钮挤成几个字）；封面在列里居中
                val colW = maxOf(coverSize, minOf(w * 0.40f, coverSize + 110.dp))
                val lyricSp = (w.value * 0.037f).coerceIn(20f, 44f)

                // 歌词隐藏时，左边整列弹簧滑到正中间
                val leftX = padH + ((w - colW) / 2 - padH) * (1f - lyricsFrac)

                // ---------- 右：歌词 ----------
                val rightW = (w - (padH + colW) - 16.dp).coerceAtLeast(w * 0.45f)
                if (lyricsFrac > 0.02f) {
                    Box(
                        Modifier.align(Alignment.TopEnd).fillMaxHeight().width(rightW)
                            .graphicsLayer {
                                alpha = lyricsFrac.coerceIn(0f, 1f)
                                translationX = (1f - lyricsFrac) * 40.dp.toPx()
                            }
                    ) {
                        LyricsView(
                            lines = track.lyrics,
                            currentIndex = ui.lyricIndex,
                            textColor = ink,
                            currentSp = lyricSp,
                            basePadding = 12.dp,
                            showTranslation = true,
                            traditional = ui.traditional,
                            positionMs = ui.positionMs,
                            onSeek = { vm.seekToMs(it) },
                            modifier = Modifier.fillMaxSize().graphicsLayer {
                                rotationY = recess
                                cameraDistance = 12f * density
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                        )
                        // 截图里右上角的翻译按钮 = 繁简切换
                        Box(
                            Modifier.align(Alignment.TopEnd)
                                .padding(top = h * 0.14f, end = padH)
                                .size(if (compact) 30.dp else 36.dp)
                                .pressable(0.9f, haptic = true) { vm.toggleTraditional() }
                                .clip(CircleShape)
                                .background(ink.copy(alpha = if (ui.traditional) 0.32f else 0.16f)),
                            contentAlignment = Alignment.Center
                        ) { EIcon(Ic.Translate, ink.copy(alpha = 0.9f), size = if (compact) 16.dp else 19.dp) }
                    }
                }

                // ---------- 左：封面 + 信息 + 进度 + 控制 + 音量（贴着底部一行按钮的上方） ----------
                Column(
                    Modifier.align(Alignment.BottomStart)
                        .offset(x = leftX)
                        .padding(bottom = bottomRowH + padBottom)
                        .width(colW)
                ) {
                    // 封面（平放，不倾斜）；双击 = 隐藏/显示歌词（封面移到正中间），和竖屏双击封面的"专辑大图"对应
                    CoverArt(
                        shown,
                        Modifier.align(Alignment.CenterHorizontally).size(coverSize)
                            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { showLyrics = !showLyrics }) }
                            .shadow(18.dp, RoundedCornerShape(corner), clip = false),
                        RoundedCornerShape(corner)
                    )
                    Spacer(Modifier.height(gapCover))

                    // 标题 / 歌手  +  加入歌单 / 星标 / ⋯
                    Row(Modifier.fillMaxWidth().height(titleH), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                            Text(
                                ChineseConv.apply(track.title, ui.traditional), color = ink,
                                fontSize = if (compact) 15.sp else 18.sp, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                track.artist, color = ink.copy(alpha = 0.6f),
                                fontSize = if (compact) 13.sp else 17.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        val inList = ui.playlists.any { it.kind == PlaylistKind.User && track.id in it.trackIds }
                        PlusCheckButton(
                            added = inList, flash = ui.addFlash, onClick = { vm.openAddSheet(track.id) },
                            idle = ink.copy(alpha = 0.7f), boxSize = btn
                        )
                        FavoriteButton(
                            track.id in ui.favorites, { vm.toggleFavorite(track.id) },
                            idle = ink.copy(alpha = 0.7f), boxSize = btn,
                            star = true, checkedColor = ink, iconSize = 22.dp
                        )
                        Box(
                            Modifier.size(btn).pressable(0.9f, haptic = true) { menuOpen = !menuOpen },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier.size(if (compact) 24.dp else 28.dp).clip(CircleShape)
                                    .background(ink.copy(alpha = 0.16f)).rotate(90f),
                                contentAlignment = Alignment.Center
                            ) { EIcon(Ic.More, ink.copy(alpha = 0.9f), size = if (compact) 16.dp else 19.dp) }
                        }
                    }

                    // 细进度条（拖动时变粗，和 Apple 一致）
                    LineSeekBar(
                        progress = ui.progress, onSeek = { vm.seekTo(it) },
                        fill = ink.copy(alpha = 0.62f), track = ink.copy(alpha = 0.22f),
                        barHeight = if (compact) 3.dp else 5.dp, hitHeight = barH
                    )
                    // 时间：左 已播放 · 右 剩余
                    Box(Modifier.fillMaxWidth().height(timeH)) {
                        val ts = if (compact) 11.sp else 12.sp
                        Text(
                            fmt(ui.positionMs), color = ink.copy(alpha = 0.55f), fontSize = ts, maxLines = 1,
                            modifier = Modifier.align(Alignment.CenterStart)
                        )
                        Text(
                            "-" + fmt((ui.durationMs - ui.positionMs).coerceAtLeast(0L)),
                            color = ink.copy(alpha = 0.55f), fontSize = ts, maxLines = 1,
                            modifier = Modifier.align(Alignment.CenterEnd)
                        )
                    }

                    // 控制行：随机 · 上一首 · 播放/暂停 · 下一首 · 循环
                    Row(
                        Modifier.fillMaxWidth().height(ctrlH).padding(horizontal = colW * 0.03f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val small = if (compact) 30.dp else 40.dp
                        val mode = ui.playMode
                        LsIconButton(
                            Ic.Shuffle, { vm.setPlayMode(if (mode == PlayMode.Shuffle) PlayMode.Sequence else PlayMode.Shuffle) },
                            tint = ink.copy(alpha = if (mode == PlayMode.Shuffle) 1f else 0.45f),
                            bg = ink.copy(alpha = if (mode == PlayMode.Shuffle) 0.2f else 0f),
                            size = small, iconSize = if (compact) 16.dp else 20.dp
                        )
                        Box(
                            Modifier.size(ctrlH).pressable(0.88f, haptic = true) { vm.prev() },
                            contentAlignment = Alignment.Center
                        ) { EIcon(Ic.Prev, ink, size = if (compact) 26.dp else 36.dp) }
                        Box(
                            Modifier.size(ctrlH).pressable(0.9f, haptic = true) { vm.togglePlay() },
                            contentAlignment = Alignment.Center
                        ) {
                            if (ui.buffering && ui.isPlaying) Spinner(ink, Modifier.size(if (compact) 26.dp else 34.dp))
                            else PlayPauseIcon(ui.isPlaying, ink, if (compact) 34.dp else 48.dp)
                        }
                        Box(
                            Modifier.size(ctrlH).pressable(0.88f, haptic = true) { vm.next() },
                            contentAlignment = Alignment.Center
                        ) { EIcon(Ic.Next, ink, size = if (compact) 26.dp else 36.dp) }
                        LsIconButton(
                            if (mode == PlayMode.RepeatOne) Ic.RepeatOne else Ic.Repeat,
                            { vm.setPlayMode(if (mode == PlayMode.RepeatOne) PlayMode.Sequence else PlayMode.RepeatOne) },
                            tint = ink.copy(alpha = if (mode == PlayMode.RepeatOne) 1f else 0.45f),
                            bg = ink.copy(alpha = if (mode == PlayMode.RepeatOne) 0.2f else 0f),
                            size = small, iconSize = if (compact) 16.dp else 20.dp
                        )
                    }

                    // 音量条（系统媒体音量）
                    VolumeRow(ink, volH, if (compact) 3.dp else 5.dp)
                }

                // ---------- 底部一行：左 输出设备 · 右 歌词 / 队列 ----------
                LsIconButton(
                    Ic.Output, { openOutputPicker(ctx) },
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = padH - 4.dp, bottom = padBottom),
                    tint = ink.copy(alpha = 0.75f), bg = Color.Transparent,
                    size = bottomRowH, iconSize = if (compact) 20.dp else 24.dp
                )
                Row(
                    Modifier.align(Alignment.BottomEnd).padding(end = padH - 4.dp, bottom = padBottom),
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val lyricBg by animateColorAsState(
                        if (showLyrics) ink.copy(alpha = 0.55f) else Color.Transparent, Springs.smooth(), label = "lsLyricBg"
                    )
                    LsIconButton(
                        Ic.Lyrics, { showLyrics = !showLyrics },
                        tint = if (showLyrics) onActive else ink.copy(alpha = 0.75f), bg = lyricBg,
                        size = bottomRowH * 0.82f, iconSize = if (compact) 18.dp else 22.dp
                    )
                    LsIconButton(
                        Ic.Queue, { vm.setDrawer(true) },
                        tint = ink.copy(alpha = 0.75f), bg = Color.Transparent,
                        size = bottomRowH * 0.82f, iconSize = if (compact) 18.dp else 22.dp
                    )
                }

                // ---------- ⋯ 菜单（竖屏有的全有，外加"竖屏模式"） ----------
                if (menuOpen) {
                    Box(
                        Modifier.fillMaxSize().clickable(
                            interactionSource = remember { MutableInteractionSource() }, indication = null
                        ) { menuOpen = false }
                    )
                }
                AnimatedVisibility(
                    visible = menuOpen,
                    modifier = Modifier.align(Alignment.BottomStart)
                        .padding(start = (leftX + colW + 12.dp).coerceAtMost(w - 232.dp), bottom = 8.dp),
                    enter = scaleIn(spring(dampingRatio = 0.7f, stiffness = 500f), transformOrigin = TransformOrigin(0f, 1f)) +
                        fadeIn(spring(stiffness = 600f)),
                    exit = scaleOut(spring(dampingRatio = 1f, stiffness = 600f), transformOrigin = TransformOrigin(0f, 1f)) +
                        fadeOut(spring(stiffness = 600f))
                ) {
                    Column(
                        Modifier.width(220.dp)
                            .shadow(20.dp, RoundedCornerShape(24.dp))
                            .clip(RoundedCornerShape(24.dp))
                            .background(mix(Color(0xFF2C2C2E), Color.White, lf))
                            .padding(8.dp)
                    ) {
                        LsMenuItem(if (dark) "切换为浅色模式" else "切换为深色模式", ink) { menuOpen = false; vm.toggleDark() }
                        LsMenuItem(if (ui.traditional) "切换为简体" else "切换为繁体", ink) { menuOpen = false; vm.toggleTraditional() }
                        LsMenuItem("歌词样式：${if (ui.lyricFlat) "平面" else "凹陷"}", ink) { vm.toggleLyricFlat() }
                        LsMenuItem("播放模式：${ui.playMode.label}", ink) { vm.cyclePlayMode() }
                        LsMenuItem("竖屏模式", ink) {
                            menuOpen = false
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            vm.setLandscape(false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LsIconButton(
    icon: Ic,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color,
    bg: Color,
    size: Dp,
    iconSize: Dp,
) {
    Box(
        modifier.size(size).pressable(0.9f, haptic = true) { onClick() }
            .clip(CircleShape).background(bg),
        contentAlignment = Alignment.Center
    ) { EIcon(icon, tint, size = iconSize) }
}

@Composable
private fun LsMenuItem(text: String, ink: Color, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(44.dp)
            .pressable(0.95f, haptic = true) { onClick() }
            .clip(RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(text, color = ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 音量行：小喇叭 — 细条 — 大喇叭；拖动实时改系统媒体音量，按住时变粗 */
@Composable
private fun VolumeRow(ink: Color, height: Dp, barHeight: Dp) {
    val ctx = LocalContext.current
    val am = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxV = remember { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var vol by remember { mutableFloatStateOf(am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxV) }
    var touching by remember { mutableStateOf(false) }
    // 没在拖动时，跟着系统音量走（侧边音量键调整也会同步）
    LaunchedEffect(touching) {
        while (!touching) {
            vol = am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxV
            delay(400)
        }
    }
    Row(Modifier.fillMaxWidth().height(height), verticalAlignment = Alignment.CenterVertically) {
        EIcon(Ic.VolLow, ink.copy(alpha = 0.6f), size = 14.dp, strokeWidth = 2.2f)
        Spacer(Modifier.width(8.dp))
        LiveSlider(
            value = vol,
            onChange = {
                vol = it
                runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, (it * maxV).roundToInt(), 0) }
            },
            onTouch = { touching = it },
            fill = ink.copy(alpha = 0.62f), track = ink.copy(alpha = 0.22f), barHeight = barHeight,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        EIcon(Ic.VolHigh, ink.copy(alpha = 0.6f), size = 16.dp, strokeWidth = 2.2f)
    }
}

@Composable
private fun LiveSlider(
    value: Float,
    onChange: (Float) -> Unit,
    onTouch: (Boolean) -> Unit,
    fill: Color,
    track: Color,
    barHeight: Dp,
    modifier: Modifier = Modifier,
) {
    var pressed by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (pressed) 1f else 0f, Springs.press(), label = "volPress")
    Canvas(
        modifier.height(28.dp).pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                pressed = true
                onTouch(true)
                onChange((down.position.x / size.width).coerceIn(0f, 1f))
                down.consume()
                do {
                    val event = awaitPointerEvent()
                    event.changes.forEach { c ->
                        if (c.pressed) {
                            onChange((c.position.x / size.width).coerceIn(0f, 1f))
                            c.consume()
                        }
                    }
                } while (event.changes.any { it.pressed })
                pressed = false
                onTouch(false)
            }
        }
    ) {
        val h = barHeight.toPx() * (1f + 0.9f * press)
        val y = size.height / 2f
        drawLine(track, Offset(h / 2, y), Offset(size.width - h / 2, y), h, StrokeCap.Round)
        val x = (size.width * value).coerceAtLeast(h / 2)
        if (value > 0.004f) drawLine(fill, Offset(h / 2, y), Offset(x, y), h, StrokeCap.Round)
    }
}

/** 左下角"输出设备"按钮：打开系统的媒体输出选择；不支持就退回音量面板 / 蓝牙设置 */
private fun openOutputPicker(ctx: Context) {
    val attempts = listOf(
        Intent("android.settings.panel.action.MEDIA_OUTPUT").putExtra("com.android.settings.panel.extra.PACKAGE_NAME", ctx.packageName),
        Intent("android.settings.panel.action.VOLUME"),
        Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
    )
    for (i in attempts) {
        val ok = runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (ok) return
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
