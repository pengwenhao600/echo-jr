package com.echo.music

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.palette.graphics.Palette
import com.echo.music.holiday.Holiday
import com.echo.music.holiday.HolidayRepo
import com.echo.music.ui.CoverLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** 自定义歌单封面的文件（key = local / fav / 歌单 id） */
fun coverFile(ctx: Context, key: String) = File(File(ctx.filesDir, "covers"), key.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".jpg")

/** 主页「发现歌单」最多存多少个（存盘用，重启后第一帧就是这些） */
private const val FEED_KEEP = 80

/** 头像文件名（存在 filesDir 下） */
const val AVATAR_FILE = "avatar.jpg"

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("echo_prefs", Context.MODE_PRIVATE)
    private val engine = AudioEngine(app)
    // 启动时同步读盘：第一帧就是上次的曲库，不会先闪一下空白、也不会有"还没读完就被存盘盖掉"的竞态
    private val loaded = Store.load(app)
    private val cachedDaily = Store.loadDaily(app)       // 主页每日推荐的缓存（一天换一次）
    private val _ui = MutableStateFlow(
        AppUiState(
            sources = loaded.sources,
            pool = loaded.tracks.distinctBy { it.id },
            playlists = loaded.playlists,
            searchHistory = (prefs.getString("search_hist", "") ?: "").split("\n").filter { it.isNotBlank() },
            darkTheme = prefs.getBoolean("dark", true),
            traditional = prefs.getBoolean("trad", false),
            lyricFlat = prefs.getBoolean("lyric_flat", false),
            minimalMode = prefs.getBoolean("minimal", false),
            flowBg = prefs.getBoolean("flow_bg", false),
            playMode = runCatching { PlayMode.valueOf(prefs.getString("mode", null) ?: "Sequence") }
                .getOrDefault(PlayMode.Sequence),
            favorites = prefs.getStringSet("fav", emptySet())?.toSet() ?: emptySet(),
            userName = prefs.getString("user_name", "") ?: "",
            avatarRev = if (File(app.filesDir, AVATAR_FILE).exists()) prefs.getInt("avatar_rev", 0) else 0,
            scripts = LxManager.list(),
            cookie = Cookies.get(),
            holidayEnabled = prefs.getBoolean("holiday_on", true),
            holidayRepo = AppInfo.HOLIDAY_REPO,
            coverRevs = prefs.all.entries
                .filter { it.key.startsWith("cover_") && ((it.value as? Int) ?: 0) > 0 }
                .associate { it.key.removePrefix("cover_") to (it.value as Int) },
            daily = cachedDaily?.tracks.orEmpty(),
            dailyLists = cachedDaily?.lists.orEmpty(),
        )
    )
    val ui: StateFlow<AppUiState> = _ui.asStateFlow()
    private var toastSeq = 0
    private var lastTrackId: String? = null
    private val lyricTried = HashSet<String>()   // 本次运行里已经找过歌词的曲目，找不到也不反复请求
    // 主页每日推荐的状态：必须写在 init 之前（init 里的协程会立刻用到它们，写在后面会被初始化语句覆盖）
    private var dailyJob: Job? = null
    private var dailyRev = 0
    private var dailySig: String? = cachedDaily?.sig
    private var dailyDay: Long = cachedDaily?.day ?: -1L
    // 主页往下滑的「发现歌单」：同样必须写在 init 之前（init 里要恢复上次的内容）
    private var feedJob: Job? = null
    private var feedPage = 0
    private var feedMiss = 0

    init {
        engine.setPlayMode(_ui.value.playMode)
        syncPlats()
        restoreFeed()
        refreshSources()

        viewModelScope.launch {
            engine.state.collect { e ->
                _ui.update { s ->
                    val track = s.queue.getOrNull(e.index) ?: s.currentTrack
                    s.copy(
                        isPlaying = e.isPlaying,
                        currentIndex = e.index,
                        currentTrack = track,
                        positionMs = e.positionMs,
                        durationMs = e.durationMs,
                        progress = if (e.durationMs > 0) (e.positionMs.toFloat() / e.durationMs).coerceIn(0f, 1f) else 0f,
                        buffering = e.buffering,
                        lyricIndex = lyricIndexAt(track, e.positionMs),
                    )
                }
                val cur = _ui.value.currentTrack
                if (cur != null && cur.id != lastTrackId) {
                    lastTrackId = cur.id
                    maybeFetchLyrics(cur)
                    ensureCurrentArt(cur)
                }
            }
        }
        viewModelScope.launch {
            LxManager.scripts.collect { list ->
                _ui.update { it.copy(scripts = list) }
                refreshDaily()            // 导入 / 停用 / 删除脚本后，能用的平台变了，主页推荐跟着变（没变就什么都不做）
            }
        }
        viewModelScope.launch { engine.errors.collect { msg ->
            val scripts = LxManager.list().joinToString("\n") { "脚本「${it.name}」" + (it.error?.let { e -> "初始化失败：$e" } ?: "支持 ${it.caps.keys}") }
            val report = msg + "\n\n" + scripts.ifBlank { "没有导入任何音源脚本" } + "\n\n" + PlayLog.dump()
            getApplication<Application>().getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText("Echo 播放诊断", report))
            _ui.update { it.copy(playError = report) }
        } }
        viewModelScope.launch { engine.meta.collect { onMeta(it) } }
    }

    /** 启动时重新抓取已启用的音乐链接，主页的推荐内容跟着链接更新；抓取失败就保留已有内容 */
    private fun refreshSources() {
        viewModelScope.launch {
            for (src in _ui.value.sources.filter { it.enabled }) {
                val fresh = runCatching { LinkImporter.refresh(src) }.getOrNull() ?: continue
                if (fresh.isEmpty()) continue
                _ui.update { s ->
                    val keep = HashSet<String>().apply {
                        addAll(s.favorites)
                        s.playlists.forEach { if (it.kind == PlaylistKind.User) addAll(it.trackIds) }
                        s.queue.forEach { add(it.id) }
                        s.currentTrack?.let { add(it.id) }
                    }
                    val freshIds = fresh.map { it.id }.toHashSet()
                    val kept = s.pool.filter { it.sourceId != src.id || it.id in freshIds || it.id in keep }
                    s.copy(pool = mergePool(kept, fresh))
                }
                persist()
            }
        }
    }

    private fun lyricIndexAt(track: Track?, pos: Long): Int {
        val l = track?.lyrics ?: return -1
        if (l.isEmpty() || l[0].timeMs < 0) return -1          // 纯文本歌词没有时间轴
        var idx = -1
        for (i in l.indices) if (l[i].timeMs <= pos) idx = i else break
        return idx
    }

    private fun updateTrack(id: String, f: (Track) -> Track) = _ui.update { s ->
        s.copy(
            pool = s.pool.map { if (it.id == id) f(it) else it },
            queue = s.queue.map { if (it.id == id) f(it) else it },
            currentTrack = s.currentTrack?.let { if (it.id == id) f(it) else it },
        )
    }

    private fun mergePool(pool: List<Track>, add: List<Track>): List<Track> {
        val have = pool.map { it.id }.toHashSet()
        return pool + add.filter { have.add(it.id) }
    }

    /** 把 链接来源 + 全部曲目 + 歌单 存盘（异步，进程被杀前已提交的也会写完） */
    private fun persist() {
        val s = _ui.value
        Store.saveAsync(getApplication<Application>(), s.sources, s.pool, s.playlists)
    }

    /**
     * 切到一首歌时找歌词，优先级：内嵌标签 → 同名外挂文件 → 在线（TTML 数据库 / 平台官方）。
     * 本地歌曲只走前两步（不联网匹配）；靠音源脚本播放的平台歌曲直接走在线。
     */
    private fun maybeFetchLyrics(track: Track) {
        if (track.lyrics.isNotEmpty()) return
        if (!track.local && track.plat == null) return      // 普通网络音频没有歌词来源
        if (!lyricTried.add(track.id)) return
        viewModelScope.launch {
            val lines = LyricSources.load(getApplication<Application>(), track)
            updateTrack(track.id) { it.copy(lyrics = lines, lyricsLoaded = true) }
        }
    }

    /** 当前曲目：确保有封面和主色（列表里的封面由 CoverArt 懒加载） */
    private fun ensureCurrentArt(track: Track) {
        if (track.artwork != null || (!track.local && track.coverUrl == null)) return
        viewModelScope.launch {
            val img = CoverLoader.load(getApplication<Application>(), track) ?: return@launch
            val rgb = withContext(Dispatchers.Default) {
                val pal = Palette.from(img.asAndroidBitmap()).maximumColorCount(16).generate()
                pal.getVibrantColor(pal.getDominantColor(0))
            }
            updateTrack(track.id) { it.copy(artwork = img, seed = if (rgb != 0) Color(rgb) else it.seed) }
        }
    }

    private fun onMeta(m: MetaUpdate) {
        val track = _ui.value.queue.getOrNull(m.index) ?: return
        viewModelScope.launch(Dispatchers.Default) {
            var updated = track
            if (track.imported && track.plat == null) {
                m.title?.takeIf { it.isNotBlank() }?.let { updated = updated.copy(title = it) }
                m.artist?.takeIf { it.isNotBlank() }?.let { updated = updated.copy(artist = it) }
            }
            val bytes = m.artwork
            if (bytes != null && track.artwork == null) {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) {
                    val pal = Palette.from(bmp).maximumColorCount(16).generate()
                    val rgb = pal.getVibrantColor(pal.getDominantColor(0))
                    updated = updated.copy(artwork = bmp.asImageBitmap(), seed = if (rgb != 0) Color(rgb) else track.seed)
                }
            }
            if (updated != track) updateTrack(track.id) { updated }
        }
    }

    // ---------------------------------------------------------------- 节日效果
    private var holidayFetchedAt = 0L          // 上次问 GitHub 的时间（开机计时，毫秒）
    private var holidayJob: Job? = null

    private fun today() = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    /** 用存下来的 holiday.json 决定现在显不显示（开关 + 日期） */
    private fun applyHoliday() {
        val s = _ui.value
        if (s.holidayPreview) return
        val h = if (s.holidayEnabled && prefs.getString("holiday_from", "") == s.holidayRepo)
            Holiday.parse(prefs.getString("holiday_json", "") ?: "")?.takeIf { it.activeOn(today()) } else null
        _ui.update { it.copy(holiday = h) }
    }

    /** 打开应用、回到应用、以及每隔几分钟调用：读 GitHub 上的开关和日期；连不上就用上次的 */
    fun checkHoliday(report: Boolean = false) {
        applyHoliday()
        val s = _ui.value
        if (!s.holidayEnabled || s.holidayPreview) return
        val repo = HolidayRepo.normalize(s.holidayRepo) ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (holidayJob?.isActive == true || (holidayFetchedAt != 0L && now - holidayFetchedAt < 60_000L)) return
        holidayJob = viewModelScope.launch {
            val text = try { HolidayRepo.fetch(repo) }
                catch (e: java.io.IOException) {                          // 没网：下次再试
                    if (report) toast("节日效果拉取失败：${e.message}", ok = false)
                    return@launch
                }
            holidayFetchedAt = now
            if (text == null) prefs.edit().remove("holiday_json").apply()
            else prefs.edit().putString("holiday_from", s.holidayRepo).putString("holiday_json", text).apply()
            applyHoliday()
            if (report) reportHoliday(text)
        }
    }

    /** 打开开关时告诉用户结果：读到了什么、为什么没显示 */
    private fun reportHoliday(text: String?) {
        val h = text?.let { Holiday.parse(it) }
        val noAnim = android.provider.Settings.Global.getFloat(
            getApplication<Application>().contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        when {
            text == null -> toast("仓库根目录没找到 holiday.json（仓库要公开）", ok = false)
            h == null -> toast("holiday.json 格式不对", ok = false)
            !h.activeOn(today()) -> toast("今天不显示：switch=${h.switch}，${h.from}～${h.to.ifBlank { h.from }}", ok = false)
            noAnim -> toast("系统关闭了动画，节日效果不会显示", ok = false)
            else -> toast("节日效果已开启：${h.name}", ok = true)
        }
    }

    private fun resetHoliday() {
        holidayJob?.cancel()
        holidayFetchedAt = 0L
        _ui.update { it.copy(holiday = null, holidayPreview = false) }
    }

    fun setHolidayEnabled(on: Boolean) {
        prefs.edit().putBoolean("holiday_on", on).apply()
        _ui.update { it.copy(holidayEnabled = on) }
        resetHoliday()
        checkHoliday(report = on)
    }

    fun setHolidayRepo(input: String) {
        val repo = if (input.isBlank()) "" else HolidayRepo.normalize(input)
        if (repo == null) { toast("请填写「用户名/仓库名」", ok = false); return }
        prefs.edit().putString("holiday_repo", repo).apply()
        _ui.update { it.copy(holidayRepo = repo) }
        resetHoliday()
        checkHoliday()
        toast("已保存")
    }

    /** 不管开关和日期，直接看仓库里的效果；再点一次关掉 */
    fun toggleHolidayPreview() {
        if (_ui.value.holidayPreview) { resetHoliday(); checkHoliday(); return }
        val repo = HolidayRepo.normalize(_ui.value.holidayRepo)
        if (repo == null) { toast("先填写节日效果的 GitHub 仓库", ok = false); return }
        holidayJob?.cancel()
        holidayJob = viewModelScope.launch {
            val text = try { HolidayRepo.fetch(repo) }
                catch (e: java.io.IOException) { toast("连接 GitHub 失败：${e.message ?: "网络错误"}", ok = false); return@launch }
            if (text == null) { toast("没找到 holiday.json：仓库要公开、分支要是 main", ok = false); return@launch }
            val h = Holiday.parse(text)
            if (h == null) { toast("holiday.json 格式不对", ok = false); return@launch }
            prefs.edit().putBoolean("holiday_on", true).apply()
            _ui.update { it.copy(holiday = h, holidayPreview = true, holidayEnabled = true) }
            toast("正在预览：${h.name}，返回主页查看")
        }
    }

    // ---------------------------------------------------------------- 播放
    fun playIndex(i: Int) = engine.playIndex(i)
    fun closePlayError() = _ui.update { it.copy(playError = null) }

    /** 点哪个列表里的歌，就把那个列表设为播放队列，从这首开始 */
    fun play(list: List<Track>, track: Track) {
        val idx = list.indexOfFirst { it.id == track.id }
        if (idx < 0) return
        val cur = _ui.value.queue
        if (cur.size == list.size && cur.indices.all { cur[it].id == list[it].id }) {
            engine.playIndex(idx)
            return
        }
        _ui.update { it.copy(queue = list, currentTrack = list[idx], currentIndex = idx) }
        engine.setQueueAndPlay(list.map { it.toMediaItem() }, idx)
        ensureInPool(list[idx])
    }

    /** 在线搜索结果里的歌：播放或收藏时才收进曲库（归属原来源），之后可离线看到 */
    private fun ensureInPool(track: Track) {
        if (_ui.value.pool.any { it.id == track.id }) return
        val latest = _ui.value.queue.firstOrNull { it.id == track.id } ?: track
        _ui.update { it.copy(pool = mergePool(it.pool, listOf(latest))) }
        persist()
    }
    fun togglePlay() = engine.toggle()
    fun next() = engine.next()
    fun prev() = engine.prev()
    fun seekTo(fraction: Float) = engine.seekToFraction(fraction)
    fun seekToMs(ms: Long) = engine.seekToMs(ms)

    fun setPlayMode(m: PlayMode) {
        engine.setPlayMode(m)
        prefs.edit().putString("mode", m.name).apply()
        _ui.update { it.copy(playMode = m) }
    }

    fun cyclePlayMode() {
        val m = _ui.value.playMode.next()
        setPlayMode(m)
        toast(m.label)
    }

    // ---------------------------------------------------------------- 链接来源（一次添加一个）
    fun addSource(text: String) {
        if (_ui.value.importBusy) return
        _ui.update { it.copy(importBusy = true) }
        viewModelScope.launch {
            try {
                val out = ImportHub.import(text)
                var added = 0
                for (a in out.sources) {
                    if (_ui.value.sources.any { it.url == a.source.url }) continue          // 已经添加过
                    val imported = a.lists.mapIndexed { i, l ->
                        Playlist("pl:${a.source.id}:$i", l.name, l.tracks.map { t -> t.id }.distinct(), PlaylistKind.Imported, a.source.id)
                    }
                    _ui.update {
                        it.copy(
                            sources = it.sources + a.source,
                            pool = mergePool(it.pool, a.tracks),
                            playlists = it.playlists + imported,
                        )
                    }
                    added++
                }
                if (added > 0) { persist(); syncPlats(); refreshDaily() }
                _ui.update { it.copy(importBusy = false, importDialogOpen = false, drawerOpen = false) }
                // 汇总提示：脚本 / 链接 / 失败原因
                val broken = out.scripts.filter { it.error != null }
                val parts = ArrayList<String>()
                if (out.scripts.isNotEmpty()) parts += "已导入 ${out.scripts.size} 个音源脚本"
                if (added > 0) {
                    // 平台链接：说明开了哪个平台、导入了几首
                    val plat = out.sources.filter { it.source.kind == SourceKind.Platform }.joinToString("、") { a ->
                        val label = PlatLinks.platOfUrl(a.source.url)?.let { LxPlat.labels[it] } ?: ""
                        label + if (a.tracks.isNotEmpty()) " ${a.tracks.size} 首" else "（搜索和每日推荐已打开）"
                    }
                    parts += "已添加 $added 个链接" + if (plat.isNotBlank()) "：$plat" else ""
                }
                if (parts.isEmpty()) parts += "该链接已添加"
                var msg = parts.joinToString("，")
                broken.firstOrNull()?.let { msg += "。「${it.name}」初始化失败：${it.error}" }
                if (out.notes.isNotEmpty()) msg += "。${out.notes.size} 个链接没成功：${out.notes.first()}"
                toast(msg, ok = broken.isEmpty() && out.notes.isEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(importBusy = false) }
                toast(e.message ?: "添加失败", ok = false)
            }
        }
    }

    // ---------------------------------------------------------------- 自定义音源（LX 脚本）
    private fun scriptTask(busy: String, block: suspend () -> String) {
        if (_ui.value.scriptBusy != null) return
        _ui.update { it.copy(scriptBusy = busy) }
        viewModelScope.launch {
            try { toast(block()) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { toast(e.message ?: "操作失败", ok = false) }
            finally { _ui.update { it.copy(scriptBusy = null) } }
        }
    }

    private fun scriptResult(s: LxScript, verb: String): String =
        if (s.error != null) throw LxException("已保存「${s.name}」，但初始化失败：${s.error}") else "$verb「${s.name}」"

    /** 从本地 .js 文件导入 */
    fun importScriptFile(uri: Uri) = scriptTask("正在导入脚本…") {
        val app = getApplication<Application>()
        val (name, bytes) = withContext(Dispatchers.IO) {
            var n = "自定义音源"
            runCatching {
                app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) n = c.getString(0).orEmpty().removeSuffix(".js").ifBlank { n }
                }
            }
            val b = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw LxException("无法读取这个文件")
            n to b
        }
        if (bytes.size > 8 * 1024 * 1024) throw LxException("文件太大（超过 8 MB），不像是音源脚本")
        scriptResult(LxManager.importText(String(bytes, Charsets.UTF_8), null, name), "已导入")
    }

    fun updateScript(id: String) = scriptTask("正在更新脚本…") { scriptResult(LxManager.update(id), "已更新") }

    fun removeScript(id: String) { LxManager.remove(id); toast("已移除音源脚本") }

    fun setScriptEnabled(id: String, on: Boolean) = LxManager.setEnabled(id, on)

    fun setCookie(c: String) {
        Cookies.set(c)
        _ui.update { it.copy(cookie = c.trim()) }
        toast(if (c.isBlank()) "已清除 Cookie" else "已保存 Cookie")
    }

    fun setSourceEnabled(id: String, on: Boolean) {
        _ui.update { s -> s.copy(sources = s.sources.map { if (it.id == id) it.copy(enabled = on) else it }) }
        persist()
        syncPlats()
        refreshDaily()
    }

    fun removeSource(id: String) {
        _ui.update { s ->
            s.copy(
                sources = s.sources.filter { it.id != id },
                pool = s.pool.filter { it.sourceId != id },
                playlists = s.playlists.filter { it.sourceId != id },
                onlineResults = s.onlineResults.filter { it.sourceId != id },
                favorites = s.favorites,
            )
        }
        persist()
        syncPlats()
        refreshDaily()
        toast("已移除")
    }

    // ---------------------------------------------------------------- 平台链接 / 主页每日推荐
    /** 把「已启用的平台链接」告诉播放线程（它要知道哪些平台可以用平台自己的公开接口取地址） */
    private fun syncPlats() {
        PlatLinks.linkPlats = _ui.value.sources
            .filter { it.enabled && it.kind == SourceKind.Platform }
            .mapNotNull { PlatLinks.platOfUrl(it.url) }.toSet()
    }

    private fun todayNumber(): Long = (System.currentTimeMillis() + java.util.TimeZone.getDefault().rawOffset) / 86_400_000L

    // ---------------------------------------------------------------- 主页往下滑：不断加载更多歌单 / 专辑
    /** 启动时把上次滑出来的「发现歌单」原样放回去（同一天、同一组平台才用）：退出再进来，主页和离开时一样，不会重新刷一遍 */
    private fun restoreFeed() {
        val saved = Store.loadFeed(getApplication<Application>()) ?: return
        val sig = _ui.value.activePlats.joinToString(",")
        if (saved.day != todayNumber() || saved.sig != sig || saved.lists.isEmpty() || _ui.value.dailyLists.isEmpty()) return
        feedPage = saved.page
        _ui.update { it.copy(feed = saved.lists) }
    }

    private fun saveFeed() {
        val s = _ui.value
        if (s.feed.size > FEED_KEEP) return       // 太长就不再更新存盘（存盘里的页数要和内容对得上）
        val sig = s.activePlats.joinToString(",")
        Store.saveFeed(getApplication<Application>(), todayNumber(), sig, feedPage, s.feed)
    }

    private fun resetFeed() {
        feedJob?.cancel()
        feedPage = 0
        feedMiss = 0
        _ui.update { if (it.feed.isEmpty() && !it.feedBusy && !it.feedEnd) it else it.copy(feed = emptyList(), feedBusy = false, feedEnd = false) }
        Store.clearFeed(getApplication<Application>())
    }

    /** 主页滑到靠近底部时调用：再取一页。连续两页都取不到才算「到底了」 */
    fun loadMoreFeed() {
        val s = _ui.value
        if (s.feedBusy || s.feedEnd) return
        val plats = s.activePlats.filter { it in Catalog.searchable }
        if (plats.isEmpty()) return
        val page = feedPage
        _ui.update { it.copy(feedBusy = true) }
        feedJob = viewModelScope.launch {
            val items = PlatLinks.feedPage(plats, page)
            _ui.update { cur ->
                val have = cur.feed.mapTo(HashSet()) { it.id } + cur.dailyLists.map { it.id }
                val fresh = items.filter { it.id !in have }
                if (fresh.isEmpty()) feedMiss++ else feedMiss = 0
                feedPage = page + 1
                cur.copy(feed = cur.feed + fresh, feedBusy = false, feedEnd = feedMiss >= 3)
            }
            saveFeed()
        }
    }

    // ---------------------------------------------------------------- 歌单 / 专辑详情页（从右边平推进来）
    private var detailJob: Job? = null

    /** 打开一个歌单 / 专辑：先显示预览，再取全部歌曲；autoPlay = 取完直接从第一首开始播 */
    fun openDetail(l: DailyList, autoPlay: Boolean = false) {
        detailJob?.cancel()
        _ui.update { it.copy(detail = DetailPage(l, l.tracks, loading = true), cardExpanded = false, drawerOpen = false) }
        detailJob = viewModelScope.launch {
            var full: List<Track>? = null
            var err: String? = null
            try {
                full = PlatLinks.loadFull(l)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                err = e.message ?: "网络错误"
            }
            _ui.update { cur ->
                val d = cur.detail
                when {
                    d == null || d.list.id != l.id -> cur
                    !full.isNullOrEmpty() -> cur.copy(detail = d.copy(tracks = full, loading = false, error = null))
                    d.tracks.isNotEmpty() -> cur.copy(detail = d.copy(loading = false, error = null))      // 取完整的失败了，至少还有预览
                    else -> cur.copy(detail = d.copy(loading = false, error = err ?: "没有取到歌曲（网络问题、接口被限制，或者歌单是私密的）"))
                }
            }
            if (autoPlay) {
                val d = _ui.value.detail
                if (d != null && d.list.id == l.id && d.tracks.isNotEmpty()) play(d.tracks, d.tracks.first())
            }
        }
    }

    fun retryDetail() {
        val d = _ui.value.detail ?: return
        openDetail(d.list)
    }

    fun closeDetail() {
        detailJob?.cancel()
        _ui.update { if (it.detail == null) it else it.copy(detail = null) }
    }

    /**
     * 主页每日推荐：从能用的平台（网易云 / QQ音乐）的榜单里按日期抽歌，混排。
     *  · 导入了音源脚本 → 两个平台混合；只添加了某个平台的链接 → 只拉那个平台；脚本 + 链接 → 混合
     *  · 一天换一次；平台组合变了（导入 / 停用 / 删除了脚本或链接）也会重新拉；force = 手动「换一批」
     */
    fun refreshDaily(force: Boolean = false) {
        val plats = _ui.value.activePlats
        if (plats.isEmpty()) {
            dailyJob?.cancel()
            dailySig = null
            _ui.update { if (it.dailyLists.isEmpty() && !it.dailyBusy && it.feed.isEmpty()) it else it.copy(daily = emptyList(), dailyLists = emptyList(), dailyBusy = false) }
            resetFeed()
            return
        }
        val sig = plats.joinToString(",")
        val day = todayNumber()
        if (!force) {
            if (dailySig == sig && dailyDay == day && _ui.value.dailyLists.isNotEmpty()) return      // 今天的已经有了
            if (dailySig == sig && dailyJob?.isActive == true) return                           // 正在取
        }
        dailyJob?.cancel()
        if (dailySig != sig) { _ui.update { it.copy(daily = emptyList(), dailyLists = emptyList()) }; resetFeed() }
        else if (force) resetFeed()       // 平台组合变了：旧推荐里有已经关掉的平台的歌，先清掉
        dailySig = sig
        _ui.update { it.copy(dailyBusy = true) }
        dailyJob = viewModelScope.launch {
            try {
                val seed = day * 1000 + (if (force) ++dailyRev else 0)
                val lists = PlatLinks.dailyLists(plats, seed)
                if (lists.isNotEmpty()) {
                    dailyDay = day
                    val tracks = lists.flatMap { it.tracks }.distinctBy { it.id }
                    _ui.update { it.copy(daily = tracks, dailyLists = lists, dailyBusy = false) }
                    Store.saveDaily(getApplication<Application>(), day, sig, lists)
                } else {
                    _ui.update { it.copy(dailyBusy = false) }
                    if (force) toast("获取推荐失败（网络问题或接口被限制）", ok = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(dailyBusy = false) }
                if (force) toast("获取推荐失败：${e.message ?: "网络错误"}", ok = false)
            }
        }
    }

    // ---------------------------------------------------------------- 在线搜索（通过已添加的链接）
    private var searchJob: Job? = null
    private var searchKey = ""          // 现在手里的在线结果是用什么搜出来的（搜索词 + 当时能用的来源）

    private fun searchKeyOf(s: AppUiState, q: String) = q + "|" + s.activePlats.joinToString(",") + "|" +
        s.sources.filter { it.enabled && it.searchTemplate != null }.joinToString(",") { it.id }

    /** 这个词的结果是否还在（或正在搜）：切页回来时不用清空重搜 */
    fun hasResultsFor(q: String): Boolean {
        val s = _ui.value
        val query = q.trim()
        return s.onlineQuery == query && searchKey == searchKeyOf(s, query) && (s.onlineBusy || s.onlineResults.isNotEmpty())
    }

    fun clearOnlineResults() {
        searchJob?.cancel()
        _ui.update { if (it.onlineResults.isEmpty() && !it.onlineBusy) it else it.copy(onlineResults = emptyList(), onlineBusy = false, onlineQuery = "") }
    }

    /**
     * 在线搜索（导入了音源脚本或链接才会搜）：
     *  · 能用的音乐平台（见 AppUiState.activePlats）：导入了音源脚本 = 网易云 + QQ音乐 一起搜；只添加了网易云链接 = 只搜网易云；
     *    只添加了 QQ音乐链接 = 只搜 QQ音乐；脚本和链接都有 = 混合搜。一页一页取回全部结果，取到一页就显示一页
     *  · 设置里打开了的普通链接来源（带搜索接口的）：各自按链接搜索
     * 所有来源的结果轮流混排（网易云一首、QQ一首、链接一首……）。都没有 = 没有在线结果（搜索页会提示先导入音源脚本或链接）。
     */
    fun searchOnline(q: String) {
        searchJob?.cancel()
        val query = q.trim()
        if (query.isEmpty() || query.startsWith("http")) {
            _ui.update { it.copy(onlineResults = emptyList(), onlineBusy = false, onlineQuery = "") }
            return
        }
        val s = _ui.value
        searchKey = searchKeyOf(s, query)
        // 和参考软件一样：导入了音源脚本时酷我也一起搜，排在最前
        val plats = (if (s.scripts.any { it.enabled }) listOf("kw") else emptyList()) + s.activePlats.filter { it in Catalog.searchable }
        val custom = s.sources.filter {
            it.enabled && (it.kind == SourceKind.Api || it.kind == SourceKind.Page) && it.searchTemplate != null
        }
        if (plats.isEmpty() && custom.isEmpty()) {
            _ui.update { it.copy(onlineResults = emptyList(), onlineBusy = false, onlineQuery = query) }
            return
        }
        // 先把旧结果清掉再搜：搜索中界面只显示本地匹配，绝不停留在上一次的搜索结果上
        _ui.update { it.copy(onlineResults = emptyList(), onlineBusy = true, onlineQuery = query) }
        searchJob = viewModelScope.launch {
            // 每个来源各存一份结果，轮流混排起来（网易云、QQ音乐、普通链接来源各出一首），边取边刷新
            val parts = LinkedHashMap<String, List<Track>>()
            val failed = java.util.Collections.synchronizedList(ArrayList<String>())
            fun publish() {
                val res = synchronized(parts) { PlatLinks.interleave(parts.values.toList()) }.distinctBy { it.id }
                _ui.update { if (it.onlineQuery == query) it.copy(onlineResults = res) else it }
            }
            synchronized(parts) {
                plats.forEach { parts["p:$it"] = emptyList() }
                custom.forEach { parts["s:${it.id}"] = emptyList() }
            }
            coroutineScope {
                plats.forEach { p ->
                    launch(Dispatchers.IO) {
                        try {
                            Catalog.search(p, query) { page ->
                                ensureActive()
                                synchronized(parts) { parts["p:$p"] = (parts["p:$p"] ?: emptyList()) + page }
                                publish()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed += (LxPlat.labels[p] ?: p)
                        }
                    }
                }
                custom.forEach { src ->
                    launch(Dispatchers.IO) {
                        try {
                            val r = LinkImporter.search(src, query)
                            synchronized(parts) { parts["s:${src.id}"] = r }
                            publish()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed += src.name
                        }
                    }
                }
            }
            ensureActive()
            _ui.update { if (it.onlineQuery == query) it.copy(onlineBusy = false) else it }
            val empty = synchronized(parts) { parts.values.all { it.isEmpty() } }
            if (empty && failed.isNotEmpty()) toast("搜索失败：${failed.joinToString("、")} 没有响应（网络问题或接口被限制）", ok = false)
        }
    }

    // ---------------------------------------------------------------- 导入本地音乐
    fun openLocalImport() = _ui.update {
        it.copy(localImportOpen = true, drawerOpen = false, localCandidates = emptyList(),
            localSelected = emptySet(), localScanning = false, localScanned = false)
    }

    fun closeLocalImport() = _ui.update { it.copy(localImportOpen = false) }

    fun scanLocal() {
        if (_ui.value.localScanning) return
        _ui.update { it.copy(localScanning = true) }
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { LocalMusic.scan(getApplication<Application>()) }.getOrDefault(emptyList()) }
            val have = _ui.value.pool.map { it.id }.toHashSet()
            _ui.update {
                it.copy(localScanning = false, localScanned = true,
                    localCandidates = found.filter { t -> t.id !in have }, localSelected = emptySet())
            }
        }
    }

    fun toggleLocalSelect(id: String) = _ui.update {
        it.copy(localSelected = if (id in it.localSelected) it.localSelected - id else it.localSelected + id)
    }

    fun selectAllLocal(all: Boolean) = _ui.update {
        it.copy(localSelected = if (all) it.localCandidates.map { t -> t.id }.toSet() else emptySet())
    }

    fun confirmLocalImport() {
        val s = _ui.value
        val chosen = s.localCandidates.filter { it.id in s.localSelected }
        if (chosen.isEmpty()) return
        _ui.update {
            it.copy(
                pool = mergePool(it.pool, chosen),
                localImportOpen = false, localCandidates = emptyList(), localSelected = emptySet(),
                currentScreen = Screen.Library, libraryPage = LibraryPage.Local, cardExpanded = false, detail = null,
            )
        }
        persist()
        toast("已添加 ${chosen.size} 首本地音乐")
    }

    fun setLibraryPage(p: LibraryPage) = _ui.update {
        it.copy(libraryPage = p, openPlaylistId = if (p == LibraryPage.Playlist) it.openPlaylistId else null)
    }

    fun openPlaylist(id: String) = _ui.update {
        it.copy(currentScreen = Screen.Library, libraryPage = LibraryPage.Playlist, openPlaylistId = id, detail = null,
            cardExpanded = false, drawerOpen = false)
    }

    // ---------------------------------------------------------------- 搜索页：搜索历史（只存关键词文字）
    private fun saveList(key: String, list: List<String>) = prefs.edit().putString(key, list.joinToString("\n")).apply()

    /** 记一条搜索关键词（新的在前，重复的提到最前面）。点搜索键、点结果播放、离开搜索页时调用 */
    fun recordSearch(q: String) {
        val t = q.trim().replace("\n", " ")
        if (t.isEmpty() || t.startsWith("http")) return
        val list = (listOf(t) + _ui.value.searchHistory.filterNot { it.equals(t, ignoreCase = true) }).take(200)
        if (list == _ui.value.searchHistory) return
        _ui.update { it.copy(searchHistory = list) }
        saveList("search_hist", list)
    }

    /** 删除选中的搜索历史（单条或多条） */
    fun removeSearchHistory(items: Set<String>) {
        if (items.isEmpty()) return
        val list = _ui.value.searchHistory.filter { it !in items }
        _ui.update { it.copy(searchHistory = list) }
        saveList("search_hist", list)
    }

    /** 在搜索结果里点开播放的歌：收进曲库（收藏 / 加歌单 / 重启后还在），搜索词也记进历史 */
    fun onSearchPlay(track: Track, query: String) {
        ensureInPool(track)
        recordSearch(query)
    }

    // ---------------------------------------------------------------- 歌单
    private fun newId(prefix: String) =
        prefix + java.lang.Long.toString(System.currentTimeMillis(), 36) + java.lang.Long.toString((Math.random() * 1296).toLong(), 36)

    fun openCoverMenu(key: String, title: String, deletable: Boolean) = _ui.update { it.copy(coverMenu = CoverMenuState(key, title, deletable)) }
    fun closeCoverMenu() = _ui.update { it.copy(coverMenu = null) }
    fun openNewPlaylist(forTrack: String? = null) = _ui.update { it.copy(newPlaylistOpen = true, newPlaylistForTrack = forTrack) }
    fun closeNewPlaylist() = _ui.update { it.copy(newPlaylistOpen = false, newPlaylistForTrack = null) }
    fun openAddSheet(trackId: String) = _ui.update { it.copy(addSheetTrackId = trackId) }
    fun closeAddSheet() = _ui.update { it.copy(addSheetTrackId = null) }

    fun createPlaylist(name: String) {
        val n = name.trim().take(30)
        if (n.isEmpty()) return
        val forTrack = _ui.value.newPlaylistForTrack
        val pl = Playlist(newId("u"), n, emptyList(), PlaylistKind.User)
        _ui.update { it.copy(playlists = it.playlists + pl, newPlaylistOpen = false, newPlaylistForTrack = null) }
        if (forTrack != null) addToPlaylist(pl.id, forTrack) else { persist(); toast("已创建歌单") }
    }

    /** 添加到歌单面板里点一个歌单：不在里面就加入（播放页的加号播放 十字→对勾 动画），已经在里面就移除 */
    fun togglePlaylistTrack(pid: String, trackId: String) {
        val pl = _ui.value.playlists.firstOrNull { it.id == pid } ?: return
        if (trackId in pl.trackIds) {
            _ui.update { s ->
                s.copy(
                    playlists = s.playlists.map { if (it.id == pid) it.copy(trackIds = it.trackIds - trackId) else it },
                    addSheetTrackId = null,
                )
            }
            persist()
            toast("已从「${pl.name}」移除")
        } else addToPlaylist(pid, trackId)
    }

    private fun addToPlaylist(pid: String, trackId: String) {
        val s = _ui.value
        val t = s.queue.firstOrNull { it.id == trackId } ?: s.onlineResults.firstOrNull { it.id == trackId } ?: s.daily.firstOrNull { it.id == trackId } ?: s.detail?.tracks?.firstOrNull { it.id == trackId }
        if (t != null) ensureInPool(t)
        _ui.update { st ->
            st.copy(
                playlists = st.playlists.map {
                    if (it.id == pid && trackId !in it.trackIds) it.copy(trackIds = it.trackIds + trackId) else it
                },
                addSheetTrackId = null,
                addFlash = st.addFlash + 1,
            )
        }
        persist()
        toast("已添加到「${_ui.value.playlists.firstOrNull { it.id == pid }?.name ?: ""}」")
    }

    fun deletePlaylist(id: String) {
        clearCover(id)
        _ui.update { s ->
            val open = s.openPlaylistId == id
            s.copy(
                playlists = s.playlists.filter { it.id != id },
                libraryPage = if (open) LibraryPage.None else s.libraryPage,
                openPlaylistId = if (open) null else s.openPlaylistId,
            )
        }
        persist()
        toast("已删除歌单")
    }

    fun removeFromPlaylist(pid: String, ids: Set<String>) {
        if (ids.isEmpty()) return
        _ui.update { s ->
            s.copy(playlists = s.playlists.map {
                if (it.id == pid) it.copy(trackIds = it.trackIds.filter { t -> t !in ids }) else it
            })
        }
        persist()
        toast("已移除 ${ids.size} 首")
    }

    // ---------------------------------------------------------------- 界面状态
    fun navigate(screen: Screen) =
        _ui.update {
            it.copy(
                currentScreen = screen, cardExpanded = false, drawerOpen = false,
                landscape = it.landscape && screen == Screen.Player,
                detail = null
            )
        }

    /** 播放页横屏模式开关（真正旋转屏幕由 MainActivity 根据这个状态去做） */
    fun setLandscape(on: Boolean) = _ui.update {
        it.copy(landscape = on && it.currentTrack != null, drawerOpen = false)
    }

    fun expandCard() = _ui.update { it.copy(cardExpanded = true) }
    fun collapseCard() = _ui.update { it.copy(cardExpanded = false) }
    fun openPlayerFromCard() = navigate(Screen.Player)
    fun setDrawer(open: Boolean) = _ui.update { it.copy(drawerOpen = open) }
    fun setImportDialog(open: Boolean) = _ui.update { it.copy(importDialogOpen = open) }
    fun openSettings() = _ui.update { it.copy(settingsOpen = true, drawerOpen = false) }
    fun closeSettings() = _ui.update { it.copy(settingsOpen = false) }

    fun setDark(dark: Boolean) {
        prefs.edit().putBoolean("dark", dark).apply()
        _ui.update { it.copy(darkTheme = dark) }
    }
    fun toggleDark() = setDark(!_ui.value.darkTheme)

    fun setTraditional(on: Boolean) {
        prefs.edit().putBoolean("trad", on).apply()
        _ui.update { it.copy(traditional = on) }
    }
    fun toggleTraditional() = setTraditional(!_ui.value.traditional)

    fun setLyricFlat(flat: Boolean) {
        prefs.edit().putBoolean("lyric_flat", flat).apply()
        _ui.update { it.copy(lyricFlat = flat) }
    }
    fun toggleLyricFlat() = setLyricFlat(!_ui.value.lyricFlat)

    fun setMinimalMode(on: Boolean) {
        prefs.edit().putBoolean("minimal", on).apply()
        _ui.update { it.copy(minimalMode = on) }
    }
    fun toggleMinimalMode() = setMinimalMode(!_ui.value.minimalMode)

    fun setFlowBg(on: Boolean) {
        prefs.edit().putBoolean("flow_bg", on).apply()
        _ui.update { it.copy(flowBg = on) }
    }

    // ---------------------------------------------------------------- 个人资料（昵称 / 头像，默认都是空的，在设置里改）
    fun setUserName(name: String) {
        val n = name.take(24)
        prefs.edit().putString("user_name", n).apply()
        _ui.update { it.copy(userName = n) }
    }

    fun setAvatar(uri: Uri) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val app = getApplication<Application>()
                    val bmp = decodeSquare(app, uri, 512) ?: return@runCatching false
                    File(app.filesDir, AVATAR_FILE).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    true
                }.getOrDefault(false)
            }
            if (ok) {
                val rev = prefs.getInt("avatar_rev", 0) + 1
                prefs.edit().putInt("avatar_rev", rev).apply()
                _ui.update { it.copy(avatarRev = rev) }
            } else toast("无法读取这张图片", ok = false)
        }
    }

    fun clearAvatar() {
        File(getApplication<Application>().filesDir, AVATAR_FILE).delete()
        prefs.edit().putInt("avatar_rev", 0).apply()
        _ui.update { it.copy(avatarRev = 0) }
    }

    /** 从相册选的图：按 EXIF 转正 → 居中裁成正方形 → 缩到 size */
    private fun decodeSquare(ctx: Context, uri: Uri, size: Int): Bitmap? {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
        val raw = cr.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val degrees = runCatching {
            cr.openInputStream(uri)?.use { st ->
                when (android.media.ExifInterface(st).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL
                )) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        }.getOrDefault(0f)
        val m = minOf(raw.width, raw.height)
        val matrix = Matrix().apply {
            if (degrees != 0f) postRotate(degrees)
            if (m > size) postScale(size.toFloat() / m, size.toFloat() / m)
        }
        return Bitmap.createBitmap(raw, (raw.width - m) / 2, (raw.height - m) / 2, m, m, matrix, true)
    }

    // ---------------------------------------------------------------- 自定义歌单封面（本地音乐 / 我喜欢的 / 歌单）
    fun setCover(key: String, uri: Uri) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = decodeSquare(app, uri, 768) ?: return@runCatching false
                    val f = coverFile(app, key)
                    f.parentFile?.mkdirs()
                    f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    true
                }.getOrDefault(false)
            }
            if (ok) {
                // 版本号用时间戳：恢复默认后再换一张，也不会读到旧缓存
                val rev = (System.currentTimeMillis() / 1000L).toInt()
                prefs.edit().putInt("cover_$key", rev).apply()
                _ui.update { it.copy(coverRevs = it.coverRevs + (key to rev)) }
            } else toast("无法读取这张图片", ok = false)
        }
    }

    fun clearCover(key: String) {
        coverFile(getApplication<Application>(), key).delete()
        prefs.edit().remove("cover_$key").apply()
        _ui.update { it.copy(coverRevs = it.coverRevs - key) }
    }

    /** 从「我喜欢的」里批量移除 */
    fun removeFavorites(ids: Set<String>) {
        if (ids.isEmpty()) return
        val next = _ui.value.favorites - ids
        prefs.edit().putStringSet("fav", next).apply()
        _ui.update { it.copy(favorites = next) }
        toast("已移出喜欢 ${ids.size} 首")
    }

    // ---------------------------------------------------------------- 删除本地音乐
    /** 把曲目从音乐库里移除（只是移出 Echo 的曲库，不会删除手机里的文件）；正在播放的被删时停止播放 */
    fun deleteTracks(ids: Set<String>) {
        if (ids.isEmpty()) return
        val s = _ui.value
        val playingRemoved = s.currentTrack?.id?.let { it in ids } == true
        if (playingRemoved) {
            engine.clear()
            lastTrackId = null
        } else {
            engine.removeItems(ids)
        }
        val newFavs = s.favorites - ids
        prefs.edit().putStringSet("fav", newFavs).apply()
        _ui.update {
            val newQueue = if (playingRemoved) emptyList() else it.queue.filter { t -> t.id !in ids }
            it.copy(
                pool = it.pool.filter { t -> t.id !in ids },
                playlists = it.playlists.map { p -> p.copy(trackIds = p.trackIds.filter { t -> t !in ids }) },
                queue = newQueue,
                favorites = newFavs,
                currentTrack = if (playingRemoved) null else it.currentTrack,
                currentIndex = if (playingRemoved) 0 else newQueue.indexOfFirst { t -> t.id == it.currentTrack?.id }.coerceAtLeast(0),
                isPlaying = if (playingRemoved) false else it.isPlaying,
                progress = if (playingRemoved) 0f else it.progress,
                positionMs = if (playingRemoved) 0L else it.positionMs,
                durationMs = if (playingRemoved) 0L else it.durationMs,
                lyricIndex = if (playingRemoved) -1 else it.lyricIndex,
                cardExpanded = if (playingRemoved) false else it.cardExpanded,
                currentScreen = if (playingRemoved && it.currentScreen == Screen.Player) Screen.Home else it.currentScreen,
            )
        }
        persist()
        toast("已移除 ${ids.size} 首")
    }

    fun toggleFavorite(id: String) {
        val added = id !in _ui.value.favorites
        if (added) {
            val t = _ui.value.queue.firstOrNull { it.id == id } ?: _ui.value.onlineResults.firstOrNull { it.id == id } ?: _ui.value.daily.firstOrNull { it.id == id } ?: _ui.value.detail?.tracks?.firstOrNull { it.id == id }
            if (t != null) ensureInPool(t)
        }
        val next = if (added) _ui.value.favorites + id else _ui.value.favorites - id
        prefs.edit().putStringSet("fav", next).apply()
        _ui.update { it.copy(favorites = next) }
        toast(if (added) "已加入喜欢" else "已取消喜欢")
    }

    private fun toast(text: String, ok: Boolean = true) {
        val seq = ++toastSeq
        _ui.update { it.copy(toast = ToastMsg(seq, text, ok)) }
        viewModelScope.launch {
            delay(if (ok) 1700L else 4500L)   // 失败提示停留久一点，免得来不及看（以前 1.7 秒一闪就没了，像「没反应」）
            _ui.update { s -> if (s.toast?.seq == seq) s.copy(toast = null) else s }
        }
    }

    override fun onCleared() { engine.release() }
}
