package com.echo.music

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.ui.CircleButton
import com.echo.music.ui.CoverArt
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.Spinner
import com.echo.music.ui.pressable

/**
 * 歌单 / 专辑 / 榜单详情页：从右边平推进来（动画在 MainActivity 里做），显示里面完整的歌曲。
 * 封面是正方形原比例；歌曲一首一行，点哪首就把整个歌单当播放队列从那首开始播。
 */
@Composable
fun DetailScreen(ui: AppUiState, vm: AppViewModel, page: DetailPage, bottomPad: Dp) {
    val e = LocalEcho.current
    val l = page.list
    val tracks = page.tracks
    val curId = ui.currentTrack?.id
    val ready = tracks.isNotEmpty()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPad),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "top") {
            Column(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.fillMaxWidth()) { CircleButton(Ic.Back, { vm.closeDetail() }, haptic = true) }
                Spacer(Modifier.height(8.dp))
                // 封面：正方形，原比例
                CoverArt(
                    l.coverTrack,
                    Modifier.size(224.dp).shadow(26.dp, RoundedCornerShape(30.dp), clip = false),
                    RoundedCornerShape(30.dp)
                )
                Spacer(Modifier.height(18.dp))
                Text(
                    l.name, color = e.text, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                val count = if (!page.loading && ready) tracks.size else l.total
                Text(
                    buildString {
                        append(l.platName).append(" · ").append(l.kindName)
                        if (count > 0) append(" · ").append(count).append(" 首")
                    },
                    color = e.sub, fontSize = 13.sp, maxLines = 1, textAlign = TextAlign.Center
                )
                if (l.desc.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(l.desc, color = e.sub, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DetailPill("播放全部", Ic.Play, filled = true, enabled = ready) { vm.play(tracks, tracks.first()) }
                    DetailPill("随机播放", Ic.Shuffle, filled = false, enabled = ready) {
                        val sh = tracks.shuffled()
                        vm.play(sh, sh.first())
                    }
                }
            }
        }

        if (page.loading) {
            item(key = "loading") {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
                ) {
                    Spinner(e.sub, Modifier.size(16.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(if (ready) "正在加载全部歌曲…" else "正在加载…", color = e.sub, fontSize = 13.sp)
                }
            }
        }
        if (page.error != null && !ready) {
            item(key = "error") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(page.error.orEmpty(), color = e.sub, fontSize = 14.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(14.dp))
                    DetailPill("重试", null, filled = false, enabled = true) { vm.retryDetail() }
                }
            }
        }

        itemsIndexed(tracks, key = { _, t -> "dt-" + t.id }) { _, t ->
            TrackRow(
                track = t,
                isCurrent = t.id == curId,
                isPlaying = ui.isPlaying,
                favorite = t.id in ui.favorites,
                onPlay = { vm.play(tracks, t) },
                onFavorite = { vm.toggleFavorite(t.id) },
                modifier = Modifier.padding(horizontal = 20.dp)
            )
        }
    }
}

@Composable
private fun DetailPill(text: String, icon: Ic?, filled: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val e = LocalEcho.current
    val bg = if (filled) e.text else e.text.copy(alpha = 0.08f)
    val fg = if (filled) e.bg else e.text
    Row(
        Modifier.height(44.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(RoundedCornerShape(22.dp))
            .background(bg)
            .then(if (enabled) Modifier.pressable(0.95f, haptic = true) { onClick() } else Modifier)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            EIcon(icon, fg, size = 18.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
