package com.echo.music.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class Ic {
    Play, Pause, Next, Prev, Heart, HeartOutline, Search, Home, Menu, More,
    Back, Queue, Shuffle, Repeat, RepeatOne, Link, Note, Close, Settings, Chevron, Library, Check, Plus, Trash,
    Translate, Lyrics, VolLow, VolHigh, Output, Star, StarOutline
}

private val FILLED = setOf(Ic.Play, Ic.Pause, Ic.Next, Ic.Prev, Ic.Heart, Ic.Star)

private const val HEART =
    "M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"
private const val REPEAT =
    "M7 7h10a3 3 0 0 1 3 3v1 M17 17H7a3 3 0 0 1-3-3v-1 M15 4l3 3-3 3 M9 20l-3-3 3-3"

// 所有图标都画在 24×24 网格里，视觉中心严格居中
private fun data(k: Ic): String = when (k) {
    Ic.Play -> "M8.5 5.5 L18.5 12 L8.5 18.5 Z"
    Ic.Pause -> "M7.5 5.5 H10.5 V18.5 H7.5 Z M13.5 5.5 H16.5 V18.5 H13.5 Z"
    Ic.Next -> "M6 6.2 L15 12 L6 17.8 Z M16.5 6 H19 V18 H16.5 Z"
    Ic.Prev -> "M18 6.2 L9 12 L18 17.8 Z M7.5 6 H5 V18 H7.5 Z"
    Ic.Heart, Ic.HeartOutline -> HEART
    Ic.Search -> "M17 10.5 a6.5 6.5 0 1 1 -13 0 a6.5 6.5 0 1 1 13 0 Z M15.3 15.3 L20 20"
    Ic.Home -> "M4 11 L12 4.5 L20 11 M6 9.5 V19.5 H18 V9.5"
    Ic.Menu -> "M4 7 H20 M4 12 H15 M4 17 H20"
    Ic.More -> "M13.8 5.5 a1.8 1.8 0 1 1 -3.6 0 a1.8 1.8 0 1 1 3.6 0 Z " +
        "M13.8 12 a1.8 1.8 0 1 1 -3.6 0 a1.8 1.8 0 1 1 3.6 0 Z " +
        "M13.8 18.5 a1.8 1.8 0 1 1 -3.6 0 a1.8 1.8 0 1 1 3.6 0 Z"
    Ic.Back -> "M15 5 L8 12 L15 19"
    Ic.Queue -> "M4 7 H14 M4 12 H14 M4 17 H9 M18.5 16.5 V6.5 L21.5 7.5 M18.5 16.5 a2 2 0 1 1 -4 0 a2 2 0 1 1 4 0 Z"
    Ic.Shuffle -> "M3.5 7 H7 C11 7 13 17 17 17 H20 M3.5 17 H7 C11 17 13 7 17 7 H20 M17.5 4.5 L20.5 7 L17.5 9.5 M17.5 14.5 L20.5 17 L17.5 19.5"
    Ic.Repeat -> REPEAT
    Ic.RepeatOne -> "$REPEAT M11 10.8 L12.5 9.6 V14.4"
    Ic.Link -> "M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71 M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71"
    Ic.Note -> "M9 18 V6.5 L19 4.5 V16 M9 18 a2.5 2.5 0 1 1 -5 0 a2.5 2.5 0 1 1 5 0 Z M19 16 a2.5 2.5 0 1 1 -5 0 a2.5 2.5 0 1 1 5 0 Z"
    Ic.Close -> "M6 6 L18 18 M18 6 L6 18"
    Ic.Settings -> "M4 8H6.8 M11.2 8H20 M11.2 8 a2.2 2.2 0 1 1 -4.4 0 a2.2 2.2 0 1 1 4.4 0 Z M4 16H12.8 M17.2 16H20 M17.2 16 a2.2 2.2 0 1 1 -4.4 0 a2.2 2.2 0 1 1 4.4 0 Z"
    Ic.Chevron -> "M9 5 L16 12 L9 19"
    Ic.Library -> "M4 5 H9 V19 H4 Z M11 5 H16 V19 H11 Z M18 5 H20.5 V19 H18 Z"
    Ic.Check -> "M5 12.5 L10 17.5 L19 7"
    Ic.Plus -> "M12 5 V19 M5 12 H19"
    Ic.Trash -> "M4 7 H20 M9 7 V4.5 H15 V7 M6.5 7 L7.5 19.5 H16.5 L17.5 7 M10 11 V16 M14 11 V16"
    Ic.Translate -> "M4 5 H13 M8.5 3 V5 M6 5 C6.5 9 9 12 12.5 13.5 M11.5 5 C11 9 8.5 12 4.5 13.5 M12.5 21 L16.5 11 L20.5 21 M14 17.5 H19"
    Ic.Lyrics -> "M5 4 H19 a2 2 0 0 1 2 2 V15 a2 2 0 0 1 -2 2 H12 L7.5 21 V17 H5 a2 2 0 0 1 -2 -2 V6 a2 2 0 0 1 2 -2 Z M9.2 9 V11.6 M14.8 9 V11.6"
    Ic.VolLow -> "M4 10 H7.5 L12 6 V18 L7.5 14 H4 Z"
    Ic.VolHigh -> "M4 10 H7.5 L12 6 V18 L7.5 14 H4 Z M15.5 9 a4 4 0 0 1 0 6 M18.2 6.2 a8 8 0 0 1 0 11.6"
    Ic.Output -> "M7 17 H5 a2 2 0 0 1 -2 -2 V6 a2 2 0 0 1 2 -2 H19 a2 2 0 0 1 2 2 V15 a2 2 0 0 1 -2 2 H17 M12 14 L16.5 20.5 H7.5 Z"
    Ic.Star, Ic.StarOutline -> "M12 3.5 L14.6 9 L20.5 9.7 L16.1 13.8 L17.3 19.7 L12 16.8 L6.7 19.7 L7.9 13.8 L3.5 9.7 L9.4 9 Z"
}

@Composable
fun EIcon(
    kind: Ic,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    strokeWidth: Float = 2f,
) {
    val path = remember(kind) { PathParser().parsePathString(data(kind)).toPath() }
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension / 24f
        withTransform({ scale(s, s, pivot = Offset.Zero) }) {
            if (kind == Ic.More) {
                drawPath(path, tint)
            } else if (kind in FILLED) {
                drawPath(path, tint)
                // 描边 1.6 让所有拐角变成圆角（几何绝对圆滑）
                drawPath(path, tint, style = Stroke(1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            } else {
                drawPath(path, tint, style = Stroke(strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
