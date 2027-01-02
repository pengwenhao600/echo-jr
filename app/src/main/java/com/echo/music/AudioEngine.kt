package com.echo.music

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class EngineState(
    val index: Int = 0,
    val isPlaying: Boolean = false,      // 用户视角的"正在播放"（含缓冲中）
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val buffering: Boolean = false,
)

class MetaUpdate(val index: Int, val title: String?, val artist: String?, val artwork: ByteArray?)

/** Media3 ExoPlayer 封装：真实网络流（允许 http↔https 跨协议重定向）、轮询进度、三种播放模式、失败自动跳过 */
@OptIn(UnstableApi::class)
class AudioEngine(context: Context) {

    init { LxManager.init(context) }

    private val http = DefaultHttpDataSource.Factory()
        .setUserAgent(PlayProbe.UA)
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(8_000)
        .setReadTimeoutMs(10_000)

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                // echo://平台/歌曲ID（以及旧版存下来的外链）在真正开始加载时才换成可播放地址：只向自定义音源脚本要
                ResolvingDataSource.Factory(DefaultDataSource.Factory(context, http)) { spec ->
                    if (PlaybackResolver.needsResolve(spec.uri)) {
                        try { spec.withUri(android.net.Uri.parse(PlaybackResolver.resolve(spec.uri))) }
                        catch (e: java.io.IOException) { throw e }
                        catch (e: Exception) { throw java.io.IOException(e.message ?: "解析播放地址失败", e) }
                    } else spec
                }
            ).setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                // 取地址失败不要让播放器反复重试（否则会一直转圈），直接报错
                override fun getMinimumLoadableRetryCount(dataType: Int): Int = 1
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                    if (generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }.any { it is PlaybackResolver.ResolveException }) C.TIME_UNSET
                    else super.getRetryDelayMsFor(loadErrorInfo)
            })
        )
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply { repeatMode = Player.REPEAT_MODE_ALL }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()
    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val errors: SharedFlow<String> = _errors.asSharedFlow()
    private val _meta = MutableSharedFlow<MetaUpdate>(extraBufferCapacity = 8)
    val meta: SharedFlow<MetaUpdate> = _meta.asSharedFlow()

    private var mode = PlayMode.Sequence
    private var errorStreak = 0

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = publish()
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) errorStreak = 0
                publish()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = publish()
            override fun onPlayerError(error: PlaybackException) {
                // 取地址失败时，把具体原因（没导入音源 / VIP·版权限制 / 脚本不支持 / 脚本出错）带给用户
                PlayLog.add("播放器错误 ${error.errorCodeName}：${error.cause?.message}")
                var reason: String? = null
                var c: Throwable? = error.cause
                while (c != null && reason == null) { if (c is PlaybackResolver.ResolveException) reason = c.message; c = c.cause }
                _errors.tryEmit(reason?.let { "无法播放：$it" } ?: "无法播放该音频（${error.errorCodeName}），已尝试下一首")
                val n = player.mediaItemCount
                if (n > 1 && errorStreak < minOf(n - 1, 2)) {     // 最多连跳两首          // 失效/VIP 歌曲自动跳过，避免卡死
                    errorStreak++
                    player.seekTo((player.currentMediaItemIndex + 1) % n, 0L)
                    player.prepare()
                    player.play()
                }
                publish()
            }
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                _meta.tryEmit(
                    MetaUpdate(player.currentMediaItemIndex, mediaMetadata.title?.toString(),
                        mediaMetadata.artist?.toString(), mediaMetadata.artworkData)
                )
            }
        })
        scope.launch {
            var since = 0L
            var item = -1
            while (isActive) {
                // 保险：同一首歌缓冲超过 70 秒就停下并报错，绝不无限转圈
                val now = android.os.SystemClock.elapsedRealtime()
                if (player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady || item != player.currentMediaItemIndex) {
                    since = now
                    item = player.currentMediaItemIndex
                } else if (now - since > 70_000L) {
                    PlayLog.add("缓冲超过 70 秒，已停止")
                    player.stop()
                    _errors.tryEmit("无法播放：加载超时")
                    publish()
                }
                if (player.isPlaying || player.playbackState == Player.STATE_BUFFERING) publish()
                delay(50)
            }
        }
    }

    private fun publish() {
        val dur = player.duration
        val pb = player.playbackState
        _state.value = EngineState(
            index = player.currentMediaItemIndex.coerceAtLeast(0),
            isPlaying = player.playWhenReady && pb != Player.STATE_IDLE && pb != Player.STATE_ENDED,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = if (dur == C.TIME_UNSET) 0L else dur.coerceAtLeast(0L),
            buffering = pb == Player.STATE_BUFFERING,
        )
    }

    private fun ensurePrepared() { if (player.playbackState == Player.STATE_IDLE) player.prepare() }

    /** 换一整个播放队列并从 index 开始播放 */
    fun setQueueAndPlay(items: List<MediaItem>, index: Int) {
        if (items.isEmpty()) return
        errorStreak = 0
        player.setMediaItems(items, index.coerceIn(0, items.size - 1), 0L)
        player.prepare()
        player.play()
        publish()
    }

    fun playIndex(i: Int) { player.seekTo(i, 0L); ensurePrepared(); player.play(); publish() }

    fun toggle() {
        ensurePrepared()
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause() else player.play()
        publish()
    }

    /** 单曲循环下手动切歌也要真的切到下一首，所以按索引自己算 */
    fun next() {
        val n = player.mediaItemCount
        if (n == 0) return
        ensurePrepared()
        if (mode == PlayMode.RepeatOne) player.seekTo((player.currentMediaItemIndex + 1) % n, 0L)
        else if (player.hasNextMediaItem()) player.seekToNextMediaItem() else player.seekTo(0, 0L)
        player.play(); publish()
    }

    fun prev() {
        val n = player.mediaItemCount
        if (n == 0) return
        ensurePrepared()
        if (player.currentPosition > 3000L) player.seekTo(0L)
        else if (mode == PlayMode.RepeatOne) player.seekTo((player.currentMediaItemIndex - 1 + n) % n, 0L)
        else if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem() else player.seekTo(n - 1, 0L)
        player.play(); publish()
    }

    fun seekToFraction(f: Float) {
        val d = player.duration
        if (d != C.TIME_UNSET && d > 0) { player.seekTo((d * f.coerceIn(0f, 1f)).toLong()); publish() }
    }

    fun seekToMs(ms: Long) { player.seekTo(ms.coerceAtLeast(0L)); publish() }

    fun setPlayMode(m: PlayMode) {
        mode = m
        player.shuffleModeEnabled = m == PlayMode.Shuffle
        player.repeatMode = if (m == PlayMode.RepeatOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_ALL
    }

    /** 清空队列并停止（正在播放的歌被从音乐库移除时用） */
    fun clear() {
        player.stop()
        player.clearMediaItems()
        publish()
    }

    /** 把队列里指定 id 的曲目移除（不是当前曲目时不会打断播放） */
    fun removeItems(ids: Set<String>) {
        for (i in player.mediaItemCount - 1 downTo 0) {
            if (player.getMediaItemAt(i).mediaId in ids) player.removeMediaItem(i)
        }
        publish()
    }

    fun release() { scope.cancel(); player.release() }
}
