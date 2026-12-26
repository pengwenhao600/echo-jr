package com.echo.music

import android.content.Context
import app.cash.quickjs.QuickJs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLException

/**
 * 自定义音源（洛雪 LX Music 用户脚本协议）。
 * 脚本跑在 QuickJS 沙箱里：没有 DOM、没有文件系统，只有我们提供的 lx.request / lx.utils。
 */

/** 一个平台上脚本声明的能力（来自 inited 事件） */
data class LxSourceCaps(val name: String, val actions: List<String>, val qualitys: List<String>)

data class LxScript(
    val id: String,
    val name: String,
    val description: String = "",
    val version: String = "",
    val author: String = "",
    val homepage: String = "",
    val url: String? = null,                       // 从链接导入的才有；有就能一键更新
    val enabled: Boolean = true,
    val error: String? = null,                     // 初始化失败的原因
    val caps: Map<String, LxSourceCaps> = emptyMap(),
    val updatedAt: Long = 0L,
)

class LxException(message: String) : Exception(message)

/** 平台键：LX 协议里的 wy/tx/kg/kw/mg */
object LxPlat {
    val labels = mapOf("wy" to "网易云", "tx" to "QQ音乐", "kg" to "酷狗", "kw" to "酷我", "mg" to "咪咕")
    fun of(t: Track): String? = t.plat?.takeIf { it in labels }
}

// ───────────────────────────────────────────────────────────── 静态校验（导入前，不运行脚本）
object LxValidator {
    private const val MAX_CHARS = 8 * 1024 * 1024

    /** 返回 null = 通过；否则是拒绝导入的原因 */
    fun check(text: String): String? {
        val t = text.trim().trimStart('﻿')
        if (t.isEmpty()) return "脚本内容为空"
        if (t.length > MAX_CHARS) return "脚本太大（超过 8 MB），不像是音源脚本"
        if (Regex("""^https?://\S+$""").matches(t)) return "这是一个网页链接，不是脚本内容（请用「从链接导入」，不要把链接当脚本内容）"
        if (t.startsWith("<") && Regex("""<(!doctype|html|head|body)""", RegexOption.IGNORE_CASE).containsMatchIn(t.take(800)))
            return "内容是网页（HTML），不是脚本。如果是从网页复制的，请换成脚本的直链或 .js 文件"
        if ((t.startsWith("{") && runCatching { JSONObject(t) }.isSuccess) || (t.startsWith("[") && runCatching { JSONArray(t) }.isSuccess))
            return "内容是 JSON，不是脚本（音源脚本是 .js 文件）"
        // 很多音源脚本是混淆过的（字符串被编码成 \x 转义、_0x 变量名），源码里根本找不到 lx / EVENT_NAMES 这些字样，
        // 所以这里只拦「明显不是脚本」的内容；是不是真的音源，交给初始化时有没有发出 inited 事件来判断
        val plain = Regex("""\blx\b""").containsMatchIn(t) || t.contains("EVENT_NAMES") || t.contains("inited")
        val obfuscated = Regex("""\\x[0-9a-fA-F]{2}|\\u[0-9a-fA-F]{4}|_0x[0-9a-f]{3,}|jsjiami""").containsMatchIn(t)
        if (!plain && !obfuscated)
            return "不是洛雪（LX Music）音源脚本：没有找到 lx 协议（缺少 globalThis.lx / EVENT_NAMES / inited / request 事件）"
        return null
    }

    /** 读取脚本头部注释里的 @name @description @version @author @homepage */
    fun header(text: String): Map<String, String> {
        val block = Regex("""/\*+([\s\S]*?)\*/""").find(text.trimStart('﻿').trimStart())?.groupValues?.get(1) ?: return emptyMap()
        val out = HashMap<String, String>()
        Regex("""@(\w+)[ \t]+([^\r\n]*)""").findAll(block).forEach { out[it.groupValues[1].lowercase()] = it.groupValues[2].trim().trimEnd('*').trim() }
        return out
    }
}

// ───────────────────────────────────────────────────────────── 下载（详细错误）
object LxDownloader {
    private const val MAX_BYTES = 8 * 1024 * 1024

