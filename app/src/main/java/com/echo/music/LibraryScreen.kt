package com.echo.music

import com.echo.music.ui.pressableLong
import com.echo.music.holiday.snowBackground
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import com.echo.music.ui.blockTouches
import androidx.compose.foundation.clickable
import androidx.compose.runtime.SideEffect
import androidx.compose.animation.core.Animatable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.graphics.graphicsLayer
import com.echo.music.ui.Springs
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.ui.CircleButton
import com.echo.music.ui.CoverArt
import com.echo.music.ui.Palette
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.pressable
import kotlinx.coroutines.delay

/** 音乐库：本地音乐 / 我喜欢的 / 自建歌单 / 从链接导入的歌单；点进去就是歌单，点歌即以该歌单为播放队列 */
@Composable
fun LibraryScreen(ui: AppUiState, vm: AppViewModel, bottomPad: Dp) {
    val e = LocalEcho.current
    val library = remember(ui.pool, ui.sources) { ui.library }
    val local = remember(library) { library.filter { it.local } }
    val favs = remember(library, ui.favorites) { library.filter { it.id in ui.favorites } }
    val byId = remember(library) { library.associateBy { it.id } }
    val page = ui.libraryPage
    BackHandler(enabled = page != LibraryPage.None) { vm.setLibraryPage(LibraryPage.None) }

    // 进「我喜欢的」「本地音乐」「歌单」= 新页面从右边滑进来、音乐库首页往左退一点；返回时反过来（类似 iOS 的 Apple Music 推入/弹出）
    AnimatedContent(
        targetState = page to (if (page == LibraryPage.Playlist) ui.openPlaylistId else null),
        transitionSpec = {
            val push = targetState.first != LibraryPage.None
            val slide = spring<IntOffset>(dampingRatio = 1f, stiffness = 380f)
            val t = if (push) {
                slideInHorizontally(slide) { it } togetherWith slideOutHorizontally(slide) { -it / 3 }
            } else {
                slideInHorizontally(slide) { -it / 3 } togetherWith slideOutHorizontally(slide) { it }
            }
            t.targetContentZIndex = if (push) 1f else 0f      // 推入：新页面盖在上面；弹出：正在离开的页面仍在上面
            t.using(SizeTransform(clip = false))
        },
        label = "libraryPage"
    ) { (pg, openId) ->
      Box(Modifier.fillMaxSize().background(e.bg).snowBackground()) {
        when (pg) {
        LibraryPage.None -> {
            val shown = remember(ui.playlists, byId) {
                ui.playlists
                    .sortedBy { it.kind.ordinal }
                    .map { it to it.trackIds.mapNotNull { id -> byId[id] } }
                    .filter { (p, tr) -> p.kind == PlaylistKind.User || tr.isNotEmpty() }
            }
            // 长按任意一项（本地音乐 / 我喜欢的 / 每一个歌单）→ 弹出菜单（画在最外层，见 CoverMenuHost）
            LazyColumn(
                Modifier.fillMaxSize().statusBarsPadding(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomPad),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "head") {
                    Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("音乐库", color = e.text, fontSize = 34.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f), maxLines = 1)
                        CircleButton(Ic.Plus, { vm.openNewPlaylist() }, haptic = true)
                    }
                }
                item(key = "local") { EntryCard(Ic.Note, "本地音乐", local.size, "local", ui.coverRevs["local"],
                    onLongClick = { vm.openCoverMenu("local", "本地音乐", false) }
                ) { vm.setLibraryPage(LibraryPage.Local) } }
                item(key = "favs") { EntryCard(Ic.Heart, "我喜欢的", favs.size, "fav", ui.coverRevs["fav"],
                    onLongClick = { vm.openCoverMenu("fav", "我喜欢的", false) }
                ) { vm.setLibraryPage(LibraryPage.Favorites) } }
                items(shown, key = { it.first.id }) { (pl, tr) ->
                    PlaylistCard(
                        playlist = pl, first = tr.firstOrNull(), coverRev = ui.coverRevs[pl.id], count = tr.size,
                        onOpen = { vm.openPlaylist(pl.id) },
                        onLongClick = { vm.openCoverMenu(pl.id, pl.name, true) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
        LibraryPage.Local -> PlaylistPage(
            title = "本地音乐", tracks = local, emptyIcon = Ic.Note, ui = ui, vm = vm, bottomPad = bottomPad,
            emptyAction = { vm.openLocalImport() }, coverKey = "local", deleteLabel = "删除", onDelete = { vm.deleteTracks(it) }
        )
        LibraryPage.Favorites -> PlaylistPage(
            title = "我喜欢的", tracks = favs, emptyIcon = Ic.HeartOutline, ui = ui, vm = vm, bottomPad = bottomPad,
            emptyAction = null, coverKey = "fav", deleteLabel = "移出喜欢", onDelete = { vm.removeFavorites(it) }
        )
        LibraryPage.Playlist -> {
            val pl = ui.playlists.firstOrNull { it.id == openId }
            if (pl == null) {
                LaunchedEffect(Unit) { vm.setLibraryPage(LibraryPage.None) }
            } else {
                PlaylistPage(
                    title = pl.name, tracks = pl.trackIds.mapNotNull { byId[it] }, emptyIcon = Ic.Note,
                    ui = ui, vm = vm, bottomPad = bottomPad, emptyAction = null,
                    // 长按勾选移除：只是从歌单里拿掉，歌曲本身不删
                    coverKey = pl.id, deleteLabel = "移除",
                    onDelete = { vm.removeFromPlaylist(pl.id, it) }
                )
            }
        }
        }
      }
    }
}

@Composable
private fun EntryCard(icon: Ic, title: String, count: Int, coverKey: String, coverRev: Int?, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val e = LocalEcho.current
    Row(
        Modifier.fillMaxWidth()
            .then(if (onLongClick != null) Modifier.pressableLong(0.96f, onLongClick = onLongClick, onClick = onClick)
                  else Modifier.pressable(0.96f) { onClick() })
            .clip(RoundedCornerShape(24.dp)).background(e.surface).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 同心圆角：卡片 24dp − 内边距 12dp = 12dp
        val custom = rememberCustomCover(coverKey, coverRev)
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(e.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) { if (custom != null) CustomCoverImage(custom) else EIcon(icon, e.accent, size = 26.dp) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = e.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text("$count 首", color = e.sub, fontSize = 13.sp, maxLines = 1)
        }
        EIcon(Ic.Chevron, e.sub, size = 18.dp)
        Spacer(Modifier.width(6.dp))
    }
}

/**
 * 音乐库长按菜单：放在应用最外层（在底部胶囊之上），所以压暗背景会盖住胶囊，弹窗也不会和胶囊重叠。
 * 背景压暗 + 弹簧弹出；收起时缩回去（和「新建歌单」弹窗同一套动画）。选图器也在这里。
 */
@Composable
fun CoverMenuHost(ui: AppUiState, vm: AppViewModel) {
    val e = LocalEcho.current
    val menu = ui.coverMenu
    // 用哪个 key 选图由 pickKey 记着（选图时应用可能被系统回收，所以要能保存）
    var pickKey by rememberSaveable { mutableStateOf<String?>(null) }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val k = pickKey
        if (uri != null && k != null) vm.setCover(k, uri)
        pickKey = null
    }
    // 收起动画播放期间 menu 已经是 null，所以记住最后一次的内容
    var last by remember { mutableStateOf<CoverMenuState?>(null) }
    SideEffect { if (menu != null) last = menu }
    val shown = menu ?: last
    val frac = remember { Animatable(0f) }
    LaunchedEffect(menu != null) { frac.animateTo(if (menu != null) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 400f)) }
    if (shown == null || (menu == null && frac.value < 0.005f)) return
    BackHandler(enabled = menu != null) { vm.closeCoverMenu() }

    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = (0.55f * frac.value).coerceIn(0f, 0.55f)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { vm.closeCoverMenu() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.padding(horizontal = 40.dp).fillMaxWidth()
                .graphicsLayer {
                    val sc = 0.88f + 0.12f * frac.value
                    scaleX = sc; scaleY = sc
                    alpha = frac.value.coerceIn(0f, 1f)
                }
                .clip(RoundedCornerShape(28.dp))
                .background(if (e.dark) Color(0xFF1C1C1E) else Color.White)
                .blockTouches()
                .padding(8.dp)
        ) {
            Text(
                shown.title, color = e.sub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
            val custom = ui.coverRevs[shown.key] != null
            val rows = ArrayList<Triple<String, Color, () -> Unit>>()
            rows += Triple(if (custom) "换一张封面" else "选择封面", e.text, {
                pickKey = shown.key
                coverPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            })
            if (custom) rows += Triple("恢复默认封面", e.text, { vm.clearCover(shown.key) })
            if (shown.deletable) rows += Triple("删除歌单", Palette.heart, { vm.deletePlaylist(shown.key) })
            rows.forEach { (label, color, action) ->
                Box(
                    Modifier.fillMaxWidth().height(52.dp)
                        .pressable(0.96f, haptic = true) { vm.closeCoverMenu(); action() }
                        .clip(RoundedCornerShape(20.dp)),
                    contentAlignment = Alignment.Center
                ) { Text(label, color = color, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

/** 歌单卡片：封面取第一首（或自己选的封面）；点按进入，长按弹出菜单（换封面 / 恢复默认 / 删除） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistCard(
    playlist: Playlist,
    first: Track?,
    coverRev: Int?,
    count: Int,
    onOpen: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val e = LocalEcho.current
    val feedback = androidx.compose.ui.platform.LocalHapticFeedback.current
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, Springs.press(), label = "plCard")
    Row(
        modifier.fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(24.dp))
            .combinedClickable(
                interactionSource = src, indication = null,
                onLongClick = {
                    feedback.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    onLongClick()
                },
                onClick = onOpen
            )
            .background(e.surface).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val custom = rememberCustomCover(playlist.id, coverRev)
        if (custom != null) Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp))) { CustomCoverImage(custom) }
        else if (first != null) CoverArt(first, Modifier.size(56.dp), RoundedCornerShape(12.dp))
        else Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(e.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) { EIcon(Ic.Note, e.accent, size = 26.dp) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(playlist.name, color = e.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text("$count 首", color = e.sub, fontSize = 13.sp, maxLines = 1)
        }
        EIcon(Ic.Chevron, e.sub, size = 18.dp)
        Spacer(Modifier.width(6.dp))
    }
}

@Composable
private fun PlaylistPage(
    title: String,
    tracks: List<Track>,
    emptyIcon: Ic,
    ui: AppUiState,
    vm: AppViewModel,
    bottomPad: Dp,
    emptyAction: (() -> Unit)?,
    coverKey: String,
    deleteLabel: String,
    onDelete: (Set<String>) -> Unit,
) {
    val e = LocalEcho.current
    val curId = ui.currentTrack?.id

    // 多选模式：长按任意一首进入，勾选 → 删除。只是移出列表 / 音乐库，不会删手机里的文件
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) { if (armed) { delay(3000); armed = false } }
    LaunchedEffect(tracks.size) {
        // 删完/列表变化后，把已经不存在的勾选清掉；列表空了就退出管理模式
        val have = tracks.map { it.id }.toHashSet()
        selected = selected.filter { it in have }.toSet()
        if (tracks.isEmpty()) editing = false
        armed = false
    }
    BackHandler(enabled = editing) { editing = false; selected = emptySet() }
    val allSelected = tracks.isNotEmpty() && selected.size == tracks.size

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircleButton(Ic.Back, { if (editing) { editing = false; selected = emptySet() } else vm.setLibraryPage(LibraryPage.None) })
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = e.text, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${tracks.size} 首", color = e.sub, fontSize = 13.sp, maxLines = 1)
            }
            if (editing) {
                Box(
                    Modifier.height(44.dp).pressable(0.92f, haptic = true) { editing = false; selected = emptySet() }
                        .clip(RoundedCornerShape(22.dp)).background(e.text.copy(alpha = 0.08f)).padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center
                ) { Text("完成", color = e.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
            }
        }
        if (tracks.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(bottom = bottomPad),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (coverKey != "fav" && coverKey != "local") CoverHeader(coverKey, ui.coverRevs[coverKey], null, emptyIcon, vm)
                if (emptyAction != null) {
                    Spacer(Modifier.height(20.dp))
                    Box(
                        Modifier.height(48.dp).pressable(0.92f, haptic = true) { emptyAction() }
                            .clip(RoundedCornerShape(24.dp)).background(e.accent).padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) { Text("导入本地音乐", color = e.onAccent, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                }
            }
        } else {
            if (editing) {
                Row(
                    Modifier.padding(horizontal = 20.dp, vertical = 4.dp).fillMaxWidth()
                        .pressable(0.98f) { selected = if (allSelected) emptySet() else tracks.map { it.id }.toSet(); armed = false }
                        .clip(RoundedCornerShape(20.dp)).background(e.surface).padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CheckDot(allSelected)
                    Spacer(Modifier.width(14.dp))
                    Text("全选", color = e.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        modifier = Modifier.weight(1f))
                    Text("${selected.size}/${tracks.size}", color = e.sub, fontSize = 13.sp, maxLines = 1)
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 20.dp, end = 20.dp, top = if (editing) 8.dp else 0.dp,
                    bottom = if (editing) 12.dp else bottomPad
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "cover") {
                    Box(Modifier.fillMaxWidth().padding(bottom = 12.dp), contentAlignment = Alignment.Center) {
                        if (coverKey != "fav" && coverKey != "local") CoverHeader(coverKey, ui.coverRevs[coverKey], tracks.firstOrNull(), emptyIcon, vm)
                    }
                }
                itemsIndexed(tracks, key = { _, t -> t.id }) { _, t ->
                    if (editing) {
                        val sel = t.id in selected
                        Row(
                            Modifier.fillMaxWidth().animateItem()
                                .pressable(0.97f) { selected = if (sel) selected - t.id else selected + t.id; armed = false }
                                .clip(RoundedCornerShape(20.dp)).background(e.surface).padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CoverArt(t, Modifier.size(52.dp), RoundedCornerShape(12.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.title, color = e.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(2.dp))
                                Text(t.artist, color = e.sub, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            CheckDot(sel)
                            Spacer(Modifier.width(8.dp))
                        }
                    } else {
                        TrackRow(
                            track = t, isCurrent = t.id == curId, isPlaying = ui.isPlaying,
                            favorite = t.id in ui.favorites,
                            onPlay = { vm.play(tracks, t) }, onFavorite = { vm.toggleFavorite(t.id) },
                            modifier = Modifier.animateItem(),
                            onLongPress = { editing = true; selected = setOf(t.id); armed = false }
                        )
                    }
                }
            }
            if (editing) {
                val n = selected.size
                val bg = if (armed) Palette.heart else Palette.heart.copy(alpha = if (n > 0) 0.9f else 0.35f)
                Box(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = bottomPad)) {
                    Box(
                        Modifier.fillMaxWidth().height(52.dp)
                            .pressable(0.95f, haptic = true, enabled = n > 0) {
                                if (armed) { onDelete(selected); selected = emptySet(); armed = false }
                                else armed = true
                            }
                            .clip(RoundedCornerShape(26.dp)).background(bg),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (n == 0) deleteLabel else if (armed) "再点一次确认$deleteLabel ($n)" else "$deleteLabel ($n)",
                            color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/** 读出自定义封面；没有返回 null */
@Composable
internal fun rememberCustomCover(key: String, rev: Int?): ImageBitmap? {
    val ctx = LocalContext.current
    var bmp by remember(key, rev) { mutableStateOf(if (rev == null) null else coverCache.get("$key#$rev")) }
    LaunchedEffect(key, rev) {
        if (rev != null && bmp == null) {
            bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(coverFile(ctx, key).path)?.asImageBitmap() }
                ?.also { coverCache.put("$key#$rev", it) }
        }
    }
    return bmp
}

private val coverCache = android.util.LruCache<String, ImageBitmap>(8)

@Composable
internal fun CustomCoverImage(bitmap: ImageBitmap) {
    Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}

/** 歌单页顶部的大封面：点它从相册换一张；换过之后下面出现「恢复默认」 */
@Composable
private fun CoverHeader(key: String, rev: Int?, first: Track?, icon: Ic, vm: AppViewModel) {
    val e = LocalEcho.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.setCover(key, uri)
    }
    fun pick() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    val custom = rememberCustomCover(key, rev)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(180.dp)
                .pressable(0.96f, haptic = true) { pick() }
                .clip(RoundedCornerShape(28.dp)).background(e.surface),
            contentAlignment = Alignment.Center
        ) {
            when {
                custom != null -> CustomCoverImage(custom)
                first != null -> CoverArt(first, Modifier.fillMaxSize(), RoundedCornerShape(0.dp))
                else -> EIcon(icon, e.sub, size = 56.dp)
            }
        }
        Row(Modifier.padding(top = 6.dp)) {
            Box(Modifier.height(34.dp).pressable(0.94f) { pick() }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text("更换封面", color = e.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            if (rev != null) Box(Modifier.height(34.dp).pressable(0.94f) { vm.clearCover(key) }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text("恢复默认", color = e.sub, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}
