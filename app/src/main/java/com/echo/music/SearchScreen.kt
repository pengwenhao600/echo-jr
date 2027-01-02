package com.echo.music

import com.echo.music.holiday.snowBackground
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.ui.CircleButton
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.Spinner
import com.echo.music.ui.Palette
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.delay
import com.echo.music.ui.pressable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import com.echo.music.ui.Springs
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(ui: AppUiState, vm: AppViewModel, bottomPad: Dp) {
    val e = LocalEcho.current
    var query by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current

    // 搜索历史的选择状态：长按某条进入，可以单选/多选后删除
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    fun exitSelect() { selecting = false; picked = emptySet() }
    BackHandler(enabled = selecting) { exitSelect() }
    LaunchedEffect(query) { if (query.isNotBlank()) exitSelect() }
    // 列表位置跟着页面一起保存；只有换了搜索词才回到顶部
    val listState = rememberLazyListState()
    var listQuery by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(query) { if (query != listQuery) { listQuery = query; listState.scrollToItem(0) } }
    LaunchedEffect(ui.searchHistory) {
        picked = picked.filter { it in ui.searchHistory }.toSet()
        if (ui.searchHistory.isEmpty()) selecting = false
    }

    // 有没有可用的搜索来源：能用的音乐平台（音源脚本 = 网易云 + QQ音乐；网易云 / QQ音乐 链接 = 对应平台）或带搜索接口的链接
    val canSearch = remember(ui.scripts, ui.sources) {
        ui.activePlats.isNotEmpty() ||
            ui.sources.any { it.enabled && (it.kind == SourceKind.Api || it.kind == SourceKind.Page) && it.searchTemplate != null }
    }

    // 输入停顿 0.5 秒后，在线搜索：能用的平台（网易云 / QQ音乐 混合）+ 已打开的链接来源。
    // instant = 点了「搜索历史」里的词 / 按了键盘上的搜索键：不用等 0.5 秒，马上搜
    var instant by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(query, tick, ui.sources, ui.scripts) {
        if (query.isBlank()) { vm.searchOnline(""); return@LaunchedEffect }
        if (vm.hasResultsFor(query)) { instant = false; return@LaunchedEffect }      // 切页回来：结果还在，不重新搜
        vm.clearOnlineResults()      // 搜索词一变，上一次的在线结果立刻消失
        if (!instant) delay(500)
        instant = false
        vm.searchOnline(query)
    }
    // 搜索历史和搜索结果是两套东西：点历史 = 把这个词填进搜索框并马上搜；历史只在搜索框为空时显示，不会和结果混在一起
    fun searchNow(text: String) {
        instant = true
        tick++
        query = text
        focusManager.clearFocus()
    }

    val local = remember(query, ui.pool, ui.sources) {
        if (query.isBlank()) emptyList()
        else ui.library.filter { it.title.contains(query, true) || it.artist.contains(query, true) }
    }
    val online = remember(ui.onlineResults, ui.onlineQuery, query) {
        if (ui.onlineQuery != query.trim()) emptyList()      // 不是当前搜索词的结果 = 旧结果，不显示
        else ui.onlineResults
    }
    // 在线结果里已经有的歌就留在在线结果的位置上：点播放后它进了曲库，也不会跳到最前面
    val results = remember(local, online) {
        val ids = online.map { it.id }.toHashSet()
        local.filter { it.id !in ids } + online
    }
    val curId = ui.currentTrack?.id

    // 离开搜索页时，把当前的搜索词记进历史（只记搜得到结果的词，不会留下打到一半的词）；回来时历史还在（存在 ViewModel + 磁盘里）
    val latestQuery by rememberUpdatedState(query)
    val latestHasHits by rememberUpdatedState(results.isNotEmpty())
    DisposableEffect(Unit) { onDispose { if (latestHasHits) vm.recordSearch(latestQuery) } }

    // ---------- 液态玻璃搜索框（Kyant0/AndroidLiquidGlass，和底栏同一个库） ----------
    // 结果列表录进采样层（带不透明底色），搜索框/标题/开关浮在列表上方：列表往上滑时会从玻璃下面穿过去，透镜折射 + 模糊都是真的
    val glassBackdrop = rememberLayerBackdrop()
    var headerPx by rememberSaveable { mutableIntStateOf(0) }
    val headerDp = with(LocalDensity.current) { headerPx.toDp() }
    var focused by remember { mutableStateOf(false) }
    val focusP by animateFloatAsState(if (focused) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 500f), label = "searchFocus")
    val glassColor by animateColorAsState(
        if (e.dark) Color.White.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.58f), Springs.smooth(), label = "searchGlass"
    )
    val rimColor by animateColorAsState(
        if (e.dark) Color.Transparent else Color.Black.copy(alpha = 0.07f), Springs.smooth(), label = "searchRim"
    )

    Box(Modifier.fillMaxSize()) {
        // 1) 结果列表（被玻璃采样）
        Box(Modifier.fillMaxSize().layerBackdrop(glassBackdrop).background(e.bg).snowBackground()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = headerDp + 4.dp, bottom = bottomPad),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (query.isBlank()) {
                    if (ui.searchHistory.isNotEmpty()) {
                        item(key = "hTitle") {
                            HistoryHeader(
                                selecting = selecting, picked = picked.size, total = ui.searchHistory.size,
                                onSelectAll = { picked = if (picked.size == ui.searchHistory.size) emptySet() else ui.searchHistory.toSet() },
                                onDelete = { vm.removeSearchHistory(picked); exitSelect() },
                                onCancel = { exitSelect() }
                            )
                        }
                        items(ui.searchHistory, key = { "h:$it" }) { h ->
                            HistoryRow(
                                text = h, selecting = selecting, checked = h in picked, modifier = Modifier.animateItem(),
                                onClick = {
                                    if (selecting) picked = if (h in picked) picked - h else picked + h
                                    else searchNow(h)
                                },
                                onLongClick = {
                                    if (!selecting) { selecting = true; picked = setOf(h) }
                                    else picked = if (h in picked) picked - h else picked + h
                                }
                            )
                        }
                    } else if (!canSearch) {
                        item(key = "hint") {
                            Text(
                                "导入音源脚本或添加链接后即可搜索", color = e.sub, fontSize = 15.sp,
                                modifier = Modifier.fillMaxWidth().padding(top = 48.dp), textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    itemsIndexed(results, key = { _, t -> t.id }) { _, t ->
                        TrackRow(
                            track = t, isCurrent = t.id == curId, isPlaying = ui.isPlaying,
                            favorite = t.id in ui.favorites,
                            onPlay = { vm.play(results, t); vm.onSearchPlay(t, query) }, onFavorite = { vm.toggleFavorite(t.id) },
                            modifier = Modifier.animateItem(),
                            // 链接来源显示来源名字，平台搜索显示平台名
                            badge = ui.sources.firstOrNull { it.id == t.sourceId }?.name?.takeIf { t.plat == null }
                                ?: LxPlat.labels[t.plat]
                        )
                    }
                    if (results.isEmpty() && !ui.onlineBusy && !canSearch) {
                        item(key = "hint2") {
                            Text(
                                "导入音源脚本或添加链接后即可搜索", color = e.sub, fontSize = 15.sp,
                                modifier = Modifier.fillMaxWidth().padding(top = 32.dp), textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }

        // 2) 浮在上面的头部：标题 + 玻璃搜索框（背景渐变盖住滑到下面的列表，只让玻璃"透"出来）
        Column(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(0f to e.bg, 0.8f to e.bg.copy(alpha = 0.94f), 1f to Color.Transparent))
                .onSizeChanged { headerPx = it.height }
                .statusBarsPadding()
        ) {
            Text(
                "搜索", color = e.text, fontSize = 34.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp), maxLines = 1
            )
            Row(
                Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(52.dp)
                    .drawBackdrop(
                        backdrop = glassBackdrop,
                        shape = { CircleShape },
                        effects = {
                            vibrancy()
                            blur(6f.dp.toPx())
                            lens(14f.dp.toPx(), 14f.dp.toPx())
                        },
                        layerBlock = {
                            // 点进去时玻璃轻轻"鼓"一下
                            val s = 1f + 0.02f * focusP
                            scaleX = s
                            scaleY = s
                        },
                        onDrawSurface = {
                            drawRect(glassColor)
                            if (rimColor.alpha > 0.001f) {
                                drawRoundRect(rimColor, cornerRadius = CornerRadius(size.height / 2f), style = Stroke(2.dp.toPx()))
                            }
                        }
                    )
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EIcon(Ic.Search, e.sub, size = 20.dp)
                Spacer(Modifier.width(10.dp))
                BasicTextField(
                    value = query, onValueChange = { query = it.replace("\n", "") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { vm.recordSearch(query); searchNow(query) }),
                    textStyle = TextStyle(color = e.text, fontSize = 16.sp),
                    cursorBrush = SolidColor(e.accent),
                    modifier = Modifier.weight(1f).onFocusChanged { focused = it.isFocused },
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) Text("搜索", color = e.sub, fontSize = 16.sp, maxLines = 1)
                            inner()
                        }
                    }
                )
                if (ui.onlineBusy) {
                    Spinner(e.sub, Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                }
                if (query.isNotEmpty()) {
                    CircleButton(Ic.Close, { query = "" }, size = 44.dp, iconSize = 16.dp, bg = Color.Transparent, tint = e.sub)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/** 「搜索历史」标题行；长按进入选择后变成：全选 · 删除 · 取消 */
@Composable
private fun HistoryHeader(
    selecting: Boolean, picked: Int, total: Int,
    onSelectAll: () -> Unit, onDelete: () -> Unit, onCancel: () -> Unit,
) {
    val e = LocalEcho.current
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (selecting) "已选 $picked" else "搜索历史", color = e.text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, modifier = Modifier.weight(1f)
        )
        if (selecting) {
            HeaderAction(if (picked == total) "取消全选" else "全选", e.sub, onSelectAll)
            HeaderAction("删除", if (picked > 0) Palette.heart else e.sub.copy(alpha = 0.4f), { if (picked > 0) onDelete() })
            HeaderAction("完成", e.text, onCancel)
        }
    }
}

@Composable
private fun HeaderAction(label: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier.height(34.dp).pressable(0.92f) { onClick() }.clip(RoundedCornerShape(17.dp)).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

/** 一条搜索历史：只有文字；点 = 用它搜索，长按 = 进入选择（再点别的可多选） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(
    text: String, selecting: Boolean, checked: Boolean, modifier: Modifier,
    onClick: () -> Unit, onLongClick: () -> Unit,
) {
    val e = LocalEcho.current
    val src = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth().height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(interactionSource = src, indication = null, onLongClick = onLongClick, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selecting) {
            CheckDot(checked)
            Spacer(Modifier.width(14.dp))
        }
        Text(text, color = e.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}
