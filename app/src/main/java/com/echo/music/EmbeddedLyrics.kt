package com.echo.music

import java.nio.charset.Charset

/** 随机读取的字节来源（本地文件、ByteArray 都可以实现） */
interface ByteSource {
    val size: Long
    /** 越过文件末尾时返回更短的数组；pos >= size 时返回空数组 */
    fun read(pos: Long, len: Int): ByteArray
}

class ArraySource(private val data: ByteArray) : ByteSource {
    override val size: Long get() = data.size.toLong()
    override fun read(pos: Long, len: Int): ByteArray {
        if (pos < 0 || pos >= data.size || len <= 0) return ByteArray(0)
        val end = minOf(data.size.toLong(), pos + len).toInt()
        return data.copyOfRange(pos.toInt(), end)
    }
}

/**
 * 读取音频文件内嵌歌词（纯 Kotlin）：
 * ID3v2 的 USLT / SYLT、FLAC 的 VorbisComment、MP4 的 ©lyr、OGG（Vorbis / Opus）的注释。
 * 同步歌词（SYLT / SYNCEDLYRICS）优先；SYLT 会转成 LRC 文本。返回的文本由 LyricParser 再解析。
 */
object EmbeddedLyrics {
    private const val MAX_TAG = 16L * 1024 * 1024
    private const val MAX_OGG_COMMENT = 20 * 1024 * 1024

    fun read(src: ByteSource): String? = runCatching {
        val head = src.read(0, 12)
        if (head.size < 8) return@runCatching null
        when {
            head.startsWith("ID3") -> {
                val (res, tagEnd) = readId3(src)
                res ?: if (src.read(tagEnd, 4).startsWith("fLaC")) readFlac(src, tagEnd + 4) else null
            }
            head.startsWith("fLaC") -> readFlac(src, 4)
            head.startsWith("OggS") -> readOgg(src)
            head.size >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> readMp4(src)
            else -> null
        }?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun ByteArray.startsWith(s: String): Boolean =
        size >= s.length && s.indices.all { this[it] == s[it].code.toByte() }

    // ───────────────────────────── ID3v2
    private fun syncsafe(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0x7F) shl 21) or ((b[o + 1].toInt() and 0x7F) shl 14) or
            ((b[o + 2].toInt() and 0x7F) shl 7) or (b[o + 3].toInt() and 0x7F)

    private fun be32(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    private fun le32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    /** 返回 (歌词, ID3 标签结束位置) */
    private fun readId3(src: ByteSource): Pair<String?, Long> {
        val h = src.read(0, 10)
        if (h.size < 10) return null to 0L
        val ver = h[3].toInt()
        val flags = h[5].toInt()
        val size = syncsafe(h, 6).toLong()
        val end = 10 + size
        if (ver !in 2..4 || size <= 0 || size > MAX_TAG) return null to end.coerceAtLeast(10)
        var tag = src.read(10, size.toInt())
        if ((flags and 0x80) != 0 && ver < 4) tag = unsync(tag)   // 整个标签做了 unsynchronisation
        var p = 0
        if ((flags and 0x40) != 0 && ver >= 3 && tag.size >= 4) {   // 扩展头
            val ext = if (ver == 4) syncsafe(tag, 0) else be32(tag, 0) + 4
            if (ext in 1..tag.size) p = ext
        }
        val idLen = if (ver == 2) 3 else 4
        val hdr = if (ver == 2) 6 else 10
        var synced: String? = null
        var unsynced: String? = null
        while (p + hdr <= tag.size) {
            if (tag[p].toInt() == 0) break
            val id = String(tag, p, idLen, Charsets.ISO_8859_1)
            val fsz = when (ver) {
                2 -> ((tag[p + 3].toInt() and 0xFF) shl 16) or ((tag[p + 4].toInt() and 0xFF) shl 8) or (tag[p + 5].toInt() and 0xFF)
                3 -> be32(tag, p + 4)
                else -> syncsafe(tag, p + 4)
            }
            if (fsz < 0 || p + hdr + fsz > tag.size) break
            var data = tag.copyOfRange(p + hdr, p + hdr + fsz)
            if (ver == 4) {
                val ff = tag[p + 9].toInt()
                if ((ff and 0x01) != 0 && data.size >= 4) data = data.copyOfRange(4, data.size)  // data length indicator
                if ((ff and 0x02) != 0) data = unsync(data)
            }
            when (id) {
                "USLT", "ULT" -> if (unsynced == null) unsynced = parseUslt(data)
                "SYLT", "SLT" -> if (synced == null) synced = parseSylt(data)
            }
            p += hdr + fsz
        }
        return (synced ?: unsynced) to end
    }

    private fun unsync(b: ByteArray): ByteArray {
        val o = java.io.ByteArrayOutputStream(b.size)
        var i = 0
        while (i < b.size) {
            o.write(b[i].toInt())
            if (b[i] == 0xFF.toByte() && i + 1 < b.size && b[i + 1] == 0.toByte()) i++
            i++
        }
        return o.toByteArray()
    }

    private fun charsetOf(enc: Int): Charset = when (enc) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }

