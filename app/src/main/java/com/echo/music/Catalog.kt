package com.echo.music

import android.util.Base64
import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 通用 Cookie（设置里只有这一个输入框）。
 * 只会附带在发往音乐平台域名的请求上，不会发给脚本去请求的其他任意网站。
 */
object Cookies {
    private fun prefs() = LxManager.context().getSharedPreferences("echo_play", android.content.Context.MODE_PRIVATE)

    fun get(): String = runCatching {
        val p = prefs()
        p.getString("cookie", null) ?: p.getString("ne_cookie", "").orEmpty()      // 旧版本存的值继续沿用
    }.getOrDefault("").orEmpty()

    fun set(c: String) {
        prefs().edit().putString("cookie", c.trim()).remove("ne_cookie").apply()
    }

    private val hosts = listOf("163.com", "126.net", "qq.com", "gtimg.cn", "kugou.com", "kuwo.cn", "migu.cn")
    fun appliesTo(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return hosts.any { h == it || h.endsWith(".$it") }
    }
}

/**
 * 曲目目录：只负责「找歌」——搜索结果里的歌名/歌手/封面/平台 ID，以及歌词。
 * LX 音源脚本只会按平台 ID 返回播放地址，本身没有搜索功能，所以搜索只在导入了音源脚本、并且脚本声明了该平台时才会用到。
 * 播放永远只走音源脚本（见 PlaybackResolver），这里不取任何播放地址。
 */
object Catalog {
    /** 目前能搜索的平台键（LX 协议里的 wy / tx） */
    val searchable: Set<String> = setOf("wy", "tx")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun hue(s: String) = Color.hsv((s.hashCode().mod(360)).toFloat(), 0.5f, 0.72f)