    /** 下载脚本文本。失败抛 LxException，信息写清楚是域名、超时、HTTP 状态还是 Content-Type 的问题 */
    fun download(start: String): String {
        val first = runCatching { URL(start) }.getOrNull()
            ?: throw LxException("链接格式不正确")
        if (first.protocol != "http" && first.protocol != "https") throw LxException("只支持 http / https 链接")
        var url = first
        try {
            repeat(6) {
                val c = url.openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = 12_000; c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) Echo/1.0")
                c.setRequestProperty("Accept", "application/javascript, text/javascript, text/plain, */*")
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) throw LxException("服务器重定向（HTTP $code）但没有给出新地址")
                    url = URL(url, loc)
                    return@repeat
                }
                if (code >= 400) {
                    val msg = c.responseMessage.orEmpty()
                    c.disconnect()
                    val hint = when (code) { 404 -> "文件不存在，请检查链接"; 403 -> "服务器拒绝访问"; 401 -> "需要登录"; 429 -> "请求太频繁"; in 500..599 -> "服务器出错"; else -> "" }
                    throw LxException("HTTP $code $msg" + if (hint.isNotEmpty()) "：$hint" else "")
                }
                val type = (c.contentType ?: "").lowercase().substringBefore(';').trim()
                if (type.contains("html"))
                    { c.disconnect(); throw LxException("服务器返回的是网页（Content-Type: $type），不是脚本文件。请使用脚本的直链（例如 GitHub 的 raw 链接）") }
                if (type.startsWith("image/") || type.startsWith("audio/") || type.startsWith("video/") || type.contains("zip") || type.contains("pdf"))
                    { c.disconnect(); throw LxException("服务器返回的内容类型是 $type，不是 JavaScript 脚本") }
                val bos = ByteArrayOutputStream()
                c.inputStream.use { ins ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = ins.read(buf); if (n < 0) break
                        bos.write(buf, 0, n)
                        if (bos.size() > MAX_BYTES) throw LxException("文件太大（超过 8 MB），不像是音源脚本")
                    }
                }
                c.disconnect()
                return String(bos.toByteArray(), Charsets.UTF_8)
            }
            throw LxException("重定向次数过多")
        } catch (e: LxException) { throw e }
        catch (e: UnknownHostException) { throw LxException("域名无法解析（${url.host}）：请检查链接拼写或网络") }
        catch (e: SocketTimeoutException) { throw LxException("连接超时：服务器没有在规定时间内响应") }
        catch (e: ConnectException) { throw LxException("无法连接到服务器（${url.host}）") }
        catch (e: SSLException) { throw LxException("HTTPS 握手失败（${e.message ?: "证书问题"}）") }
        catch (e: IOException) { throw LxException("网络错误：${e.message ?: e.javaClass.simpleName}") }
    }
}

// ───────────────────────────────────────────────────────────── QuickJS 运行时
/** JS 能调用的宿主函数（QuickJS 要求是 Java 接口）。参数/返回值只用 String / int */
interface LxHost {
    fun request(url: String, optionsJson: String): String
    fun md5(dataB64: String): String
    fun aes(mode: String, dataB64: String, keyB64: String, ivB64: String): String
    fun rsa(dataB64: String, publicKey: String): String
    fun randomBytes(n: Int): String
    fun log(msg: String)
}

