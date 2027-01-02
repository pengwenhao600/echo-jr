package com.echo.music

import android.content.Context
import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONTokener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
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
import java.security.MessageDigest
import java.security.SecureRandom
import java.math.BigInteger
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLException

/**
 * 自定义音源（洛雪 LX Music 用户脚本协议）。
 * 脚本跑在 QuickJS 沙箱里：没有 DOM、没有文件系统，只有我们提供的 lx.request / lx.utils。
 */

/** 一个平台上脚本声明的能力（来自 inited 事件） */
data class LxSourceCaps(val name: String, val actions: List<String>, val qualitys: List<String>, val type: String = "music")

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
    // 与参考 APK 支持的 LX 平台键保持一致。
    val labels = mapOf("wy" to "网易云", "tx" to "QQ音乐", "kg" to "酷狗", "kw" to "酷我", "mg" to "咪咕", "qs" to "汽水音乐")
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
    fun startRequest(id: String, url: String, optionsJson: String): String
    fun pollRequest(id: String): String
    fun cancelRequest(id: String)
    fun md5(dataB64: String): String
    fun aes(mode: String, dataB64: String, keyB64: String, ivB64: String): String
    fun rsa(dataB64: String, publicKey: String): String
    fun randomBytes(n: Int): String
    fun log(msg: String)
}

