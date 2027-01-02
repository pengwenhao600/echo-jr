package com.echo.music

import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.echo.music.holiday.Holiday

enum class Screen { Home, Search, Library, Player }

/** 音乐库里的子页：None = 音乐库首页（两个入口卡片） */
enum class LibraryPage { None, Local, Favorites, Playlist }

/** 链接来源类型：返回 JSON 的接口 / 网页 / 音频直链或播放列表 / 音乐平台链接（网易云、QQ音乐） */
enum class SourceKind { Api, Page, Audio, Platform }

/** 用户添加的一个音乐链接（来源）：可在设置里启用/停用/删除，也用来在线搜索 */
data class MusicSource(
    val id: String,
    val name: String,
    val url: String,
    val kind: SourceKind,
    val searchTemplate: String? = null,   // 含 {q} 的搜索地址；为空表示该来源只能浏览、不能在线搜索
    val enabled: Boolean = true,
)

/** 歌单类型：User 自建 / Imported 从链接里导入 */
enum class PlaylistKind { User, Imported }

data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<String>,
    val kind: PlaylistKind = PlaylistKind.User,
    val sourceId: String? = null,
)

enum class PlayMode(val label: String) {
    Sequence("顺序循环"), Shuffle("随机播放"), RepeatOne("单曲循环");

    fun next(): PlayMode = entries[(ordinal + 1) % entries.size]
}

/** 逐字/逐音节歌词里的一个字（时间为整首歌的绝对毫秒；text 里可带空格，拼起来 = 整行文字） */
data class LyricWord(val startMs: Long, val endMs: Long, val text: String)

/**
 * 一行歌词。timeMs < 0 表示纯文本歌词（没有时间轴）。
 * words 不为空 = 逐字歌词（卡拉 OK 式高亮）；为空 = 整行进度填充。
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
    val endMs: Long = 0L,
    val roman: String? = null,
    val words: List<LyricWord> = emptyList(),
)

/**
 * 主页推荐里的一个「歌单 / 榜单 / 专辑」。
 * · 大横幅和长条歌单带一份 12 首的预览（tracks）；无限往下滑出来的那些 tracks 是空的，点开才会取完整歌曲。
 * · kind：playlist / toplist / album；rawId 是平台里的 ID，打开时按它取全部歌曲。
 */
class DailyList(
    val id: String,
    val name: String,
    val plat: String,
    val tracks: List<Track>,
    val kind: String = "playlist",
    val rawId: String = "",
    val coverUrl: String? = null,
    val count: Int = 0,
    val desc: String = "",
) {
    val platName: String get() = if (plat == "wy") "网易云音乐" else "QQ音乐"
    val kindName: String get() = when (kind) { "album" -> "专辑"; "toplist" -> "榜单"; else -> "歌单" }
    val total: Int get() = if (count > 0) count else tracks.size

    /** 封面：有预览曲目就用第一首的封面，否则用平台给的封面地址（都是正方形，按原比例裁切显示，不拉伸） */
    val coverTrack: Track? by lazy {
        tracks.firstOrNull() ?: coverUrl?.let {
            Track(id = "cov:$id", title = name, artist = "", url = "", seed = Color.hsv((id.hashCode().mod(360)).toFloat(), 0.5f, 0.72f), coverUrl = it)
        }
    }

    /** 「网易云音乐 · 歌单 · 128 首」 */
    val meta: String get() = buildString {
        append(platName).append(" · ").append(kindName)
        if (total > 0) append(" · ").append(total).append(" 首")
    }
}

