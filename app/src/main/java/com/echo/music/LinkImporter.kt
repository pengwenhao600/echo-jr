package com.echo.music

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 链接来源：每次添加一个音乐链接/音乐网址，识别类型后作为「来源」保存；
 * 来源既能浏览其中的曲目，也能用来在线搜索：
 *  - 带搜索参数的接口（?q= ?keyword= ?wd= …）或含 {q} 的地址：把关键词替换进去再请求
 *  - 网页：自动发现页面里的搜索表单；搜索结果页里的链接会逐个进去找音频
 *  - 音频直链 / M3U / PLS：只能浏览；搜索时按名称过滤
 */
object LinkImporter {
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val urlRe = Regex("""https?://[\x21-\x7E&&[^"'<>\\]]+""")   // 只取 ASCII：分享文案里链接后面紧跟的中文不算进链接
    private val audioExt = Regex("""\.(mp3|m4a|aac|flac|wav|ogg|opus|wma)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val audioUrlRe = Regex("""https?:(?:\\?/){2}[^\s"'<>]+?\.(?:mp3|m4a|aac|flac|wav|ogg|opus)(?:\?[^\s"'<>]*)?""", RegexOption.IGNORE_CASE)
    private val strongUrlKeys = listOf("url", "src", "mp3Url", "mp3", "playUrl", "play_url", "audioUrl", "audio", "musicUrl", "music_url")
    private val weakUrlKeys = listOf("link", "file", "path", "download")

    /** 一个歌单（名字为空 = 单曲，不建歌单） */
    class NeList(val name: String, val tracks: List<Track>)
    class AddedSource(val source: MusicSource, val tracks: List<Track>, val lists: List<NeList> = emptyList())


    private val searchKeys = listOf("q", "query", "keyword", "keywords", "kw", "wd", "key", "s", "search", "name", "song", "songname", "word", "title")
    private val placeholders = listOf("{q}", "{keyword}", "{keywords}", "{kw}", "{key}", "{query}", "{s}", "%s", "%25s")

    private fun normalize(raw: String): String {
        val t = raw.trim()
        urlRe.find(t)?.value?.trimEnd('.', ',', ';', ')', '(', '，', '。', '；')?.let { return it }
        if (Regex("""^[\w-]+(\.[\w-]+)+(/\S*)?$""").matches(t)) return "https://$t"
        throw IllegalArgumentException("链接无效")
    }

    /** 添加一个链接（一次一个）。识别失败会抛出带原因的异常。 */
    suspend fun addSource(raw: String): AddedSource = withContext(Dispatchers.IO) {
        var url = normalize(raw)
        val host = runCatching { Uri.parse(url).host }.getOrNull()?.lowercase()?.removePrefix("www.")
            ?: throw IllegalArgumentException("链接无效")
        val id = "s" + java.lang.Long.toString(System.currentTimeMillis(), 36)

        // 1) 用户直接给了搜索模板（含 {q}）
        if (placeholders.any { url.contains(it, true) }) {
            for (p in placeholders) url = url.replace(p, "{q}", ignoreCase = true)
            crawlSearch(url.replace("{q}", URLEncoder.encode("love", "UTF-8")))   // 探测一次，网络/HTTP 错误直接抛出
            return@withContext AddedSource(MusicSource(id, host, url, SourceKind.Api, searchTemplate = url), emptyList())
        }

        // 2) 普通链接：抓一次，按内容判断
        val f = fetch(url)
        if (f.body == null) {
            val t = trackFromUrl(f.url).copy(sourceId = id)
            return@withContext AddedSource(MusicSource(id, t.title, url, SourceKind.Audio), listOf(t))
        }
        val body: String = f.body
        val tracks = parseContent(f)
        val paramTpl = templateFromParams(url)
        val t = stripLead(body)
        val isHtml = !t.startsWith("{") && !t.startsWith("[") &&
            (t.contains("<html", true) || t.contains("<!doctype", true) || t.contains("<body", true))
        val isJson = t.startsWith("{") || t.startsWith("[")
        val kind = when { isJson -> SourceKind.Api; isHtml -> SourceKind.Page; else -> SourceKind.Audio }
        val tpl = when (kind) {
            SourceKind.Api -> paramTpl
            SourceKind.Page -> paramTpl ?: discoverSearchTemplate(body, f.url)
            else -> null
        }
        if (isJson && tracks.isEmpty() && looksLikeSourceConfig(t))
            throw IllegalStateException("这是别的软件的「音源配置」：里面没有歌曲，也没有接口地址，Echo 读不了。请换成歌单链接、音频直链，或带 {q} 的搜索接口")
        if (tracks.isEmpty() && tpl == null) throw IllegalStateException("这个链接里没有找到歌曲或音频地址")
        val name = if (kind == SourceKind.Page)
            Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(body)?.groupValues?.get(1)?.trim()?.take(20)?.takeIf { it.isNotBlank() } ?: host
        else host
        AddedSource(MusicSource(id, name, url, kind, tpl), tracks.map { it.copy(sourceId = id) })
    }

    // 去掉开头的 BOM、空白和注释（有的 JSON 文件开头带一段 块注释 或 // 注释，直接解析会失败）
    private fun stripLead(s: String): String {
        var t = s.trimStart('﻿', ' ', '\n', '\r', '\t')
        while (true) {
            val next = when {
                t.startsWith("/*") -> {
                    val e = t.indexOf("*/")
                    if (e < 0) return t
                    t.substring(e + 2)
                }
                t.startsWith("//") -> t.substringAfter('\n', "")
                else -> return t
            }
            t = next.trimStart('﻿', ' ', '\n', '\r', '\t')
        }
    }

    // 「音源配置」类 JSON：只有 lines/sources + searchApi/detailApi 这种函数名，没有歌曲也没有地址
    private fun looksLikeSourceConfig(t: String): Boolean = runCatching {
        val root = JSONObject(t)
        val arr = root.optJSONArray("lines") ?: root.optJSONArray("sources") ?: return@runCatching false
        (0 until arr.length()).any { i ->
            arr.optJSONObject(i)?.let { it.has("searchApi") || it.has("detailApi") } == true
        }
    }.getOrDefault(false)

    /** 重新抓取一个已添加的链接来源，返回它现在的曲目；搜索模板类来源（含 {q}）没有固定内容，返回 null */
    suspend fun refresh(src: MusicSource): List<Track>? = withContext(Dispatchers.IO) {
        if (src.url.contains("{q}") || src.kind == SourceKind.Platform) return@withContext null   // 平台来源的歌曲是导入时定下的，不重新抓
        parseContent(fetch(src.url)).map { it.copy(sourceId = src.id) }
    }

    /** 用某个来源在线搜索 */
    suspend fun search(src: MusicSource, q: String): List<Track> = withContext(Dispatchers.IO) {
        val found = when (src.kind) {
            SourceKind.Api, SourceKind.Page ->
                src.searchTemplate?.let { crawlSearch(it.replace("{q}", URLEncoder.encode(q, "UTF-8"))) } ?: emptyList()
            SourceKind.Audio, SourceKind.Platform -> emptyList()      // 平台来源的搜索由 Catalog 负责（见 AppViewModel.searchOnline）
        }
        found.map { it.copy(sourceId = src.id) }
    }

    private fun templateFromParams(url: String): String? {
        val q = url.substringAfter('?', "").substringBefore('#')
        if (q.isEmpty()) return null
        val name = q.split('&').mapNotNull { it.substringBefore('=', "").takeIf { n -> n.isNotEmpty() } }
            .firstOrNull { it.lowercase() in searchKeys } ?: return null
        val re = Regex("""([?&]${Regex.escape(name)}=)[^&#]*""")
        return re.replaceFirst(url, "$1{q}")
    }

    private fun attr(tag: String, name: String): String? =
        Regex("""\b$name\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)

    /** 在网页里找一个 GET 搜索表单，拼成带 {q} 的搜索地址 */
    private fun discoverSearchTemplate(html: String, base: String): String? {
        val forms = Regex("<form[^>]*>.*?</form>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(html)
        for (m in forms) {
            val form = m.value
            val open = form.substringBefore('>')
            if ((attr(open, "method") ?: "get").lowercase() != "get") continue
            val inputs = Regex("<input[^>]*>", RegexOption.IGNORE_CASE).findAll(form).map { it.value }.toList()
            val textInputs = inputs.filter { (attr(it, "type") ?: "text").lowercase().let { t -> t == "text" || t == "search" } && attr(it, "name") != null }
            val field = (textInputs.firstOrNull { attr(it, "name")!!.lowercase() in searchKeys } ?: textInputs.firstOrNull())
                ?.let { attr(it, "name") } ?: continue
            val action = runCatching { URL(URL(base), attr(open, "action") ?: "").toString() }.getOrNull() ?: continue
            val hidden = inputs.filter { (attr(it, "type") ?: "").lowercase() == "hidden" && attr(it, "name") != null }
                .joinToString("") { "&" + attr(it, "name") + "=" + URLEncoder.encode(attr(it, "value") ?: "", "UTF-8") }
            val sep = if (action.contains('?')) "&" else "?"
            return "$action$sep$field={q}$hidden"
        }
        return null
    }

    /** 请求搜索地址：接口直接解析；网页没有音频时，逐个进入结果链接找音频 */
    private suspend fun crawlSearch(url: String): List<Track> {
        val f = fetch(url)
        val direct = parseContent(f)
        val body = f.body ?: return direct
        if (direct.isNotEmpty()) return direct
        val t = stripLead(body)
        if (t.startsWith("{") || t.startsWith("[")) return direct
        return followLinks(body, f.url)
    }

    private suspend fun followLinks(html: String, base: String): List<Track> = coroutineScope {
        val host = runCatching { URL(base).host }.getOrNull() ?: return@coroutineScope emptyList<Track>()
        val links = LinkedHashMap<String, String>()
        Regex("""<a[^>]+href=["']([^"'#]+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html).forEach { m ->
                val href = m.groupValues[1].trim()
                if (href.startsWith("javascript", true) || href.startsWith("mailto", true)) return@forEach
                val abs = runCatching { URL(URL(base), href).toString() }.getOrNull() ?: return@forEach
                if (abs == base || runCatching { URL(abs).host }.getOrNull() != host) return@forEach
                val text = m.groupValues[2].replace(Regex("<[^>]+>"), "").trim()
                if (text.length !in 2..60) return@forEach
                links.putIfAbsent(abs, text)
            }
        links.entries.take(30).map { (u, title) ->
            async(Dispatchers.IO) {
                runCatching {
                    val pf = fetch(u)
                    val tr = pf.body?.let { parseHtml(it, pf.url) } ?: listOf(trackFromUrl(pf.url))
                    if (tr.size == 1) tr.map { it.copy(title = title) } else tr
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
    }

    fun fetchBitmap(url: String): Bitmap? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", UA)
        c.inputStream.use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    // ---------------------------------------------------------------- 通用抓取
    internal class Fetched(val url: String, val type: String, val body: String?)

    internal fun fetch(start: String, headers: Map<String, String> = emptyMap()): Fetched {
        var url = start
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false          // 手动跟随，才能处理 https→http 跨协议重定向
            c.connectTimeout = 12000; c.readTimeout = 15000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "*/*")
            c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc == null) throw IllegalStateException("重定向缺少 Location")
                url = URL(URL(url), loc).toString()
                return@repeat
            }
            if (code >= 400) { c.disconnect(); throw IllegalStateException("HTTP $code") }
            val type = (c.contentType ?: "").lowercase()
            val textual = type.contains("mpegurl") || type.contains("scpls") || type.startsWith("text/") ||
                type.contains("json") || type.contains("xml") || type.contains("html") || type.isEmpty()
            val binary = !textual && (type.startsWith("audio/") || type.startsWith("video/") ||
                type.contains("octet-stream") || audioExt.containsMatchIn(url))
            if (binary) { c.disconnect(); return Fetched(url, type, null) }
            val bos = ByteArrayOutputStream()
            c.inputStream.use { ins ->
                val buf = ByteArray(16 * 1024)
                while (bos.size() < 24_000_000) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    bos.write(buf, 0, n)
                }
            }
            return Fetched(url, type, bos.toString("UTF-8"))
        }
        throw IllegalStateException("重定向次数过多")
    }