class LxHostImpl(
    private val cancelled: () -> Boolean,
    private val onDone: (String) -> Unit,
    private val onInited: (String) -> Unit,
    private val onResult: (String, String) -> Unit,
) : LxHost {
    @JavascriptInterface fun inited(json: String) = onInited(json)
    @JavascriptInterface fun result(callId: String, json: String) = onResult(callId, json)

    private class RequestJob {
        @Volatile var cancelled = false
        @Volatile var completed = false
        @Volatile var result: String? = null
        @Volatile var connection: HttpURLConnection? = null
        @Volatile var future: Future<*>? = null
    }

    private val jobs = ConcurrentHashMap<String, RequestJob>()
    private val network = Executors.newCachedThreadPool { r ->
        Thread(r, "lx-http").apply { isDaemon = true }
    }

    /** 请求真正跑在网络线程；QuickJS 只轮询结果，回调仍在 QuickJS 线程执行。 */
    @JavascriptInterface
    override fun startRequest(id: String, url: String, optionsJson: String): String {
        if (id.isBlank()) return "无效的请求 ID"
        if (cancelled()) return "音源运行时已关闭"
        val job = RequestJob()
        if (jobs.putIfAbsent(id, job) != null) return "重复的请求 ID"
        return try {
            job.future = network.submit {
                val result = performRequest(url, optionsJson, job)
                if (!job.cancelled && !cancelled()) {
                    job.result = result
                    job.completed = true
                    onDone(id)
                }
            }
            if (job.cancelled || cancelled()) cancelRequest(id)
            ""
        } catch (e: Exception) {
            jobs.remove(id, job)
            e.message ?: "无法启动音源请求"
        }
    }

    @JavascriptInterface
    override fun pollRequest(id: String): String {
        val job = jobs[id] ?: return "{\"cancelled\":true}"
        if (job.cancelled) {
            jobs.remove(id, job)
            return "{\"cancelled\":true}"
        }
        if (!job.completed) return ""
        jobs.remove(id, job)
        return job.result ?: JSONObject().put("error", "请求没有返回结果").toString()
    }

    @JavascriptInterface
    override fun cancelRequest(id: String) {
        val job = jobs.remove(id) ?: return
        job.cancelled = true
        job.connection?.disconnect()
        job.future?.cancel(true)
    }

    fun cancelAllRequests() { jobs.keys.toList().forEach(::cancelRequest) }

    fun close() {
        cancelAllRequests()
        network.shutdownNow()
    }

    private fun performRequest(url: String, optionsJson: String, job: RequestJob): String = try {
        fun isCancelledNow(): Boolean = cancelled() || job.cancelled || Thread.currentThread().isInterrupted
        if (isCancelledNow()) throw IOException("已取消")
        val o = JSONObject(optionsJson)
        var u = URL(url)
        var method = o.optString("method", "get").uppercase()
        val timeout = o.optInt("timeout", 15_000).coerceIn(1_000, 60_000)
        val headers = o.optJSONObject("headers")
        val hasOwnCookie = headers != null && headers.keys().asSequence().any { it.equals("cookie", true) }
        var body: String? = if (o.has("body") && !o.isNull("body")) o.optString("body") else null
        val bodyBytes: ByteArray? = if (o.optBoolean("bodyBinary", false)) {
            android.util.Base64.decode(o.optString("bodyBase64"), android.util.Base64.DEFAULT)
        } else null
        val form = o.opt("form")?.takeUnless { it == JSONObject.NULL }
            ?: o.opt("formData")?.takeUnless { it == JSONObject.NULL }
        if (method != "GET" && method != "HEAD" && form != null) {
            body = when (form) {
                is JSONObject -> form.keys().asSequence().joinToString("&") { key ->
                    val value = form.opt(key)
                    java.net.URLEncoder.encode(key, "UTF-8") + "=" +
                        java.net.URLEncoder.encode(if (value == null || value == JSONObject.NULL) "" else value.toString(), "UTF-8")
                }
                is String -> form
                else -> form.toString()
            }
        }
        val binary = o.optBoolean("binary", false)
        var result: JSONObject? = null
        var redirects = 0
        while (result == null && redirects <= 6) {
            if (isCancelledNow()) throw IOException("已取消")
            val c = u.openConnection() as HttpURLConnection
            job.connection = c
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = timeout
                c.readTimeout = timeout
                c.requestMethod = method
                c.setRequestProperty("User-Agent", DEFAULT_LX_USER_AGENT)
                c.setRequestProperty("Accept", "application/json, text/plain, */*")
                // 兼容 Echo 内置的通用平台 Cookie；脚本自行提供 Cookie 时完全以脚本为准。
                if (!hasOwnCookie && Cookies.appliesTo(u.host)) {
                    Cookies.get().takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Cookie", it) }
                }
                var hasContentType = false
                if (headers != null) for (k in headers.keys()) {
                    if (k.equals("content-type", true)) hasContentType = true
                    val value = headers.opt(k)
                    if (value != null && value != JSONObject.NULL) c.setRequestProperty(k, value.toString())
                }
                if ((body != null || bodyBytes != null) && method != "GET" && method != "HEAD") {
                    // LX 参考适配器只在 formData / 对象 body 时补 Content-Type；
                    // 普通字符串 body 保留脚本自己的请求头，不擅自改成 JSON。
                    if (!hasContentType && bodyBytes != null) c.setRequestProperty("Content-Type", "application/octet-stream")
                    c.doOutput = true
                    c.outputStream.use { out ->
                        if (bodyBytes != null) out.write(bodyBytes) else out.write(body!!.toByteArray(Charsets.UTF_8))
                    }
                }
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    if (!loc.isNullOrBlank() && redirects < 6) {
                        u = URL(u, loc)
                        if (code == 301 || code == 302 || code == 303) {
                            method = "GET"
                            body = null
                        }
                        redirects++
                        continue
                    }
                }
                val stream = if (code >= 400) c.errorStream else c.inputStream
                val bos = ByteArrayOutputStream()
                stream?.use { ins ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        if (isCancelledNow()) throw IOException("已取消")
                        val n = ins.read(buf)
                        if (n < 0) break
                        bos.write(buf, 0, n)
                        if (bos.size() > 16 * 1024 * 1024) throw IOException("音源请求响应过大")
                    }
                }
                val bytes = bos.toByteArray()
                val responseHeaders = JSONObject()
                c.headerFields.forEach { (k, v) ->
                    if (k != null && v != null) responseHeaders.put(k.lowercase(), v.joinToString(", "))
                }
                result = JSONObject()
                    .put("statusCode", code)
                    .put("statusMessage", c.responseMessage ?: "")
                    .put("headers", responseHeaders)
                    .put("bytes", bytes.size)
                    .put("body", if (binary) "" else String(bytes, Charsets.UTF_8))
                    .put("bodyBase64", if (binary) android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP) else "")
                    .put("binary", binary)
                    .put("url", u.toString())
            } finally {
                c.disconnect()
                if (job.connection === c) job.connection = null
            }
        }
        (result ?: JSONObject().put("error", "重定向次数过多或服务器未返回响应")).toString()
    } catch (e: Exception) {
        val msg = when (e) {
            is UnknownHostException -> "域名无法解析"
            is SocketTimeoutException -> "请求超时"
            else -> e.message ?: e.javaClass.simpleName
        }
        JSONObject().put("error", msg).toString()
    }

    @JavascriptInterface
    override fun md5(dataB64: String): String =
        MessageDigest.getInstance("MD5").digest(android.util.Base64.decode(dataB64, android.util.Base64.DEFAULT))
            .joinToString("") { "%02x".format(it) }

    @JavascriptInterface
    override fun aes(mode: String, dataB64: String, keyB64: String, ivB64: String): String {
        val normalized = mode.lowercase()
        val ecb = normalized == "aes-128-ecb" || normalized.contains("ecb")
        val cbc = normalized == "aes-128-cbc" || normalized.contains("cbc")
        require(ecb || cbc) { "不支持的 AES 模式：$mode" }
        // 与 Vyrbe 内置 lx-plugin.js 完全一致：ECB 使用 NoPadding，CBC 使用 PKCS7。
        // Java 的 PKCS5Padding 对 AES 16 字节分组等同 PKCS7。
        val cipher = Cipher.getInstance(if (ecb) "AES/ECB/NoPadding" else "AES/CBC/PKCS5Padding")
        val key = SecretKeySpec(android.util.Base64.decode(keyB64, android.util.Base64.DEFAULT), "AES")
        if (ecb) cipher.init(Cipher.ENCRYPT_MODE, key)
        else cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(android.util.Base64.decode(ivB64, android.util.Base64.DEFAULT)))
        return android.util.Base64.encodeToString(
            cipher.doFinal(android.util.Base64.decode(dataB64, android.util.Base64.DEFAULT)),
            android.util.Base64.NO_WRAP
        )
    }

    @JavascriptInterface
    override fun rsa(dataB64: String, publicKey: String): String {
        val der = android.util.Base64.decode(
            publicKey.replace(Regex("-----[^-]+-----"), "").replace(Regex("\\s"), ""),
            android.util.Base64.DEFAULT
        )
        data class DerValue(val tag: Int, val start: Int, val end: Int)
        fun derAt(bytes: ByteArray, position: Int): DerValue {
            require(position >= 0 && position + 2 <= bytes.size) { "RSA 公钥 DER 数据不完整" }
            val tag = bytes[position].toInt() and 0xff
            var length = bytes[position + 1].toInt() and 0xff
            var start = position + 2
            if (length and 0x80 != 0) {
                val count = length and 0x7f
                require(count in 1..4 && start + count <= bytes.size) { "RSA 公钥 DER 长度无效" }
                length = 0
                repeat(count) { length = (length shl 8) or (bytes[start++].toInt() and 0xff) }
            }
            val end = start + length
            require(end <= bytes.size) { "RSA 公钥 DER 长度超出范围" }
            return DerValue(tag, start, end)
        }
        val outer = derAt(der, 0)
        val first = derAt(der, outer.start)
        val keySequence = if (first.tag == 0x30) {
            val bitString = derAt(der, first.end)
            require(bitString.tag == 0x03 && bitString.start < bitString.end) { "RSA 公钥 BIT STRING 无效" }
            derAt(der, bitString.start + 1)
        } else outer
        val modulusValue = derAt(der, keySequence.start)
        val exponentValue = derAt(der, modulusValue.end)
        require(modulusValue.tag == 0x02 && exponentValue.tag == 0x02) { "无法解析 RSA 公钥" }
        val modulusBytes = der.copyOfRange(modulusValue.start, modulusValue.end).dropWhile { it == 0.toByte() }.toByteArray()
        val exponentBytes = der.copyOfRange(exponentValue.start, exponentValue.end).dropWhile { it == 0.toByte() }.toByteArray()
        val modulus = BigInteger(1, modulusBytes)
        val exponent = BigInteger(1, exponentBytes)
        val input = android.util.Base64.decode(dataB64, android.util.Base64.DEFAULT)
        val encrypted = BigInteger(1, input).modPow(exponent, modulus).toByteArray().let { raw ->
            val unsigned = if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
            val size = modulusBytes.size
            if (unsigned.size < size) ByteArray(size - unsigned.size) + unsigned else unsigned.takeLast(size).toByteArray()
        }
        return android.util.Base64.encodeToString(encrypted, android.util.Base64.NO_WRAP)
    }

    @JavascriptInterface
    override fun randomBytes(n: Int): String {
        val b = ByteArray(n.coerceIn(0, 4096))
        SecureRandom().nextBytes(b)
        return android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
    }

    @JavascriptInterface
    override fun log(msg: String) { android.util.Log.d("EchoLx", msg.take(500)) }

    companion object {
        // 参考 APK 的 lx-plugin.js 所用桌面 UA，避免部分音源接口按 UA 返回空数据。
        const val DEFAULT_LX_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}

