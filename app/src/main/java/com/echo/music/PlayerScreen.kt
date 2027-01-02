package com.echo.music

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.lerp as lerpDp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.ui.ChineseConv
import com.echo.music.ui.FlowBackground
import com.echo.music.ui.MinimalChrome
import com.echo.music.ui.minimalFade
import com.echo.music.ui.CircleButton
import com.echo.music.ui.CoverArt
import com.echo.music.ui.DragSheet
import com.echo.music.ui.Ic
import com.echo.music.ui.LyricsView
import com.echo.music.ui.PlayPauseIcon
import com.echo.music.ui.Spinner
import com.echo.music.ui.Springs
import com.echo.music.ui.WaveSeekBar
import com.echo.music.ui.fmt
import com.echo.music.ui.mix
import com.echo.music.ui.pressable
import com.echo.music.ui.rememberReduceMotion
import kotlinx.coroutines.launch

// 歌词"凹陷"：左边缘不动，右侧向屏幕内陷（绕左边缘的 rotationY，纯透视，没有任何平面内倾斜）
// 菜单里可切换成"平面"（rotationY = 0），切换时用弹簧过渡
private const val LYRIC_RECESS_Y = -20f

/**
 * 播放详情页。深色是标准形态；浅色只是背景换成浅色毛玻璃（文字/图标改深色保证可读），组件形状完全一致：
 * 波浪进度条、胶囊播放键、半透明圆形上一首/下一首、左对齐景深歌词。
 * 切换深浅色时整页做 3D 物理陷落：rotationX 0→15、cameraDistance 8→12、scale 1→0.85，spring(0.8, 150)。
 */