/** 点开一个歌单 / 专辑后的详情页：tracks 先是预览，取完整歌曲后换成全部；loading 表示还在取 */
data class DetailPage(
    val list: DailyList,
    val tracks: List<Track>,
    val loading: Boolean = false,
    val error: String? = null,
)

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val url: String,
    val seed: Color,
    val lyrics: List<LyricLine> = emptyList(),
    val artwork: ImageBitmap? = null,
    val imported: Boolean = false,
    val coverUrl: String? = null,
    val lyricsLoaded: Boolean = true,
    val sourceId: String? = null,        // 属于哪个链接来源（本地/演示曲目为 null）
    val local: Boolean = false,          // 本地音乐（url 为 content:// URI）
    val localAlbumId: Long = 0L,
    val plat: String? = null,            // 音源脚本里的平台键（LX 协议：wy / tx / kg / kw / mg）；只有靠脚本取播放地址的曲目才有
    val platId: String? = null,          // 平台内歌曲 ID，播放时交给音源脚本
    val durationMs: Long = 0L,           // 完整歌曲时长；LX 的 interval 需要 mm:ss
    val albumName: String = "",         // LX musicInfo.albumName
    val albumId: String? = null,         // 平台专辑 ID
    val albumMid: String? = null,        // QQ 音乐专辑 mid
    val lxMeta: Map<String, String> = emptyMap(), // 平台特有 LX 字段（hash、strMediaMid 等）
    val lxHashes: Map<String, String> = emptyMap(), // 各音质对应 hash（例如酷狗）
) {
    fun toMediaItem(): MediaItem {
        // echo:// 只作为播放器内部的解析占位符。把原曲目一并登记，解析播放 URL 时
        // 必须把同一份完整歌曲信息交给 LX 脚本，不能只凭 platform/id 重建空曲目。
        val playbackUri = if (url.startsWith("echo://", ignoreCase = true)) PlaybackResolver.register(this) else url
        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(playbackUri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).build())
            .build()
    }
}

data class ToastMsg(val seq: Int, val text: String, val ok: Boolean = true)

/** 单向数据流的唯一 UI 状态 */
data class AppUiState(
    val playError: String? = null,       // 播放失败的诊断内容，非空时弹窗显示
    val currentScreen: Screen = Screen.Home,
    val isPlaying: Boolean = false,
    val currentTrack: Track? = null,
    val progress: Float = 0f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val buffering: Boolean = false,
    val lyricIndex: Int = -1,
    val pool: List<Track> = emptyList(),        // 已知的全部曲目（各链接来源 + 本地）
    val sources: List<MusicSource> = emptyList(),
    val queue: List<Track> = emptyList(),       // 当前播放队列（点哪个列表就播哪个列表）
    val currentIndex: Int = 0,
    val favorites: Set<String> = emptySet(),
    val cardExpanded: Boolean = false,   // false = 状态0 悬浮小卡；true = 状态1 半屏歌词
    val drawerOpen: Boolean = false,
    val importDialogOpen: Boolean = false,
    val importBusy: Boolean = false,
    val settingsOpen: Boolean = false,
    val darkTheme: Boolean = true,       // 全局深色/浅色（只换背景与文字对比色，组件形态不变）
    val traditional: Boolean = false,
    val lyricFlat: Boolean = false,      // 播放页歌词样式：false = 凹陷（右侧沉下去），true = 平面
    val minimalMode: Boolean = false,    // 极简模式：播放页 6 秒没操作，除了歌词什么都慢慢淡出（手一碰屏幕再慢慢回来）
    val flowBg: Boolean = false,         // 背景流光：播放页背景 = 封面主色 + 缓慢流动的光斑（设置里开关）
    val playMode: PlayMode = PlayMode.Sequence,
    val landscape: Boolean = false,      // 播放页横屏模式（只在 Screen.Player 下有效，离开播放页自动退出）
    val userName: String = "",          // 侧边栏昵称，默认为空（在设置里自己改）
    val avatarRev: Int = 0,              // 头像版本号，0 = 没有头像；换头像时 +1 触发重新加载
    val toast: ToastMsg? = null,
    // 在线搜索
    val onlineResults: List<Track> = emptyList(),
    val onlineBusy: Boolean = false,
    val onlineQuery: String = "",             // onlineResults 对应的搜索词；和输入框不一致就说明是旧结果，不显示
    // 主页每日推荐（网易云 / QQ音乐 混合；按当前能用的平台拉取）
    val daily: List<Track> = emptyList(),          // 所有推荐歌单里的歌（去重）：按 id 找歌用
    val dailyLists: List<DailyList> = emptyList(),
    val feed: List<DailyList> = emptyList(),          // 主页往下滑不断加载出来的更多歌单 / 专辑
    val feedBusy: Boolean = false,
    val feedEnd: Boolean = false,
    val detail: DetailPage? = null,                   // 非空 = 正在显示歌单 / 专辑详情页（从右边平推进来）
    val dailyBusy: Boolean = false,
    // 自定义音源（LX 脚本）
    val scripts: List<LxScript> = emptyList(),
    val scriptBusy: String? = null,           // 正在导入/更新的脚本提示文字；null = 空闲
    val cookie: String = "",                  // 通用 Cookie（可选）
    // 搜索页没输入时显示：搜索过的关键词（只有文字，新的在前，存盘）
    val searchHistory: List<String> = emptyList(),
    // 音乐库
    val libraryPage: LibraryPage = LibraryPage.None,
    // 歌单
    val playlists: List<Playlist> = emptyList(),
    // 节日效果（从 GitHub 取）
    val holiday: Holiday? = null,
    val holidayEnabled: Boolean = true,
    val holidayRepo: String = "",             // 用户名/仓库名
    val holidayPreview: Boolean = false,
    val coverRevs: Map<String, Int> = emptyMap(),   // 自定义封面版本号（key = local / fav / 歌单 id）
    val openPlaylistId: String? = null,
    val addSheetTrackId: String? = null,      // 不为空 = 显示「添加到歌单」面板
    val coverMenu: CoverMenuState? = null,   // 音乐库里长按某一项弹出的菜单（换封面 / 恢复默认 / 删除）；弹窗画在最外层，盖住底部胶囊
    val newPlaylistOpen: Boolean = false,
    val newPlaylistForTrack: String? = null,  // 新建完歌单后顺便把这首加进去
    val addFlash: Int = 0,                    // 每成功加入一次歌单 +1，播放页的加号据此播放 十字→对勾→绿→灰 动画
    // 导入本地音乐
    val localImportOpen: Boolean = false,
    val localScanning: Boolean = false,
    val localScanned: Boolean = false,
    val localCandidates: List<Track> = emptyList(),
    val localSelected: Set<String> = emptySet(),
) {
    /** 已启用来源的曲目 + 本地；停用的来源其曲目不显示 */
    val library: List<Track>
        get() {
            val off = sources.filter { !it.enabled }.map { it.id }.toSet()
            return if (off.isEmpty()) pool else pool.filter { it.sourceId == null || it.sourceId !in off }
        }

    /**
     * 现在能用的音乐平台（wy = 网易云，tx = QQ音乐），搜索、主页推荐都按它来：
     *  · 导入了能用的音源脚本 → 网易云 + QQ音乐 一起（混合）
     *  · 添加了某个平台的链接（music.163.com / y.qq.com …）→ 这个平台
     *  · 两个都有 → 两个平台混合
     */
    val activePlats: List<String>
        get() {
            val set = HashSet<String>()
            if (scripts.any { it.enabled }) { set += "wy"; set += "tx" }
            sources.forEach { s -> if (s.enabled && s.kind == SourceKind.Platform) PlatLinks.platOfUrl(s.url)?.let { set += it } }
            return PlatLinks.ORDER.filter { it in set }
        }

    /** 歌单里的曲目（按歌单顺序，已停用来源的曲目不算） */
    fun playlistTracks(p: Playlist): List<Track> {
        val m = library.associateBy { it.id }
        return p.trackIds.mapNotNull { m[it] }
    }
}

