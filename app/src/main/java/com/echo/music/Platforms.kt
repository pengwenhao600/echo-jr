package com.echo.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Random

/**
 * 音乐平台链接（网易云 / QQ音乐）。
 *
 * 粘贴 music.163.com 或 y.qq.com 的链接（单曲 / 歌单 / 专辑 / 歌手 / 榜单 / 用户主页 / 分享短链 / 首页）：
 *  · 链接里的歌曲会导入（歌单、专辑、歌手会生成歌单）
 *  · 这个平台的「搜索」和主页「每日推荐」同时打开
 *  · 播放不需要音源脚本：用平台自己的公开接口取地址（免费歌可播；VIP / 无版权的歌取不到）；
 *    同时导入了脚本的话，脚本优先，脚本失败了再用这里的公开接口
 *
 * 平台键沿用 LX 协议：wy = 网易云，tx = QQ音乐。
 * 这些都是平台不需要登录的公开接口，接口以后变了需要跟着调整（都在这个文件里）。
 */
object PlatLinks {
    /** 平台显示顺序（混合搜索 / 混合推荐时按这个顺序轮流排） */
    val ORDER = listOf("wy", "tx")

    /** 已启用的平台链接对应的平台；播放线程里也要读，所以是 volatile，由 ViewModel 在来源变化时更新 */
    @Volatile
    var linkPlats: Set<String> = emptySet()

    // ---------------------------------------------------------------- 识别
    private val urlRe = Regex("""https?://[\x21-\x7E&&[^"'<>\\^]]+""")

    fun hostOf(u: String): String = runCatching { URL(u).host }.getOrNull()?.lowercase().orEmpty()

    fun platOfHost(h: String): String? = when {
        h == "163cn.tv" || h == "music.163.com" || h.endsWith(".music.163.com") -> "wy"
        h == "y.qq.com" || h.endsWith(".y.qq.com") -> "tx"
        else -> null
    }

    fun platOfUrl(u: String): String? = platOfHost(hostOf(u))

    /** 从一段文字（含分享文案）里找出第一个网易云 / QQ音乐 链接；只取 ASCII，链接后面紧跟的中文不算 */
    fun findUrl(text: String): String? =
        urlRe.findAll(text).map { it.value.trimEnd('.', ',', ';', ')', '(', '!', '?') }.firstOrNull { platOfUrl(it) != null }

    class Ref(val plat: String, val type: String, val id: String)   // type: song / playlist / album / artist / user / toplist / home

    private fun parseWy(u: String): Ref {
        val low = u.lowercase()
        val q = Regex("""[?&]id=(\d+)""").find(u)?.groupValues?.get(1)
        fun idOf(word: String): String =
            Regex("""/$word/(\d+)""").find(u)?.groupValues?.get(1) ?: q ?: throw IllegalArgumentException("链接里没有找到网易云的 ID")
        return when {
            low.contains("/djradio") || low.contains("/program") || low.contains("/dj?") ->
                throw IllegalArgumentException("暂不支持网易云电台 / 节目链接")
            low.contains("/playlist") -> Ref("wy", "playlist", idOf("playlist"))
            low.contains("/toplist") -> Ref("wy", "playlist", idOf("toplist"))        // 榜单本质是歌单
            low.contains("/album") -> Ref("wy", "album", idOf("album"))
            low.contains("/artist") -> Ref("wy", "artist", idOf("artist"))
            low.contains("/user") -> Ref("wy", "user", idOf("user"))
            low.contains("/song") -> Ref("wy", "song", idOf("song"))
            else -> Ref("wy", "home", "")
        }
    }