@Composable
fun PlayerScreen(ui: AppUiState, vm: AppViewModel, bottomReserve: Dp, chrome: MinimalChrome) {
    val track = ui.currentTrack ?: return
    val dark = ui.darkTheme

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

    // 背景主色与悬浮小卡共用同一个 track.seed，进入播放页时无缝衔接
    val seed by animateColorAsState(track.seed, Springs.smooth(), label = "seed")
    val shown = track.copy(seed = seed)
    val ink = mix(Color.White, Color(0xFF111114), lf)
    val accent = mix(seed, Color.White, 0.25f)

    // 歌词样式：凹陷 ↔ 平面，带阻尼地过渡
    val recess by animateFloatAsState(if (ui.lyricFlat) 0f else LYRIC_RECESS_Y, Springs.fall(), label = "recess")

    var menuOpen by remember { mutableStateOf(false) }
    // 极简模式：菜单开着的时候别开始倒计时；关掉极简模式时，各处 minimalFade 直接不生效
    val minimal = ui.minimalMode
    SideEffect { chrome.hold = menuOpen }
    DisposableEffect(Unit) { onDispose { chrome.hold = false } }

    // 专辑大图模式：双击封面 → 封面弹簧放大到正中间，下面只留两行滚动歌词；点歌词/封面 → 缩回左上角，恢复原样。
    // 用带轻微回弹的弹簧（阻尼 0.68）：放大时"鼓"一下，缩回时"弹"回去。
    var albumMode by remember { mutableStateOf(false) }
    val albumAnim by animateFloatAsState(
        if (albumMode) 1f else 0f,
        spring(dampingRatio = 0.68f, stiffness = 220f),
        label = "album"
    )
    BackHandler { if (menuOpen) menuOpen = false else if (albumMode) albumMode = false else vm.navigate(Screen.Home) }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        // 大图尺寸：不超过屏宽，也要给下面的两行歌词/进度条/控制区留够位置
        val bigSize = minOf(
            maxWidth - 40.dp,
            maxOf(maxHeight - (statusTop + 52.dp + 20.dp + 70.dp + 96.dp + 150.dp + bottomReserve), 160.dp)
        )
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
            // ---------- 背景：取色重度模糊 + 遮罩（深色 40% 黑 / 浅色白雾） ----------
            Box(Modifier.fillMaxSize()) {
                if (ui.flowBg) {
                    // 设置里开了「背景流光」：封面主色打底，上面是缓慢流动的光斑
                    FlowBackground(shown.seed, Modifier.fillMaxSize())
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

            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                // ---------- 顶栏 ----------
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircleButton(Ic.Back, { vm.navigate(Screen.Home) }, bg = ink.copy(alpha = 0.10f), tint = ink)
                    Column(
                        Modifier.weight(1f).padding(horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(ChineseConv.apply(track.title, ui.traditional), color = ink, fontSize = 17.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artist, color = ink.copy(alpha = 0.55f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    CircleButton(Ic.More, { menuOpen = !menuOpen }, bg = ink.copy(alpha = 0.10f), tint = ink, haptic = true)
                }

                // ---------- 封面（右倾 3°、深阴影）+ 标题 + 收藏；点封面放大成专辑大图 ----------
                val aa = albumAnim
                val ac = aa.coerceIn(0f, 1f)
                BoxWithConstraints(
                    Modifier.fillMaxWidth()
                        .padding(horizontal = 20.dp).padding(top = 16.dp, bottom = 4.dp)
                        .height(lerpDp(80.dp, bigSize + 70.dp, aa).coerceAtLeast(0.dp))
                ) {
                    val coverSize = lerpDp(80.dp, bigSize, aa).coerceAtLeast(0.dp)
                    val corner = lerpDp(20.dp, 30.dp, ac)
                    // 封面：从左上角滑到正中间，同时变大、摆正、阴影加深
                    CoverArt(
                        shown,
                        Modifier
                            .offset(x = (maxWidth - coverSize) / 2 * aa)
                            .size(coverSize)
                            // 双击才切换（单击不响应，避免误触）
                            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { albumMode = !albumMode }) }
                            .graphicsLayer { rotationZ = 3f * (1f - ac) }
                            .shadow(lerpDp(18.dp, 34.dp, ac), RoundedCornerShape(corner), clip = false),
                        RoundedCornerShape(corner)
                    )
                    // 标题/歌手：跟着封面一起从右边滑到封面正下方
                    Column(
                        Modifier
                            .offset(x = lerpDp(96.dp, 0.dp, aa), y = lerpDp(14.dp, bigSize + 12.dp, aa))
                            .width(lerpDp(maxWidth - 96.dp - 96.dp, maxWidth - 96.dp, ac).coerceAtLeast(0.dp))
                    ) {
                        Text(ChineseConv.apply(track.title, ui.traditional), color = ink, fontSize = 22.sp,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(2.dp))
                        Text(track.artist, color = ink.copy(alpha = 0.6f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    // 加号（加入歌单）+ 爱心（收藏）
                    Row(
                        Modifier.align(Alignment.TopEnd).offset(y = lerpDp(18.dp, bigSize + 14.dp, aa)),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val inList = ui.playlists.any { it.kind == PlaylistKind.User && track.id in it.trackIds }
                        PlusCheckButton(
                            added = inList, flash = ui.addFlash, onClick = { vm.openAddSheet(track.id) },
                            idle = ink.copy(alpha = 0.7f)
                        )
                        FavoriteButton(
                            track.id in ui.favorites, { vm.toggleFavorite(track.id) },
                            idle = ink.copy(alpha = 0.7f)
                        )
                    }
                }

                // ---------- 歌词区：普通模式 = 景深歌词（凹陷/平面）；专辑模式 = 只显示两行并滚动，点一下缩回封面 ----------
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (albumAnim < 0.98f) {
                        LyricsView(
                            lines = track.lyrics,
                            currentIndex = ui.lyricIndex,
                            textColor = ink,
                            currentSp = 26f,
                            basePadding = 20.dp,
                            showTranslation = true,
                            traditional = ui.traditional,
                            positionMs = ui.positionMs,
                            onSeek = { vm.seekToMs(it) },
                            modifier = Modifier.fillMaxSize().graphicsLayer {
                                alpha = 1f - albumAnim.coerceIn(0f, 1f)
                                rotationY = recess
                                cameraDistance = 12f * density
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                        )
                    }
                    if (albumAnim > 0.02f) {
                        TwoLineLyrics(
                            track = track,
                            index = ui.lyricIndex,
                            traditional = ui.traditional,
                            ink = ink,
                            onTap = { albumMode = false },
                            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = albumAnim.coerceIn(0f, 1f) }
                        )
                    }
                }

                // ---------- 波浪进度条 ----------
                Column(Modifier.fillMaxWidth().minimalFade(chrome, minimal)) {
                WaveSeekBar(
                    progress = ui.progress,
                    waveFrac = 1f,
                    playing = ui.isPlaying,
                    fill = accent,
                    track = ink.copy(alpha = 0.18f),
                    dot = ink.copy(alpha = 0.35f),
                    onSeek = { vm.seekTo(it) },
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(fmt(ui.positionMs), color = ink.copy(alpha = 0.55f), fontSize = 13.sp, maxLines = 1)
                    Text(fmt(ui.durationMs), color = ink.copy(alpha = 0.55f), fontSize = 13.sp, maxLines = 1)
                }
                Spacer(Modifier.height(8.dp))
                }

                // ---------- 控制区（深色形态，浅色不变） ----------
                Row(
                    Modifier.fillMaxWidth().minimalFade(chrome, minimal).padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val modeIcon = when (ui.playMode) {
                        PlayMode.Sequence -> Ic.Repeat
                        PlayMode.Shuffle -> Ic.Shuffle
                        PlayMode.RepeatOne -> Ic.RepeatOne
                    }
                    CircleButton(
                        modeIcon, { vm.cyclePlayMode() }, size = 44.dp, iconSize = 22.dp,
                        bg = Color.Transparent, tint = ink.copy(alpha = 0.9f), haptic = true
                    )
                    CircleButton(Ic.Prev, { vm.prev() }, size = 64.dp, iconSize = 26.dp, bg = ink.copy(alpha = 0.12f), tint = ink)
                    Box(
                        Modifier
                            .size(100.dp, 76.dp)
                            .pressable(0.92f, haptic = true) { vm.togglePlay() }
                            .clip(RoundedCornerShape(38.dp))
                            .background(accent.copy(alpha = 0.92f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (ui.buffering && ui.isPlaying) Spinner(Color.White, Modifier.size(30.dp))
                        else PlayPauseIcon(ui.isPlaying, Color.White, 32.dp)
                    }
                    CircleButton(Ic.Next, { vm.next() }, size = 64.dp, iconSize = 26.dp, bg = ink.copy(alpha = 0.12f), tint = ink)
                    CircleButton(Ic.Queue, { vm.setDrawer(true) }, size = 44.dp, iconSize = 22.dp, bg = Color.Transparent, tint = ink.copy(alpha = 0.9f))
                }
                Spacer(Modifier.height(bottomReserve))
            }

            // ---------- 右上角 ⋯ 菜单：可拖动的底部面板（半屏 ↔ 近全屏，往下拉/甩 = 收起），背景压暗 ----------
            DragSheet(
                open = menuOpen,
                onDismiss = { menuOpen = false },
                maxHeight = maxHeight,
                topGap = statusTop + 8.dp,
                color = mix(Color(0xFF2C2C2E), Color.White, lf),
                ink = ink,
                title = "更多选项",
                onPresentChange = { chrome.sheetUp = it },
            ) {
                SheetRow("深色模式", if (dark) "开" else "关", ink) { menuOpen = false; vm.toggleDark() }
                SheetRow("歌词文字", if (ui.traditional) "繁体" else "简体", ink) { menuOpen = false; vm.toggleTraditional() }
                SheetRow("歌词样式", if (ui.lyricFlat) "平面" else "凹陷", ink) { vm.toggleLyricFlat() }
                SheetRow("播放模式", ui.playMode.label, ink) { vm.cyclePlayMode() }
                SheetRow("极简模式", if (ui.minimalMode) "开" else "关", ink) { menuOpen = false; vm.toggleMinimalMode() }
                SheetRow("横屏模式", "", ink) { menuOpen = false; vm.setLandscape(true) }
            }
        }
    }
}

/** 专辑大图模式下的两行歌词：当前行（大）+ 下一行（淡），换行时整体向上滚动；点一下回到普通模式 */
@Composable
private fun TwoLineLyrics(
    track: Track,
    index: Int,
    traditional: Boolean,
    ink: Color,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onTap() }
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        AnimatedContent(
            targetState = index,
            transitionSpec = {
                (slideInVertically(spring<IntOffset>(dampingRatio = 0.85f, stiffness = 300f)) { it / 2 } +
                    fadeIn(spring(stiffness = 400f))) togetherWith
                    (slideOutVertically(spring<IntOffset>(dampingRatio = 1f, stiffness = 400f)) { -it / 2 } +
                        fadeOut(spring(stiffness = 500f)))
            },
            label = "twoLines"
        ) { i ->
            val cur = track.lyrics.getOrNull(i)?.text
            val next = track.lyrics.getOrNull(i + 1)?.text
            Column {
                Text(
                    ChineseConv.apply(cur ?: " ", traditional), color = ink, fontSize = 22.sp,
                    fontWeight = FontWeight.Bold, lineHeight = 28.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    ChineseConv.apply(next ?: " ", traditional), color = ink.copy(alpha = 0.45f), fontSize = 17.sp,
                    fontWeight = FontWeight.Medium, lineHeight = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** 面板里的一行：左边是功能名，右边是当前状态 */
@Composable
private fun SheetRow(title: String, value: String, ink: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(56.dp)
            .pressable(0.97f, haptic = true) { onClick() }
            .clip(RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f))
        if (value.isNotEmpty()) Text(value, color = ink.copy(alpha = 0.55f), fontSize = 15.sp, maxLines = 1)
    }
}