    private fun parseContent(f: Fetched): List<Track> {
        val text = f.body ?: return listOf(trackFromUrl(f.url))
        val t = stripLead(text)
        return when {
            t.startsWith("#EXTM3U") || t.startsWith("#EXTINF") ->
                if (t.contains("#EXT-X-")) listOf(trackFromUrl(f.url)) else parseM3u(t, f.url)
            t.startsWith("[playlist]", true) -> parsePls(t)
            t.startsWith("{") || t.startsWith("[") -> runCatching { parseJson(t) }.getOrDefault(emptyList())
            t.contains("<html", true) || t.contains("<!doctype", true) || t.contains("<body", true) -> parseHtml(t, f.url)
            else -> parseLines(t)
        }
    }

    // ---------------------------------------------------------------- 各类格式
    private fun parseM3u(t: String, base: String): List<Track> {
        val out = ArrayList<Track>()
        var title: String? = null
        for (line in t.lines().map { it.trim() }) {
            if (line.startsWith("#EXTINF")) title = line.substringAfter(',', "").trim().ifBlank { null }
            else if (line.isNotEmpty() && !line.startsWith("#")) {
                val u = runCatching { URL(URL(base), line).toString() }.getOrNull() ?: continue
                val parts = title?.split(" - ", limit = 2)
                out += makeTrack(u, if (parts?.size == 2) parts[1] else title, if (parts?.size == 2) parts[0] else null, null)
                title = null
            }
        }
        return out
    }

