package com.echo.music.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.echo.music.LinkImporter
import com.echo.music.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 封面懒加载 + 内存缓存。
 *  - 本地音乐：先取文件内嵌封面，取不到再用系统缩略图 / 专辑图
 *  - 在线音乐：下载 coverUrl
 * 列表滚动到哪、加载到哪；缓存按字节限制，不会因为曲目很多而吃光内存。
 */
object CoverLoader {
    private const val MAX_PX = 512
    private val cache = object : LruCache<String, ImageBitmap>(40 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val failed = HashSet<String>()
    private val gate = Semaphore(4)

    fun cached(id: String): ImageBitmap? = cache.get(id)

    suspend fun load(ctx: Context, t: Track): ImageBitmap? {
        cache.get(t.id)?.let { return it }
        if (synchronized(failed) { t.id in failed }) return null
        val app = ctx.applicationContext
        val bmp = gate.withPermit {
            withContext(Dispatchers.IO) {
                runCatching { if (t.local) loadLocal(app, t) else t.coverUrl?.let { LinkImporter.fetchBitmap(it) } }.getOrNull()
            }
        }?.let { scaleDown(it) }
        if (bmp == null) { synchronized(failed) { failed += t.id }; return null }
        val img = bmp.asImageBitmap()
        cache.put(t.id, img)
        return img
    }

    private fun scaleDown(b: Bitmap): Bitmap {
        val m = maxOf(b.width, b.height)
        if (m <= MAX_PX) return b
        val f = MAX_PX.toFloat() / m
        return Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(1), (b.height * f).toInt().coerceAtLeast(1), true)
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= MAX_PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun loadLocal(ctx: Context, t: Track): Bitmap? {
        val uri = Uri.parse(t.url)
        // 1) 内嵌封面
        runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, uri)
                r.embeddedPicture?.let { decode(it) }
            } finally { r.release() }
        }.getOrNull()?.let { return it }
        // 2) 系统缩略图（Android 10+）
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { ctx.contentResolver.loadThumbnail(uri, Size(MAX_PX, MAX_PX), null) }.getOrNull()?.let { return it }
        }
        // 3) 专辑图
        if (t.localAlbumId > 0) {
            runCatching {
                val u = Uri.parse("content://media/external/audio/albumart/${t.localAlbumId}")
                ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()?.let { return it }
        }
        return null
    }
}