    private fun parseTx(u: String): Ref {
        val low = u.lowercase()
        fun param(vararg names: String): String? = names.firstNotNullOfOrNull { n ->
            Regex("""[?&]$n=([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE).find(u)?.groupValues?.get(1)
        }
        fun seg(word: String): String? =
            Regex("""/$word/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE).find(u)?.groupValues?.get(1)
        fun need(v: String?): String = v ?: throw IllegalArgumentException("链接里没有找到 QQ音乐 的 ID")
        return when {
            low.contains("songdetail") || low.contains("songmid") || low.contains("playsong") || low.contains("/song/") ->
                Ref("tx", "song", need(seg("songDetail") ?: param("songmid") ?: seg("song") ?: param("mid")))
            low.contains("playlist") || low.contains("taoge") || low.contains("disstid") ->
                Ref("tx", "playlist", need(seg("playlist") ?: param("id") ?: param("disstid") ?: param("dissid")))
            low.contains("album") -> Ref("tx", "album", need(seg("albumDetail") ?: param("albummid") ?: param("albumid") ?: param("id")))
            low.contains("singer") -> Ref("tx", "artist", need(seg("singer") ?: param("singermid") ?: param("id")))
            low.contains("toplist") -> Ref("tx", "toplist", need(param("id") ?: param("topid") ?: seg("toplist")))
            else -> Ref("tx", "home", "")
        }
    }

    private fun parse(u: String): Ref? = when (platOfUrl(u)) {
        "wy" -> parseWy(u)
        "tx" -> parseTx(u)
        else -> null
    }

    /** 分享短链：163cn.tv/xxx、c6.y.qq.com/base/fcgi-bin/u?__=xxx 要先跟随跳转拿到真正的地址 */
    private fun isShort(u: String): Boolean {
        val h = hostOf(u)
        return h == "163cn.tv" || (h.endsWith("y.qq.com") && u.contains("/fcgi-bin/u?"))
    }

    // ---------------------------------------------------------------- 导入
    class Imported(val name: String, val tracks: List<Track>, val lists: List<LinkImporter.NeList>)

    /** 导入一个平台链接。失败抛出带原因的异常 */
    suspend fun import(rawUrl: String): LinkImporter.AddedSource = withContext(Dispatchers.IO) {
        val final = if (isShort(rawUrl)) {
            try { LinkImporter.fetch(rawUrl).url }
            catch (e: Exception) { throw IllegalStateException("分享短链接打不开：${e.message ?: "网络错误"}") }
        } else rawUrl
        val ref = parse(final) ?: throw IllegalArgumentException("不是网易云 / QQ音乐 的链接")
        val label = LxPlat.labels[ref.plat] ?: ref.plat
        val id = "s" + java.lang.Long.toString(System.currentTimeMillis(), 36)
        val imp = try {
            if (ref.plat == "wy") wyImport(ref) else txImport(ref)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("$label 请求失败：${e.message ?: "网络错误"}")
        }
        if (ref.type != "home" && imp.tracks.isEmpty())
            throw IllegalStateException("$label 没有返回歌曲（歌单可能是私密的，或者网络 / 接口被限制）")
        val tracks = imp.tracks.map { it.copy(sourceId = id) }
        val lists = imp.lists.map { l -> LinkImporter.NeList(l.name, l.tracks.map { it.copy(sourceId = id) }) }
        val name = if (ref.type == "home") label else "$label · ${imp.name}".take(26)
        LinkImporter.AddedSource(MusicSource(id, name, rawUrl, SourceKind.Platform), tracks, lists)
    }

    // ---- 网易云
    private fun idsOf(arr: JSONArray?): List<String> =
        Catalog.objs(arr).mapNotNull { it.optLong("id", 0L).takeIf { v -> v > 0 }?.toString() }

    /** 歌单 / 榜单：(名字, 全部歌曲 ID) */
    private fun wyTrackIds(id: String): Pair<String, List<String>> {
        val v6 = runCatching { Catalog.wyJson("https://music.163.com/api/v6/playlist/detail?id=$id&n=1000&s=0").optJSONObject("playlist") }.getOrNull()
        val ids6 = idsOf(v6?.optJSONArray("trackIds"))
        if (v6 != null && ids6.isNotEmpty()) return v6.optString("name").ifBlank { "歌单" } to ids6
        val old = Catalog.wyJson("https://music.163.com/api/playlist/detail?id=$id").optJSONObject("result")
            ?: throw IllegalStateException("网易云没有返回这个歌单（可能是私密歌单或已删除）")
        return old.optString("name").ifBlank { "歌单" } to idsOf(old.optJSONArray("tracks"))
    }

    private fun wyPlaylist(id: String, limit: Int, rnd: Random? = null): Pair<String, List<Track>> {
        val (name, ids) = wyTrackIds(id)
        val pick = (if (rnd != null) ids.shuffled(rnd) else ids).take(limit)
        return name to Catalog.wySongs(pick)
    }

    private fun wyImport(ref: Ref): Imported = when (ref.type) {
        "song" -> {
            val t = Catalog.wySongs(listOf(ref.id))
            Imported(t.firstOrNull()?.title ?: "歌曲", t, emptyList())
        }
        "playlist" -> {
            val (name, tracks) = wyPlaylist(ref.id, Int.MAX_VALUE)       // 歌单有多少首就导入多少首
            Imported(name, tracks, listOf(LinkImporter.NeList(name, tracks)))
        }
        "album" -> {
            val a = Catalog.wyJson("https://music.163.com/api/album/${ref.id}").optJSONObject("album")
            val name = a?.optString("name").orEmpty().ifBlank { "专辑" }
            val tracks = Catalog.wySongs(idsOf(a?.optJSONArray("songs")))
            Imported(name, tracks, listOf(LinkImporter.NeList(name, tracks)))
        }
        "artist" -> {
            val j = Catalog.wyJson("https://music.163.com/api/artist/${ref.id}")
            val name = j.optJSONObject("artist")?.optString("name").orEmpty().ifBlank { "歌手" }
            val tracks = Catalog.wySongs(idsOf(j.optJSONArray("hotSongs")).take(50))
            Imported(name, tracks, listOf(LinkImporter.NeList("$name 热门歌曲", tracks)))
        }
        "user" -> {
            val j = Catalog.wyJson("https://music.163.com/api/user/playlist?uid=${ref.id}&limit=30&offset=0")
            val pls = Catalog.objs(j.optJSONArray("playlist")).filter { it.optInt("trackCount", 0) > 0 }.take(6)
            if (pls.isEmpty()) throw IllegalStateException("没有找到这个用户的公开歌单")
            val nick = pls.first().optJSONObject("creator")?.optString("nickname").orEmpty().ifBlank { "用户" }
            val rnd = Random(System.currentTimeMillis())
            val lists = pls.mapNotNull { p ->
                runCatching {
                    val (n, tr) = wyPlaylist(p.optLong("id").toString(), 15, rnd)    // 每个歌单随机取几首
                    LinkImporter.NeList(n, tr)
                }.getOrNull()
            }.filter { it.tracks.isNotEmpty() }
            Imported("$nick 的歌单", lists.flatMap { it.tracks }.distinctBy { it.id }, lists)
        }
        else -> Imported("网易云音乐", emptyList(), emptyList())          // 首页 = 只打开这个平台
    }

    // ---- QQ音乐
    private fun txToplistPage(topid: String, begin: Int, num: Int): Pair<List<Track>, Int> {
        val j = Catalog.txJson(
            "https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg?tpl=3&page=detail&date=&topid=$topid&type=top&song_begin=$begin&song_num=$num" +
                "&g_tk=5381&loginUin=0&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0"
        )
        val raw = Catalog.objs(j.optJSONArray("songlist"))
        return raw.mapNotNull { Catalog.txParse(it.optJSONObject("data") ?: it) } to j.optInt("total_song_num", 0)
    }

    /** 榜单前 num 首（每日推荐用，只取一页） */
    private fun txToplist(topid: String, num: Int): List<Track> = txToplistPage(topid, 0, num).first

    /** 榜单的全部歌曲：一页 300 首，翻页取到没有为止（接口不认翻页参数时，重复的一页会被识别出来并停止） */
    private fun txToplistAll(topid: String): List<Track> {
        val out = LinkedHashMap<String, Track>()
        var begin = 0
        var total = Int.MAX_VALUE
        while (begin < total && begin < 100_000) {
            val (page, t) = txToplistPage(topid, begin, 300)
            if (page.isEmpty()) break
            val before = out.size
            page.forEach { out.putIfAbsent(it.id, it) }
            if (out.size == before) break
            if (t > 0) total = t
            begin += page.size
        }
        return out.values.toList()
    }

    private fun txImport(ref: Ref): Imported = when (ref.type) {
        "song" -> {
            val j = Catalog.txJson("https://c.y.qq.com/v8/fcg-bin/fcg_play_single_song.fcg?songmid=${ref.id}&platform=yqq&format=json")
            val t = Catalog.objs(j.optJSONArray("data")).mapNotNull { Catalog.txParse(it) }
            Imported(t.firstOrNull()?.title ?: "歌曲", t, emptyList())
        }
        "playlist" -> {
            // 歌单有多少首就取多少首：一页 500 首，翻页（song_begin）取到没有为止
            val out = LinkedHashMap<String, Track>()
            var name = ""
            var begin = 0
            var total = Int.MAX_VALUE
            while (begin < total && begin < 100_000) {
                val j = Catalog.txJson(
                    "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&new_format=1&disstid=${ref.id}" +
                        "&song_begin=$begin&song_num=500&format=json&g_tk=5381&loginUin=0&hostUin=0&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0"
                )
                val cd = Catalog.objs(j.optJSONArray("cdlist")).firstOrNull()
                if (cd == null) {
                    if (begin == 0) throw IllegalStateException("QQ音乐没有返回这个歌单")
                    break
                }
                if (begin == 0) name = cd.optString("dissname")
                val page = Catalog.objs(cd.optJSONArray("songlist")).mapNotNull { Catalog.txParse(it) }
                if (page.isEmpty()) break
                val before = out.size
                page.forEach { out.putIfAbsent(it.id, it) }
                if (out.size == before) break
                val t = cd.optInt("total_song_num", 0).takeIf { it > 0 } ?: cd.optInt("songnum", 0).takeIf { it > 0 }
                total = t ?: (if (page.size >= 500) Int.MAX_VALUE else out.size)
                begin += page.size
            }
            val tracks = out.values.toList()
            val nm = name.ifBlank { "歌单" }
            Imported(nm, tracks, listOf(LinkImporter.NeList(nm, tracks)))
        }
        "album" -> {
            val key = if (ref.id.all { it.isDigit() }) "albumid" else "albummid"
            val j = Catalog.txJson(
                "https://c.y.qq.com/v8/fcg-bin/fcg_v8_album_detail_cp.fcg?$key=${ref.id}&format=json&inCharset=utf8&outCharset=utf-8" +
                    "&platform=yqq.json&newsong=1&needNewCode=0"
            )
            val d = j.optJSONObject("data")
            val name = d?.optString("name").orEmpty().ifBlank { "专辑" }
            val tracks = Catalog.objs(d?.optJSONArray("getSongInfo")).mapNotNull { Catalog.txParse(it) }
            Imported(name, tracks, listOf(LinkImporter.NeList(name, tracks)))
        }
        "artist" -> {
            val j = Catalog.txJson(
                "https://c.y.qq.com/v8/fcg-bin/fcg_v8_singer_track_cp.fcg?singermid=${ref.id}&begin=0&num=50&order=listen&format=json" +
                    "&inCharset=utf8&outCharset=utf-8&platform=yqq.json&newsong=1&needNewCode=0"
            )
            val d = j.optJSONObject("data")
            val name = d?.optString("singer_name").orEmpty().ifBlank { "歌手" }
            val tracks = Catalog.objs(d?.optJSONArray("list")).mapNotNull { Catalog.txParse(it.optJSONObject("musicData") ?: it) }
            Imported(name, tracks, listOf(LinkImporter.NeList("$name 热门歌曲", tracks)))
        }
        "toplist" -> {
            val tracks = txToplistAll(ref.id)
            Imported("榜单", tracks, listOf(LinkImporter.NeList("QQ音乐榜单", tracks)))
        }
        else -> Imported("QQ音乐", emptyList(), emptyList())
    }

    // ---------------------------------------------------------------- 每日推荐（混合）
    /** 网易云榜单：(榜单 ID, 名字) */
    private val wyCharts = listOf("3779629" to "新歌榜", "3778678" to "热歌榜", "19723756" to "飙升榜", "2884035" to "原创榜")

    /** QQ音乐榜单：(榜单 ID, 名字) */
    private val txCharts = listOf("26" to "热歌榜", "27" to "新歌榜", "62" to "飙升榜", "5" to "内地榜")

    private suspend fun wyLists(seed: Long): List<DailyList> = coroutineScope {
        wyCharts.mapIndexed { i, (cid, name) ->
            async(Dispatchers.IO) {
                runCatching {
                    val rnd = Random(seed * 31 + 1 + i)
                    val all = wyTrackIds(cid).second
                    val ids = all.take(60).shuffled(rnd).take(12)
                    val tracks = Catalog.wySongs(ids).distinctBy { it.id }
                    if (tracks.size >= 3) DailyList("wy-$cid", name, "wy", tracks, kind = "playlist", rawId = cid, count = all.size) else null
                }.getOrNull()
            }
        }.awaitAll().filterNotNull()
    }

    private suspend fun txLists(seed: Long): List<DailyList> = coroutineScope {
        txCharts.mapIndexed { i, (cid, name) ->
            async(Dispatchers.IO) {
                runCatching {
                    val rnd = Random(seed * 31 + 2 + i)
                    val (page, total) = txToplistPage(cid, 0, 30)
                    val tracks = page.shuffled(rnd).take(12).distinctBy { it.id }
                    if (tracks.size >= 3) DailyList("tx-$cid", name, "tx", tracks, kind = "toplist", rawId = cid, count = total) else null
                }.getOrNull()
            }
        }.awaitAll().filterNotNull()
    }

    /**
     * 每日推荐：每个平台的几个榜单各当作一个「歌单」，每个歌单随机抽 12 首歌；两个平台的歌单混在一起再按 seed 洗牌，
     * 第一个当主页的大横幅，后面的做长条 / 正方形。
     * seed 由「日期 + 手动换一批的次数」决定，同一天同一个 seed 抽到的一样。
     * 某个平台取不到就只用另一个；全都取不到返回空列表。
     */
    suspend fun dailyLists(plats: List<String>, seed: Long): List<DailyList> = coroutineScope {
        val parts = plats.map { p ->
            async(Dispatchers.IO) {
                runCatching { if (p == "wy") wyLists(seed) else txLists(seed) }.getOrDefault(emptyList())
            }
        }.awaitAll()
        interleave(parts).shuffled(Random(seed * 31 + 7))
    }

    // ---------------------------------------------------------------- 无限往下滑的推荐
    private val wyTags = listOf("华语", "流行", "民谣", "摇滚", "电子", "说唱", "轻音乐", "影视原声", "ACG", "古风", "治愈", "夜晚",
        "学习", "运动", "怀旧", "驾车", "欧美", "日语", "韩语", "粤语")

    private const val FEED_PER = 4          // 每个平台每一页取几个歌单

    private fun wyFeed(page: Int): List<DailyList> {
        val out = ArrayList<DailyList>()
        val tag = wyTags[page % wyTags.size]
        val round = page / wyTags.size          // 标签轮完一圈后，每个标签翻到下一批
        runCatching {
            val j = Catalog.wyJson("https://music.163.com/api/playlist/list?cat=${URLEncoder.encode(tag, "UTF-8")}&order=hot&offset=${round * FEED_PER}&limit=$FEED_PER")
            Catalog.objs(j.optJSONArray("playlists")).forEach { o ->
                val id = o.optLong("id")
                if (id <= 0) return@forEach
                out += DailyList(
                    "wy-pl-$id", o.optString("name").ifBlank { "歌单" }, "wy", emptyList(), "playlist", id.toString(),
                    o.optString("coverImgUrl").takeIf { it.startsWith("http") }?.let { "$it?param=400y400" },
                    o.optInt("trackCount", 0), o.optJSONObject("creator")?.optString("nickname").orEmpty()
                )
            }
        }
        if (page % 2 == 1) runCatching {                 // 隔一页插两张新专辑
            val j = Catalog.wyJson("https://music.163.com/api/album/new?area=ALL&offset=${(page / 2) * 2}&total=true&limit=2")
            Catalog.objs(j.optJSONArray("albums")).forEach { o ->
                val id = o.optLong("id")
                if (id <= 0) return@forEach
                out += DailyList(
                    "wy-al-$id", o.optString("name").ifBlank { "专辑" }, "wy", emptyList(), "album", id.toString(),
                    o.optString("picUrl").takeIf { it.startsWith("http") }?.let { "$it?param=400y400" },
                    o.optInt("size", 0), o.optJSONObject("artist")?.optString("name").orEmpty()
                )
            }
        }
        return out
    }

    private fun txFeed(page: Int): List<DailyList> {
        val out = ArrayList<DailyList>()
        val sin = page * FEED_PER
        runCatching {
            val j = Catalog.txJson(
                "https://c.y.qq.com/splcloud/fcgi-bin/fcg_get_diss_by_tag.fcg?picmid=1&rnd=${System.currentTimeMillis()}&g_tk=5381&loginUin=0&hostUin=0" +
                    "&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0&categoryId=10000000&sortId=5&sin=$sin&ein=${sin + FEED_PER - 1}"
            )
            Catalog.objs(j.optJSONObject("data")?.optJSONArray("list")).forEach { o ->
                val id = o.optString("dissid").ifBlank { o.optLong("dissid").toString() }
                if (id.isBlank() || id == "0") return@forEach
                out += DailyList(
                    "tx-pl-$id", o.optString("dissname").ifBlank { "歌单" }, "tx", emptyList(), "playlist", id,
                    o.optString("imgurl").takeIf { it.startsWith("http") }?.replace("http://", "https://"),
                    o.optInt("song_count", 0), o.optJSONObject("creator")?.optString("name").orEmpty()
                )
            }
        }
        return out
    }

    /**
     * 主页往下滑时不断追加的一页推荐：每个平台几个热门歌单（标签一路轮换，轮完一圈翻下一批）+ 隔页插几张新专辑，
     * 两个平台轮流排。取不到（网络 / 接口变了）返回空列表，不抛异常。
     */
    suspend fun feedPage(plats: List<String>, page: Int): List<DailyList> = coroutineScope {
        val parts = plats.map { p ->
            async(Dispatchers.IO) { runCatching { if (p == "wy") wyFeed(page) else txFeed(page) }.getOrDefault(emptyList()) }
        }.awaitAll()
        interleave(parts)
    }

    /** 点开一个歌单 / 专辑 / 榜单：取里面全部的歌曲（有多少取多少） */
    suspend fun loadFull(l: DailyList): List<Track> = withContext(Dispatchers.IO) {
        val ref = Ref(l.plat, l.kind, l.rawId)
        val imp = if (l.plat == "wy") wyImport(ref) else txImport(ref)
        imp.tracks.distinctBy { it.id }
    }

    /** 轮流取：每个列表各取第 1 首、各取第 2 首……（混合搜索 / 混合推荐用） */
    fun <T> interleave(lists: List<List<T>>): List<T> {
        val out = ArrayList<T>()
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) for (l in lists) if (i < l.size) out += l[i]
        return out
    }
}