object Lrc {
    private val tag = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")

    /** 每行格式： [mm:ss.xx]原文|译文   （译文可省略） */
    fun parse(raw: String, bilingual: Boolean = true): List<LyricLine> = raw.lineSequence().mapNotNull { line ->
        val m = tag.find(line) ?: return@mapNotNull null
        val ms = m.groupValues[1].toLong() * 60_000L +
            m.groupValues[2].toLong() * 1000L +
            (m.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L)
        val body = line.substring(m.range.last + 1).trim()
        if (body.isEmpty()) return@mapNotNull null
        if (!bilingual) return@mapNotNull LyricLine(ms, body)
        val parts = body.split("|", limit = 2)
        LyricLine(ms, parts[0].trim(), parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() })
    }.sortedBy { it.timeMs }.toList()
}

fun trackFromUrl(url: String): Track {
    val name = runCatching { Uri.parse(url).lastPathSegment }.getOrNull()
        ?.substringBeforeLast('.')
        ?.let { Uri.decode(it) }
        ?.takeIf { it.isNotBlank() }
        ?: "网络音频"
    val hue = ((url.hashCode() and 0x7fffffff) % 360).toFloat()
    return Track(
        id = "url:$url",
        title = name,
        artist = "网络音频",
        url = url,
        seed = Color.hsv(hue, 0.55f, 0.75f),
        imported = true,
    )
}

/** 长按菜单对应的对象：key = local / fav / 歌单 id（同时也是自定义封面的 key）；deletable = 可以删除（歌单） */
data class CoverMenuState(val key: String, val title: String, val deletable: Boolean)
