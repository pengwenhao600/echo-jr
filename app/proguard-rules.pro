# ---------- 通用 ----------
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, SourceFile, LineNumberTable
-keep class kotlin.Metadata { *; }
-dontwarn kotlinx.coroutines.**

# ---------- Jetpack Compose ----------
-dontwarn androidx.compose.**
-keep class androidx.compose.runtime.** { *; }
-keepclassmembers class androidx.compose.ui.platform.AndroidCompositionLocals_androidKt { *; }

# ---------- Media3 / ExoPlayer ----------
-dontwarn androidx.media3.**
-keep class androidx.media3.common.** { *; }
-keep class androidx.media3.exoplayer.ExoPlayer { *; }
-keep class androidx.media3.exoplayer.ExoPlayerImpl { *; }
-keep interface androidx.media3.** { *; }
-keepclassmembers class * implements androidx.media3.common.Player$Listener { *; }

# ---------- Haze ----------
-dontwarn dev.chrisbanes.haze.**
-keep class dev.chrisbanes.haze.** { *; }

# ---------- Palette ----------
-keep class androidx.palette.graphics.** { *; }

# ---------- 项目数据模型 ----------
-keep class com.echo.music.Track { *; }
-keep class com.echo.music.LyricLine { *; }
-keep class com.echo.music.LyricWord { *; }
-keep class com.echo.music.AppUiState { *; }

# ---------- QuickJS（JNI 按名字回调，不能混淆）+ 暴露给脚本的宿主接口 ----------
-keep class app.cash.quickjs.** { *; }
-keep interface com.echo.music.LxHost { *; }
-keep class com.echo.music.LxHostImpl { *; }

# ---------- 去掉 release 日志 ----------
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
}