/**
 * 平台自带的公开取地址接口（只有「添加了该平台链接」的平台才会用，见 PlaybackResolver）。
 * 免费歌可以播；VIP / 无版权的歌取不到，会带着原因报错。
 */
object BuiltinPlay {
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    fun resolve(plat: String, id: String): String = when (plat) {
        "wy" -> wy(id)
        "tx" -> tx(id)
        else -> throw PlaybackResolver.ResolveException("没有这个平台的播放接口")
    }

    private fun upgrade(u: String): String {
        val host = PlatLinks.hostOf(u)
        return if (u.startsWith("http://") && (host.endsWith("126.net") || host.endsWith("163.com"))) "https://" + u.removePrefix("http://") else u
    }

    private fun wy(id: String): String {
        // 1) 公开的取地址接口（设置里填了 Cookie 的话，VIP 歌也可能拿到）
        try {
            val j = Catalog.wyJson("https://music.163.com/api/song/enhance/player/url?id=$id&ids=%5B$id%5D&br=320000")
            val u = j.optJSONArray("data")?.optJSONObject(0)?.optString("url", "").orEmpty()
            if (u.startsWith("http")) return upgrade(u)
        } catch (e: Exception) { /* 继续试外链 */ }
        // 2) 官方外链：免费歌会 302 到真实地址，没有版权的会跳到 /404
        try {
            val c = URL("https://music.163.com/song/media/outer/url?id=$id.mp3").openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Referer", "https://music.163.com/")
            Cookies.get().takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Cookie", it) }
            val code = c.responseCode
            val loc = c.getHeaderField("Location")
            c.disconnect()
            if (code in 300..399 && !loc.isNullOrBlank() && !loc.contains("/404")) return upgrade(loc)
        } catch (e: Exception) {
            throw PlaybackResolver.ResolveException("网易云取播放地址失败：${e.message ?: "网络错误"}")
        }
        throw PlaybackResolver.ResolveException("网易云没有给出播放地址：这首歌是 VIP / 没有版权（可以在设置里填 Cookie，或导入音源脚本）")
    }

