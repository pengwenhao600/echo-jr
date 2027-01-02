package com.echo.music

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * 把「链接来源 + 全部曲目 + 歌单」存到 filesDir/library.json，重启后直接恢复。
 * 存盘走独立的单线程执行器（不挂在 ViewModel 的协程上）：划掉后台、进程被杀前已经提交的写入也会写完；
 * 写入用「先写临时文件再改名」，不会因为中途被杀而留下半个文件。
 */
object Store {
    class Loaded(val sources: List<MusicSource>, val tracks: List<Track>, val playlists: List<Playlist>)

    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "echo-store").apply { isDaemon = false } }
    private fun file(ctx: Context) = File(ctx.filesDir, "library.json")

    fun load(ctx: Context): Loaded = synchronized(lock) {
        val empty = Loaded(emptyList(), emptyList(), emptyList())
        val f = file(ctx)
        if (!f.exists()) return empty
        runCatching {
            val root = JSONObject(f.readText())
            val srcArr = root.optJSONArray("sources") ?: JSONArray()
            val sources = (0 until srcArr.length()).mapNotNull { i ->
                val o = srcArr.optJSONObject(i) ?: return@mapNotNull null
                if (o.optString("kind") in REMOVED_KINDS) return@mapNotNull null        // 旧版本的内置平台来源已移除
                MusicSource(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    url = o.optString("url"),
                    kind = runCatching { SourceKind.valueOf(o.optString("kind")) }.getOrDefault(SourceKind.Api),
                    searchTemplate = o.optString("tpl", "").ifBlank { null },
                    enabled = o.optBoolean("on", true),
                )
            }
            val trArr = root.optJSONArray("tracks") ?: JSONArray()
            val tracks = (0 until trArr.length()).mapNotNull { i ->
                runCatching { trArr.optJSONObject(i)?.let(::trackFromJson) }.getOrNull()
            }
            val plArr = root.optJSONArray("playlists") ?: JSONArray()
            val playlists = (0 until plArr.length()).mapNotNull { i ->
                runCatching { plArr.optJSONObject(i)?.let(::playlistFromJson) }.getOrNull()
            }
            Loaded(sources, tracks, playlists)
        }.getOrElse {
            // 文件损坏时留一份副本，不让下一次存盘把它直接盖掉
            runCatching { f.copyTo(File(ctx.filesDir, "library.json.bad"), overwrite = true) }
            empty
        }
    }

    /** 异步存盘：调用后立刻返回；快照在调用时就已经定下 */
    fun saveAsync(ctx: Context, sources: List<MusicSource>, tracks: List<Track>, playlists: List<Playlist>) {
        val app = ctx.applicationContext
        val json = runCatching { toJson(sources, tracks, playlists) }.getOrNull() ?: return
        writer.execute { write(app, json) }
    }

    private fun write(ctx: Context, json: String) = synchronized(lock) {
        runCatching {
            val tmp = File(ctx.filesDir, "library.json.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(file(ctx))) { file(ctx).writeText(json); tmp.delete() }
        }
    }

    private fun toJson(sources: List<MusicSource>, tracks: List<Track>, playlists: List<Playlist>): String {
        val root = JSONObject()
        root.put("sources", JSONArray().also { arr ->
            sources.forEach { s ->
                arr.put(JSONObject().put("id", s.id).put("name", s.name).put("url", s.url)
                    .put("kind", s.kind.name).put("tpl", s.searchTemplate ?: "").put("on", s.enabled))
            }
        })
        root.put("tracks", JSONArray().also { arr -> tracks.forEach { arr.put(trackToJson(it)) } })
        root.put("playlists", JSONArray().also { arr ->
            playlists.forEach { p ->
                arr.put(JSONObject().put("id", p.id).put("name", p.name).put("kind", p.kind.name)
                    .put("src", p.sourceId ?: "")
                    .put("ids", JSONArray().also { ids -> p.trackIds.forEach { ids.put(it) } }))
            }
        })
        return root.toString()
    }

    // ---- 主页每日推荐的缓存（一天换一次；重启后第一帧就是上次的内容）
    class Daily(val day: Long, val sig: String, val lists: List<DailyList>) {
        val tracks: List<Track> get() = lists.flatMap { it.tracks }.distinctBy { it.id }
    }

    private fun dailyFile(ctx: Context) = File(ctx.filesDir, "daily.json")

    private fun dailyListsFromJson(arr: JSONArray): List<DailyList> = (0 until arr.length()).mapNotNull { i ->
        runCatching {
            val l = arr.optJSONObject(i) ?: return@runCatching null
            if (!l.has("rawId")) return@runCatching null        // 旧版缓存没有歌单 ID，点开取不到歌：丢掉，主页会重新取
            val ta = l.optJSONArray("tracks") ?: JSONArray()
            val tr = (0 until ta.length()).mapNotNull { j -> runCatching { ta.optJSONObject(j)?.let(::trackFromJson) }.getOrNull() }
            if (tr.isEmpty()) null else DailyList(
                l.optString("id"), l.optString("name"), l.optString("plat"), tr,
                l.optString("kind", "playlist"), l.optString("rawId"), l.optString("cover").ifBlank { null }, l.optInt("count", 0), l.optString("desc")
            )
        }.getOrNull()
    }

    private fun dailyListsToJson(lists: List<DailyList>): JSONArray = JSONArray().also { arr ->
        lists.forEach { l ->
            arr.put(JSONObject().put("id", l.id).put("name", l.name).put("plat", l.plat)
                .put("kind", l.kind).put("rawId", l.rawId).put("count", l.count).put("cover", l.coverUrl ?: "").put("desc", l.desc)
                .put("tracks", JSONArray().also { a -> l.tracks.forEach { a.put(trackToJson(it)) } }))
        }
    }

    fun loadDaily(ctx: Context): Daily? = synchronized(lock) {
        runCatching {
            val f = dailyFile(ctx)
            if (!f.exists()) return@runCatching null
            val o = JSONObject(f.readText())
            // 旧版本存的是平铺的 tracks：读出来 lists 为空，主页会重新取一次
            Daily(o.optLong("day"), o.optString("sig"), dailyListsFromJson(o.optJSONArray("lists") ?: JSONArray()))
        }.getOrNull()
    }

    fun saveDaily(ctx: Context, day: Long, sig: String, lists: List<DailyList>) {
        val app = ctx.applicationContext
        val json = runCatching {
            JSONObject().put("day", day).put("sig", sig).put("lists", dailyListsToJson(lists)).toString()
        }.getOrNull() ?: return
        writer.execute {
            synchronized(lock) { runCatching { dailyFile(app).writeText(json) } }
        }
    }

    // ---- 主页往下滑出来的「发现歌单」（和每日推荐同一天、同一组平台才会被用上）
    class Feed(val day: Long, val sig: String, val page: Int, val lists: List<DailyList>)

    private fun feedFile(ctx: Context) = File(ctx.filesDir, "feed.json")

    fun loadFeed(ctx: Context): Feed? = synchronized(lock) {
        runCatching {
            val f = feedFile(ctx)
            if (!f.exists()) return@runCatching null
            val o = JSONObject(f.readText())
            Feed(o.optLong("day"), o.optString("sig"), o.optInt("page"), dailyListsFromJson(o.optJSONArray("lists") ?: JSONArray()))
        }.getOrNull()
    }

    fun saveFeed(ctx: Context, day: Long, sig: String, page: Int, lists: List<DailyList>) {
        val app = ctx.applicationContext
        val json = runCatching {
            JSONObject().put("day", day).put("sig", sig).put("page", page).put("lists", dailyListsToJson(lists)).toString()
        }.getOrNull() ?: return
        writer.execute {
            synchronized(lock) { runCatching { feedFile(app).writeText(json) } }
        }
    }

    fun clearFeed(ctx: Context) {
        val app = ctx.applicationContext
        writer.execute { synchronized(lock) { runCatching { feedFile(app).delete() } } }
    }

    private fun playlistFromJson(o: JSONObject): Playlist? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        if (o.optString("kind") in REMOVED_PLAYLIST_KINDS) return null
        val ids = o.optJSONArray("ids") ?: JSONArray()
        return Playlist(
            id = id,
            name = o.optString("name"),
            trackIds = (0 until ids.length()).map { ids.optString(it) }.filter { it.isNotBlank() },
            kind = runCatching { PlaylistKind.valueOf(o.optString("kind")) }.getOrDefault(PlaylistKind.User),
            sourceId = o.optString("src", "").ifBlank { null },
        )
    }

    // 旧版本内置平台留下的来源类型；旧版本自动获取的「每日推荐 / 推荐歌单」也在这里清掉
    private val REMOVED_KINDS = setOf("Kugou", "Kuwo", "Migu")
    private val REMOVED_PLAYLIST_KINDS = setOf("Daily", "Recommended")

    internal fun trackToJson(t: Track) = JSONObject()
        .put("id", t.id).put("title", t.title).put("artist", t.artist).put("url", t.url)
        .put("seed", t.seed.toArgb()).put("cover", t.coverUrl ?: "")
        .put("src", t.sourceId ?: "")
        .put("local", t.local).put("alb", t.localAlbumId)
        .put("plat", t.plat ?: "").put("pid", t.platId ?: "")
        .put("durationMs", t.durationMs).put("albumName", t.albumName)
        .put("albumId", t.albumId ?: "").put("albumMid", t.albumMid ?: "")
        .put("lxMeta", JSONObject(t.lxMeta)).put("lxHashes", JSONObject(t.lxHashes))

    internal fun trackFromJson(o: JSONObject): Track? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        val url0 = o.optString("url").takeIf { it.isNotBlank() } ?: return null
        val local = o.optBoolean("local", false)
        if (o.optBoolean("auto", false)) return null          // 旧版本自动获取的每日推荐/推荐歌单曲目：不再保留
        // 旧版本的平台标记换成脚本协议里的平台键：网易云（ne 字段）→ wy，qq → tx；酷狗/酷我/咪咕没有对应的搜索，保留标记交给脚本播放
        val ne = o.optLong("ne", 0L).takeIf { it > 0L }
        var plat = o.optString("plat", "").ifBlank { null }
        var platId = o.optString("pid", "").ifBlank { null }
        var url = url0
        if (ne != null) { plat = "wy"; platId = ne.toString() }
        if (plat == "qq") plat = "tx"
        if (url.startsWith("echo://ne/")) url = "echo://wy/" + url.removePrefix("echo://ne/")
        if (url.startsWith("echo://qq/")) url = "echo://tx/" + url.removePrefix("echo://qq/")
        return Track(
            id = id,
            title = o.optString("title"),
            artist = o.optString("artist"),
            url = url,
            seed = Color(o.optInt("seed", 0xFF5B5BD6.toInt())),
            imported = !local,
            coverUrl = o.optString("cover", "").ifBlank { null },
            lyricsLoaded = plat == null,
            sourceId = o.optString("src", "").ifBlank { null },
            local = local,
            localAlbumId = o.optLong("alb", 0L),
            plat = plat,
            platId = platId,
            durationMs = o.optLong("durationMs", 0L).coerceAtLeast(0L),
            albumName = o.optString("albumName", ""),
            albumId = o.optString("albumId", "").ifBlank { null },
            albumMid = o.optString("albumMid", "").ifBlank { null },
            lxMeta = o.optJSONObject("lxMeta")?.let { json -> buildMap { json.keys().forEach { k -> put(k, json.optString(k)) } } } ?: emptyMap(),
            lxHashes = o.optJSONObject("lxHashes")?.let { json -> buildMap { json.keys().forEach { k -> put(k, json.optString(k)) } } } ?: emptyMap(),
        )
    }
}
