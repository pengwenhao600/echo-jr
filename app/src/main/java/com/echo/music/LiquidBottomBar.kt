package com.echo.music

import com.echo.music.holiday.BarShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.music.glass.LiquidBottomTab
import com.echo.music.glass.LiquidBottomTabs
import com.echo.music.ui.EIcon
import com.echo.music.ui.Ic
import com.echo.music.ui.LocalEcho
import com.kyant.backdrop.Backdrop

/** 底栏整体高度（和 glass/LiquidBottomTabs 里的 64dp 一致；MainActivity 的底栏占位都用它） */
val BottomBarHeight = 64.dp

/** 底栏宽度占屏幕的比例（上面的小播放卡跟它同宽） */
const val BAR_WIDTH_FRACTION = 0.80f

private class Tab(val screen: Screen, val label: String, val icon: Ic)

private val TABS = listOf(
    Tab(Screen.Home, "首页", Ic.Home),
    Tab(Screen.Search, "搜索", Ic.Search),
    Tab(Screen.Library, "音乐库", Ic.Library),
    Tab(Screen.Player, "播放", Ic.Note),
)

/**
 * 底栏：直接用 Kyant0/AndroidLiquidGlass 官方的 LiquidBottomTabs（见 glass/ 目录），
 * 大小和原来的胶囊一样（高 64dp，宽 80%）。这里只负责放图标和文字。
 */
@Composable
fun LiquidBottomBar(
    selected: Screen,
    backdrop: Backdrop,
    onSelect: (Screen) -> Unit,
    modifier: Modifier = Modifier,
    onBounds: (Rect) -> Unit = {},
    shape: BarShape? = null,
) {
    val haptic = LocalHapticFeedback.current
    val selectedIndex = TABS.indexOfFirst { it.screen == selected }.coerceAtLeast(0)
    val indexNow by rememberUpdatedState(selectedIndex)
    val indexProvider = remember { { indexNow } }
    val ink = if (LocalEcho.current.dark) Color.White else Color.Black

    LiquidBottomTabs(
        selectedTabIndex = indexProvider,
        onTabSelected = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onSelect(TABS[it].screen)
        },
        backdrop = backdrop,
        barShape = shape,
        tabsCount = TABS.size,
        modifier = modifier.fillMaxWidth(BAR_WIDTH_FRACTION).onGloballyPositioned { onBounds(it.boundsInRoot()) },
        onReselect = { onSelect(TABS[it].screen) },
    ) {
        TABS.forEach { tab ->
            LiquidBottomTab({ onSelect(tab.screen) }) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { EIcon(tab.icon, ink, size = 22.dp) }
                Text(tab.label, color = ink, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
