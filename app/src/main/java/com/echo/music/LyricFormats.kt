package com.echo.music

/**
 * 歌词格式解析（纯 Kotlin，不依赖 Android）。自动识别：
 *  - LRC：标准 [mm:ss.xx]；一行多个时间戳；[offset:] 标签；同一时间戳的两行 = 原文 + 译文
 *  - 增强 LRC：<mm:ss.xx>（A2 扩展）、<毫秒,时长>（LX/KRC，相对本行开头）
 *  - QRC / KRC / YRC：行 [毫秒,时长]；字 文字(毫秒,时长)（绝对时间）或 <偏移,时长,0>文字（相对本行）
 *  - TTML：Apple Music / AMLL 风格，含 x-translation / x-roman 与嵌套 span，以及 iTunesMetadata 里的译文/音译
 *  - SRT / VTT：字幕式歌词；双语字幕第二行 = 译文
 *  - 纯文本：没有时间轴，timeMs = -1，不做任何时间补全
 */
object LyricParser {

    fun parse(raw: String, hint: String? = null): List<LyricLine> {
        val text = raw.trimStart('﻿').replace("\r\n", "\n").replace('\r', '\n')
        if (text.isBlank()) return emptyList()
        val ext = hint?.substringAfterLast('.', hint)?.lowercase()
        return runCatching {
            when {
                ext == "ttml" || looksTtml(text) -> parseTtml(text)
                ext == "srt" || ext == "vtt" || looksSubtitle(text) -> parseSubtitle(text)
                looksLrc(text) -> parseLrc(text)
                else -> parsePlain(text)
            }
        }.getOrDefault(emptyList())
    }

    // ------------------------------------------------------------------ 识别
    private fun looksTtml(t: String): Boolean {
        val head = t.take(3000)
        return Regex("""<tt[\s>]""", RegexOption.IGNORE_CASE).containsMatchIn(head) ||
            (head.trimStart().startsWith("<?xml") && head.contains("<p ", true))
    }

    private val timingArrow = Regex("""\d{1,2}:\d{2}(?::\d{2})?[.,]\d{1,3}\s*-->\s*\d{1,2}:\d{2}""")

    private fun looksSubtitle(t: String): Boolean =
        t.trimStart().startsWith("WEBVTT") || timingArrow.containsMatchIn(t.take(4000))

    private val tsRe = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val msPrefixRe = Regex("""^\[(\d+),(\d+)]""")

    private fun looksLrc(t: String): Boolean = tsRe.containsMatchIn(t) ||
        t.lineSequence().take(40).any { msPrefixRe.containsMatchIn(it.trim()) }

    // ------------------------------------------------------------------ 纯文本
    private fun parsePlain(t: String): List<LyricLine> =
        t.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { LyricLine(-1L, it) }

