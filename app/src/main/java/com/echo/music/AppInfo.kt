package com.echo.music

/** 设置页「构建者 / 关于」里显示的文字，改这里即可 */
object AppInfo {
    /** 节日效果仓库（公开的 GitHub 仓库，填「用户名/仓库名」）。打包前填好，装上的人就不用自己设置 */
    const val HOLIDAY_REPO = "pengwenhao600/echo-jr"

    const val BUILDER = "Echo Studio × Claude"
    const val ABOUT = "Echo 是一款纯原生 Android 沉浸式音乐播放器。界面基于 Jetpack Compose，音频引擎为 Media3 ExoPlayer，毛玻璃由 Haze 提供，所有交互均使用物理弹簧动画。"
    const val LIBS = "Jetpack Compose · Media3 ExoPlayer · Haze · AndroidX Palette"
}