class LxHostImpl(private val cancelled: () -> Boolean) : LxHost {
    override fun request(url: String, optionsJson: String): String = try {
        if (cancelled()) throw IOException("已取消")
        val o = JSONObject(optionsJson)
        var u = URL(url)
        val method = o.optString("method", "get").uppercase()
        val timeout = o.optInt("timeout", 15_000).coerceIn(1_000, 20_000)
        val headers = o.optJSONObject("headers")
        val hasOwnCookie = headers != null && headers.keys().asSequence().any { it.equals("cookie", true) }
        var body: String? = if (o.has("body") && !o.isNull("body")) o.optString("body") else null
        if (body == null && o.optJSONObject("form") != null) {
            val f = o.getJSONObject("form")
            body = f.keys().asSequence().joinToString("&") { k -> java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(f.optString(k), "UTF-8") }
        }
        var result: JSONObject? = null
        repeat(5) {
            if (result != null) return@repeat
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = timeout; c.readTimeout = timeout
            c.requestMethod = method
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
            var hasCt = false
            // 通用 Cookie：只附带在音乐平台域名的请求上，脚本自己带了 Cookie 就不动
            if (!hasOwnCookie && Cookies.appliesTo(u.host)) Cookies.get().takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Cookie", it) }
            if (headers != null) for (k in headers.keys()) {
                if (k.equals("content-type", true)) hasCt = true
                c.setRequestProperty(k, headers.optString(k))
            }
            if (body != null && method != "GET" && method != "HEAD") {
                if (!hasCt) c.setRequestProperty("Content-Type", if (o.optJSONObject("form") != null) "application/x-www-form-urlencoded" else "application/json")
                c.doOutput = true
                c.outputStream.use { it.write(body!!.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (!loc.isNullOrBlank()) { u = URL(u, loc); return@repeat }
            }
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val bos = ByteArrayOutputStream()
            stream?.use { ins ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    if (cancelled()) throw IOException("已取消")
                    val n = ins.read(buf); if (n < 0) break
                    bos.write(buf, 0, n)
                    if (bos.size() > 6 * 1024 * 1024) break
                }
            }
            val hs = JSONObject()
            c.headerFields.forEach { (k, v) -> if (k != null && v != null) hs.put(k.lowercase(), v.joinToString(", ")) }
            result = JSONObject().put("statusCode", code).put("statusMessage", c.responseMessage ?: "")
                .put("headers", hs).put("bytes", bos.size()).put("body", String(bos.toByteArray(), Charsets.UTF_8))
            c.disconnect()
        }
        (result ?: JSONObject().put("error", "重定向次数过多")).toString()
    } catch (e: Exception) {
        val msg = when (e) {
            is UnknownHostException -> "域名无法解析"
            is SocketTimeoutException -> "请求超时"
            else -> e.message ?: e.javaClass.simpleName
        }
        JSONObject().put("error", msg).toString()
    }

    override fun md5(dataB64: String): String =
        MessageDigest.getInstance("MD5").digest(android.util.Base64.decode(dataB64, android.util.Base64.DEFAULT))
            .joinToString("") { "%02x".format(it) }

    override fun aes(mode: String, dataB64: String, keyB64: String, ivB64: String): String {
        val b64 = android.util.Base64.DEFAULT
        val ecb = mode.lowercase().contains("ecb")
        val cipher = Cipher.getInstance(if (ecb) "AES/ECB/PKCS5Padding" else "AES/CBC/PKCS5Padding")
        val key = SecretKeySpec(android.util.Base64.decode(keyB64, b64), "AES")
        if (ecb) cipher.init(Cipher.ENCRYPT_MODE, key)
        else cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(android.util.Base64.decode(ivB64, b64)))
        return android.util.Base64.encodeToString(cipher.doFinal(android.util.Base64.decode(dataB64, b64)), android.util.Base64.NO_WRAP)
    }

    override fun rsa(dataB64: String, publicKey: String): String {
        val der = android.util.Base64.decode(
            publicKey.replace(Regex("-----[^-]+-----"), "").replace(Regex("\\s"), ""), android.util.Base64.DEFAULT
        )
        val pub = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der)) as java.security.interfaces.RSAPublicKey
        val size = (pub.modulus.bitLength() + 7) / 8
        var data = android.util.Base64.decode(dataB64, android.util.Base64.DEFAULT)
        if (data.size < size) data = ByteArray(size - data.size) + data      // NoPadding：左侧补零
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, pub)
        return android.util.Base64.encodeToString(cipher.doFinal(data), android.util.Base64.NO_WRAP)
    }

    override fun randomBytes(n: Int): String {
        val b = ByteArray(n.coerceIn(0, 4096)); SecureRandom().nextBytes(b)
        return android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
    }

    override fun log(msg: String) { android.util.Log.d("EchoLx", msg.take(500)) }
}

