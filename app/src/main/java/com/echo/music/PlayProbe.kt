package com.echo.music

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** 播放诊断记录：失败时复制到剪贴板 */
object PlayLog {
    private val lines = ArrayDeque<String>()
    @Synchronized fun add(s: String) { lines.addLast(s.take(300)); while (lines.size > 25) lines.removeFirst() }
    @Synchronized fun dump(): String = lines.joinToString("\n")
}

object PlayProbe {
    const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

    /** 交给播放器之前先连一下：返回跟完跳转后的直链；连不上或不是音频就抛出原因 */
    fun check(start: String): String {
        var url = start
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 6_000
                c.readTimeout = 6_000
                c.setRequestProperty("User-Agent", UA)
                c.setRequestProperty("Range", "bytes=0-1")
                val code = c.responseCode
                if (code in 300..399) {
                    url = URL(URL(url), c.getHeaderField("Location") ?: throw IOException("跳转缺少地址")).toString()
                } else {
                    if (code != 200 && code != 206) throw IOException("播放地址返回 HTTP $code")
                    val type = c.contentType.orEmpty().lowercase()
                    if (type.contains("html") || type.contains("json")) throw IOException("播放地址返回的不是音频（$type）")
                    PlayLog.add("地址可用：$url")
                    return url
                }
            } finally { c.disconnect() }
        }
        throw IOException("播放地址跳转次数过多")
    }
}

/** 换源：网易云 / QQ 取不到时，到酷我找同名同歌手的歌，再向音源要地址 */
object KwFallback {
    private fun norm(s: String) = s.lowercase().replace("&nbsp;", "")
        .replace(Regex("[（(\\[【].*?[）)\\]】]"), "").replace(Regex("[\\s·'’-]"), "")

    fun resolve(t: Track): String? {
        try {
            val singers = t.artist.split('/', '&', '、', ',').map { norm(it) }.filter { it.isNotEmpty() }
            val q = URLEncoder.encode(t.title + " " + t.artist.substringBefore('/').trim(), "UTF-8")
            val body = LinkImporter.fetch("http://search.kuwo.cn/r.s?client=kt&all=$q&pn=0&rn=10&uid=794762570" +
                "&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1&ft=music&cluster=0&strategy=2012" +
                "&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1").body ?: return null
            val list = JSONObject(body).optJSONArray("abslist") ?: return null
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val rid = o.optString("MUSICRID").removePrefix("MUSIC_")
                val artist = norm(o.optString("ARTIST"))
                if (rid.isBlank() || norm(o.optString("SONGNAME")) != norm(t.title) || singers.none { it in artist }) continue
                PlayLog.add("换源到酷我：$rid")
                return LxManager.resolve(t.copy(plat = "kw", platId = rid, lxMeta = emptyMap(), lxHashes = emptyMap(), albumId = null, albumMid = null))
            }
        } catch (e: Exception) { PlayLog.add("换源失败：${e.message}") }
        return null
    }
}

/** 播放失败弹窗：标题带版本号，方便确认装的是不是新包 */
@Composable
fun PlayErrorDialog(report: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val ver = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("播放失败（版本 $ver）", fontSize = 18.sp) },
        text = { SelectionContainer { Text(report, fontSize = 12.sp, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) } },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭（内容已复制）") } },
    )
}