    private fun tx(mid: String): String {
        val req = JSONObject()
            .put("comm", JSONObject().put("uin", 0).put("format", "json").put("ct", 24).put("cv", 0))
            .put(
                "req_1", JSONObject().put("module", "vkey.GetVkeyServer").put("method", "CgiGetVkey").put(
                    "param", JSONObject()
                        .put("guid", "10000").put("uin", "0").put("loginflag", 1).put("platform", "20")
                        .put("songmid", JSONArray().put(mid)).put("songtype", JSONArray().put(0))
                        .put("filename", JSONArray().put("M500$mid$mid.mp3"))          // M500 = 128k mp3
                )
            )
        val data = try {
            Catalog.txJson("https://u.y.qq.com/cgi-bin/musicu.fcg?format=json&data=" + URLEncoder.encode(req.toString(), "UTF-8"))
                .optJSONObject("req_1")?.optJSONObject("data")
        } catch (e: Exception) {
            throw PlaybackResolver.ResolveException("QQ音乐取播放地址失败：${e.message ?: "网络错误"}")
        }
        val purl = data?.optJSONArray("midurlinfo")?.optJSONObject(0)?.optString("purl", "").orEmpty()
        if (purl.isBlank())
            throw PlaybackResolver.ResolveException("QQ音乐没有给出播放地址：这首歌是 VIP / 没有版权（可以在设置里填 Cookie，或导入音源脚本）")
        val sip = data?.optJSONArray("sip")?.optString(0, "").orEmpty().ifBlank { "https://dl.stream.qqmusic.qq.com/" }
        return sip + purl
    }
}