/** 一个脚本对应一个运行时：单线程执行（QuickJS 不是线程安全的），初始化有 20 秒超时保护 */
class LxRuntime(private val script: LxScript, private val code: String) {
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "lx-${script.id}").apply { isDaemon = true } }
    @Volatile private var qjs: QuickJs? = null
    @Volatile private var cancelled = false
    @Volatile var ready = false
        private set

    /** 初始化并返回脚本声明的能力。超时 / 出错抛 LxException */
    fun init(timeoutMs: Long = INIT_TIMEOUT_MS): Map<String, LxSourceCaps> {
        val f = exec.submit(Callable { doInit() })
        try {
            val caps = f.get(timeoutMs, TimeUnit.MILLISECONDS)
            ready = true
            return caps
        } catch (e: TimeoutException) {
            cancelled = true
            f.cancel(true)
            exec.shutdownNow()
            throw LxException("初始化超时（${timeoutMs / 1000} 秒）：脚本没有响应，已中止，应用不受影响")
        } catch (e: ExecutionException) {
            exec.shutdownNow()
            throw (e.cause as? LxException) ?: LxException("脚本执行出错：" + (e.cause?.message ?: e.message))
        }
    }

    private fun doInit(): Map<String, LxSourceCaps> {
        val q = try { QuickJs.create() } catch (e: Throwable) { throw LxException("无法启动 JS 引擎：${e.message}") }
        try {
            q.set("__host", LxHost::class.java, LxHostImpl { cancelled })
            val info = JSONObject().put("name", script.name).put("description", script.description)
                .put("version", script.version).put("author", script.author).put("homepage", script.homepage).put("rawScript", code)
            q.evaluate(LxPrelude.JS.replace("__INFO__", info.toString()), "lx-prelude.js")
            q.evaluate(code, "script.js")
            // 很多脚本是「先发网络请求，回来之后（Promise 的 then）才发 inited」，所以要反复推动待执行的任务，直到 inited 出现
            var raw = ""
            for (i in 0 until 800) {
                if (cancelled) throw LxException("初始化已取消")
                q.evaluate("0", "tick.js")                        // 先让 Promise 的后续任务自己跑完
                raw = (q.evaluate("globalThis.__lxInit || ''", "init.js") as? String).orEmpty()
                if (raw.isNotEmpty()) break
                if (i >= 2) q.evaluate("__drain()", "drain.js")   // 还没好才去触发 setTimeout 里的任务
                Thread.sleep(25)
            }
            if (raw.isEmpty()) throw LxException("脚本没有发送 inited 事件，初始化没有完成")
            qjs = q
            return parseCaps(raw)
        } catch (e: LxException) { q.close(); throw e }
        catch (e: Throwable) { q.close(); throw LxException("脚本执行出错：${e.message ?: e.javaClass.simpleName}") }
    }

    private fun parseCaps(raw: String): Map<String, LxSourceCaps> {
        val srcs = JSONObject(raw).optJSONObject("sources") ?: return emptyMap()
        val out = LinkedHashMap<String, LxSourceCaps>()
        srcs.keys().forEach { k ->
            val o = srcs.optJSONObject(k) ?: return@forEach
            fun list(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
            out[k] = LxSourceCaps(o.optString("name", k), list(o.optJSONArray("actions")), list(o.optJSONArray("qualitys")))
        }
        return out
    }

    /** 向脚本要一个临时播放地址 */
    fun musicUrl(source: String, quality: String, musicInfo: JSONObject, timeoutMs: Long = 25_000): String {
        val f = exec.submit(Callable {
            val q = qjs ?: throw LxException("脚本尚未初始化")
            val params = JSONObject().put("source", source).put("action", "musicUrl")
                .put("info", JSONObject().put("type", quality).put("musicInfo", musicInfo))
            q.evaluate("__lxCall(" + JSONObject.quote(params.toString()) + ")", "call.js")
            var res = ""
            val deadline = System.currentTimeMillis() + (timeoutMs - 1_500).coerceAtLeast(3_000)
            var i = 0
            while (System.currentTimeMillis() < deadline) {
                q.evaluate("0", "tick.js")
                res = (q.evaluate("globalThis.__lxResult || ''", "poll.js") as? String).orEmpty()
                if (res.isNotEmpty()) break
                if (i >= 2) q.evaluate("__drain()", "drain.js")   // 脚本里用 setTimeout 做重试 / 延时的，也要能跑
                i++
                Thread.sleep(15)
            }
            if (res.isEmpty()) throw LxException("脚本没有返回结果")
            val r = JSONObject(res)
            if (r.has("err")) throw LxException(r.optString("err").ifBlank { "脚本返回了错误" })
            val u = r.optString("ok").trim()
            if (!u.startsWith("http", true)) throw LxException("脚本返回的不是有效的播放地址")
            u
        })
        try { return f.get(timeoutMs, TimeUnit.MILLISECONDS) }
        catch (e: TimeoutException) { f.cancel(true); throw LxException("脚本取地址超时（${timeoutMs / 1000} 秒）") }
        catch (e: ExecutionException) { throw (e.cause as? LxException) ?: LxException("脚本执行出错：" + (e.cause?.message ?: e.message)) }
    }

    fun close() {
        cancelled = true
        runCatching { exec.submit { runCatching { qjs?.close() } } }
        exec.shutdown()
    }

    companion object { const val INIT_TIMEOUT_MS = 20_000L }
}

// ───────────────────────────────────────────────────────────── 管理器：保存 / 导入 / 更新 / 取地址
object LxManager {
    private lateinit var app: Context
    private var inited = false
    private val _scripts = MutableStateFlow<List<LxScript>>(emptyList())
    val scripts: StateFlow<List<LxScript>> = _scripts.asStateFlow()
    private val runtimes = HashMap<String, LxRuntime>()
    private val lock = Any()

    private fun dir() = File(app.filesDir, "lx").apply { mkdirs() }
    private fun index() = File(dir(), "index.json")
    private fun codeFile(id: String) = File(dir(), "$id.js")

    fun init(ctx: Context) {
        if (inited) return
        synchronized(lock) {
            if (inited) return
            app = ctx.applicationContext
            _scripts.value = loadIndex()
            inited = true
        }
    }

