package com.echo.music

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.echo.music.ui.CircleButton
import com.echo.music.ui.CoverArt
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.Spinner
import com.echo.music.ui.Springs
import com.echo.music.ui.blockTouches
import com.echo.music.ui.pressable

/** 导入本地音乐：自动扫描手机里的音乐 → 勾选（可全选）→ 添加到「音乐库 · 本地音乐」 */
@Composable
fun LocalImportSheet(ui: AppUiState, vm: AppViewModel) {
    val e = LocalEcho.current
    val ctx = LocalContext.current
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { denied = false; vm.scanLocal() } else denied = true
    }
    fun granted() = ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED

    LaunchedEffect(ui.localImportOpen) {
        if (ui.localImportOpen) {
            denied = false
            if (granted()) vm.scanLocal() else launcher.launch(perm)
        }
    }

    val frac = remember { Animatable(0f) }
    LaunchedEffect(ui.localImportOpen) { frac.animateTo(if (ui.localImportOpen) 1f else 0f, Springs.drawer()) }
    if (!ui.localImportOpen && frac.value <= 0.002f) return
    BackHandler(enabled = ui.localImportOpen) { vm.closeLocalImport() }

    val all = ui.localCandidates
    val allSelected = all.isNotEmpty() && ui.localSelected.size == all.size

    Column(
        Modifier.fillMaxSize()
            .graphicsLayer { translationX = (1f - frac.value.coerceAtMost(1f)) * size.width }
            .background(e.bg)
            .blockTouches()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircleButton(Ic.Back, { vm.closeLocalImport() })
            Spacer(Modifier.width(14.dp))
            Text("导入本地音乐", color = e.text, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                modifier = Modifier.weight(1f))
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                denied -> Center {
                    Text("需要音乐读取权限才能扫描本地音乐", color = e.sub, fontSize = 15.sp, maxLines = 2)
                    Spacer(Modifier.height(16.dp))
                    PillButton("授予权限") { launcher.launch(perm) }
                }
                ui.localScanning || !ui.localScanned -> Center { Spinner(e.accent, Modifier.size(32.dp)) }
                all.isEmpty() -> Center {
                    Box(Modifier.size(88.dp).clip(CircleShape).background(e.surface), contentAlignment = Alignment.Center) {
                        EIcon(Ic.Note, e.sub, size = 40.dp)
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("没有新的本地音乐", color = e.sub, fontSize = 15.sp, maxLines = 1)
                }
                else -> Column(Modifier.fillMaxSize()) {
                    // 全选
                    Row(
                        Modifier.padding(horizontal = 20.dp, vertical = 4.dp).fillMaxWidth()
                            .pressable(0.98f) { vm.selectAllLocal(!allSelected) }
                            .clip(RoundedCornerShape(20.dp)).background(e.surface).padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CheckDot(allSelected)
                        Spacer(Modifier.width(14.dp))
                        Text("全选", color = e.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            modifier = Modifier.weight(1f))
                        Text("${all.size} 首", color = e.sub, fontSize = 13.sp, maxLines = 1)
                    }
                    LazyColumn(
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(all, key = { it.id }) { t ->
                            val sel = t.id in ui.localSelected
                            Row(
                                Modifier.fillMaxWidth().pressable(0.97f) { vm.toggleLocalSelect(t.id) }
                                    .clip(RoundedCornerShape(20.dp)).background(e.surface).padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CoverArt(t, Modifier.size(48.dp), RoundedCornerShape(12.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(t.title, color = e.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(t.artist, color = e.sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                CheckDot(sel)
                                Spacer(Modifier.width(8.dp))
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                        val n = ui.localSelected.size
                        Box(
                            Modifier.fillMaxWidth().height(52.dp)
                                .pressable(0.95f, haptic = true, enabled = n > 0) { vm.confirmLocalImport() }
                                .clip(RoundedCornerShape(26.dp))
                                .background(e.accent.copy(alpha = if (n > 0) 1f else 0.4f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(if (n > 0) "添加 ($n)" else "添加", color = e.onAccent, fontSize = 16.sp,
                                fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Center(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) { content() }
}

@Composable
private fun PillButton(label: String, onClick: () -> Unit) {
    val e = LocalEcho.current
    Box(
        Modifier.height(48.dp).pressable(0.92f, haptic = true) { onClick() }
            .clip(RoundedCornerShape(24.dp)).background(e.accent).padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, color = e.onAccent, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
}

@Composable
internal fun CheckDot(checked: Boolean) {
    val e = LocalEcho.current
    Box(
        Modifier.size(24.dp).clip(CircleShape)
            .then(if (checked) Modifier.background(e.accent) else Modifier.border(2.dp, e.sub.copy(alpha = 0.6f), CircleShape)),
        contentAlignment = Alignment.Center
    ) { if (checked) EIcon(Ic.Check, e.onAccent, size = 14.dp) }
}
