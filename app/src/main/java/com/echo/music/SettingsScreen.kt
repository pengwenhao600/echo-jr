package com.echo.music

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.echo.music.ui.AvatarImage
import com.echo.music.ui.CircleButton
import com.echo.music.ui.EIcon
import com.echo.music.ui.EchoSwitch
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.Palette
import com.echo.music.ui.Segmented
import com.echo.music.ui.Springs
import com.echo.music.ui.blockTouches
import com.echo.music.ui.pressable
import com.echo.music.ui.rememberAvatar
import kotlinx.coroutines.delay

/** 设置页：个人资料 · 外观 · 音乐链接管理 · 自定义音源 · Cookie · 歌词 · 版本信息 / 构建者 / 关于 */
@Composable
fun SettingsSheet(ui: AppUiState, vm: AppViewModel) {
    val e = LocalEcho.current
    val frac = remember { Animatable(0f) }
    LaunchedEffect(ui.settingsOpen) { frac.animateTo(if (ui.settingsOpen) 1f else 0f, Springs.drawer()) }
    if (!ui.settingsOpen && frac.value <= 0.002f) return
    BackHandler(enabled = ui.settingsOpen) { vm.closeSettings() }

    val ctx = LocalContext.current
    val version = remember {
        runCatching {
            val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
            "${p.versionName} ($code)"
        }.getOrDefault("1.0.0")
    }
    var aboutOpen by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize()
            .graphicsLayer { translationX = (1f - frac.value.coerceAtMost(1f)) * size.width }
            .background(e.bg)
            .blockTouches()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircleButton(Ic.Back, { vm.closeSettings() })
            Spacer(Modifier.width(14.dp))
            Text("设置", color = e.text, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Group("个人资料") {
                val avatar = rememberAvatar(ui.avatarRev)
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                    if (uri != null) vm.setAvatar(uri)
                }
                Row2("头像", null, onClick = {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape).background(e.text.copy(alpha = 0.08f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (avatar != null) AvatarImage(avatar) else EIcon(Ic.Plus, e.sub, size = 20.dp)
                    }
                }
                if (avatar != null) {
                    Divider()
                    Row2("移除头像", null, onClick = { vm.clearAvatar() }) {
                        EIcon(Ic.Trash, Palette.heart, size = 20.dp)
                    }
                }
                Divider()
                NameRow(ui.userName) { vm.setUserName(it) }
            }
            Group("外观") {
                Row2("深色模式", null) {
                    EchoSwitch(ui.darkTheme, { vm.setDark(it) })
                }
                Divider()
                Row2("背景流光", null) {
                    EchoSwitch(ui.flowBg, { vm.setFlowBg(it) })
                }
            }
            Group("节日效果") {
                Row2("显示节日效果", null) {
                    EchoSwitch(ui.holidayEnabled, { vm.setHolidayEnabled(it) })
                }
            }
            Group("音乐链接") {
                ui.sources.forEach { src ->
                    SourceRow(src, vm)
                    Divider()
                }
                Row2("添加链接", null, onClick = { vm.setImportDialog(true) }) {
                    EIcon(Ic.Link, e.accent, size = 20.dp)
                }
            }
            Group("自定义音源（LX）") {
                val jsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) vm.importScriptFile(uri)
                }
                ui.scripts.forEach { sc ->
                    ScriptRow(sc, ui.scriptBusy != null, vm)
                    Divider()
                }
                Row2("导入 .js 脚本文件", ui.scriptBusy, onClick = {
                    if (ui.scriptBusy == null) jsPicker.launch(arrayOf("*/*"))
                }) { EIcon(Ic.Plus, e.accent, size = 20.dp) }
                Divider()
                Row2("从链接导入", null, onClick = { vm.setImportDialog(true) }) {
                    EIcon(Ic.Link, e.accent, size = 20.dp)
                }
            }
            Group("Cookie") {
                CookieRow(ui.cookie) { vm.setCookie(it) }
            }
            Group("歌词") {
                Row2("繁体歌词", null) {
                    EchoSwitch(ui.traditional, { vm.setTraditional(it) })
                }
            }
            Group("关于") {
                Row2("版本信息", null) { Text(version, color = e.sub, fontSize = 15.sp, maxLines = 1) }
                Divider()
                Row2("构建者", null) { Text(AppInfo.BUILDER, color = e.sub, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Divider()
                Column(Modifier.animateContentSize(spring(dampingRatio = 0.8f, stiffness = 400f))) {
                    Row2("关于 Echo", null, onClick = { aboutOpen = !aboutOpen }) {
                        EIcon(Ic.Chevron, e.sub, Modifier.graphicsLayer { rotationZ = if (aboutOpen) 90f else 0f }, size = 18.dp)
                    }
                    if (aboutOpen) {
                        Text(AppInfo.ABOUT, color = e.sub, fontSize = 14.sp, lineHeight = 21.sp,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                        Text(AppInfo.LIBS, color = e.sub.copy(alpha = 0.8f), fontSize = 12.sp,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    val e = LocalEcho.current
    Text(title, color = e.sub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 8.dp, top = 20.dp, bottom = 8.dp), maxLines = 1)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(e.surface), content = content)
}

/** 一个链接来源：开关 = 是否启用（停用后其曲目隐藏、不参与搜索）；删除要点两次（第一次变红） */
@Composable
private fun SourceRow(src: MusicSource, vm: AppViewModel) {
    val e = LocalEcho.current
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) { if (armed) { delay(3000); armed = false } }
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(src.name, color = e.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(src.url, color = e.sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        EchoSwitch(src.enabled, { vm.setSourceEnabled(src.id, it) })
        CircleButton(
            Ic.Close,
            { if (armed) vm.removeSource(src.id) else armed = true },
            size = 44.dp, iconSize = 18.dp, bg = Color.Transparent,
            tint = if (armed) Palette.heart else e.sub
        )
    }
}

/** 一个自定义音源脚本：名称 + 能力（支持的平台、音质）+ 初始化错误 + 一键更新（仅链接导入的）+ 启用开关 + 删除（点两次） */
@Composable
private fun ScriptRow(sc: LxScript, busy: Boolean, vm: AppViewModel) {
    val e = LocalEcho.current
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) { if (armed) { delay(3000); armed = false } }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                sc.name + if (sc.version.isNotBlank()) "  v${sc.version.removePrefix("v")}" else "",
                color = e.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (sc.error != null) {
                Text(sc.error, color = Palette.heart, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            } else if (sc.caps.isEmpty()) {
                Text("没有声明任何平台", color = e.sub, fontSize = 12.sp, maxLines = 1)
            } else sc.caps.forEach { (k, c) ->
                val name = c.name.ifBlank { LxPlat.labels[k] ?: k }
                val q = if (c.qualitys.isEmpty()) "" else "  " + c.qualitys.joinToString(" ")
                Text(name + q, color = e.sub, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (sc.url != null) {
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier.height(28.dp).pressable(0.94f) { if (!busy) vm.updateScript(sc.id) }
                        .clip(RoundedCornerShape(14.dp)).background(e.surface2).padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) { Text("一键更新", color = if (busy) e.sub else e.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
            }
        }
        EchoSwitch(sc.enabled, { vm.setScriptEnabled(sc.id, it) })
        CircleButton(
            Ic.Close, { if (armed) vm.removeScript(sc.id) else armed = true },
            size = 44.dp, iconSize = 18.dp, bg = Color.Transparent,
            tint = if (armed) Palette.heart else e.sub
        )
    }
}

/** 通用 Cookie：留空 = 不带 Cookie。点「保存」才生效 */
@Composable
private fun CookieRow(saved: String, onSave: (String) -> Unit) {
    val e = LocalEcho.current
    var text by remember(saved) { mutableStateOf(saved) }
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = text, onValueChange = { text = it.replace("\n", "") }, singleLine = true,
            textStyle = TextStyle(color = e.text, fontSize = 15.sp),
            cursorBrush = SolidColor(e.accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) Text("Cookie", color = e.sub, fontSize = 15.sp, maxLines = 1)
                    inner()
                }
            }
        )
        if (text.trim() != saved) {
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier.height(32.dp).pressable(0.94f) { onSave(text) }.clip(RoundedCornerShape(16.dp)).background(e.accent)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) { Text("保存", color = e.onAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
        }
    }
}



/** 昵称输入行：直接在行里编辑，改一个字存一次；留空 = 侧边栏不显示昵称 */
@Composable
private fun NameRow(name: String, onChange: (String) -> Unit) {
    val e = LocalEcho.current
    var text by remember { mutableStateOf(name) }
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("昵称", color = e.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        Spacer(Modifier.width(16.dp))
        BasicTextField(
            value = text,
            onValueChange = { text = it.take(24); onChange(text) },
            singleLine = true,
            textStyle = TextStyle(color = e.text, fontSize = 16.sp, textAlign = TextAlign.End),
            cursorBrush = SolidColor(e.accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterEnd) {
                    if (text.isEmpty()) Text("未设置", color = e.sub, fontSize = 16.sp, maxLines = 1, textAlign = TextAlign.End)
                    inner()
                }
            }
        )
    }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(LocalEcho.current.divider))
}

@Composable
private fun Row2(title: String, sub: String?, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit) {
    val e = LocalEcho.current
    Row(
        Modifier.fillMaxWidth().height(if (sub == null) 56.dp else 64.dp)
            .then(if (onClick != null) Modifier.pressable(0.98f) { onClick() } else Modifier)
            .padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = e.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, color = e.sub, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}