    fun list(): List<LxScript> = _scripts.value
    fun context(): Context = app

    // ---- 存取
    private fun loadIndex(): List<LxScript> = runCatching {
        val arr = JSONArray(index().takeIf { it.exists() }?.readText() ?: "[]")
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val caps = LinkedHashMap<String, LxSourceCaps>()
            o.optJSONObject("caps")?.let { c ->
                c.keys().forEach { k ->
                    val s = c.optJSONObject(k) ?: return@forEach
                    fun l(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
                    caps[k] = LxSourceCaps(s.optString("name"), l(s.optJSONArray("actions")), l(s.optJSONArray("qualitys")))
                }
            }
            LxScript(id, o.optString("name"), o.optString("description"), o.optString("version"), o.optString("author"),
                o.optString("homepage"), o.optString("url").ifBlank { null }, o.optBoolean("enabled", true),
                o.optString("error").ifBlank { null }, caps, o.optLong("updatedAt"))
        }
    }.getOrDefault(emptyList())

    private fun saveIndex(list: List<LxScript>) {
        val arr = JSONArray()
        list.forEach { s ->
            val caps = JSONObject()
            s.caps.forEach { (k, v) ->
                caps.put(k, JSONObject().put("name", v.name).put("actions", JSONArray(v.actions)).put("qualitys", JSONArray(v.qualitys)))
            }
            arr.put(JSONObject().put("id", s.id).put("name", s.name).put("description", s.description).put("version", s.version)
                .put("author", s.author).put("homepage", s.homepage).put("url", s.url ?: "").put("enabled", s.enabled)
                .put("error", s.error ?: "").put("caps", caps).put("updatedAt", s.updatedAt))
        }
        runCatching {
            val tmp = File(dir(), "index.json.tmp"); tmp.writeText(arr.toString())
            if (!tmp.renameTo(index())) { index().writeText(arr.toString()); tmp.delete() }
        }
        _scripts.value = list
    }

    // ---- 导入
    /** 导入脚本文本。静态校验不过抛 LxException（带原因）；初始化失败则照样保存，但记下 error */
    suspend fun importText(code: String, url: String? = null, fallbackName: String = "自定义音源"): LxScript = withContext(Dispatchers.IO) {
        LxValidator.check(code)?.let { throw LxException(it) }
        val h = LxValidator.header(code)
        // 同一个链接再次导入 = 更新
        val existing = url?.let { u -> list().firstOrNull { it.url == u } }
        val id = existing?.id ?: ("lx" + java.lang.Long.toString(System.currentTimeMillis(), 36))
        codeFile(id).writeText(code)
        val base = LxScript(
            id = id, name = h["name"]?.takeIf { it.isNotBlank() } ?: existing?.name ?: fallbackName,
            description = h["description"].orEmpty(), version = h["version"].orEmpty(), author = h["author"].orEmpty(),
            homepage = h["homepage"].orEmpty(), url = url, enabled = existing?.enabled ?: true, updatedAt = System.currentTimeMillis(),
        )
        val done = activate(base, code)
        synchronized(lock) {
            val cur = list()
            saveIndex(if (cur.any { it.id == id }) cur.map { if (it.id == id) done else it } else cur + done)
        }
        done
    }

    suspend fun importFromUrl(url: String): LxScript = withContext(Dispatchers.IO) {
        val text = LxDownloader.download(url)
        val nameGuess = url.substringBefore('?').substringAfterLast('/').removeSuffix(".js").ifBlank { "自定义音源" }
        importText(text, url, nameGuess)
    }

    /** 一键更新：重新下载并重新初始化 */
    suspend fun update(id: String): LxScript = withContext(Dispatchers.IO) {
        val s = list().firstOrNull { it.id == id } ?: throw LxException("找不到这个音源脚本")
        val u = s.url ?: throw LxException("这个脚本是从本地文件导入的，没有更新地址")
        importFromUrl(u)
    }

    private fun activate(base: LxScript, code: String): LxScript {
        synchronized(lock) { runtimes.remove(base.id)?.close() }
        return try {
            val rt = LxRuntime(base, code)
            val caps = rt.init()
            synchronized(lock) { runtimes[base.id] = rt }
            base.copy(caps = caps, error = null)
        } catch (e: LxException) {
            base.copy(error = e.message ?: "初始化失败")
        }
    }

    fun remove(id: String) {
        synchronized(lock) {
            runtimes.remove(id)?.close()
            runCatching { codeFile(id).delete() }
            saveIndex(list().filter { it.id != id })
        }
    }

    fun setEnabled(id: String, on: Boolean) {
        synchronized(lock) { saveIndex(list().map { if (it.id == id) it.copy(enabled = on) else it }) }
    }