    /** 找到编码对应的终止符位置（返回终止符起点；找不到返回 -1） */
    private fun findTerm(b: ByteArray, from: Int, enc: Int): Int {
        if (enc == 1 || enc == 2) {
            var i = from
            while (i + 1 < b.size) { if (b[i].toInt() == 0 && b[i + 1].toInt() == 0) return i; i += 2 }
            return -1
        }
        for (i in from until b.size) if (b[i].toInt() == 0) return i
        return -1
    }

    private fun decode(b: ByteArray, from: Int, to: Int, enc: Int): String {
        if (to <= from) return ""
        val part = b.copyOfRange(from, to)
        var cs = charsetOf(enc)
        if (enc == 1 && part.size >= 2) {      // 手动处理 BOM，兼容小端 BOM
            val le = part[0] == 0xFF.toByte() && part[1] == 0xFE.toByte()
            val be = part[0] == 0xFE.toByte() && part[1] == 0xFF.toByte()
            cs = if (le) Charsets.UTF_16LE else Charsets.UTF_16BE
            return String(part, if (le || be) 2 else 0, part.size - if (le || be) 2 else 0, cs).trimEnd('\u0000')
        }
        return String(part, cs).trimEnd('\u0000')
    }

    private fun parseUslt(d: ByteArray): String? {
        if (d.size < 5) return null
        val enc = d[0].toInt() and 0xFF
        val term = findTerm(d, 4, enc)
        if (term < 0) return null
        val start = term + if (enc == 1 || enc == 2) 2 else 1
        return decode(d, start, d.size, enc).takeIf { it.isNotBlank() }
    }

    private fun parseSylt(d: ByteArray): String? {
        if (d.size < 7) return null
        val enc = d[0].toInt() and 0xFF
        val tsFormat = d[4].toInt() and 0xFF
        if (tsFormat != 2) return null
        val tl = if (enc == 1 || enc == 2) 2 else 1
        val dt = findTerm(d, 6, enc)
        if (dt < 0) return null
        var p = dt + tl
        val items = ArrayList<Pair<String, Long>>()
        while (p < d.size) {
            val t = findTerm(d, p, enc)
            if (t < 0 || t + tl + 4 > d.size) break
            val text = decode(d, p, t, enc)
            val time = be32(d, t + tl).toLong() and 0xFFFFFFFFL
            items += text to time
            p = t + tl + 4
        }
        if (items.isEmpty()) return null
        val lines = ArrayList<Pair<Long, String>>()
        if (items.any { it.first.contains('\n') }) {
            // 逐字：遇到换行才换行，行首时间 = 该行第一个字的时间
            var lineStart = -1L
            val sb = StringBuilder()
            for ((txt, time) in items) {
                var first = true
                for (seg in txt.split('\n')) {
                    if (!first) { lines += lineStart to sb.toString(); sb.clear(); lineStart = -1L }
                    first = false
                    if (seg.isNotEmpty()) { if (lineStart < 0) lineStart = time; sb.append(seg) }
                }
            }
            if (sb.isNotEmpty()) lines += lineStart to sb.toString()
        } else {
            for ((txt, time) in items) lines += time to txt
        }
        return lines.filter { it.first >= 0 && it.second.isNotBlank() }.joinToString("\n") { (t, s) ->
            val cs = t / 10
            "[%02d:%02d.%02d]%s".format(cs / 6000, (cs / 100) % 60, cs % 100, s.trim())
        }.ifBlank { null }
    }

    // ───────────────────────────── Vorbis 注释（FLAC / OGG 共用）
    private fun parseVorbisComments(b: ByteArray, from: Int): String? {
        var p = from
        if (p + 4 > b.size) return null
        val vlen = le32(b, p); if (vlen < 0 || p + 4L + vlen > b.size) return null
        p += 4 + vlen
        if (p + 4 > b.size) return null
        val n = le32(b, p); p += 4
        var synced: String? = null
        var plain: String? = null
        var i = 0
        while (i < n && p + 4 <= b.size) {
            val l = le32(b, p); p += 4
            if (l < 0 || p.toLong() + l > b.size) break
            val kv = String(b, p, l, Charsets.UTF_8)
            p += l
            val eq = kv.indexOf('=')
            if (eq > 0) {
                val key = kv.substring(0, eq).trim().uppercase()
                val v = kv.substring(eq + 1)
                when (key) {
                    "SYNCEDLYRICS" -> if (synced == null && v.isNotBlank()) synced = v
                    "LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS", "LYRICS:", "USLT" -> if (plain == null && v.isNotBlank()) plain = v
                }
            }
            i++
        }
        return synced ?: plain
    }

