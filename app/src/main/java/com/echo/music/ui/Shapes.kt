package com.echo.music.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * 苹果那种「连续曲率」圆角矩形（squircle）：普通圆角是 1/4 圆弧直接接直线，曲率在接点处突变，看起来「硬」；
 * 这里每个角用一段三次贝塞尔曲线，从离角 radius × (1 + smooth) 的地方就开始慢慢弯，曲率是渐变的，所以更圆润、更像 iOS 的卡片 / 图标。
 * 圆角太大放不下时（卡片很矮）自动收小到不超过高 / 宽的一半。
 */
class ContinuousRoundedShape(private val radius: Dp, private val smooth: Float = 0.5f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width
        val h = size.height
        val r = with(density) { radius.toPx() }
        val m = minOf(r * (1f + smooth), w / 2f, h / 2f)     // 每个角过渡段的长度
        val k = m * 0.111f                                    // 控制点离角的距离：越小角越「紧」，0.111 时最接近苹果的曲线
        val p = Path().apply {
            moveTo(m, 0f)
            lineTo(w - m, 0f)
            cubicTo(w - k, 0f, w, k, w, m)
            lineTo(w, h - m)
            cubicTo(w, h - k, w - k, h, w - m, h)
            lineTo(m, h)
            cubicTo(k, h, 0f, h - k, 0f, h - m)
            lineTo(0f, m)
            cubicTo(0f, k, k, 0f, m, 0f)
            close()
        }
        return Outline.Generic(p)
    }
}
