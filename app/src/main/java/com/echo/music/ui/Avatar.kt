package com.echo.music.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.echo.music.AVATAR_FILE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 用户头像（设置里选的图）。rev = 0 表示没有头像；换头像时 rev 变化，自动重新加载 */
@Composable
fun rememberAvatar(rev: Int): ImageBitmap? {
    val ctx = LocalContext.current
    var bmp by remember(rev) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(rev) {
        bmp = if (rev <= 0) null else withContext(Dispatchers.IO) {
            runCatching {
                BitmapFactory.decodeFile(File(ctx.filesDir, AVATAR_FILE).path)?.asImageBitmap()
            }.getOrNull()
        }
    }
    return bmp
}

@Composable
fun AvatarImage(bitmap: ImageBitmap, modifier: Modifier = Modifier) {
    Image(bitmap, null, modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}