    // ------------------------------------------------------------------ LRC 家族
    private val offsetRe = Regex("""^\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val metaRe = Regex("""^\[[A-Za-z#]{1,12}:[^\]]*]\s*$""")
    private val a2Re = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
    private val angleMsRe = Regex("""<(\d+),(\d+)(?:,-?\d+)?>""")
    private val parenMsRe = Regex("""\((\d+),(\d+)(?:,-?\d+)?\)""")

    private fun tsMs(mm: String, ss: String, frac: String): Long =
        mm.toLong() * 60_000L + ss.toLong() * 1000L + (frac.padEnd(3, '0').take(3).toLongOrNull() ?: 0L)

    private class Raw(val start: Long, var end: Long, val text: String, val words: MutableList<LyricWord>, var tr: String? = null)

    private fun parseLrc(text: String): List<LyricLine> {
        var offset = 0L
        val raws = ArrayList<Raw>()
        for (line0 in text.lines()) {
            val l = line0.trim()
            if (l.isEmpty()) continue
            val om = offsetRe.find(l)
            if (om != null) { offset = om.groupValues[1].toLong(); continue }
            val mp = msPrefixRe.find(l)
            if (mp != null) {
                val start = mp.groupValues[1].toLong()
                val dur = mp.groupValues[2].toLong()
                raws += buildRaw(start, start + dur, l.substring(mp.range.last + 1), absoluteParen = true)
                continue
            }
            if (metaRe.matches(l) && !tsRe.containsMatchIn(l)) continue
            val times = ArrayList<Long>()
            var pos = 0
            while (true) {
                val m = tsRe.find(l, pos) ?: break
                if (m.range.first != pos) break
                times += tsMs(m.groupValues[1], m.groupValues[2], m.groupValues[3])
                pos = m.range.last + 1
            }
            if (times.isEmpty()) continue
            val body = l.substring(pos)
            for (t in times) raws += buildRaw(t, -1L, body, absoluteParen = false)
        }
        if (raws.isEmpty()) return emptyList()
        // 应用 offset：正数 = 歌词提前出现
        val shifted = if (offset == 0L) raws else raws.map { r ->
            Raw((r.start - offset).coerceAtLeast(0), if (r.end > 0) r.end - offset else r.end, r.text,
                r.words.map { w -> LyricWord((w.startMs - offset).coerceAtLeast(0), (w.endMs - offset).coerceAtLeast(0), w.text) }.toMutableList())
        }
        val sorted = shifted.sortedBy { it.start }       // 稳定排序
        return finish(sorted)
    }

    private fun buildRaw(start: Long, end: Long, body: String, absoluteParen: Boolean): Raw {
        val words = ArrayList<LyricWord>()
        val a2 = a2Re.findAll(body).toList()
        val ang = angleMsRe.findAll(body).toList()
        val par = if (absoluteParen) parenMsRe.findAll(body).toList() else emptyList()
        when {
            a2.isNotEmpty() -> {
                for ((i, m) in a2.withIndex()) {
                    val s = tsMs(m.groupValues[1], m.groupValues[2], m.groupValues[3])
                    val next = a2.getOrNull(i + 1)
                    val txt = body.substring(m.range.last + 1, next?.range?.first ?: body.length)
                    val e = next?.let { tsMs(it.groupValues[1], it.groupValues[2], it.groupValues[3]) } ?: -1L
                    words += LyricWord(s, e, txt)
                }
            }
            ang.isNotEmpty() -> {
                for ((i, m) in ang.withIndex()) {
                    val s = start + m.groupValues[1].toLong()
                    val e = s + m.groupValues[2].toLong()
                    val next = ang.getOrNull(i + 1)
                    words += LyricWord(s, e, body.substring(m.range.last + 1, next?.range?.first ?: body.length))
                }
            }
            par.isNotEmpty() && par[0].range.first == 0 -> {
                // YRC：(开始,时长,0)文字
                for ((i, m) in par.withIndex()) {
                    val s = m.groupValues[1].toLong()
                    val e = s + m.groupValues[2].toLong()
                    val next = par.getOrNull(i + 1)
                    words += LyricWord(s, e, body.substring(m.range.last + 1, next?.range?.first ?: body.length))
                }
            }
            par.isNotEmpty() -> {
                // QRC：文字(开始,时长)
                var prev = 0
                for (m in par) {
                    val s = m.groupValues[1].toLong()
                    val e = s + m.groupValues[2].toLong()
                    words += LyricWord(s, e, body.substring(prev, m.range.first))
                    prev = m.range.last + 1
                }
            }
        }
        val cleaned = words.filter { it.text.isNotEmpty() }.toMutableList()
        if (cleaned.isEmpty()) {
            val plain = body.replace(a2Re, "").replace(angleMsRe, "").trim()
            return Raw(start, end, plain, ArrayList())
        }
        cleaned[0] = cleaned[0].copy(text = cleaned[0].text.trimStart())
        cleaned[cleaned.lastIndex] = cleaned.last().copy(text = cleaned.last().text.trimEnd())
        return Raw(start, end, cleaned.joinToString("") { it.text }, cleaned)
    }

    /** 合并同时间戳行（译文）、空行当作结束标记、补全结束时间 */
    private fun finish(sorted: List<Raw>): List<LyricLine> {
        val main = ArrayList<Raw>()
        for (r in sorted) {
            if (r.text.isBlank()) {
                // 空行：结束标记
                main.lastOrNull()?.let { p -> if (p.end <= 0L || p.end > r.start) p.end = r.start }
                continue
            }
            val prev = main.lastOrNull()
            if (prev != null && prev.start == r.start && r.words.isEmpty()) {
                if (prev.tr == null) prev.tr = r.text
                continue
            }
            main += r
        }
        val out = ArrayList<LyricLine>(main.size)
        for ((i, r) in main.withIndex()) {
            val nextStart = main.getOrNull(i + 1)?.start
            var end = r.end
            if (end <= r.start) end = nextStart ?: (r.words.lastOrNull()?.endMs?.takeIf { it > r.start } ?: (r.start + 5000L))
            val ws = r.words.mapIndexed { wi, w ->
                var we = w.endMs
                if (we <= w.startMs) we = r.words.getOrNull(wi + 1)?.startMs ?: end
                LyricWord(w.startMs, maxOf(we, w.startMs), w.text)
            }
            out += LyricLine(r.start, r.text, r.tr, end, null, ws)
        }
        return out
    }

    // ------------------------------------------------------------------ SRT / VTT
    private val cueTime = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")

    private fun cueMs(m: MatchResult): Long {
        val h = m.groupValues[1].ifEmpty { "0" }.toLong()
        return h * 3_600_000L + m.groupValues[2].toLong() * 60_000L + m.groupValues[3].toLong() * 1000L +
            m.groupValues[4].padEnd(3, '0').take(3).toLong()
    }

    private fun parseSubtitle(text: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (block in text.split(Regex("\n\\s*\n"))) {
            val lines = block.lines().map { it.trim() }
            val ai = lines.indexOfFirst { it.contains("-->") }
            if (ai < 0) continue
            val parts = lines[ai].split("-->")
            val s = cueTime.find(parts[0])?.let(::cueMs) ?: continue
            val e = cueTime.find(parts.getOrElse(1) { "" })?.let(::cueMs) ?: 0L
            val body = lines.drop(ai + 1).map { it.replace(Regex("<[^>]+>"), "").trim() }.filter { it.isNotEmpty() }
            if (body.isEmpty()) continue
            out += LyricLine(s, body[0], body.drop(1).joinToString(" ").ifBlank { null }, e)
        }
        return out.sortedBy { it.timeMs }
    }

    // ------------------------------------------------------------------ TTML
    private sealed class Tok {
        class Start(val name: String, val attrs: Map<String, String>, val selfClose: Boolean) : Tok()
        class End(val name: String) : Tok()
        class Text(val s: String) : Tok()
    }

    private fun decodeEntities(s: String): String {
        if (!s.contains('&')) return s
        return Regex("""&(#x[0-9A-Fa-f]+|#\d+|amp|lt|gt|quot|apos);""").replace(s) { m ->
            val g = m.groupValues[1]
            when {
                g == "amp" -> "&"; g == "lt" -> "<"; g == "gt" -> ">"; g == "quot" -> "\""; g == "apos" -> "'"
                g.startsWith("#x") -> g.substring(2).toInt(16).let { String(Character.toChars(it)) }
                else -> g.substring(1).toInt().let { String(Character.toChars(it)) }
            }
        }
    }

    private val attrRe = Regex("""([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")

    private fun localName(n: String) = n.substringAfterLast(':').lowercase()

    private fun tokenize(x: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        val n = x.length
        while (i < n) {
            val lt = x.indexOf('<', i)
            if (lt < 0) { out += Tok.Text(decodeEntities(x.substring(i))); break }
            if (lt > i) out += Tok.Text(decodeEntities(x.substring(i, lt)))
            when {
                x.startsWith("<!--", lt) -> { val e = x.indexOf("-->", lt + 4); i = if (e < 0) n else e + 3 }
                x.startsWith("<![CDATA[", lt) -> {
                    val e = x.indexOf("]]>", lt + 9)
                    out += Tok.Text(x.substring(lt + 9, if (e < 0) n else e)); i = if (e < 0) n else e + 3
                }
                x.startsWith("<?", lt) || x.startsWith("<!", lt) -> { val e = x.indexOf('>', lt); i = if (e < 0) n else e + 1 }
                x.startsWith("</", lt) -> {
                    val e = x.indexOf('>', lt); val end = if (e < 0) n else e
                    out += Tok.End(localName(x.substring(lt + 2, end).trim())); i = end + 1
                }
                else -> {
                    var e = lt + 1; var q = 0.toChar()
                    while (e < n) {   // 找标签结尾，属性值里可能有 '>'
                        val c = x[e]
                        if (q != 0.toChar()) { if (c == q) q = 0.toChar() } else if (c == '"' || c == '\'') q = c else if (c == '>') break
                        e++
                    }
                    val inner = x.substring(lt + 1, minOf(e, n))
                    val self = inner.endsWith("/")
                    val body = inner.removeSuffix("/")
                    val name = body.takeWhile { !it.isWhitespace() }
                    val attrs = HashMap<String, String>()
                    attrRe.findAll(body.substring(name.length)).forEach { m ->
                        attrs[localName(m.groupValues[1])] = decodeEntities(m.groupValues[2].ifEmpty { m.groupValues[3] })
                    }
                    out += Tok.Start(localName(name), attrs, self)
                    if (self) out += Tok.End(localName(name))
                    i = e + 1
                }
            }
        }
        return out
    }

    private fun ttTime(s: String?): Long {
        if (s.isNullOrBlank()) return -1L
        val t = s.trim()
        Regex("""^([\d.]+)ms$""").find(t)?.let { return it.groupValues[1].toDouble().toLong() }
        Regex("""^([\d.]+)s$""").find(t)?.let { return (it.groupValues[1].toDouble() * 1000).toLong() }
        val parts = t.split(':')
        return runCatching {
            var sec = 0.0
            for (p in parts) sec = sec * 60 + p.toDouble()
            (sec * 1000).toLong()
        }.getOrDefault(-1L)
    }

    private class WordAcc(val start: Long, val end: Long, val sb: StringBuilder = StringBuilder())
    private class TtLine(val start: Long, val end: Long, val key: String?) {
        val words = ArrayList<WordAcc>()
        val plain = StringBuilder()
        val trans = StringBuilder()
        val roman = StringBuilder()
    }
    private class Frame(val name: String, val kind: Int, val attrs: Map<String, String>, var word: WordAcc? = null)

    private fun parseTtml(x: String): List<LyricLine> {
        val toks = tokenize(x)
        val stack = ArrayList<Frame>()
        val lines = ArrayList<TtLine>()
        val transMap = HashMap<String, StringBuilder>()
        val romanMap = HashMap<String, StringBuilder>()
        var cur: TtLine? = null
        // kind: 0 普通  1 译文  2 音译  3 metadata 译文 text  4 metadata 音译 text
        for (t in toks) when (t) {
            is Tok.Start -> {
                var kind = 0
                when (t.name) {
                    "p" -> cur = TtLine(ttTime(t.attrs["begin"]), ttTime(t.attrs["end"]), t.attrs["key"])
                    "span" -> {
                        val role = t.attrs["role"]?.lowercase()
                        kind = when (role) { "x-translation" -> 1; "x-roman" -> 2; else -> 0 }
                    }
                    "text" -> {
                        val f = t.attrs["for"]
                        if (f != null) {
                            if (stack.any { it.name == "translations" }) { kind = 3; transMap.getOrPut(f) { StringBuilder() } }
                            else if (stack.any { it.name == "transliterations" }) { kind = 4; romanMap.getOrPut(f) { StringBuilder() } }
                        }
                    }
                }
                stack += Frame(t.name, kind, t.attrs)
            }
            is Tok.End -> {
                val idx = stack.indexOfLast { it.name == t.name }
                if (idx >= 0) while (stack.size > idx) stack.removeAt(stack.size - 1)
                if (t.name == "p") { cur?.let { lines += it }; cur = null }
            }
            is Tok.Text -> {
                val s = t.s
                val meta = stack.lastOrNull { it.kind == 3 || it.kind == 4 }
                if (meta != null) {
                    val f = meta.attrs["for"] ?: continue
                    (if (meta.kind == 3) transMap[f] else romanMap[f])?.append(s)
                    continue
                }
                val c = cur ?: continue
                val role = stack.lastOrNull { it.kind == 1 || it.kind == 2 }
                if (role != null) { (if (role.kind == 1) c.trans else c.roman).append(s); continue }
                val timed = stack.lastOrNull { it.name == "span" && it.attrs["begin"] != null }
                if (timed != null) {
                    val w = timed.word ?: WordAcc(ttTime(timed.attrs["begin"]), ttTime(timed.attrs["end"])).also { timed.word = it; c.words += it }
                    w.sb.append(s)
                } else if (c.words.isNotEmpty()) c.words.last().sb.append(s)
                else c.plain.append(s)
            }
        }
        val out = ArrayList<LyricLine>()
        for (l in lines) {
            val words = l.words.filter { it.sb.isNotEmpty() }
            val ws = ArrayList<LyricWord>()
            for ((i, w) in words.withIndex()) {
                val s = if (w.start >= 0) w.start else (ws.lastOrNull()?.endMs ?: maxOf(l.start, 0L))
                var e = w.end
                if (e < s) e = words.getOrNull(i + 1)?.start?.takeIf { it >= s } ?: (if (l.end >= s) l.end else s)
                ws += LyricWord(s, e, w.sb.toString().replace(Regex("\\s+"), " "))
            }
            if (ws.isNotEmpty()) {
                ws[0] = ws[0].copy(text = ws[0].text.trimStart())
                ws[ws.lastIndex] = ws.last().copy(text = ws.last().text.trimEnd())
            }
            val text = (if (ws.isNotEmpty()) ws.joinToString("") { it.text } else l.plain.toString().replace(Regex("\\s+"), " ")).trim()
            if (text.isEmpty()) continue
            val start = if (l.start >= 0) l.start else ws.firstOrNull()?.startMs ?: continue
            val end = if (l.end > start) l.end else ws.lastOrNull()?.endMs ?: (start + 5000L)
            val tr = l.trans.toString().trim().ifEmpty { l.key?.let { transMap[it]?.toString()?.trim() } ?: "" }.ifEmpty { null }
            val ro = l.roman.toString().trim().ifEmpty { l.key?.let { romanMap[it]?.toString()?.trim() } ?: "" }.ifEmpty { null }
            out += LyricLine(start, text, tr, end, ro, ws)
        }
        return out.sortedBy { it.timeMs }
    }

    // ------------------------------------------------------------------ 合并译文 / 音译（来自另一份歌词，比如 songname.zh.lrc）
    fun mergeExtra(main: List<LyricLine>, extra: List<LyricLine>, asRoman: Boolean = false): List<LyricLine> {
        if (main.isEmpty() || extra.isEmpty() || main.first().timeMs < 0) return main
        val sorted = extra.filter { it.timeMs >= 0 && it.text.isNotBlank() }.sortedBy { it.timeMs }
        if (sorted.isEmpty()) return main
        return main.map { l ->
            val hit = sorted.minByOrNull { Math.abs(it.timeMs - l.timeMs) }?.takeIf { Math.abs(it.timeMs - l.timeMs) <= 600L }
            if (hit == null) l else if (asRoman) l.copy(roman = l.roman ?: hit.text) else l.copy(translation = l.translation ?: hit.text)
        }
    }
}
