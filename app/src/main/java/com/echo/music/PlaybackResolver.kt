package com.echo.music

import android.net.Uri
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 播放地址。曲目里存的是 echo://平台键/歌曲ID（wy / tx / kg / kw / mg），真正开始播放时才取地址：
 *  1. 导入了音源脚本（LX 协议）：先问脚本；
 *  2. 脚本不行（没导入 / 不支持该平台 / 出错），而且添加了该平台的链接（网易云 / QQ音乐）：用平台自己的公开接口（BuiltinPlay）；
 *  3. 都不行：带着具体原因报出来（没导入音源 / 脚本不支持 / 脚本出错 / VIP·版权限制），不会悄悄换别的渠道。
 */
object PlaybackResolver {
    class ResolveException(msg: String) : IOException(msg)

    private val cache = ConcurrentHashMap<String, Pair<String, Long>>()
    private const val TTL = 10 * 60_000L

    /** 旧版本存下来的 echo://ne/、echo://qq/ 地址，对应现在的 wy / tx */
    private fun platKey(host: String): String = when (host) { "ne" -> "wy"; "qq" -> "tx"; else -> host }

    /** 旧版本存下来的网易云外链（music.163.com/song/media/outer/url?id=xxx.mp3）：取出歌曲 ID，同样交给脚本 */
    private fun legacyId(uri: Uri): String? =
        if (uri.host == "music.163.com" && uri.path?.startsWith("/song/media/outer/url") == true)
            uri.getQueryParameter("id")?.removeSuffix(".mp3")?.takeIf { it.isNotBlank() } else null

    fun needsResolve(uri: Uri): Boolean = uri.scheme == "echo" || legacyId(uri) != null

    /** 播放线程里调用，允许阻塞 */
    fun resolve(uri: Uri): String {
        val key = uri.toString()
        cache[key]?.let { (u, t) -> if (System.currentTimeMillis() - t < TTL) return u }
        val (plat, id) = legacyId(uri)?.let { "wy" to it }
            ?: ((uri.host ?: throw ResolveException("无效地址")).let { platKey(it) } to (uri.lastPathSegment ?: throw ResolveException("无效地址")))
        val probe = Track(
            id = "$plat:$id", title = "", artist = "", url = uri.toString(),
            seed = androidx.compose.ui.graphics.Color.Gray, plat = plat, platId = id,
        )
        val url = resolveUrl(plat, id, probe)
        cache[key] = url to System.currentTimeMillis()
        return url
    }

    private fun resolveUrl(plat: String, id: String, probe: Track): String {
        val builtin = plat in PlatLinks.linkPlats                 // 添加了这个平台的链接 = 可以用平台自己的公开接口
        var scriptError: String? = null
        if (!builtin || LxManager.list().any { it.enabled }) {
            try { return LxManager.resolve(probe) }
            catch (e: LxException) { scriptError = e.message ?: "音源脚本没有返回播放地址" }
            catch (e: Exception) { scriptError = e.message ?: "解析播放地址失败" }
            if (!builtin) throw ResolveException(scriptError ?: "解析播放地址失败")      // 没有平台链接可退：直接报脚本这边的原因
        }
        try { return BuiltinPlay.resolve(plat, id) }
        catch (e: ResolveException) {
            throw if (scriptError != null) ResolveException("${e.message}（音源脚本：$scriptError）") else e
        }
        catch (e: Exception) { throw ResolveException(e.message ?: "解析播放地址失败") }
    }
}