    private fun runtimeFor(s: LxScript): LxRuntime {
        synchronized(lock) { runtimes[s.id]?.let { if (it.ready) return it } }
        val f = codeFile(s.id)
        if (!f.exists()) throw LxException("脚本文件丢失，请重新导入")
        val rt = LxRuntime(s, f.readText())
        rt.init()                                           // 失败会抛 LxException
        synchronized(lock) { runtimes.put(s.id, rt)?.close() }
        return rt
    }

    // ---- 取地址
    private val QUALITY_ORDER = listOf("320k", "128k", "flac", "flac24bit")

    fun musicInfo(t: Track, src: String): JSONObject {
        val id = t.platId ?: ""
        val o = JSONObject().put("songmid", id).put("id", id).put("name", t.title).put("singer", t.artist)
            .put("albumName", "").put("albumId", "").put("interval", "").put("source", src)
            .put("img", t.coverUrl ?: "").put("types", JSONArray()).put("_types", JSONObject())
        when (src) {
            "kg" -> o.put("hash", id)
            "mg" -> o.put("copyrightId", id)
            "tx" -> o.put("strMediaMid", id).put("mediaMid", id)
        }
        return o
    }

    /**
     * 用已启用的脚本取临时播放地址（阻塞，在播放线程里调用）。
     * 失败时抛 LxException，信息写明：没有导入音源 / 脚本不支持该平台 / 脚本执行出错。
     */
    fun resolve(t: Track): String {
        val src = LxPlat.of(t) ?: throw LxException("这首歌不属于脚本支持的平台")
        val label = LxPlat.labels[src] ?: src
        retryBroken()
        val enabled = list().filter { it.enabled }
        if (enabled.isEmpty()) throw LxException("还没有导入音源脚本（设置 → 自定义音源）")
        val support = enabled.filter { s -> s.error == null && s.caps[src]?.let { "musicUrl" in it.actions || it.actions.isEmpty() } == true }
        if (support.isEmpty()) {
            val broken = enabled.firstOrNull { it.error != null }
            if (broken != null && enabled.all { it.error != null }) throw LxException("音源脚本「${broken.name}」初始化失败：${broken.error}")
            throw LxException("已导入的音源脚本不支持「$label」")
        }
        var last: String? = null
        for (s in support) {
            val caps = s.caps[src]!!
            val qs = (QUALITY_ORDER.filter { it in caps.qualitys }.ifEmpty { caps.qualitys.ifEmpty { listOf("128k") } }).take(3)
            for (q in qs) {
                try { return runtimeFor(s).musicUrl(src, q, musicInfo(t, src)) }
                catch (e: LxException) { last = "「${s.name}」$q：${e.message}" }
                catch (e: Exception) { last = "「${s.name}」$q：${e.message ?: e.javaClass.simpleName}" }
            }
        }
        throw LxException("音源脚本执行出错：$last")
    }

    // ---- 初始化失败过的脚本（当时网络不通 / 接口临时挂了）：取地址之前重新试一次，成功就恢复，不用重新导入
    private val lastRetry = HashMap<String, Long>()

    private fun retryBroken() {
        for (s in list().filter { it.enabled && it.error != null }) {
            val now = System.currentTimeMillis()
            synchronized(lock) {
                if (now - (lastRetry[s.id] ?: 0L) < 20_000L) return@synchronized
                lastRetry[s.id] = now
            }
            if (lastRetry[s.id] != now) continue
            val f = codeFile(s.id)
            if (!f.exists()) continue
            try {
                val rt = LxRuntime(s, f.readText())
                val caps = rt.init()
                synchronized(lock) {
                    runtimes.put(s.id, rt)?.close()
                    saveIndex(list().map { if (it.id == s.id) it.copy(caps = caps, error = null) else it })
                }
            } catch (e: LxException) {
                synchronized(lock) { saveIndex(list().map { if (it.id == s.id) it.copy(error = e.message ?: it.error) else it }) }
            }
        }
    }
}

