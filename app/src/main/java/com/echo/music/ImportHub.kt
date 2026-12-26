package com.echo.music

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/**
 * 「添加链接」的总入口。一个链接可能是：
 *  - 网易云 / QQ音乐 链接（单曲、歌单、专辑、歌手、榜单、主页、分享短链）→ 平台来源：导入歌曲，并打开该平台的搜索和每日推荐
 *  - 音频直链、搜索接口、返回歌曲的 JSON                          → 音乐来源
 *  - LX 音源脚本（.js 链接，或者直接粘贴脚本内容）                → 自定义音源
 *  - 语雀（yuque.com）文档：里面列出的脚本 / JSON / 音乐链接都会逐个导入
 *  - 只是一份 JSON 清单（里面是脚本、JSON 或歌曲的链接，如 music.json）→ 逐个跟进导入
 */
object ImportHub {
    class Outcome(
        val sources: List<LinkImporter.AddedSource>,
        val scripts: List<LxScript>,
        val notes: List<String>,       // 没成功的链接及原因
    ) {
        val isEmpty get() = sources.isEmpty() && scripts.isEmpty()
    }

    private const val MAX_URLS = 12
    private const val MAX_DEPTH = 2
    private val urlRe = Regex("""https?://[^\s"'<>`\\^{}|)\]，。；、]+""")
    private val junkExt = Regex("""\.(png|jpe?g|gif|svg|webp|ico|css|woff2?|ttf|map)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val junkHosts = listOf("nlark.com", "alipayobjects.com", "w3.org", "alicdn.com")
    private val audioExt = Regex("""\.(mp3|m4a|aac|flac|wav|ogg|opus|wma|m3u8?|pls)(\?|#|$)""", RegexOption.IGNORE_CASE)

    private class Acc {
        val sources = ArrayList<LinkImporter.AddedSource>()
        val scripts = ArrayList<LxScript>()
        val notes = ArrayList<String>()
        val visited = HashSet<String>()
    }

    suspend fun import(raw: String): Outcome = withContext(Dispatchers.IO) {
        val text = raw.trim()
        val acc = Acc()
        // A) 直接粘贴了脚本内容
        if (!text.startsWith("http", true) && text.length > 200 && LxValidator.check(text) == null) {
            acc.scripts += LxManager.importText(text)
            return@withContext Outcome(acc.sources, acc.scripts, acc.notes)
        }
        // 网易云 / QQ音乐 的链接（含带中文的分享文案）先认出来：只取 ASCII 部分，链接后面紧跟的中文不算进链接
        val url = PlatLinks.findUrl(text)
            ?: urlRe.find(text)?.value?.trimEnd('.', ',', ';')
            ?: if (Regex("""^[\w-]+(\.[\w-]+)+(/\S*)?$""").matches(text)) "https://$text" else throw IllegalArgumentException("链接无效")
        handle(rawToDirect(url), 0, acc, top = true)
        Outcome(acc.sources, acc.scripts, acc.notes)
    }

    /** GitHub 网页链接 → raw 直链 */
    private fun rawToDirect(u: String): String {
        val m = Regex("""^https?://github\.com/([^/]+)/([^/]+)/blob/(.+)$""").find(u) ?: return u
        return "https://raw.githubusercontent.com/${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[3]}"
    }

    private fun hostOf(u: String) = runCatching { Uri.parse(u).host }.getOrNull()?.lowercase()?.removePrefix("www.").orEmpty()
    private fun pathOf(u: String) = u.substringBefore('?').substringBefore('#').lowercase()

    private suspend fun handle(url: String, depth: Int, acc: Acc, top: Boolean) {
        if (!acc.visited.add(url) || acc.visited.size > MAX_URLS * 2) return
        val host = hostOf(url)
        try {
            when {
                PlatLinks.platOfUrl(url) != null -> acc.sources += PlatLinks.import(url)         // 网易云 / QQ音乐
                pathOf(url).endsWith(".js") -> acc.scripts += LxManager.importFromUrl(url)
                host.endsWith("yuque.com") -> handleDoc(url, depth, acc)
                else -> handleGeneric(url, depth, acc)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (top && acc.sources.isEmpty() && acc.scripts.isEmpty()) throw e          // 单个链接：原样报错
            acc.notes += "${url.take(60)}：${e.message ?: "失败"}"
        }
    }

    private suspend fun handleGeneric(url: String, depth: Int, acc: Acc) {
        val f = LinkImporter.fetch(url)
        val body = f.body
        if (body == null) { acc.sources += LinkImporter.addSource(url); return }         // 音频直链
        if (LxValidator.check(body) == null) {                                             // 没写 .js 后缀的脚本
            acc.scripts += LxManager.importText(body, url, hostOf(url)); return
        }
        val t = body.trimStart('﻿', ' ', '\n', '\r', '\t')
        if ((t.startsWith("{") || t.startsWith("[")) && depth < MAX_DEPTH) {
            try { acc.sources += LinkImporter.addSource(url); return }                    // 歌曲 JSON / 搜索接口
            catch (e: Exception) {
                val links = jsonLinks(t)
                if (links.isEmpty()) throw e
                followAll(links, depth, acc)                                               // 清单：里面是别的链接
                return
            }
        }
        acc.sources += LinkImporter.addSource(url)
    }

    private suspend fun followAll(links: List<String>, depth: Int, acc: Acc) {
        for (l in links.take(MAX_URLS)) handle(l, depth + 1, acc, top = false)
    }

    /** JSON 里所有字符串形式的 http 链接（只留脚本 / JSON / 音乐 / 搜索模板这类有用的） */
    private fun jsonLinks(t: String): List<String> {
        val out = LinkedHashSet<String>()
        fun walk(v: Any?) {
            when (v) {
                is JSONObject -> v.keys().forEach { walk(v.opt(it)) }
                is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
                is String -> if (v.startsWith("http", true) && useful(v)) out += v.trim()
            }
        }
        runCatching { walk(if (t.startsWith("[")) JSONArray(t) else JSONObject(t)) }
        return out.toList()
    }

    private fun useful(u: String): Boolean {
        if (junkExt.containsMatchIn(u)) return false
        val h = hostOf(u)
        if (junkHosts.any { h.endsWith(it) }) return false
        val p = pathOf(u)
        return p.endsWith(".js") || p.endsWith(".json") || audioExt.containsMatchIn(u) || PlatLinks.platOfUrl(u) != null ||
            h.endsWith("yuque.com") || u.contains("{q}") || u.contains("{keyword}")
    }

    // ---------------------------------------------------------------- 语雀
    private suspend fun handleDoc(url: String, depth: Int, acc: Acc) {
        if (depth >= MAX_DEPTH) return
        val text = fetchYuqueText(url)
        // 文档里直接贴了脚本（代码块）
        Regex("""```[a-zA-Z]*\n([\s\S]*?)```""").findAll(text).forEach { m ->
            val code = m.groupValues[1]
            if (code.length > 200 && LxValidator.check(code) == null) runCatching { acc.scripts += LxManager.importText(code, null, "语雀音源") }
        }
        val links = urlRe.findAll(text).map { it.value.trimEnd('.', ',', ';') }
            .filter { it != url && !it.startsWith(url.substringBefore('?')) && useful(it) && !hostOf(it).endsWith("yuque.com") }
            .map { rawToDirect(it) }.distinct().toList()
        if (links.isEmpty() && acc.scripts.isEmpty())
            throw IllegalStateException("这篇语雀文档里没有找到音源脚本或音乐链接（文档可能需要登录，或内容是图片）")
        followAll(links, depth, acc)
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("\\u002F", "/").replace("\\/", "/")

    private fun htmlToText(h: String) = unescape(
        h.replace(Regex("<br\\s*/?>"), "\n").replace(Regex("</(p|div|li|pre|h\\d|tr)>"), "\n").replace(Regex("<[^>]+>"), "")
    )

    /** 取语雀文档正文：先试公开文档的 markdown 导出，不行再从网页内嵌的数据里取 */
    private fun fetchYuqueText(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#').trimEnd('/')
        runCatching {
            LinkImporter.fetch("$clean/markdown?plain=true&linebreak=false&anchor=false").body
        }.getOrNull()?.takeIf { it.isNotBlank() && !it.trimStart().startsWith("<!") && !it.contains("<html", true) }?.let { return unescape(it) }

        val html = LinkImporter.fetch(clean).body ?: throw IllegalStateException("语雀返回的不是网页")
        Regex("""decodeURIComponent\("([^"]+)"\)""").find(html)?.groupValues?.get(1)?.let { enc ->
            val json = runCatching { URLDecoder.decode(enc.replace("+", "%2B"), "UTF-8") }.getOrNull()
            val doc = runCatching { JSONObject(json!!).optJSONObject("doc") }.getOrNull()
            val body = doc?.let { d -> listOf("content", "body", "body_asl", "body_html").map { d.optString(it) }.firstOrNull { it.length > 20 } }
            if (body != null) return if (body.contains("<")) htmlToText(body) else unescape(body)
        }
        if (html.contains("login", true) && !html.contains("doc", true)) throw IllegalStateException("这篇语雀文档需要登录或没有公开")
        return htmlToText(html)
    }
}
