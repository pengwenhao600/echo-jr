package com.echo.music

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.ui.CoverArt
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.blockTouches
import com.echo.music.ui.lerpF
import com.echo.music.ui.pressable
import kotlinx.coroutines.delay

/** 播放页点加号弹出：选一个歌单加入（已经在里面的再点一次就移除），或者新建歌单 */
@Composable
fun AddToPlaylistSheet(ui: AppUiState, vm: AppViewModel) {
    val e = LocalEcho.current
    val open = ui.addSheetTrackId != null
    var lastId by remember { mutableStateOf<String?>(null) }
    if (ui.addSheetTrackId != null) lastId = ui.addSheetTrackId      // 收起动画期间内容保持不变
    val frac = remember { Animatable(0f) }
    LaunchedEffect(open) { frac.animateTo(if (open) 1f else 0f, spring(dampingRatio = 0.85f, stiffness = 300f)) }
    if (!open && frac.value < 0.005f) return
    BackHandler(enabled = open) { vm.closeAddSheet() }
    val trackId = lastId ?: return
    val lists = ui.playlists.filter { it.kind == PlaylistKind.User }
    val byId = remember(ui.pool, ui.sources) { ui.library.associateBy { it.id } }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = (0.5f * frac.value).coerceIn(0f, 0.5f)))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { vm.closeAddSheet() }
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .graphicsLayer { translationY = (1f - frac.value.coerceAtMost(1f)) * size.height }
                .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
                .background(if (e.dark) Color(0xFF1C1C1E) else Color.White)
                .blockTouches()
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp)
        ) {
            Text("添加到歌单", color = e.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Spacer(Modifier.height(14.dp))
            LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "new") {
                    SheetRow(onClick = { vm.openNewPlaylist(forTrack = trackId) }) {
                        Box(
                            Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(e.accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) { EIcon(Ic.Plus, e.accent, size = 22.dp) }
                        Spacer(Modifier.width(12.dp))
                        Text("新建歌单", color = e.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, modifier = Modifier.weight(1f))
                    }
                }
                items(lists, key = { it.id }) { pl ->
                    val inIt = trackId in pl.trackIds
                    SheetRow(onClick = { vm.togglePlaylistTrack(pl.id, trackId) }) {
                        val first = pl.trackIds.firstNotNullOfOrNull { byId[it] }
                        if (first != null) CoverArt(first, Modifier.size(48.dp), RoundedCornerShape(12.dp))
                        else Box(
                            Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(e.text.copy(alpha = 0.08f)),
                            contentAlignment = Alignment.Center
                        ) { EIcon(Ic.Note, e.sub, size = 22.dp) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pl.name, color = e.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${pl.trackIds.size} 首", color = e.sub, fontSize = 13.sp, maxLines = 1)
                        }
                        CheckDot(inIt)
                        Spacer(Modifier.width(6.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetRow(onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val e = LocalEcho.current
    Row(
        Modifier.fillMaxWidth().pressable(0.97f, haptic = true) { onClick() }
            .clip(RoundedCornerShape(20.dp)).background(e.text.copy(alpha = 0.06f)).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/** 新建歌单：输入名字 → 创建（如果是从播放页的加号来的，会顺便把当前这首加进去） */
@Composable
fun NewPlaylistDialog(ui: AppUiState, vm: AppViewModel) {
    val e = LocalEcho.current
    val open = ui.newPlaylistOpen
    val frac = remember { Animatable(0f) }
    LaunchedEffect(open) { frac.animateTo(if (open) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 400f)) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(open) { if (!open) text = "" }
    val focus = remember { FocusRequester() }
    LaunchedEffect(open) { if (open) { delay(180); runCatching { focus.requestFocus() } } }
    if (!open && frac.value < 0.005f) return
    BackHandler(enabled = open) { vm.closeNewPlaylist() }

    val shape = RoundedCornerShape(32.dp)
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = (0.55f * frac.value).coerceIn(0f, 0.55f)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { vm.closeNewPlaylist() }
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(horizontal = 28.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    val s = lerpF(0.9f, 1f, frac.value)
                    scaleX = s; scaleY = s
                    alpha = frac.value.coerceIn(0f, 1f)
                }
                .clip(shape)
                .background(if (e.dark) Color(0xFF1C1C1E) else Color.White)
                .blockTouches()
                .padding(20.dp)
        ) {
            Text("新建歌单", color = e.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp))
                    .background(e.text.copy(alpha = 0.08f)).padding(horizontal = 18.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                BasicTextField(
                    value = text, onValueChange = { text = it.replace("\n", "").take(30) }, singleLine = true,
                    textStyle = TextStyle(color = e.text, fontSize = 16.sp),
                    cursorBrush = SolidColor(e.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) vm.createPlaylist(text) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (text.isEmpty()) Text("歌单名称", color = e.sub.copy(alpha = 0.8f), fontSize = 16.sp, maxLines = 1)
                            inner()
                        }
                    }
                )
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.weight(1f).height(52.dp).pressable(0.92f) { vm.closeNewPlaylist() }
                        .clip(RoundedCornerShape(26.dp)).background(e.text.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) { Text("取消", color = e.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                Box(
                    Modifier.weight(1.4f).height(52.dp)
                        .pressable(0.92f, haptic = true, enabled = text.isNotBlank()) { vm.createPlaylist(text) }
                        .clip(RoundedCornerShape(26.dp))
                        .background(e.accent.copy(alpha = if (text.isBlank()) 0.45f else 1f)),
                    contentAlignment = Alignment.Center
                ) { Text("创建", color = e.onAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
            }
        }
    }
}
