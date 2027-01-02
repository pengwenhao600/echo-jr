package com.echo.music

import android.app.Activity
import android.graphics.Color as AColor
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import com.echo.music.holiday.SnowPile
import com.echo.music.holiday.BarShape
import androidx.compose.runtime.CompositionLocalProvider
import com.echo.music.holiday.LocalSnow
import com.echo.music.holiday.snowBackground
import com.echo.music.holiday.rememberSnow
import com.echo.music.holiday.sweepSnow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.EchoTheme
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.Palette
import com.echo.music.ui.Springs
import com.echo.music.ui.minimalFade
import com.echo.music.ui.rememberMinimalChrome
import com.echo.music.ui.trackMinimalTouch
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import dev.chrisbanes.haze.rememberHazeState
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onResume() {
        super.onResume()
        vm.checkHoliday()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent {
            val darkFlow = remember { vm.ui.map { it.darkTheme }.distinctUntilChanged() }
            val dark by darkFlow.collectAsState(initial = true)
            EchoTheme(dark) { EchoApp(vm) }
        }
    }
}

@Composable
fun EchoApp(vm: AppViewModel) {
    val ui by vm.ui.collectAsState()
    val e = LocalEcho.current
    val hazeState = rememberHazeState()      // 页面内容（遮罩采样）
    val barBackdrop = rememberLayerBackdrop() // 液态玻璃底栏采样的页面内容
    val dialogHaze = rememberHazeState()     // 弹窗之下的"一切"（抽屉/小卡/底栏…）

    // 只在弹窗显示期间才把整屏录成采样层，避免平时白白多一层渲染
    var dialogLive by remember { mutableStateOf(false) }
    LaunchedEffect(ui.importDialogOpen) {
        if (ui.importDialogOpen) dialogLive = true else { delay(500); dialogLive = false }
    }

    // 横屏播放页：状态里 landscape = true 且正在播放页且有歌，才真正转屏并隐藏底栏
    val landscapeOn = ui.landscape && ui.currentScreen == Screen.Player && ui.currentTrack != null
    val activity = LocalView.current.context.let { c ->
        var x = c
        while (x is android.content.ContextWrapper && x !is Activity) x = x.baseContext
        x as? Activity
    }
    LaunchedEffect(landscapeOn) {
        activity?.requestedOrientation =
            if (landscapeOn) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    // 不在播放页/没有歌时，别留着横屏状态
    LaunchedEffect(ui.landscape, landscapeOn) {
        if (ui.landscape && !landscapeOn) vm.setLandscape(false)
    }

    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val listBottomPad = navBottom + 12.dp + BottomBarHeight + 10.dp + MiniCardHeight + 24.dp
    val playerReserve = navBottom + 12.dp + BottomBarHeight + 8.dp

    val cardFrac = remember { Animatable(0f) }
    LaunchedEffect(ui.cardExpanded) {
        cardFrac.animateTo(if (ui.cardExpanded) 1f else 0f, Springs.cardExpand())
    }
    // 歌单 / 专辑详情页：系统返回键 / 左边缘右滑返回 = 退回上一页（先于「收起小卡」注册，小卡展开时优先收小卡）
    BackHandler(enabled = ui.detail != null) { vm.closeDetail() }
    BackHandler(enabled = ui.cardExpanded) { vm.collapseCard() }
    // 详情页平推：0 = 没有，1 = 完全盖住。下面的页面同时往左让一点（像 iOS 的页面推入）
    val detailFrac by animateFloatAsState(
        if (ui.detail != null) 1f else 0f,
        spring(dampingRatio = 0.9f, stiffness = 380f), label = "detailPush"
    )
    // 每个页面的界面状态（搜索词、列表滑到哪里）切走再切回来都保留
    val screenStates = rememberSaveableStateHolder()
    // 节日效果：开着应用时每 5 分钟看一次开关和日期（回到应用时 onResume 也会看）
    LaunchedEffect(Unit) { while (true) { delay(5 * 60_000L); vm.checkHoliday() } }
    var barBounds by remember { mutableStateOf<Rect?>(null) }
    val snow = rememberSnow(ui.holiday, if (landscapeOn) null else barBounds)
    val overlayOpen = ui.drawerOpen || ui.settingsOpen || ui.localImportOpen || ui.addSheetTrackId != null || ui.newPlaylistOpen
    var lastDetail by remember { mutableStateOf<DetailPage?>(null) }
    LaunchedEffect(ui.detail) { if (ui.detail != null) lastDetail = ui.detail }
    val shownDetail = ui.detail ?: lastDetail

    // 极简模式：在播放页（竖屏）、开着极简模式、没有别的浮层盖着 → 才计时；手一抬起数 6 秒，歌词以外的东西（包括底栏胶囊）慢慢淡掉
    val minimalOnPlayer = ui.minimalMode && ui.currentScreen == Screen.Player && ui.currentTrack != null && !landscapeOn
    val minimalChrome = rememberMinimalChrome(minimalOnPlayer && !overlayOpen)

    // 播放页的「更多选项」半屏面板开着 = minimalChrome.hold（PlayerScreen 设置）：底栏胶囊淡出，面板才能一直盖到屏幕底部
    val sheetShown = (minimalChrome.hold || minimalChrome.sheetUp) && ui.currentScreen == Screen.Player
    val sheetAlpha by androidx.compose.animation.core.animateFloatAsState(if (sheetShown) 0f else 1f, androidx.compose.animation.core.tween(if (sheetShown) 120 else 220), label = "sheetBar")

    val lightBars = !e.dark
    val view = LocalView.current
    SideEffect {
        val w = (view.context as Activity).window
        WindowCompat.getInsetsController(w, view).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
    }

    val barShape = remember { BarShape() }
    CompositionLocalProvider(LocalSnow provides snow) {
    Box(Modifier.fillMaxSize().background(e.bg).trackMinimalTouch(minimalChrome)) {
        Box(Modifier.fillMaxSize().then(if (dialogLive) Modifier.hazeSource(dialogHaze) else Modifier)) {
            BoxWithConstraints(Modifier.fillMaxSize().sweepSnow(if (overlayOpen) null else snow)) {
                // 背景色必须录进采样层（background 放在 layerBackdrop 之后）：采样层是透明的话，模糊出来的玻璃也是半透明的，
                // 下面清晰的原文字会直接透出来（看起来就是"没模糊 + 重影"）；采样层不透明，玻璃才能真正盖住并模糊后面的内容
                Box(Modifier.fillMaxSize().hazeSource(hazeState).layerBackdrop(barBackdrop).background(e.bg).snowBackground(root = true)) {
                  Box(Modifier.fillMaxSize().graphicsLayer { translationX = -size.width * 0.22f * detailFrac }) {
                    AnimatedContent(
                        targetState = ui.currentScreen,
                        transitionSpec = {
                            (fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                                scaleIn(spring(stiffness = Spring.StiffnessMediumLow), initialScale = 0.96f)) togetherWith
                                fadeOut(spring(stiffness = Spring.StiffnessMedium))
                        },
                        label = "screen"
                    ) { screen ->
                        screenStates.SaveableStateProvider(screen.name) {
                          when (screen) {
                            Screen.Home -> HomeScreen(ui, vm, listBottomPad, ui.holiday?.greeting)
                            Screen.Search -> SearchScreen(ui, vm, listBottomPad)
                            Screen.Library -> LibraryScreen(ui, vm, listBottomPad)
                            Screen.Player ->
                                if (ui.currentTrack != null) {
                                    if (landscapeOn) LandscapePlayerScreen(ui, vm)
                                    else PlayerScreen(ui, vm, playerReserve, minimalChrome)
                                } else Box(Modifier.fillMaxSize())
                          }
                        }
                    }
                  }

                    // 歌单 / 专辑详情页：从右边平推进来，盖住当前页面（小播放卡和底栏仍在它上面）
                    val sd = shownDetail
                    if (sd != null && detailFrac > 0.001f) {
                        Box(
                            Modifier.fillMaxSize()
                                .graphicsLayer { translationX = size.width * (1f - detailFrac) }
                                .background(e.bg).snowBackground()
                        ) {
                            DetailScreen(ui, vm, sd, listBottomPad)
                            // 左边缘一道淡淡的阴影，像一页纸压在下面的页面上
                            Box(
                                Modifier.fillMaxHeight().width(16.dp).offset(x = (-16).dp)
                                    .background(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.18f))))
                            )
                        }
                    }
                }

                CardScrim(cardFrac, hazeState) { vm.collapseCard() }

                val track = ui.currentTrack
                if (track != null) {
                    AnimatedVisibility(
                        visible = ui.currentScreen != Screen.Player,
                        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp + BottomBarHeight + 10.dp),
                        enter = fadeIn(spring(stiffness = 500f)) +
                            slideInVertically(spring<IntOffset>(dampingRatio = 0.8f, stiffness = 400f)) { it / 2 },
                        exit = fadeOut(spring(stiffness = 500f)) +
                            slideOutVertically(spring<IntOffset>(dampingRatio = 1f, stiffness = 500f)) { it / 2 }
                    ) {
                        MiniPlayerCard(
                            ui = ui, track = track, frac = cardFrac, vm = vm,
                            maxExpandedHeight = maxHeight - statusTop - navBottom - (12.dp + BottomBarHeight + 10.dp) - 16.dp,
                        )
                    }
                }

                if (!landscapeOn) {
                    LiquidBottomBar(
                        selected = ui.currentScreen,
                        backdrop = barBackdrop,
                        onSelect = { vm.navigate(it) },
                        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp)
                            .graphicsLayer { alpha = sheetAlpha }
                            .then(if (sheetShown) Modifier.pointerInput(Unit) {
                                // 播放页的「更多选项」面板开着时，底栏先淡出并且不接收点击
                                awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
                            } else Modifier)
                            .minimalFade(minimalChrome, minimalOnPlayer),
                        onBounds = { barBounds = it },
                        shape = barShape,
                    )
                }
                if (snow != null && !landscapeOn) {
                    // 胶囊上的积雪跟着胶囊一起淡出（极简模式）
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = sheetAlpha * (if (minimalOnPlayer) minimalChrome.alpha.value else 1f) }) {
                        SnowPile(snow, barShape)
                    }
                }

                SideDrawer(ui, vm)
                SettingsSheet(ui, vm)
                LocalImportSheet(ui, vm)
                AddToPlaylistSheet(ui, vm)
                NewPlaylistDialog(ui, vm)
                CoverMenuHost(ui, vm)
            }
        }

        ui.playError?.let { PlayErrorDialog(it) { vm.closePlayError() } }

        ImportLinkDialog(
            open = ui.importDialogOpen,
            busy = ui.importBusy,
            hazeState = dialogHaze,
            onDismiss = { vm.setImportDialog(false) },
            onConfirm = { vm.addSource(it) }
        )

        // 提示条放在最顶层，设置页/本地导入页打开时也看得到
        ToastPill(ui.toast, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 8.dp))
    }
    }
}

