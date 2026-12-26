package com.echo.music

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.ui.LocalEcho
import com.echo.music.ui.Palette
import com.echo.music.ui.Spinner
import com.echo.music.ui.blockTouches
import com.echo.music.ui.lerpF
import com.echo.music.ui.pressable
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/**
 * 添加音乐链接：一次一个链接或网址。
 * 背景：72dp 超强高斯模糊 + 近乎不透明的着色，底下任何内容（含抽屉/小卡/底栏）都透不出来。
 */
@Composable
fun ImportLinkDialog(
    open: Boolean,
    busy: Boolean,
    hazeState: HazeState,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val e = LocalEcho.current
    val frac = remember { Animatable(0f) }
    LaunchedEffect(open) { frac.animateTo(if (open) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 400f)) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(open) { if (!open) text = "" }
    if (!open && frac.value < 0.005f) return
    BackHandler(enabled = open && !busy) { onDismiss() }

    val shape = RoundedCornerShape(36.dp)
    val base = if (e.dark) Color(0xFF141416) else Color(0xFFF7F7FA)

    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = (0.55f * frac.value).coerceIn(0f, 0.55f)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { if (!busy) onDismiss() }
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    val s = lerpF(0.9f, 1f, frac.value)
                    scaleX = s; scaleY = s
                    alpha = frac.value.coerceIn(0f, 1f)
                }
                .clip(shape)
                .hazeEffect(state = hazeState) {
                    blurRadius = 72.dp
                    noiseFactor = 0.05f
                    tints = listOf(HazeTint(base.copy(alpha = 0.86f)))
                }
                .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.White.copy(alpha = 0.05f))), shape)
                .blockTouches()
                .padding(20.dp)
        ) {
            Text("添加音乐链接", color = e.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Spacer(Modifier.height(16.dp))
            // 同心圆角：36 − 20 = 16
            Box(
                Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp))
                    .background(e.text.copy(alpha = 0.08f)).padding(horizontal = 18.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                BasicTextField(
                    value = text, onValueChange = { text = it.replace("\n", "") }, enabled = !busy, singleLine = true,
                    textStyle = TextStyle(color = e.text, fontSize = 15.sp),
                    cursorBrush = SolidColor(e.accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (!busy && text.isNotBlank()) onConfirm(text) }),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (text.isEmpty()) Text("https://", color = e.sub.copy(alpha = 0.8f), fontSize = 15.sp, maxLines = 1)
                            inner()
                        }
                    }
                )
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.weight(1f).height(52.dp).pressable(0.92f, enabled = !busy) { onDismiss() }
                        .clip(RoundedCornerShape(26.dp)).background(e.text.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) { Text("取消", color = e.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                Box(
                    Modifier.weight(1.4f).height(52.dp)
                        .pressable(0.92f, haptic = true, enabled = !busy && text.isNotBlank()) { onConfirm(text) }
                        .clip(RoundedCornerShape(26.dp))
                        .background(e.accent.copy(alpha = if (busy || text.isBlank()) 0.45f else 1f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (busy) Spinner(e.onAccent, Modifier.size(22.dp))
                    else Text("添加", color = e.onAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}