// ───────────────────────────────────────────────────────────── JS 侧的 lx 对象
internal object LxPrelude {
    /** 注意：__INFO__ 会被替换成脚本信息的 JSON */
    val JS = """
(function (g) {
  var handlers = {}, timers = [], timerId = 0;
  g.setTimeout = function (fn, ms) { var id = ++timerId; timers.push({ id: id, fn: fn, ms: ms || 0 }); return id; };
  g.clearTimeout = function (id) { timers = timers.filter(function (t) { return t.id !== id; }); };
  g.setInterval = function () { return 0; };
  g.clearInterval = function () {};
  g.__drain = function () {
    var n = 0;
    while (timers.length && n < 2000) {
      timers.sort(function (a, b) { return a.ms - b.ms; });
      var t = timers.shift(); n++;
      try { t.fn(); } catch (e) { __host.log('timer error: ' + e); }
    }
  };
  var cons = function () { __host.log(Array.prototype.slice.call(arguments).map(function (x) { try { return typeof x === 'object' ? JSON.stringify(x) : String(x); } catch (e) { return String(x); } }).join(' ')); };
  g.console = { log: cons, info: cons, warn: cons, error: cons, debug: cons };
  // 补齐 QuickJS 里没有、脚本偶尔会用的几个标准函数（已有就不动）
  g.queueMicrotask = g.queueMicrotask || function (fn) { Promise.resolve().then(fn); };
  if (!String.prototype.replaceAll) String.prototype.replaceAll = function (a, b) {
    return typeof a === 'string' ? this.split(a).join(b) : this.replace(a, b);
  };
  if (!Array.prototype.at) Array.prototype.at = function (i) { i = Math.trunc(i) || 0; if (i < 0) i += this.length; return this[i]; };
  if (!String.prototype.at) String.prototype.at = function (i) { i = Math.trunc(i) || 0; if (i < 0) i += this.length; return this.charAt(i); };
  if (!Object.hasOwn) Object.hasOwn = function (o, k) { return Object.prototype.hasOwnProperty.call(o, k); };

  function utf8Encode(s) {
    var out = [];
    for (var i = 0; i < s.length; i++) {
      var c = s.charCodeAt(i);
      if (c >= 0xD800 && c < 0xDC00 && i + 1 < s.length) {
        var d = s.charCodeAt(i + 1);
        if (d >= 0xDC00 && d < 0xE000) { c = 0x10000 + ((c - 0xD800) << 10) + (d - 0xDC00); i++; }
      }
      if (c < 0x80) out.push(c);
      else if (c < 0x800) out.push(0xC0 | (c >> 6), 0x80 | (c & 63));
      else if (c < 0x10000) out.push(0xE0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
      else out.push(0xF0 | (c >> 18), 0x80 | ((c >> 12) & 63), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
    }
    return out;
  }
  function utf8Decode(a) {
    var s = '', i = 0;
    while (i < a.length) {
      var c = a[i++];
      if (c < 0x80) s += String.fromCharCode(c);
      else if (c < 0xE0) s += String.fromCharCode(((c & 31) << 6) | (a[i++] & 63));
      else if (c < 0xF0) { var b1 = a[i++] & 63, b2 = a[i++] & 63; s += String.fromCharCode(((c & 15) << 12) | (b1 << 6) | b2); }
      else {
        var x1 = a[i++] & 63, x2 = a[i++] & 63, x3 = a[i++] & 63;
        var cp = (((c & 7) << 18) | (x1 << 12) | (x2 << 6) | x3) - 0x10000;
        s += String.fromCharCode(0xD800 + (cp >> 10), 0xDC00 + (cp & 1023));
      }
    }
    return s;
  }
  var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  function b64enc(a) {
    var o = '', i = 0;
    for (; i + 2 < a.length; i += 3) {
      var n = (a[i] << 16) | (a[i + 1] << 8) | a[i + 2];
      o += B64[(n >> 18) & 63] + B64[(n >> 12) & 63] + B64[(n >> 6) & 63] + B64[n & 63];
    }
    if (i + 1 === a.length) { var m = a[i] << 16; o += B64[(m >> 18) & 63] + B64[(m >> 12) & 63] + '=='; }
    else if (i + 2 === a.length) { var k = (a[i] << 16) | (a[i + 1] << 8); o += B64[(k >> 18) & 63] + B64[(k >> 12) & 63] + B64[(k >> 6) & 63] + '='; }
    return o;
  }
  function b64dec(s) {
    s = String(s).replace(/[^A-Za-z0-9+\/\-_]/g, '').replace(/-/g, '+').replace(/_/g, '/');
    var out = [], buf = 0, bits = 0;
    for (var i = 0; i < s.length; i++) {
      buf = (buf << 6) | B64.indexOf(s[i]); bits += 6;
      if (bits >= 8) { bits -= 8; out.push((buf >> bits) & 255); }
    }
    return out;
  }
  function hexEnc(a) { var o = ''; for (var i = 0; i < a.length; i++) o += (a[i] < 16 ? '0' : '') + a[i].toString(16); return o; }
  function hexDec(s) { var o = []; for (var i = 0; i + 1 < s.length; i += 2) o.push(parseInt(s.substr(i, 2), 16)); return o; }
  function toBytes(x, enc) {
    if (typeof x === 'string') {
      enc = (enc || 'utf8').toLowerCase();
      if (enc === 'hex') return hexDec(x);
      if (enc === 'base64') return b64dec(x);
      return utf8Encode(x);
    }
    if (x && x.length !== undefined) return Array.prototype.slice.call(x);
    return [];
  }
  function mkBuf(arr) {
    var u = new Uint8Array(arr);
    u.toString = function (enc) {
      enc = (enc || 'utf8').toLowerCase();
      if (enc === 'hex') return hexEnc(u);
      if (enc === 'base64') return b64enc(u);
      return utf8Decode(u);
    };
    return u;
  }
  var buffer = {
    from: function (x, enc) { return mkBuf(toBytes(x, enc)); },
    bufToString: function (b, enc) { return mkBuf(toBytes(b)).toString(enc); }
  };
  g.Buffer = { from: buffer.from, isBuffer: function (b) { return b instanceof Uint8Array; }, alloc: function (n) { return mkBuf(new Array(n).fill(0)); } };
  g.btoa = g.btoa || function (s) { var a = []; s = String(s); for (var i = 0; i < s.length; i++) a.push(s.charCodeAt(i) & 255); return b64enc(a); };
  g.atob = g.atob || function (s) { return Array.prototype.map.call(b64dec(s), function (c) { return String.fromCharCode(c); }).join(''); };
  g.TextEncoder = g.TextEncoder || function () { this.encoding = 'utf-8'; this.encode = function (s) { return new Uint8Array(utf8Encode(String(s))); }; };
  g.TextDecoder = g.TextDecoder || function () { this.encoding = 'utf-8'; this.decode = function (b) { return utf8Decode(Array.prototype.slice.call(b || [])); }; };
  var crypto = {
    md5: function (s) { return __host.md5(b64enc(toBytes(s))); },
    aesEncrypt: function (b, mode, key, iv) { return mkBuf(b64dec(__host.aes(String(mode), b64enc(toBytes(b)), b64enc(toBytes(key)), b64enc(toBytes(iv || []))))); },
    rsaEncrypt: function (b, key) { return mkBuf(b64dec(__host.rsa(b64enc(toBytes(b)), String(key)))); },
    randomBytes: function (n) { return mkBuf(b64dec(__host.randomBytes(n))); }
  };

  function request(url, options, cb) {
    options = options || {};
    var err = null, resp = null, body = null;
    try {
      var headers = options.headers || {};
      var b = options.body;
      if (b !== undefined && b !== null && typeof b === 'object') {
        b = JSON.stringify(b);
        var has = false; for (var k in headers) if (k.toLowerCase() === 'content-type') has = true;
        if (!has) { headers = Object.assign({}, headers, { 'Content-Type': 'application/json' }); }
      }
      var res = JSON.parse(__host.request(String(url), JSON.stringify({
        method: options.method || 'get', headers: headers, body: b === undefined ? null : b,
        form: options.form || null, timeout: options.timeout
      })));
      if (res.error) err = new Error(res.error);
      else {
        body = res.body;
        try { body = JSON.parse(res.body); } catch (e) {}
        resp = { statusCode: res.statusCode, statusMessage: res.statusMessage, headers: res.headers, bytes: res.bytes, raw: res.body, body: body };
      }
    } catch (e) { err = e; }
    if (typeof cb === 'function') cb(err, resp, body);
    return function () {};
  }

  g.lx = {
    version: '2.0.0',
    env: 'mobile',
    currentScriptInfo: __INFO__,
    EVENT_NAMES: { request: 'request', inited: 'inited', updateAlert: 'updateAlert' },
    on: function (name, h) { handlers[name] = h; return Promise.resolve(); },
    send: function (name, data) {
      if (name === 'inited') g.__lxInit = JSON.stringify(data || {});
      else if (name === 'updateAlert') g.__lxUpdate = JSON.stringify(data || {});
      return Promise.resolve();
    },
    request: request,
    utils: { crypto: crypto, buffer: buffer }
  };

  g.__lxResult = '';
  g.__lxCall = function (json) {
    g.__lxResult = '';
    var p;
    try {
      if (typeof handlers.request !== 'function') throw new Error('脚本没有注册 request 事件');
      p = handlers.request(JSON.parse(json));
    } catch (e) { g.__lxResult = JSON.stringify({ err: String((e && e.message) || e) }); return; }
    Promise.resolve(p).then(
      function (v) { g.__lxResult = JSON.stringify({ ok: v }); },
      function (e) { g.__lxResult = JSON.stringify({ err: String((e && e.message) || e) }); }
    );
  };
})(globalThis);
""".trimIndent()
}