/** 一个脚本对应一个隐藏的系统 WebView（V8）：Promise / async 由系统引擎自动执行；联网只能走 lx.request */
class LxRuntime(private val script: LxScript, private val code: String) {
    private class Waiter {
        val latch = CountDownLatch(1)
        @Volatile var value: String? = null
        @Synchronized fun done(v: String) { if (value == null) { value = v; latch.countDown() } }
    }
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null                    // 只在主线程访问
    @Volatile private var host: LxHostImpl? = null
    @Volatile private var closed = false
    @Volatile var ready = false
        private set
    private val initWait = Waiter()
    private val calls = ConcurrentHashMap<String, Waiter>()
    private val serial = AtomicInteger()

    private fun js(src: String) { main.post { web?.evaluateJavascript(src, null) } }

    /** 初始化并返回脚本声明的能力（不能在主线程调用）。超时 / 出错抛 LxException */
    fun init(timeoutMs: Long = INIT_TIMEOUT_MS): Map<String, LxSourceCaps> {
        if (Looper.myLooper() == Looper.getMainLooper()) throw LxException("音源不能在主线程初始化")
        val h = LxHostImpl({ closed }, { id -> js("__onDone(" + JSONObject.quote(id) + ")") },
            { initWait.done(it) }, { id, r -> calls[id]?.done(r) })
        host = h
        main.post { if (!closed) start(h) }
        if (!initWait.latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            close()
            throw LxException("初始化超时（${timeoutMs / 1000} 秒）：脚本没有发送 inited 事件")
        }
        val raw = initWait.value.orEmpty()
        if (raw.startsWith("!")) { close(); throw LxException("脚本执行出错：" + raw.drop(1)) }
        ready = true
        return parseCaps(raw)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun start(h: LxHostImpl) {
        try {
            val w = WebView(LxManager.context())
            web = w
            w.settings.javaScriptEnabled = true
            w.settings.blockNetworkLoads = true
            w.settings.allowFileAccess = false
            w.settings.allowContentAccess = false
            w.addJavascriptInterface(h, "__host")
            w.webViewClient = object : WebViewClient() {
                private var started = false
                override fun onPageFinished(view: WebView, url: String?) {
                    if (started) return
                    started = true
                    val info = JSONObject().put("name", script.name).put("description", script.description)
                        .put("version", script.version).put("author", script.author).put("homepage", script.homepage).put("rawScript", code)
                    view.evaluateJavascript(LxPrelude.JS.replace("__INFO__", info.toString()), null)
                    view.evaluateJavascript("(function(){try{(0,eval)(" + JSONObject.quote(code) + ");return ''}catch(e){return String((e&&e.message)||e)}})()") { r ->
                        val err = runCatching { JSONTokener(r).nextValue() as? String }.getOrNull()
                        if (!err.isNullOrEmpty()) initWait.done("!$err")
                    }
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    close(); return true
                }
            }
            w.loadDataWithBaseURL("https://lx.invalid/", "<html><body></body></html>", "text/html", "utf-8", null)
        } catch (e: Throwable) { initWait.done("!无法启动系统 WebView：${e.message}") }
    }

    private fun parseCaps(raw: String): Map<String, LxSourceCaps> {
        val srcs = JSONObject(raw).optJSONObject("sources") ?: return emptyMap()
        val out = LinkedHashMap<String, LxSourceCaps>()
        srcs.keys().forEach { k ->
            val o = srcs.optJSONObject(k) ?: return@forEach
            fun list(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
            out[k] = LxSourceCaps(o.optString("name", k), list(o.optJSONArray("actions")), list(o.optJSONArray("qualitys")), o.optString("type"))
        }
        return out
    }

    /** 向脚本要一个临时播放地址 */
    fun musicUrl(source: String, quality: String, musicInfo: JSONObject, timeoutMs: Long = 18_000): String {
        val id = "c" + serial.incrementAndGet()
        val w = Waiter()
        calls[id] = w
        try {
            val params = JSONObject().put("source", source).put("action", "musicUrl")
                .put("info", JSONObject().put("type", quality).put("musicInfo", musicInfo))
            js("__lxCall(" + JSONObject.quote(id) + "," + JSONObject.quote(params.toString()) + ")")
            if (!w.latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw LxException("脚本取地址超时（${timeoutMs / 1000} 秒）")
            val res = w.value ?: throw LxException("脚本没有返回结果")
            val r = JSONObject(res)
            if (r.has("err")) throw LxException(r.optString("err").ifBlank { "脚本返回了错误" })
            // 与参考 APK getMediaSource 一致：既接受 URL 字符串，也接受 { url } / { data }。
            val answer = r.opt("ok")
            val u = when (answer) {
                is String -> answer.trim()
                is JSONObject -> {
                    val direct = answer.optString("url").trim()
                    if (direct.isNotBlank()) direct else {
                        val data = answer.opt("data")
                        when (data) {
                            is String -> data.trim()
                            is JSONObject -> data.optString("url").trim()
                            else -> ""
                        }
                    }
                }
                else -> ""
            }
            if (!u.startsWith("http://", true) && !u.startsWith("https://", true))
                throw LxException("音源没有给出有效的 HTTP 播放地址（返回值格式不符合 LX 协议）")
            return u
        } finally { calls.remove(id) }
    }

    fun close() {
        closed = true
        ready = false
        host?.close()
        calls.values.forEach { it.done("{\"err\":\"音源运行时已关闭\"}") }
        main.post { web?.destroy(); web = null }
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
                    caps[k] = LxSourceCaps(s.optString("name"), l(s.optJSONArray("actions")), l(s.optJSONArray("qualitys")), s.optString("type"))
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
                caps.put(k, JSONObject().put("name", v.name).put("type", v.type).put("actions", JSONArray(v.actions)).put("qualitys", JSONArray(v.qualitys)))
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

    // ---- 取地址：默认优先标准音质，按参考 APK 的 LX quality 映射回退
    private val QUALITY_ORDER = listOf("320k", "128k", "flac", "flac24bit", "hires")

    fun musicInfo(t: Track, src: String): JSONObject {
        val metaExtras = t.lxMeta
        val songmid = t.platId?.takeIf { it.isNotBlank() } ?: t.id
        val image = t.coverUrl?.takeIf { it.isNotBlank() }
        val albumName = t.albumName
        val albumId = t.albumId ?: metaExtras["albumId"]
        val albumMid = t.albumMid ?: metaExtras["albumMid"]
        val duration = if (t.durationMs > 0L) String.format(
            java.util.Locale.US, "%02d:%02d", t.durationMs / 60_000L, (t.durationMs % 60_000L) / 1_000L
        ) else null

        val types = JSONArray()
        val typeMap = JSONObject()
        val qualityKeys = listOf("128k", "320k", "flac", "flac24bit")
        qualityKeys.forEach { quality ->
            val hash = t.lxHashes[quality]
            // 如果搜索结果带了质量 hash，只声明真实存在的质量；否则按标准 LX info 声明通用质量项。
            if (t.lxHashes.isNotEmpty() && hash.isNullOrBlank()) return@forEach
            val type = JSONObject().put("type", quality).put("size", JSONObject.NULL)
            if (!hash.isNullOrBlank()) type.put("hash", hash)
            types.put(type)
            typeMap.put(quality, JSONObject().put("size", JSONObject.NULL).also { if (!hash.isNullOrBlank()) it.put("hash", hash) })
        }

        val meta = JSONObject()
            .put("songId", metaExtras["songId"] ?: songmid)
            .put("contentId", metaExtras["contentId"] ?: JSONObject.NULL)
            .put("albumName", albumName)
            .put("albumId", albumId ?: JSONObject.NULL)
            .put("picUrl", image ?: JSONObject.NULL)
            .put("qualitys", types)
            .put("_qualitys", typeMap)
        listOf("hash", "mixSongId", "strMediaMid", "albumMid", "copyrightId", "lrcUrl").forEach { key ->
            metaExtras[key]?.takeIf { it.isNotBlank() }?.let { meta.put(key, it) }
        }
        metaExtras["numericId"]?.toLongOrNull()?.let { meta.put("id", it) }

        // 与参考程序 lxMusicInfo 一样：顶层 hash 只来自歌曲的原始 hash；
        // 各码率 hash 只放在 types/_types 中，不能把 128k hash 冒充歌曲主 hash。
        val hash = metaExtras["hash"]
        val info = JSONObject()
            .put("id", songmid)
            .put("name", t.title)
            .put("singer", t.artist)
            .put("source", src)
            .put("interval", duration ?: JSONObject.NULL)
            .put("songmid", songmid)
            .put("albumName", albumName)
            .put("albumId", albumId ?: JSONObject.NULL)
            .put("img", image ?: JSONObject.NULL)
            .put("hash", hash ?: JSONObject.NULL)
            .put("strMediaMid", metaExtras["strMediaMid"] ?: JSONObject.NULL)
            .put("albumMid", albumMid ?: JSONObject.NULL)
            .put("copyrightId", metaExtras["copyrightId"] ?: JSONObject.NULL)
            .put("contentId", metaExtras["contentId"] ?: JSONObject.NULL)
            .put("songId", metaExtras["songId"] ?: songmid)
            .put("lrcUrl", metaExtras["lrcUrl"] ?: JSONObject.NULL)
            .put("types", types)
            .put("_types", typeMap)
            .put("typeUrl", JSONObject())
            .put("meta", meta)
        metaExtras["mixSongId"]?.takeIf { it.isNotBlank() }?.let { info.put("mixSongId", it) }
        // 兼容旧音源以及官方适配器可能读取的 QQ mediaMid 字段。
        metaExtras["mediaMid"]?.takeIf { it.isNotBlank() }?.let { info.put("mediaMid", it) }
        return info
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
        // LX 允许旧音源省略 type；参考播放器只在 type 存在且不是 music 时才排除。
        val support = enabled.filter { s -> s.error == null && s.caps[src]?.let { (it.type.isBlank() || it.type == "music") && "musicUrl" in it.actions } == true }
        if (support.isEmpty()) {
            val broken = enabled.firstOrNull { it.error != null }
            if (broken != null && enabled.all { it.error != null }) throw LxException("音源脚本「${broken.name}」初始化失败：${broken.error}")
            throw LxException("已导入的音源脚本不支持「$label」")
        }
        var last: String? = null
        val deadline = System.currentTimeMillis() + 30_000L          // 总时限，避免一直转圈
        for (s in support) {
            val caps = s.caps[src]!!
            val qs = (QUALITY_ORDER.filter { it in caps.qualitys }.ifEmpty { caps.qualitys.ifEmpty { listOf("320k") } }).take(3)
            for (q in qs) {
                val left = deadline - System.currentTimeMillis()
                if (left < 3_000L) break
                try {
                    val u = runtimeFor(s).musicUrl(src, q, musicInfo(t, src), minOf(left, 18_000L))
                    PlayLog.add("「${s.name}」$src $q 给出 $u")
                    return PlayProbe.check(u)
                }
                catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw LxException("已取消") }
                catch (e: LxException) { last = "「${s.name}」$q：${e.message}".also { PlayLog.add(it) } }
                catch (e: Exception) { last = "「${s.name}」$q：${e.message ?: e.javaClass.simpleName}".also { PlayLog.add(it) } }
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
  var handlers = {}, waiting = {};
  g.setImmediate = function (fn) { return g.setTimeout(fn, 0); };
  g.clearImmediate = function (id) { g.clearTimeout(id); };
  g.__onDone = function (id) { var f = waiting[id]; if (f) f(); };
  var cons = function () { __host.log(Array.prototype.slice.call(arguments).map(function (x) { try { return typeof x === 'object' ? JSON.stringify(x) : String(x); } catch (e) { return String(x); } }).join(' ')); };
  g.console = { log: cons, info: cons, warn: cons, error: cons, debug: cons };
  // 补齐 QuickJS 里没有、脚本偶尔会用的几个标准函数（已有就不动）
  g.queueMicrotask = g.queueMicrotask || function (fn) { Promise.resolve().then(fn); };
  // QuickJS 没有浏览器 URL API；LX 音源常用 URLSearchParams 拼接平台请求参数。
  if (!g.URLSearchParams) {
    g.URLSearchParams = function (init) {
      this._pairs = [];
      var self = this;
      function add(k, v) { self._pairs.push([String(k), String(v)]); }
      if (typeof init === 'string') {
        var raw = init.charAt(0) === '?' ? init.slice(1) : init;
        raw.split('&').forEach(function (part) {
          if (!part) return;
          var at = part.indexOf('='), k = at < 0 ? part : part.slice(0, at), v = at < 0 ? '' : part.slice(at + 1);
          try { add(decodeURIComponent(k.replace(/\+/g, ' ')), decodeURIComponent(v.replace(/\+/g, ' '))); }
          catch (e) { add(k, v); }
        });
      } else if (Array.isArray(init)) init.forEach(function (pair) { if (pair && pair.length >= 2) add(pair[0], pair[1]); });
      else if (init && typeof init === 'object') Object.keys(init).forEach(function (k) { add(k, init[k]); });
    };
    g.URLSearchParams.prototype.append = function (k, v) { this._pairs.push([String(k), String(v)]); };
    g.URLSearchParams.prototype.delete = function (k) { k = String(k); this._pairs = this._pairs.filter(function (p) { return p[0] !== k; }); };
    g.URLSearchParams.prototype.get = function (k) { var p = this._pairs.find(function (p) { return p[0] === String(k); }); return p ? p[1] : null; };
    g.URLSearchParams.prototype.getAll = function (k) { return this._pairs.filter(function (p) { return p[0] === String(k); }).map(function (p) { return p[1]; }); };
    g.URLSearchParams.prototype.has = function (k) { return this._pairs.some(function (p) { return p[0] === String(k); }); };
    g.URLSearchParams.prototype.set = function (k, v) {
      k = String(k); v = String(v); var found = false, out = [];
      this._pairs.forEach(function (p) { if (p[0] !== k) out.push(p); else if (!found) { out.push([k, v]); found = true; } });
      if (!found) out.push([k, v]); this._pairs = out;
    };
    g.URLSearchParams.prototype.sort = function () { this._pairs.sort(function (a, b) { return a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0; }); };
    g.URLSearchParams.prototype.forEach = function (fn, self) { this._pairs.slice().forEach(function (p) { fn.call(self, p[1], p[0], this); }, this); };
    g.URLSearchParams.prototype.entries = function () { return this._pairs.map(function (p) { return [p[0], p[1]]; })[Symbol.iterator](); };
    g.URLSearchParams.prototype.keys = function () { return this._pairs.map(function (p) { return p[0]; })[Symbol.iterator](); };
    g.URLSearchParams.prototype.values = function () { return this._pairs.map(function (p) { return p[1]; })[Symbol.iterator](); };
    g.URLSearchParams.prototype.toString = function () {
      return this._pairs.map(function (p) { return encodeURIComponent(p[0]).replace(/%20/g, '+') + '=' + encodeURIComponent(p[1]).replace(/%20/g, '+'); }).join('&');
    };
    if (typeof Symbol !== 'undefined' && Symbol.iterator) g.URLSearchParams.prototype[Symbol.iterator] = g.URLSearchParams.prototype.entries;
  }
  if (!g.URL) {
    g.URL = function (input, base) {
      var value = String(input);
      if (base && !/^[a-z][a-z0-9+.-]*:\/\//i.test(value)) {
        var b = new g.URL(String(base));
        if (value.slice(0, 2) === '//') value = b.protocol + value;
        else if (value.charAt(0) === '/') value = b.origin + value;
        else value = b.origin + b.pathname.replace(/[^/]*$/, '') + value;
      }
      var match = /^([a-z][a-z0-9+.-]*:)\/\/([^/?#]*)([^?#]*)(\?[^#]*)?(#.*)?$/i.exec(value);
      if (!match) throw new TypeError('Invalid URL: ' + value);
      this.protocol = match[1].toLowerCase(); this.host = match[2];
      this.hostname = this.host.replace(/:\d+$/, '');
      this.port = this.host.indexOf(':') >= 0 ? this.host.slice(this.host.lastIndexOf(':') + 1) : '';
      this.pathname = match[3] || '/'; this.hash = match[5] || '';
      this.origin = this.protocol + '//' + this.host;
      this.searchParams = new g.URLSearchParams(match[4] || '');
      Object.defineProperty(this, 'search', { enumerable: true, get: function () { var q = this.searchParams.toString(); return q ? '?' + q : ''; }, set: function (v) { this.searchParams = new g.URLSearchParams(v); } });
      Object.defineProperty(this, 'href', { enumerable: true, get: function () { return this.toString(); }, set: function (v) { var n = new g.URL(v); this.protocol=n.protocol; this.host=n.host; this.hostname=n.hostname; this.port=n.port; this.pathname=n.pathname; this.hash=n.hash; this.origin=n.origin; this.searchParams=n.searchParams; } });
    };
    g.URL.prototype.toString = function () { return this.origin + (this.pathname || '/') + this.search + this.hash; };
    g.URL.prototype.toJSON = g.URL.prototype.toString;
  }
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
      if (enc === 'binary' || enc === 'latin1') return Array.prototype.map.call(x, function (c) { return c.charCodeAt(0) & 255; });
      return utf8Encode(x);
    }
    if (typeof ArrayBuffer !== 'undefined' && x instanceof ArrayBuffer) return Array.prototype.slice.call(new Uint8Array(x));
    if (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView && ArrayBuffer.isView(x))
      return Array.prototype.slice.call(new Uint8Array(x.buffer, x.byteOffset, x.byteLength));
    if (Array.isArray(x)) return x.map(function (v) { return Number(v) & 255; });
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
  g.TextDecoder = g.TextDecoder || function () { this.encoding = 'utf-8'; this.decode = function (b) { return utf8Decode(toBytes(b || [])); }; };
  var crypto = {
    md5: function (s) { return __host.md5(b64enc(toBytes(s))); },
    aesEncrypt: function (b, mode, key, iv) { return mkBuf(b64dec(__host.aes(String(mode), b64enc(toBytes(b)), b64enc(toBytes(key)), b64enc(toBytes(iv || []))))); },
    rsaEncrypt: function (b, key) { return mkBuf(b64dec(__host.rsa(b64enc(toBytes(b)), String(key)))); },
    randomBytes: function (n) { return mkBuf(b64dec(__host.randomBytes(n))); }
  };

  var requestSerial = 0;
  function request(url, options, cb) {
    // 与参考 APK 的 Axios 适配器一样，网络请求在后台执行，回调回到 JS 运行线程。
    if (typeof options === 'function') { cb = options; options = {}; }
    options = options || {};
    var cancelled = false, called = false, id = 'lx_' + (++requestSerial);
    var answer = function (err, resp, body) {
      if (called || cancelled || typeof cb !== 'function') return;
      called = true;
      try { cb.call(g.lx, err, resp, body); }
      catch (e) { __host.log('request callback error: ' + e); }
    };
    try {
      var method = String(options.method || 'get').toLowerCase();
      var headers = Object.assign({}, options.headers || {});
      var bodyData = options.body;
      var bodyBinary = false, bodyBase64 = '';
      var form = options.form != null ? options.form : options.formData;
      if (method !== 'get' && method !== 'head' && form != null) {
        if (typeof form === 'string') bodyData = form;
        else bodyData = Object.keys(form).map(function (k) {
          return encodeURIComponent(k) + '=' + encodeURIComponent(form[k] == null ? '' : form[k]);
        }).join('&');
        var formHasType = false;
        for (var fk in headers) if (fk.toLowerCase() === 'content-type') formHasType = true;
        if (!formHasType) headers['Content-Type'] = 'application/x-www-form-urlencoded';
      } else if (bodyData !== undefined && bodyData !== null && typeof bodyData === 'object') {
        if ((typeof ArrayBuffer !== 'undefined' && bodyData instanceof ArrayBuffer) ||
            (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView && ArrayBuffer.isView(bodyData))) {
          bodyBinary = true; bodyBase64 = b64enc(toBytes(bodyData)); bodyData = null;
        } else {
          bodyData = JSON.stringify(bodyData);
          var hasType = false;
          for (var k in headers) if (k.toLowerCase() === 'content-type') hasType = true;
          if (!hasType) headers['Content-Type'] = 'application/json';
        }
      }
      var startError = __host.startRequest(id, String(url), JSON.stringify({
        method: method, headers: headers,
        body: bodyData === undefined ? null : bodyData,
        bodyBinary: bodyBinary, bodyBase64: bodyBase64,
        timeout: options.timeout, binary: options.binary === true
      }));
      if (startError) {
        g.setTimeout(function () { answer(new Error(String(startError)), null, null); }, 0);
      } else {
        var poll = function () {
          if (cancelled) return;
          try {
            var raw = __host.pollRequest(id);
            if (!raw) return;
            delete waiting[id];
            var res = JSON.parse(raw);
            if (res.cancelled) return;
            if (res.error) answer(new Error(res.error), null, null);
            else {
              var rawBody = res.body == null ? '' : String(res.body);
              var body = rawBody;
              if (res.binary && res.bodyBase64) body = Buffer.from(res.bodyBase64, 'base64');
              else { try { body = JSON.parse(rawBody); } catch (e) {} }
              var response = {
                statusCode: res.statusCode, statusMessage: res.statusMessage,
                headers: res.headers || {}, body: body, bytes: res.bytes || 0,
                raw: rawBody, url: res.url || String(url)
              };
              answer(null, response, body);
            }
          } catch (e) { answer(e, null, null); }
        };
        waiting[id] = poll;
      }
    } catch (e) { g.setTimeout(function () { answer(e, null, null); }, 0); }
    // Calling the returned function cancels the native request and suppresses its callback.
    return function () { cancelled = true; delete waiting[id]; __host.cancelRequest(id); };
  }

  g.lx = {
    version: '2.0.0',
    env: 'mobile',
    currentScriptInfo: Object.freeze(__INFO__),
    EVENT_NAMES: { request: 'request', inited: 'inited', updateAlert: 'updateAlert' },
    on: function (name, h) {
      if (name !== 'request') return Promise.reject(new Error('The event is not supported: ' + name));
      handlers[name] = h; return Promise.resolve();
    },
    send: function (name, data) {
      if (name === 'inited') {
        if (g.__lxInit) return Promise.reject(new Error('Script is inited'));
        g.__lxInit = JSON.stringify(data || {});
        __host.inited(g.__lxInit);
        return Promise.resolve();
      }
      if (name === 'updateAlert') { g.__lxUpdate = JSON.stringify(data || {}); return Promise.resolve(); }
      return Promise.reject(new Error('The event is not supported: ' + name));
    },
    request: request,
    utils: {
      crypto: crypto,
      buffer: buffer,
      zlib: {
        inflate: function () { return Promise.reject(new Error('当前运行环境不支持 zlib')); },
        deflate: function () { return Promise.reject(new Error('当前运行环境不支持 zlib')); }
      }
    }
  };

  g.__lxCall = function (callId, json) {
    var done = function (o) { __host.result(callId, JSON.stringify(o)); };
    var fail = function (e) { done({ err: String((e && e.message) || e) }); };
    try {
      if (typeof handlers.request !== 'function') throw new Error('脚本没有注册 request 事件');
      Promise.resolve(handlers.request.call(g.lx, JSON.parse(json))).then(function (v) { done({ ok: v }); }, fail);
    } catch (e) { fail(e); }
  };
})(globalThis);
""".trimIndent()
}
