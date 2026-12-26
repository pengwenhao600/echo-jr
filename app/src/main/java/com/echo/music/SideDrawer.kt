package com.echo.music

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.ui.AvatarImage
import com.echo.music.ui.CoverArt
import com.echo.music.ui.EIcon
import com.echo.music.ui.EqBars
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.Springs
import com.echo.music.ui.blockTouches
import com.echo.music.ui.darken
import com.echo.music.ui.lighten
import com.echo.music.ui.pressable
import com.echo.music.ui.rememberAvatar

/** 宽 75% 的全高抽屉，仅由主页菜单按钮触发；点 Scrim 关闭；弹簧滑出。底部：添加音乐链接 + 设置 */
@Composable
fun SideDrawer(ui: AppUiState, vm: AppViewModel) {
    val e = LocalEcho.current
    val frac = remember { Animatable(0f) }
    LaunchedEffect(ui.drawerOpen) {
        frac.animateTo(if (ui.drawerOpen) 1f else 0f, Springs.drawer())
    }
    if (!ui.drawerOpen && frac.value <= 0.002f) return
    BackHandler(enabled = ui.drawerOpen) { vm.setDrawer(false) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = minOf(maxWidth * 0.75f, 380.dp)      // 横屏时别占 75% 屏宽
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = (0.5f * frac.value).coerceIn(0f, 0.5f)))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    vm.setDrawer(false)
                }
        )
        Column(
            Modifier
                .width(w)
                .fillMaxHeight()
                .graphicsLayer { translationX = -(1f - frac.value.coerceAtMost(1f)) * w.toPx() }
                .clip(RoundedCornerShape(topEnd = 32.dp, bottomEnd = 32.dp))
                .background(if (e.dark) Color(0xFF151517) else Color.White)
                .blockTouches()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(20.dp)
        ) {
            // 昵称 / 头像默认都是空的：设置里设置了才显示，没设置就什么都不显示
            val avatar = rememberAvatar(ui.avatarRev)
            val hasName = ui.userName.isNotBlank()
            if (avatar != null || hasName) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (avatar != null) {
                        Box(Modifier.size(64.dp).clip(RoundedCornerShape(22.dp))) { AvatarImage(avatar) }
                        if (hasName) Spacer(Modifier.width(14.dp))
                    }
                    if (hasName) {
                        Text(ui.userName, color = e.text, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top = if (avatar != null || hasName) 0.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("播放队列", color = e.sub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    modifier = Modifier.weight(1f))
                Text("${ui.queue.size} 首 · ${ui.playMode.label}", color = e.sub, fontSize = 13.sp, maxLines = 1)
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(ui.queue, key = { _, t -> t.id }) { i, t ->
                    val cur = i == ui.currentIndex
                    val hl = if (e.dark) t.seed.lighten(0.5f) else t.seed.darken(0.2f)
                    Row(
                        Modifier.fillMaxWidth()
                            .pressable(0.95f) { vm.playIndex(i) }
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (cur) e.text.copy(alpha = 0.08f) else Color.Transparent)
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CoverArt(t, Modifier.size(44.dp), RoundedCornerShape(8.dp))   // 16 − 8 = 8 同心
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.title, color = if (cur) hl else e.text, fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t.artist, color = e.sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (cur) EqBars(ui.isPlaying, hl, Modifier.size(16.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            DrawerButton(Ic.Link, "添加音乐链接") { vm.setImportDialog(true) }
            Spacer(Modifier.height(8.dp))
            DrawerButton(Ic.Note, "导入本地音乐") { vm.openLocalImport() }
            Spacer(Modifier.height(8.dp))
            DrawerButton(Ic.Settings, "设置") { vm.openSettings() }
        }
    }
}

@Composable
private fun DrawerButton(icon: Ic, label: String, onClick: () -> Unit) {
    val e = LocalEcho.current
    Row(
        Modifier.fillMaxWidth().height(52.dp)
            .pressable(0.95f, haptic = true) { onClick() }
            .clip(RoundedCornerShape(26.dp))
            .background(e.text.copy(alpha = 0.08f)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        EIcon(icon, e.text, size = 20.dp)
        Spacer(Modifier.width(8.dp))
        Text(label, color = e.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
