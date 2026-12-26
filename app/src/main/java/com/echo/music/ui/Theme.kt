package com.echo.music.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** 全局配色。深色是标准形态；浅色只换背景与文字对比色，组件形状/尺寸/动效完全一致 */
@Immutable
class EchoColors(
    val dark: Boolean,
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val text: Color,
    val sub: Color,
    val accent: Color,
    val onAccent: Color,
    val divider: Color,
)

private fun target(dark: Boolean) = if (dark) EchoColors(
    true, Color(0xFF0A0A0C), Color(0xFF1C1C1E), Color(0xFF2C2C2E), Color.White,
    Color(0xFF8E8E93), Color(0xFF7DD3FC), Color(0xFF06222E), Color.White.copy(alpha = 0.08f)
) else EchoColors(
    false, Color(0xFFF2F2F7), Color.White, Color(0xFFE5E5EA), Color(0xFF111114),
    Color(0xFF6E6E73), Color(0xFF0A84C8), Color.White, Color.Black.copy(alpha = 0.08f)
)

val LocalEcho = staticCompositionLocalOf { target(true) }

@Composable
private fun animatedEcho(dark: Boolean): EchoColors {
    val t = target(dark)
    val spec = Springs.smooth<Color>()
    val bg by animateColorAsState(t.bg, spec, label = "bg")
    val surface by animateColorAsState(t.surface, spec, label = "surface")
    val surface2 by animateColorAsState(t.surface2, spec, label = "surface2")
    val text by animateColorAsState(t.text, spec, label = "text")
    val sub by animateColorAsState(t.sub, spec, label = "sub")
    val accent by animateColorAsState(t.accent, spec, label = "accent")
    val onAccent by animateColorAsState(t.onAccent, spec, label = "onAccent")
    val divider by animateColorAsState(t.divider, spec, label = "divider")
    // 只有动画值真的变化时才产生新实例，避免整棵树无谓重组
    return remember(dark, bg, surface, surface2, text, sub, accent, onAccent, divider) {
        EchoColors(dark, bg, surface, surface2, text, sub, accent, onAccent, divider)
    }
}

@Composable
fun EchoTheme(dark: Boolean, content: @Composable () -> Unit) {
    val colors = animatedEcho(dark)
    CompositionLocalProvider(LocalEcho provides colors) {
        MaterialTheme(
            colorScheme = if (dark) darkColorScheme(primary = colors.accent, background = colors.bg, surface = colors.surface)
            else lightColorScheme(primary = colors.accent, background = colors.bg, surface = colors.surface),
            content = content
        )
    }
}
