package com.echo.music

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.Inflater

/**
 * 歌词来源优先级：
 *   ① 内嵌标签（ID3v2 USLT/SYLT、FLAC VorbisComment、MP4 ©lyr、OGG/Opus）
 *   ② 同名外挂文件（.lrc .ttml .srt .qrc .krc .vtt .txt；songname.zh.lrc 这样的译文文件；支持 GBK）
 *   ③ 在线：只针对靠音源脚本播放的曲目——先按平台歌曲 ID 去 amll-ttml-db（jsDelivr CDN）找 TTML（逐字 + 译文），没有再取平台歌词；本地歌曲不联网匹配
 */
object LyricSources {

    suspend fun load(ctx: Context, t: Track): List<LyricLine> = withContext(Dispatchers.IO) {
        if (t.local) {
            runCatching { embedded(ctx, t) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
            return@withContext runCatching { sidecar(ctx, t) }.getOrNull().orEmpty()
        }
        runCatching { online(t) }.getOrDefault(emptyList())
    }

    // ───────────────────────────── ① 内嵌
    private class ChannelSource(private val ch: FileChannel) : ByteSource {
        override val size: Long = ch.size()
        override fun read(pos: Long, len: Int): ByteArray {
            if (pos < 0 || pos >= size || len <= 0) return ByteArray(0)
            val bb = ByteBuffer.allocate(minOf(len.toLong(), size - pos).toInt())
            var p = pos
            while (bb.hasRemaining()) { val n = ch.read(bb, p); if (n <= 0) break; p += n }
            return bb.array().copyOf(bb.position())
        }
    }

    private fun embedded(ctx: Context, t: Track): List<LyricLine> {
        val pfd = ctx.contentResolver.openFileDescriptor(Uri.parse(t.url), "r") ?: return emptyList()
        val text = pfd.use { p ->
            java.io.FileInputStream(p.fileDescriptor).use { fis -> EmbeddedLyrics.read(ChannelSource(fis.channel)) }
        } ?: return emptyList()
        return LyricParser.parse(text)
    }

    // ───────────────────────────── ② 外挂文件
    private val exts = listOf("ttml", "qrc", "krc", "lrc", "vtt", "srt", "txt")
    private val transTags = setOf("zh", "zh-cn", "zh-tw", "zh-hans", "zh-hant", "cn", "chs", "cht", "tr", "trans", "translation", "tl", "en", "ja")
    private val romanTags = setOf("roman", "romaji", "rom", "pinyin", "romanization", "roma")

    private fun readText(f: File): String {
        val b = f.readBytes()
        if (isEncryptedKrc(b)) return runCatching { decodeKrcBytes(b) }.getOrDefault("")
        val utf8 = String(b, Charsets.UTF_8)
        return (if (utf8.contains('�')) String(b, Charset.forName("GBK")) else utf8).trimStart('﻿')
    }

    private fun sidecar(ctx: Context, t: Track): List<LyricLine> {
        val uri = Uri.parse(t.url)
        val path = ctx.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: return emptyList()
        val audio = File(path)
        val dir = audio.parentFile ?: return emptyList()
        val base = audio.nameWithoutExtension
        val files = dir.listFiles()?.filter { it.isFile && it.name.startsWith("$base.", ignoreCase = true) } ?: return emptyList()
        // 主歌词：base.ext
        var main: List<LyricLine> = emptyList()
        for (e in exts) {
            val f = files.firstOrNull { it.name.equals("$base.$e", ignoreCase = true) } ?: continue
            main = LyricParser.parse(readText(f), e)
            if (main.isNotEmpty()) break
        }
        // 译文 / 音译：base.<tag>.ext
        for (f in files) {
            val mid = f.name.substring(base.length + 1).substringBeforeLast('.', "").lowercase()
            val ext = f.extension.lowercase()
            if (mid.isEmpty() || ext !in exts) continue
            val extra = runCatching { LyricParser.parse(readText(f), ext) }.getOrDefault(emptyList())
            if (extra.isEmpty()) continue
            when {
                mid in romanTags -> main = LyricParser.mergeExtra(main, extra, asRoman = true)
                mid in transTags -> main = LyricParser.mergeExtra(main, extra)
            }
        }
        return main
    }

    // ───────────────────────────── ③ 在线
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

    private fun httpText(url: String, headers: Map<String, String> = emptyMap()): String? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        c.setRequestProperty("User-Agent", UA)
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (c.responseCode !in 200..299) { c.disconnect(); return@runCatching null }
        val s = c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        c.disconnect(); s
    }.getOrNull()

    /** amll-ttml-db 在 GitHub 上换过组织名，两个都试；每个平台一个文件夹，文件名 = 平台歌曲 ID */
    private val ttmlRepos = listOf("amll-dev/amll-ttml-db", "Steve-xmh/amll-ttml-db")

    private fun ttmlFromDb(folder: String, id: String): List<LyricLine> {
        for (repo in ttmlRepos) {
            val body = httpText("https://cdn.jsdelivr.net/gh/$repo@main/$folder/$id.ttml") ?: continue
            val lines = LyricParser.parse(body, "ttml")
            if (lines.isNotEmpty()) return lines
        }
        return emptyList()
    }

    private fun online(t: Track): List<LyricLine> {
        val id = t.platId ?: return emptyList()
        return when (t.plat) {
            // TTML 数据库（只有 wy / tx 有）→ 没有再取平台歌词
            "wy" -> ttmlFromDb("ncm-lyrics", id).ifEmpty { id.toLongOrNull()?.let { wyLyrics(it) } ?: emptyList() }
            "tx" -> ttmlFromDb("qq-lyrics", id).ifEmpty { Catalog.lyrics(t) }
            else -> emptyList()
        }
    }

    /** wy：优先逐字歌词（yrc），没有用 LRC；译文（tlyric）和音译（romalrc）按时间对齐 */
    private fun wyLyrics(id: Long): List<LyricLine> {
        val j = Catalog.wyLyricJson(id)
        fun text(key: String) = j.optJSONObject(key)?.optString("lyric").orEmpty()
        var main = LyricParser.parse(text("yrc")).takeIf { it.isNotEmpty() } ?: LyricParser.parse(text("lrc"))
        if (main.isEmpty()) return main
        text("tlyric").takeIf { it.isNotBlank() }?.let { main = LyricParser.mergeExtra(main, LyricParser.parse(it)) }
        text("romalrc").takeIf { it.isNotBlank() }?.let { main = LyricParser.mergeExtra(main, LyricParser.parse(it), asRoman = true) }
        return main
    }

    // ---- KRC 文件（酷狗的加密歌词）：前 4 字节是 "krc1"，后面 XOR 16 字节密钥再 zlib 解压
    private val krcKey = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)

    fun isEncryptedKrc(b: ByteArray) =
        b.size > 4 && b[0] == 'k'.code.toByte() && b[1] == 'r'.code.toByte() && b[2] == 'c'.code.toByte() && b[3] == '1'.code.toByte()

    fun decodeKrcBytes(raw: ByteArray): String {
        require(raw.size > 4) { "KRC 太短" }
        val x = ByteArray(raw.size - 4) { i -> (raw[i + 4].toInt() xor krcKey[i % 16]).toByte() }
        val inf = Inflater()
        inf.setInput(x)
        val bos = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
            bos.write(buf, 0, n)
        }
        inf.end()
        return String(bos.toByteArray(), Charsets.UTF_8).trimStart('\uFEFF')
    }
}
