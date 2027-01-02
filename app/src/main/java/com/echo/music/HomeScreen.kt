package com.echo.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.ui.CircleButton
import com.echo.music.ui.CoverArt
import com.echo.music.ui.EIcon
import com.echo.music.ui.EqBars
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.Spinner
import com.echo.music.ui.darken
import com.echo.music.ui.lighten
import com.echo.music.ui.pressable
import com.echo.music.ui.pressableLong
import java.util.Calendar
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    val e = LocalEcho.current
    Text(
        text, color = e.text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
        modifier = modifier.padding(horizontal = 20.dp, vertical = 8.dp), maxLines = 1
    )
}

/** 内容层：不透明深色圆角行（不使用玻璃）。同心圆角：行 20dp − 内边距 8dp = 封面 12dp */
@Composable
fun TrackRow(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean,
    favorite: Boolean,
    onPlay: () -> Unit,
    onFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    onRemove: (() -> Unit)? = null,       // 不为空 = 行尾多一个 ✕（搜索页"最近播放"里用来单条移除）
    onLongPress: (() -> Unit)? = null,    // 不为空 = 长按进入多选
    badge: String? = null,                // 不为空 = 卡片右下角显示这首歌是哪个音源搜到的
) {
    val e = LocalEcho.current
    val hl = if (e.dark) track.seed.lighten(0.45f) else track.seed.darken(0.2f)
    Box(
        modifier
            .fillMaxWidth()
            .then(
                if (onLongPress != null) Modifier.pressableLong(0.95f, onLongPress, onPlay)
                else Modifier.pressable(0.95f) { onPlay() }
            )
            .clip(RoundedCornerShape(20.dp))
            .background(e.surface)
    ) {
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        CoverArt(track, Modifier.size(52.dp), RoundedCornerShape(12.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.title, color = if (isCurrent) hl else e.text,
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                track.artist, color = e.sub, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (isCurrent) {
            EqBars(isPlaying, hl, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        FavoriteButton(favorite, onFavorite)
        if (onRemove != null) {
            CircleButton(Ic.Close, onRemove, size = 40.dp, iconSize = 16.dp, bg = Color.Transparent, tint = e.sub)
        }
    }
    if (badge != null) {
        Text(
            badge, color = e.sub, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 10.dp, bottom = 3.dp)
                .widthIn(max = 110.dp)
                .clip(RoundedCornerShape(50))
                .background(e.text.copy(alpha = 0.08f))
                .padding(horizontal = 6.dp)
        )
    }
    }
}

@Composable
fun HomeScreen(ui: AppUiState, vm: AppViewModel, bottomPad: Dp, holidayGreeting: String? = null) {
    val e = LocalEcho.current
    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "早上好"
            in 12..17 -> "下午好"
            in 18..22 -> "晚上好"
            else -> "夜深了"
        }
    }
    val dateLine = remember { SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(Date()) }
    val library = remember(ui.pool, ui.sources) { ui.library }
    val tracks = remember(library) { library.filter { !it.local } }
    val local = remember(library) { library.filter { it.local } }
    // 歌单：只有从链接里导入的歌单（没有任何自动推荐内容）
    val lists = remember(ui.pool, ui.sources, ui.playlists) {
        ui.playlists.filter { it.kind == PlaylistKind.Imported }
            .map { it to ui.playlistTracks(it) }
            .filter { it.second.isNotEmpty() }
    }
    val mine = remember(ui.pool, ui.sources, ui.playlists) {
        ui.playlists.filter { it.kind == PlaylistKind.User }.map { it to ui.playlistTracks(it) }
    }
    val curId = ui.currentTrack?.id
    // 每日推荐（网易云 / QQ音乐 混合）：有能用的平台才会有
    val dl = ui.dailyLists
    val showDaily = dl.isNotEmpty() || ui.dailyBusy
    val heroes = remember(dl) { dl.take(5) }
    // 拼贴区：排在大卡片后面的歌单；不够 3 个就从前面补
    val bento = remember(dl) { if (dl.size >= 4) (if (dl.size >= 8) dl.drop(5) else dl.drop(1)).take(3) else emptyList() }
    // 「单曲推荐」：各歌单里挑几首，轮流排
    val singles = remember(dl) {
        PlatLinks.interleave((if (dl.size > 1) dl.drop(1) else dl).map { it.tracks.take(5) }).distinctBy { it.id }.take(15)
    }

    // 顶部快捷格子：本地音乐、自己的歌单、导入的歌单，最多 6 个（「我喜欢的」只在音乐库里，主页不放）
    val tiles = ArrayList<Tile>()
    if (local.isNotEmpty()) tiles += Tile("local", "本地音乐", local.first(), Ic.Note, ui.coverRevs["local"]) {
        vm.navigate(Screen.Library); vm.setLibraryPage(LibraryPage.Local)
    }
    (mine + lists).forEach { (pl, tr) ->
        tiles += Tile(pl.id, pl.name, tr.firstOrNull(), Ic.Note, ui.coverRevs[pl.id]) { vm.openPlaylist(pl.id) }
    }
    val quick = tiles.take(6)

    // 无限往下滑：有每日推荐时，滑到离底部还剩几项就再取一页歌单 / 专辑，一直取到没有为止
    val listState = rememberLazyListState()
    val canFeed = dl.isNotEmpty()
    LaunchedEffect(canFeed, ui.feed.size, ui.feedBusy, ui.feedEnd) {
        if (!canFeed || ui.feedBusy || ui.feedEnd) return@LaunchedEffect
        snapshotFlow { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) to listState.layoutInfo.totalItemsCount }
            .first { (last, total) -> total == 0 || last >= total - 4 }
        vm.loadMoreFeed()
    }
    val open: (DailyList) -> Unit = { vm.openDetail(it) }
    val openAndPlay: (DailyList) -> Unit = { vm.openDetail(it, autoPlay = true) }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(bottom = bottomPad),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "header") {
            Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp)) {
                CircleButton(Ic.Menu, { vm.setDrawer(true) }, haptic = true)
                Spacer(Modifier.height(16.dp))
                Text(holidayGreeting ?: dateLine, color = e.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                // 设置里填了昵称：昵称显示在问候语前面（"小明，早上好"）；没填就只显示问候语
                val name = ui.userName.trim()
                Text(
                    if (name.isEmpty()) greeting else "$name，$greeting",
                    color = e.text, fontSize = 34.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (quick.isNotEmpty()) item(key = "quick") { QuickGrid(quick) }

        if (tiles.isEmpty() && tracks.isEmpty() && !showDaily) {
            // 没有任何内容：空状态里直接给入口
            item(key = "empty") {
                Column(
                    Modifier.fillMaxWidth().padding(top = 56.dp, start = 32.dp, end = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(Modifier.size(88.dp).clip(CircleShape).background(e.surface), contentAlignment = Alignment.Center) {
                        EIcon(Ic.Note, e.sub, size = 40.dp)
                    }
                    Spacer(Modifier.height(24.dp))
                    if (ui.activePlats.isNotEmpty()) {
                        Text("在搜索页搜歌，点击即可播放", color = e.sub, fontSize = 15.sp, maxLines = 1)
                        Spacer(Modifier.height(16.dp))
                        EmptyAction("去搜索", filled = true) { vm.navigate(Screen.Search) }
                    } else {
                        EmptyAction("添加音乐链接", filled = true) { vm.setImportDialog(true) }
                        Spacer(Modifier.height(10.dp))
                        EmptyAction("导入本地音乐", filled = false) { vm.openLocalImport() }
                    }
                }
            }
        }

        if (showDaily) {
            item(key = "dailyTitle") {
                Row(Modifier.fillMaxWidth().padding(end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("今日主题", Modifier.weight(1f))
                    if (ui.dailyBusy) Spinner(e.sub, Modifier.size(18.dp))
                    else TextAction("换一批") { vm.refreshDaily(force = true) }
                }
            }
            if (dl.isEmpty()) {
                item(key = "dailyWait") {
                    Text("正在获取推荐…", color = e.sub, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp), maxLines = 1)
                }
            } else {
                // 1) 左右滑的大卡片
                item(key = "heroPager") { HeroPager(heroes, curId, ui.isPlaying, open, openAndPlay) }
                // 2) 单曲榜：三首一列，横着滑
                if (singles.isNotEmpty()) {
                    item(key = "singleTitle") { SectionTitle("单曲推荐") }
                    item(key = "singles") { RankColumns(singles, curId, ui.isPlaying) { vm.play(singles, it) } }
                }
                // 3) 一大两小的拼贴
                if (bento.size == 3) {
                    item(key = "bentoTitle") { SectionTitle("精选歌单") }
                    item(key = "bento") { Bento(bento, mirrored = false, open) }
                }
                // 4) 往下一直滑：拼贴 → 唱片架 → 横幅 → 两列方块，10 个一轮
                ui.feed.distinctBy { it.id }.chunked(10).forEachIndexed { b, group ->
                    if (b == 0) item(key = "feedTitle") { SectionTitle("发现歌单") }
                    val top = group.take(3)
                    val vinyls = group.drop(3).take(4)
                    val banner = group.getOrNull(7)
                    val pair = group.drop(8)
                    item(key = "f-$b-bento") {
                        if (top.size == 3) Bento(top, mirrored = b % 2 == 0, open) else SquarePair(top.take(2), open)
                    }
                    if (vinyls.isNotEmpty()) item(key = "f-$b-vinyl") { VinylShelf(vinyls, open) }
                    if (banner != null) item(key = "f-$b-banner") {
                        DailyHero(banner, curId, ui.isPlaying, onOpen = { open(banner) }, onPlayNow = { openAndPlay(banner) })
                    }
                    if (pair.isNotEmpty()) item(key = "f-$b-pair") { SquarePair(pair, open) }
                }
                if (ui.feedBusy) item(key = "feedBusy") {
                    Text("正在加载更多…", color = e.sub, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), textAlign = TextAlign.Center)
                } else if (ui.feedEnd && ui.feed.isNotEmpty()) item(key = "feedEnd") {
                    Text("已经到底了", color = e.sub, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), textAlign = TextAlign.Center)
                }
            }
        }

        if (lists.isNotEmpty()) {
            item(key = "plTitle") { SectionTitle("歌单") }
            item(key = "pl") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(lists, key = { it.first.id }) { (pl, tr) ->
                        Column(Modifier.width(148.dp).pressable(0.95f) { vm.openPlaylist(pl.id) }) {
                            val custom = rememberCustomCover(pl.id, ui.coverRevs[pl.id])
                            if (custom != null) Box(Modifier.size(148.dp).clip(RoundedCornerShape(28.dp))) { CustomCoverImage(custom) }
                            else CoverArt(tr.first(), Modifier.size(148.dp), RoundedCornerShape(28.dp))
                            Spacer(Modifier.height(8.dp))
                            Text(pl.name, color = e.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${tr.size} 首", color = e.sub, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
            }
        }

        // 没有每日推荐时（没导入脚本 / 链接）：自己的歌也用同样的版式
        if (!showDaily) {
            val pool = if (tracks.isNotEmpty()) tracks else local
            if (pool.isNotEmpty()) {
                item(key = "t1") { SectionTitle("为你推荐") }
                item(key = "featured") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(pool.take(20), key = { it.id }) { t -> CoverCard(t, curId, ui.isPlaying) { vm.play(pool, t) } }
                    }
                }
                item(key = "t2") { SectionTitle("全部歌曲") }
                itemsIndexed(pool, key = { _, t -> "row-" + t.id }) { _, t ->
                    TrackRow(
                        track = t,
                        isCurrent = t.id == curId,
                        isPlaying = ui.isPlaying,
                        favorite = t.id in ui.favorites,
                        onPlay = { vm.play(pool, t) },
                        onFavorite = { vm.toggleFavorite(t.id) },
                        modifier = Modifier.animateItem().padding(horizontal = 20.dp)
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 主页的几种版式

private class Tile(val key: String, val title: String, val track: Track?, val icon: Ic, val coverRev: Int?, val onClick: () -> Unit)

/** 两列小格子：左边方封面，右边名字 */
@Composable
private fun QuickGrid(tiles: List<Tile>) {
    val e = LocalEcho.current
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { t ->
                    Row(
                        Modifier.weight(1f).height(58.dp).pressable(0.95f) { t.onClick() }
                            .clip(RoundedCornerShape(14.dp)).background(e.surface),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val custom = rememberCustomCover(t.key, t.coverRev)
                        Box(Modifier.size(58.dp).background(e.accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                            when {
                                custom != null -> CustomCoverImage(custom)
                                t.track != null -> CoverArt(t.track, Modifier.fillMaxSize(), RoundedCornerShape(0.dp))
                                else -> EIcon(t.icon, e.accent, size = 24.dp)
                            }
                        }
                        Text(
                            t.title, color = e.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 17.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** 图片底部的深色渐变 + 文字，保证白字看得清 */
private val Scrim = Brush.verticalGradient(0f to Color.Transparent, 0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.78f))

/** 左右滑的正方形大卡片：两边露出一点下一张，离中间越远越小 */
@Composable
private fun HeroPager(
    heroes: List<DailyList>, curId: String?, playing: Boolean,
    onOpen: (DailyList) -> Unit, onPlayNow: (DailyList) -> Unit,
) {
    val e = LocalEcho.current
    val pager = rememberPagerState(pageCount = { heroes.size })
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(state = pager, contentPadding = PaddingValues(horizontal = 36.dp), pageSpacing = 12.dp) { page ->
            val list = heroes.getOrNull(page) ?: return@HorizontalPager
            val active = curId != null && list.tracks.any { it.id == curId }
            Box(
                Modifier.fillMaxWidth().aspectRatio(1f)
                    .graphicsLayer {
                        val d = abs(pager.currentPage - page + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                        scaleX = 1f - 0.08f * d
                        scaleY = 1f - 0.08f * d
                        alpha = 1f - 0.3f * d
                    }
                    .pressable(0.97f) { onOpen(list) }
                    .clip(RoundedCornerShape(32.dp))
            ) {
                CoverArt(list.coverTrack, Modifier.fillMaxSize(), RoundedCornerShape(0.dp))
                Box(Modifier.fillMaxSize().background(Scrim))
                Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(list.name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(list.meta, color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(12.dp))
                    Box(
                        Modifier.size(52.dp).pressable(0.9f, haptic = true) { onPlayNow(list) }.clip(CircleShape).background(Color.White),
                        contentAlignment = Alignment.Center
                    ) { if (active) EqBars(playing, Color.Black, Modifier.size(18.dp)) else EIcon(Ic.Play, Color.Black, size = 22.dp) }
                }
            }
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(heroes.size) { i ->
                val on = i == pager.currentPage
                Box(Modifier.height(6.dp).width(if (on) 18.dp else 6.dp).clip(CircleShape).background(if (on) e.accent else e.text.copy(alpha = 0.18f)))
            }
        }
    }
}

/** 单曲榜：三首一列，带名次，整列吸附 */
@Composable
private fun RankColumns(songs: List<Track>, curId: String?, playing: Boolean, onPlay: (Track) -> Unit) {
    val e = LocalEcho.current
    val state = rememberLazyListState()
    LazyRow(
        state = state,
        flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        itemsIndexed(songs.chunked(3), key = { _, c -> "col-" + c.first().id }) { col, three ->
            Column(Modifier.fillParentMaxWidth(0.9f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                three.forEachIndexed { i, t ->
                    val current = t.id == curId
                    Row(Modifier.fillMaxWidth().pressable(0.97f) { onPlay(t) }, verticalAlignment = Alignment.CenterVertically) {
                        CoverArt(t, Modifier.size(56.dp), RoundedCornerShape(12.dp))
                        Text(
                            "${col * 3 + i + 1}", color = if (col == 0) e.accent else e.sub, fontSize = 17.sp,
                            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.width(34.dp), maxLines = 1
                        )
                        Column(Modifier.weight(1f)) {
                            Text(t.title, color = if (current) e.accent else e.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t.artist, color = e.sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (current) EqBars(playing, e.accent, Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

/** 拼贴里的一块：正方形封面，名字压在图上 */
@Composable
private fun MosaicTile(list: DailyList, size: Dp, big: Boolean, onOpen: (DailyList) -> Unit) {
    Box(Modifier.size(size).pressable(0.96f) { onOpen(list) }.clip(RoundedCornerShape(if (big) 28.dp else 20.dp))) {
        CoverArt(list.coverTrack, Modifier.fillMaxSize(), RoundedCornerShape(0.dp))
        Box(Modifier.fillMaxSize().background(Scrim))
        Text(
            list.name, color = Color.White, fontSize = if (big) 18.sp else 12.sp, fontWeight = FontWeight.Bold,
            lineHeight = if (big) 23.sp else 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(if (big) 16.dp else 10.dp)
        )
    }
}

/** 一大两小；mirrored = 大的放右边 */
@Composable
private fun Bento(three: List<DailyList>, mirrored: Boolean, onOpen: (DailyList) -> Unit) {
    BoxWithConstraints(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
        val gap = 10.dp
        val small = (maxWidth - gap * 2) / 3
        val large = small * 2 + gap
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            if (!mirrored) MosaicTile(three[0], large, true, onOpen)
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                MosaicTile(three[1], small, false, onOpen)
                MosaicTile(three[2], small, false, onOpen)
            }
            if (mirrored) MosaicTile(three[0], large, true, onOpen)
        }
    }
}

/** 唱片架：封面后面露出半张黑胶 */
@Composable
private fun VinylShelf(items: List<DailyList>, onOpen: (DailyList) -> Unit) {
    val e = LocalEcho.current
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        items(items, key = { "v-" + it.id }) { l ->
            Column(Modifier.width(156.dp).pressable(0.95f) { onOpen(l) }) {
                Box(Modifier.width(156.dp).height(120.dp)) {
                    val label = l.coverTrack?.seed ?: e.accent
                    Canvas(Modifier.align(Alignment.CenterEnd).size(112.dp)) {
                        val r = size.minDimension / 2f
                        drawCircle(Color(0xFF131316), r)
                        for (i in 1..4) drawCircle(Color.White.copy(alpha = 0.07f), r * (0.5f + i * 0.11f), style = Stroke(1.dp.toPx()))
                        drawCircle(label, r * 0.34f)
                        drawCircle(Color(0xFF131316), r * 0.06f)
                    }
                    CoverArt(l.coverTrack, Modifier.size(120.dp), RoundedCornerShape(16.dp))
                }
                Spacer(Modifier.height(8.dp))
                Text(l.name, color = e.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(l.meta, color = e.sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SquarePair(pair: List<DailyList>, onOpen: (DailyList) -> Unit) {
    Row(Modifier.padding(horizontal = 20.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        pair.forEach { l -> ListSquare(l, Modifier.weight(1f)) { onOpen(l) } }
        if (pair.size == 1) Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun TextAction(label: String, onClick: () -> Unit) {
    val e = LocalEcho.current
    Box(
        Modifier.height(34.dp).pressable(0.92f) { onClick() }.clip(RoundedCornerShape(17.dp)).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, color = e.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

@Composable
private fun EmptyAction(label: String, filled: Boolean, onClick: () -> Unit) {
    val e = LocalEcho.current
    Box(
        Modifier.fillMaxWidth().height(52.dp).pressable(0.95f, haptic = true) { onClick() }
            .clip(RoundedCornerShape(26.dp))
            .background(if (filled) e.accent else e.text.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (filled) e.onAccent else e.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun CoverCard(t: Track, curId: String?, playing: Boolean, onClick: () -> Unit) {
    val e = LocalEcho.current
    Column(Modifier.width(148.dp).pressable(0.95f) { onClick() }) {
        Box {
            CoverArt(t, Modifier.size(148.dp), RoundedCornerShape(28.dp))
            if (t.id == curId) {
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(10.dp).size(30.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) { EqBars(playing, Color.White, Modifier.size(14.dp)) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(t.title, color = e.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(t.artist, color = e.sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 大横幅：今日主题歌单。长方形；背景是封面放大 + 模糊（不是拉伸），前面放一张正方形的原比例封面 */
@Composable
private fun DailyHero(list: DailyList, curId: String?, playing: Boolean, onOpen: () -> Unit, onPlayNow: () -> Unit) {
    val e = LocalEcho.current
    val cover = list.coverTrack
    val base = cover?.seed ?: e.accent
    val active = curId != null && list.tracks.any { it.id == curId }
    Box(
        Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(200.dp)
            .pressable(0.97f) { onOpen() }
            .clip(RoundedCornerShape(32.dp))
            .background(Brush.linearGradient(listOf(base.darken(0.25f), base.darken(0.6f))))
    ) {
        CoverArt(cover, Modifier.fillMaxSize().blur(40.dp).alpha(0.6f), RoundedCornerShape(0.dp))
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.1f)))))
        Row(Modifier.fillMaxSize().padding(start = 22.dp, end = 18.dp, top = 18.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(list.kindName, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Spacer(Modifier.height(4.dp))
                    Text(list.name, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(list.meta, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1)
                }
                Row(
                    Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(Color.White).pressable(0.94f, haptic = true) { onPlayNow() }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (active) EqBars(playing, Color.Black, Modifier.size(16.dp)) else EIcon(Ic.Play, Color.Black, size = 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(if (active) "播放中" else "播放", color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
            Spacer(Modifier.width(16.dp))
            CoverArt(cover, Modifier.size(128.dp), RoundedCornerShape(22.dp))      // 正方形原比例
        }
    }
}

/** 正方形歌单 / 专辑卡：封面永远 1:1（宽度由外面决定：横滑里固定 148dp，两列网格里平分） */
@Composable
private fun ListSquare(list: DailyList, modifier: Modifier, onClick: () -> Unit) {
    val e = LocalEcho.current
    Column(modifier.pressable(0.95f) { onClick() }) {
        CoverArt(list.coverTrack, Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(26.dp))
        Spacer(Modifier.height(8.dp))
        Text(list.name, color = e.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(list.meta, color = e.sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