@Composable
private fun CardScrim(frac: Animatable<Float, AnimationVector1D>, hazeState: HazeState, onClick: () -> Unit) {
    val f = frac.value
    if (f > 0.01f) {
        Box(
            Modifier.fillMaxSize()
                .hazeEffect(state = hazeState) {
                    blurRadius = (22f * f.coerceIn(0f, 1f)).dp
                    noiseFactor = 0.02f
                    tints = listOf(HazeTint(Color.Black.copy(alpha = (f * 0.5f).coerceIn(0f, 0.5f))))
                }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() }
        )
    }
}

@Composable
private fun ToastPill(toast: ToastMsg?, modifier: Modifier) {
    var last by remember { mutableStateOf<ToastMsg?>(null) }
    LaunchedEffect(toast) { if (toast != null) last = toast }
    val shown = toast ?: last
    AnimatedVisibility(
        visible = toast != null,
        modifier = modifier,
        enter = slideInVertically(spring<IntOffset>(dampingRatio = 0.6f, stiffness = 400f)) { -it * 2 } + fadeIn(spring(stiffness = 600f)),
        exit = slideOutVertically(spring<IntOffset>(dampingRatio = 1f, stiffness = 500f)) { -it * 2 } + fadeOut(spring(stiffness = 600f))
    ) {
        if (shown != null) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF2C2C2E))
                    .padding(start = 14.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (shown.ok) AnimatedCheckmark(shown.seq, Color(0xFF34D399), Modifier.size(20.dp))
                else EIcon(Ic.Close, Palette.heart, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text(shown.text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