    private fun parsePls(t: String): List<Track> {
        val files = Regex("""File\d+=(\S+)""").findAll(t).map { it.groupValues[1] }.toList()
        val titles = Regex("""Title\d+=(.*)""").findAll(t).map { it.groupValues[1].trim() }.toList()
        return files.mapIndexed { i, u -> makeTrack(u, titles.getOrNull(i), null, null) }
    }

    private fun parseLines(t: String): List<Track> =
        t.lines().map { it.trim() }.filter { it.startsWith("http") && audioExt.containsMatchIn(it) }.map { trackFromUrl(it) }

    private fun parseJson(t: String): List<Track> {
        val root: Any = if (t.startsWith("[")) JSONArray(t) else JSONObject(t)
        val out = ArrayList<Track>()
        walk(root, out, 0)
        return out
    }

    private fun walk(node: Any?, out: MutableList<Track>, depth: Int) {
        if (depth > 8) return
        when (node) {
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), out, depth + 1)
            is JSONObject -> {
                val t = objToTrack(node)
                if (t != null) out += t else node.keys().forEach { walk(node.opt(it), out, depth + 1) }
            }
        }
    }

    private fun str(o: JSONObject, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k -> o.optString(k, "").takeIf { it.isNotBlank() && it != "null" } }

    private fun artistOf(o: JSONObject): String? {
        str(o, "artist", "singer", "author", "artistName", "artist_name")?.let { return it }
        val arr = o.optJSONArray("ar") ?: o.optJSONArray("artists") ?: o.optJSONArray("singers") ?: return null
        val names = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
        return names.joinToString(" / ").ifBlank { null }
    }

    private fun objToTrack(o: JSONObject): Track? {
        val title = str(o, "name", "title", "songName", "songname", "song", "musicName")
        var url: String? = strongUrlKeys.firstNotNullOfOrNull { k -> o.optString(k, "").takeIf { it.startsWith("http") } }
        if (url == null) url = weakUrlKeys.firstNotNullOfOrNull { k -> o.optString(k, "").takeIf { it.startsWith("http") && audioExt.containsMatchIn(it) } }
        val cover = str(o, "pic", "picUrl", "cover", "coverUrl", "img", "image", "albumPic")
        if (url == null) {
            val id = o.optLong("id", 0L)
            val netease = id > 0 && title != null && (o.has("ar") || o.has("artists"))
            return if (netease) Catalog.wyTrack(id, title!!, artistOf(o) ?: "", cover) else null
        }
        return makeTrack(url, title, artistOf(o), cover)
    }

    private fun parseHtml(html: String, base: String): List<Track> {
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)?.groupValues?.get(1)?.trim()
        val urls = LinkedHashSet<String>()
        audioUrlRe.findAll(html).forEach { urls += it.value.replace("\\/", "/") }
        // 分享页常见的 <meta property="og:audio" content="…">
        Regex("""<meta[^>]+(?:og:audio|og:music)[^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE).findAll(html).forEach { m ->
            runCatching { urls += URL(URL(base), m.groupValues[1]).toString() }
        }
        Regex("""<(?:audio|source)[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE).findAll(html).forEach { m ->
            runCatching { urls += URL(URL(base), m.groupValues[1]).toString() }
        }
        val out = ArrayList<Track>()
        urls.forEach { u -> out += makeTrack(u, if (urls.size == 1) title else null, null, null) }
        return out
    }

    private fun makeTrack(url: String, title: String?, artist: String?, cover: String?): Track {
        val b = trackFromUrl(url)
        return b.copy(
            title = title?.takeIf { it.isNotBlank() } ?: b.title,
            artist = artist?.takeIf { it.isNotBlank() } ?: b.artist,
            coverUrl = cover?.takeIf { it.startsWith("http") },
        )
    }
}