    // ───────────────────────────── FLAC
    private fun readFlac(src: ByteSource, start: Long): String? {
        var pos = start
        repeat(256) {
            val h = src.read(pos, 4)
            if (h.size < 4) return null
            val last = (h[0].toInt() and 0x80) != 0
            val type = h[0].toInt() and 0x7F
            val len = ((h[1].toInt() and 0xFF) shl 16) or ((h[2].toInt() and 0xFF) shl 8) or (h[3].toInt() and 0xFF)
            if (type == 4 && len in 8..MAX_OGG_COMMENT) {
                val body = src.read(pos + 4, len)
                if (body.size == len) parseVorbisComments(body, 0)?.let { return it }
            }
            if (last) return null
            pos += 4L + len
            if (pos >= src.size) return null
        }
        return null
    }

    // ───────────────────────────── OGG（Vorbis / Opus）
    private fun readOgg(src: ByteSource): String? {
        var pos = 0L
        val cur = java.io.ByteArrayOutputStream()
        var packets = 0
        var total = 0
        while (pos + 27 <= src.size) {
            val h = src.read(pos, 27)
            if (h.size < 27 || !h.startsWith("OggS")) return null
            val nseg = h[26].toInt() and 0xFF
            val segs = src.read(pos + 27, nseg)
            if (segs.size < nseg) return null
            var dataPos = pos + 27 + nseg
            var seg = 0
            while (seg < nseg) {
                // 把连续的 255 累加成一个 lacing 段
                var chunk = 0
                var more = true
                while (seg < nseg && more) {
                    val v = segs[seg].toInt() and 0xFF
                    chunk += v; seg++
                    if (v < 255) more = false
                }
                total += chunk
                if (total > MAX_OGG_COMMENT) return null
                if (packets == 1) {                       // 注释包：读出来
                    val part = src.read(dataPos, chunk)
                    if (part.size < chunk) return null
                    cur.write(part)
                }
                dataPos += chunk
                if (!more) {
                    if (packets == 1) {
                        val b = cur.toByteArray()
                        return when {
                            b.startsWith("OpusTags") -> parseVorbisComments(b, 8)
                            b.size > 7 && b[0].toInt() == 3 && String(b, 1, 6, Charsets.ISO_8859_1) == "vorbis" -> parseVorbisComments(b, 7)
                            else -> null
                        }
                    }
                    packets++
                }
            }
            pos = dataPos
            if (packets >= 2) return null
        }
        return null
    }

    // ───────────────────────────── MP4 / M4A
    private fun readMp4(src: ByteSource): String? = findLyr(src, 0, src.size, 0)

    private fun findLyr(src: ByteSource, from: Long, to: Long, depth: Int): String? {
        if (depth > 6) return null
        var pos = from
        while (pos + 8 <= to) {
            val h = src.read(pos, 16)
            if (h.size < 8) return null
            var size = be32(h, 0).toLong() and 0xFFFFFFFFL
            val type = String(h, 4, 4, Charsets.ISO_8859_1)
            var hdr = 8
            if (size == 1L) {
                if (h.size < 16) return null
                size = (be32(h, 8).toLong() and 0xFFFFFFFFL shl 32) or (be32(h, 12).toLong() and 0xFFFFFFFFL)
                hdr = 16
            } else if (size == 0L) size = to - pos
            if (size < hdr || pos + size > to) { if (pos + size > to && size >= hdr) size = to - pos else return null }
            val body = pos + hdr
            val end = pos + size
            when (type) {
                "moov", "udta", "ilst" -> findLyr(src, body, end, depth + 1)?.let { return it }
                "meta" -> findLyr(src, body + 4, end, depth + 1)?.let { return it }
                "©lyr" -> {
                    // 子原子 data：8 字节头 + 1 版本 + 3 标志 + 4 语言
                    var q = body
                    while (q + 16 <= end) {
                        val dh = src.read(q, 16)
                        if (dh.size < 16) return null
                        val dsz = be32(dh, 0).toLong() and 0xFFFFFFFFL
                        if (dsz < 16 || q + dsz > end) return null
                        if (String(dh, 4, 4, Charsets.ISO_8859_1) == "data") {
                            val len = (dsz - 16).toInt()
                            if (len <= 0 || len > MAX_TAG) return null
                            val txt = src.read(q + 16, len)
                            return String(txt, Charsets.UTF_8).trimEnd('\u0000')
                        }
                        q += dsz
                    }
                }
            }
            if (end <= pos) return null
            pos = end
        }
        return null
    }
}