    internal fun objs(arr: JSONArray?): List<JSONObject> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }

    internal fun names(arr: JSONArray?): String =
        objs(arr).mapNotNull { it.optString("name").takeIf { n -> n.isNotBlank() } }.joinToString(" / ")

    /** 搜索：一页一页取，每取到一页就回调一次（界面边取边显示）；取到没有更多为止，不设 30 条这样的上限 */
    fun search(plat: String, q: String, onPage: (List<Track>) -> Unit) {
        when (plat) {
            "wy" -> wySearch(q, onPage)
            "tx" -> txSearch(q, onPage)
            "kw" -> kwSearch(q, onPage)
        }
    }

    private fun kwSearch(q: String, onPage: (List<Track>) -> Unit) {
        val seen = HashSet<String>()
        for (pn in 0 until 20) {
            val body = LinkImporter.fetch("http://search.kuwo.cn/r.s?client=kt&all=${enc(q)}&pn=$pn&rn=30&uid=794762570" +
                "&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1&ft=music&cluster=0&strategy=2012" +
                "&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1").body ?: return
            val page = objs(JSONObject(body).optJSONArray("abslist")).mapNotNull { o ->
                val rid = o.optString("MUSICRID").removePrefix("MUSIC_")
                if (rid.isBlank() || !seen.add(rid)) return@mapNotNull null
                val pic = o.optString("web_albumpic_short")
                Track(
                    id = "kw:$rid",
                    title = o.optString("SONGNAME").replace("&nbsp;", " ").ifBlank { "歌曲" },
                    artist = o.optString("ARTIST").replace("&nbsp;", " ").replace("&", " / ").ifBlank { "未知歌手" },
                    url = "echo://kw/$rid",
                    seed = hue(rid),
                    imported = true,
                    coverUrl = pic.takeIf { it.isNotBlank() }?.let { "https://img4.kuwo.cn/star/albumcover/500/" + it.replace(Regex("^\\d+/"), "") },
                    lyricsLoaded = false,
                    plat = "kw", platId = rid,
                    durationMs = o.optString("DURATION").toLongOrNull()?.times(1000L) ?: 0L,
                    albumName = o.optString("ALBUM").replace("&nbsp;", " "),
                    albumId = o.optString("ALBUMID").ifBlank { null },
                )
            }
            if (page.isEmpty()) return
            onPage(page)
        }
    }

    fun lyrics(t: Track): List<LyricLine> = runCatching {
        val id = t.platId ?: return emptyList()
        when (t.plat) {
            "tx" -> txLyrics(id)
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    // ================================================================ wy
    private fun wyHeaders(): Map<String, String> {
        val ck = Cookies.get()
        return mapOf("Referer" to "https://music.163.com/", "Cookie" to (if (ck.isNotBlank()) ck else "os=pc; appver=2.7.1.198277"))
    }

    internal fun wyJson(url: String) = JSONObject(LinkImporter.fetch(url, wyHeaders()).body ?: "{}")

    internal fun wyLyricJson(id: Long): JSONObject = wyJson("https://music.163.com/api/song/lyric?id=$id&lv=1&kv=1&tv=-1&rv=1&yv=1")

    fun wyTrack(
        id: Long,
        name: String,
        artist: String,
        pic: String?,
        albumName: String = "",
        albumId: String? = null,
        durationMs: Long = 0L,
    ) = Track(
        id = "ne:$id",
        title = name.ifBlank { "歌曲 $id" },
        artist = artist.ifBlank { "未知歌手" },
        url = "echo://wy/$id",
        seed = Color.hsv((id % 360).toFloat(), 0.5f, 0.72f),
        imported = true,
        coverUrl = pic?.takeIf { it.startsWith("http") }?.let { "$it?param=512y512" },
        lyricsLoaded = false,
        plat = "wy", platId = id.toString(),
        durationMs = durationMs,
        albumName = albumName,
        albumId = albumId,
    )

    private fun wyParse(arr: JSONArray): List<Track> = objs(arr).mapNotNull { o ->
        val id = o.optLong("id")
        if (id <= 0) return@mapNotNull null
        val album = o.optJSONObject("album") ?: o.optJSONObject("al")
        val pic = album?.optString("picUrl")
        val artist = names(o.optJSONArray("artists") ?: o.optJSONArray("ar"))
        val albumName = album?.optString("name").orEmpty()
        val albumId = album?.optLong("id", 0L)?.takeIf { it > 0L }?.toString()
        val durationMs = o.optLong("dt", o.optLong("duration", 0L)).coerceAtLeast(0L)
        wyTrack(id, o.optString("name"), artist, pic, albumName, albumId, durationMs)
    }

    internal fun wySongs(ids: List<String>): List<Track> {
        val out = ArrayList<Track>()
        ids.chunked(100).forEach { chunk ->
            val q = URLEncoder.encode("[" + chunk.joinToString(",") + "]", "UTF-8")
            wyJson("https://music.163.com/api/song/detail/?ids=$q").optJSONArray("songs")?.let { out += wyParse(it) }
        }
        return out
    }

    /** 网易云搜索的一页：tracks = 这一页的曲目；raw = 服务器这一页给了几条；total = 服务器说一共有多少（不知道 = null） */
    private class SearchPage(val tracks: List<Track>, val raw: Int, val total: Int?)

    private fun wyPage(q: String, offset: Int, cloud: Boolean): SearchPage {
        if (cloud) {
            // 备用接口：结果里直接带专辑封面，不用再补查详情
            val u = "https://music.163.com/api/cloudsearch/get/web?csrf_token=&hlpretag=&hlposttag=&s=" + enc(q) +
                "&type=1&offset=$offset&total=true&limit=100"
            val res = wyJson(u).optJSONObject("result")
            val songs = res?.optJSONArray("songs")
            return SearchPage(if (songs == null) emptyList() else wyParse(songs), songs?.length() ?: 0,
                res?.optInt("songCount", 0)?.takeIf { it > 0 })
        }
        val u = "https://music.163.com/api/search/get/web?csrf_token=&hlpretag=&hlposttag=&s=" + enc(q) +
            "&type=1&offset=$offset&total=true&limit=100"
        val res = wyJson(u).optJSONObject("result")
        val songs = res?.optJSONArray("songs")
        val ids = objs(songs).mapNotNull { it.optLong("id", 0L).takeIf { id -> id > 0 }?.toString() }
        val tracks = if (ids.isEmpty()) emptyList() else wySongs(ids)        // 详情接口带专辑封面
        return SearchPage(tracks, songs?.length() ?: 0, res?.optInt("songCount", 0)?.takeIf { it > 0 })
    }

    /**
     * 网易云搜索：一页一页取，取到没有更多为止，没有「最多多少首」的上限。
     * 主接口取完（或者服务器说的总数到顶了）之后，会再用备用接口从当前位置接着往后取，所以主接口封顶的话也能继续拿。
     * 某一页出错会重试一次；已经取到过的歌不会重复出现。
     */
    private fun wySearch(q: String, onPage: (List<Track>) -> Unit) {
        val seen = HashSet<String>()
        var offset = 0
        var anyOk = false
        var firstErr: Exception? = null
        for (cloud in listOf(false, true)) {
            var total = Int.MAX_VALUE
            var fails = 0
            var stale = 0
            while (offset < total && offset < 200_000) {
                val pg = try { wyPage(q, offset, cloud) } catch (e: Exception) {
                    if (++fails >= 2) { firstErr = firstErr ?: e; break }
                    Thread.sleep(400); continue
                }
                fails = 0
                anyOk = true
                if (pg.total != null && total == Int.MAX_VALUE) total = pg.total
                if (pg.raw == 0) break
                val fresh = pg.tracks.filter { seen.add(it.id) }
                if (fresh.isNotEmpty()) { onPage(fresh); stale = 0 } else if (++stale >= 2) break
                offset += pg.raw
            }
        }
        if (!anyOk && firstErr != null) throw firstErr
    }

    // ================================================================ tx
    private val txH = mapOf("Referer" to "https://y.qq.com/", "Origin" to "https://y.qq.com")

    private fun parseLoose(raw: String): JSONObject {
        var t = raw.trim().trimStart('\uFEFF')
        Regex("""^[\w.]+\((.*)\)\s*;?$""", RegexOption.DOT_MATCHES_ALL).find(t)?.let { t = it.groupValues[1] }
        return try { JSONObject(t) } catch (e: Exception) { JSONObject(t.replace('\'', '"')) }
    }

    internal fun txJson(url: String): JSONObject = parseLoose(LinkImporter.fetch(url, txH + cookieHeader()).body ?: "{}")

    private fun cookieHeader(): Map<String, String> = Cookies.get().takeIf { it.isNotBlank() }?.let { mapOf("Cookie" to it) } ?: emptyMap()

    private fun txTrack(
        mid: String,
        name: String,
        artist: String,
        albumMid: String?,
        albumName: String = "",
        albumId: String? = albumMid,
        durationMs: Long = 0L,
        lxMeta: Map<String, String> = emptyMap(),
        lxHashes: Map<String, String> = emptyMap(),
    ) = Track(
        id = "qq:$mid",
        title = name.ifBlank { "歌曲" },
        artist = artist.ifBlank { "未知歌手" },
        url = "echo://tx/$mid",
        seed = hue(mid),
        imported = true,
        coverUrl = albumMid?.takeIf { it.length >= 10 }?.let { "https://y.gtimg.cn/music/photo_new/T002R500x500M000$it.jpg" },
        lyricsLoaded = false,
        plat = "tx", platId = mid,
        durationMs = durationMs,
        albumName = albumName,
        albumId = albumId,
        albumMid = albumMid,
        lxMeta = lxMeta,
        lxHashes = lxHashes,
    )

    private fun parseTxDurationMs(o: JSONObject): Long {
        val raw = o.opt("interval") ?: o.opt("duration")
        return when (raw) {
            is Number -> raw.toLong().let { if (it > 10_000L) it else it * 1_000L }
            is String -> {
                val value = raw.trim()
                if (value.contains(":")) {
                    val bits = value.split(":").mapNotNull { it.toLongOrNull() }
                    if (bits.size == 2) (bits[0] * 60L + bits[1]) * 1_000L else 0L
                } else value.toLongOrNull()?.let { if (it > 10_000L) it else it * 1_000L } ?: 0L
            }
            else -> 0L
        }.coerceAtLeast(0L)
    }

    internal fun txParse(o: JSONObject): Track? {
        val mid = o.optString("songmid").ifBlank { o.optString("mid") }
        if (mid.isBlank()) return null
        val name = o.optString("songname").ifBlank { o.optString("name") }.ifBlank { o.optString("title") }
        val album = o.optJSONObject("album")
        val alb = o.optString("albummid").ifBlank { album?.optString("mid").orEmpty() }
        val albumName = o.optString("albumname").ifBlank { album?.optString("name").orEmpty() }
        val albumId = o.optString("albumid").ifBlank { album?.optString("id").orEmpty() }
        val file = o.optJSONObject("file")
        val strMediaMid = o.optString("strMediaMid")
            .ifBlank { file?.optString("media_mid").orEmpty() }
        val songId = o.optString("songid").ifBlank { o.optString("id") }
        val contentId = o.optString("contentid").ifBlank { o.optString("contentId") }
        val copyrightId = o.optString("copyrightid").ifBlank { o.optString("copyrightId") }
        val extras = buildMap {
            if (strMediaMid.isNotBlank()) {
                put("strMediaMid", strMediaMid)
                put("mediaMid", strMediaMid)
            }
            if (alb.isNotBlank()) put("albumMid", alb)
            if (songId.isNotBlank()) put("songId", songId)
            if (contentId.isNotBlank()) put("contentId", contentId)
            if (copyrightId.isNotBlank()) put("copyrightId", copyrightId)
            o.optString("hash").takeIf { it.isNotBlank() }?.let { put("hash", it) }
            o.optString("mixSongId").takeIf { it.isNotBlank() }?.let { put("mixSongId", it) }
            o.optString("lrcUrl").takeIf { it.isNotBlank() }?.let { put("lrcUrl", it) }
        }
        val hashes = o.optJSONObject("hashes")?.let { hashJson ->
            buildMap { hashJson.keys().forEach { key -> hashJson.optString(key).takeIf { it.isNotBlank() }?.let { put(key, it) } } }
        } ?: emptyMap()
        val numericId = o.optLong("id", 0L).takeIf { it > 0L }?.toString()
        val completeExtras = if (numericId != null) extras + ("numericId" to numericId) else extras
        return txTrack(mid, name, names(o.optJSONArray("singer")), alb, albumName, albumId.ifBlank { null }, parseTxDurationMs(o), completeExtras, hashes)
    }

    private fun txPage(q: String, offset: Int, modern: Boolean): SearchPage {
        if (modern) {
            // 备用接口（QQ音乐桌面端用的）：page_num 从 1 开始，一页 50 条
            val data = JSONObject()
                .put("comm", JSONObject().put("ct", 19).put("cv", 1859).put("uin", 0))
                .put("req", JSONObject().put("method", "DoSearchForQQMusicDesktop").put("module", "music.search.SearchCgiService")
                    .put("param", JSONObject().put("grp", 1).put("num_per_page", 50).put("page_num", offset / 50 + 1)
                        .put("query", q).put("search_type", 0)))
            val j = txJson("https://u.y.qq.com/cgi-bin/musicu.fcg?format=json&data=" + enc(data.toString()))
            val d = j.optJSONObject("req")?.optJSONObject("data")
            val list = objs(d?.optJSONObject("body")?.optJSONObject("song")?.optJSONArray("list"))
            return SearchPage(list.mapNotNull(::txParse), list.size, d?.optJSONObject("meta")?.optInt("sum", 0)?.takeIf { it > 0 })
        }
        val j = txJson(
            "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?ct=24&qqmusic_ver=1298&new_json=1&remoteplace=txt.yqq.song" +
                "&searchid=1&t=0&aggr=1&cr=1&catZhida=1&lossless=0&flag_qc=0&p=${offset / 50 + 1}&n=50&w=${enc(q)}&g_tk=5381&loginUin=0" +
                "&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0"
        )
        val song = j.optJSONObject("data")?.optJSONObject("song")
        val list = objs(song?.optJSONArray("list"))
        return SearchPage(list.mapNotNull(::txParse), list.size, song?.optInt("totalnum", 0)?.takeIf { it > 0 })
    }

    /** QQ音乐搜索：和网易云一样，取到没有更多为止；旧接口到顶了就换新接口从当前位置接着取 */
    private fun txSearch(q: String, onPage: (List<Track>) -> Unit) {
        val seen = HashSet<String>()
        var offset = 0
        var anyOk = false
        var firstErr: Exception? = null
        for (modern in listOf(false, true)) {
            var total = Int.MAX_VALUE
            var fails = 0
            var stale = 0
            while (offset < total && offset < 200_000) {
                val pg = try { txPage(q, offset, modern) } catch (e: Exception) {
                    if (++fails >= 2) { firstErr = firstErr ?: e; break }
                    Thread.sleep(400); continue
                }
                fails = 0
                anyOk = true
                if (pg.total != null && total == Int.MAX_VALUE) total = pg.total
                if (pg.raw == 0) break
                val fresh = pg.tracks.filter { seen.add(it.id) }
                if (fresh.isNotEmpty()) { onPage(fresh); stale = 0 } else if (++stale >= 2) break
                offset += 50                         // 按页走（page = offset / 50 + 1），某一页少给几条也不会错位
            }
        }
        if (!anyOk && firstErr != null) throw firstErr
    }

    private fun txLyrics(mid: String): List<LyricLine> {
        val j = txJson("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=$mid&format=json&nobase64=1&g_tk=5381")
        fun text(key: String): String {
            val s = j.optString(key)
            if (s.isBlank()) return ""
            return if (s.contains("[")) s else runCatching { String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8) }.getOrDefault("")
        }
        val main = Lrc.parse(text("lyric"), bilingual = false)
        val tr = text("trans")
        if (tr.isBlank()) return main
        val trans = Lrc.parse(tr, bilingual = false).associate { it.timeMs to it.text }
        return main.map { it.copy(translation = trans[it.timeMs]) }
    }
}
