package com.echo.music.holiday

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 节日效果（内容来自 GitHub 上的 holiday.json）。颜色是 ARGB */
data class Holiday(
    val name: String,
    val greeting: String?,
    val snow: SnowConfig,
    val flakeColors: List<Int>,
    val pileColor: Int,
    val edgeColor: Int,
    val switch: String = "auto",        // on / off / auto
    val from: String = "12-25",
    val to: String = "12-25",
) {
    fun activeOn(today: String) = HolidayDates.active(switch, from, to, today)

    companion object {
        /** 解析失败、或这个版本不认识的效果 → null。数值都限制在安全范围里 */
        fun parse(text: String): Holiday? = runCatching {
            val o = JSONObject(text)
            if (o.optString("effect", "snow") != "snow") return@runCatching null
            val f = o.optJSONObject("flakes") ?: JSONObject()
            val p = o.optJSONObject("pile") ?: JSONObject()
            fun JSONObject.num(k: String, d: Float, lo: Float, hi: Float) =
                optDouble(k, d.toDouble()).toFloat().let { if (it.isNaN()) d else it.coerceIn(lo, hi) }
            val d = SnowConfig()
            val sh = f.optJSONObject("shapes") ?: JSONObject()
            val min = f.num("minSize", d.minSize, 0.8f, 14f)
            val speed = f.num("speedMin", d.speedMin, 5f, 300f)
            Holiday(
                name = o.optString("name", "节日"),
                greeting = o.optString("greeting").ifBlank { null },
                snow = SnowConfig(
                    count = f.num("count", d.count.toFloat(), 0f, 300f).toInt(),
                    minSize = min,
                    maxSize = f.num("maxSize", d.maxSize, min, 20f),
                    speedMin = speed,
                    speedMax = f.num("speedMax", d.speedMax, speed, 400f),
                    hex = sh.num("hex", d.hex, 0f, 100f),
                    heart = sh.num("heart", d.heart, 0f, 100f),
                    irregular = sh.num("irregular", d.irregular, 0f, 100f),
                    heartScale = f.num("heartScale", d.heartScale, 0.2f, 4f),
                    lineWidth = f.num("lineWidth", d.lineWidth, 0.3f, 4f),
                    opacity = f.num("opacity", d.opacity, 0.05f, 1f),
                    sway = f.num("sway", d.sway, 0f, 60f),
                    sizeBias = f.num("sizeBias", d.sizeBias, 0.3f, 6f),
                    dotBelow = f.num("dotBelow", d.dotBelow, 0f, 20f),
                    wind = f.num("wind", d.wind, -60f, 60f),
                    pile = p.optBoolean("enabled", true),
                    maxPile = p.num("maxHeight", d.maxPile, 0f, 24f),
                    pileSpeed = p.num("speed", d.pileSpeed, 0.1f, 8f),
                ),
                flakeColors = colors(f.optJSONArray("colors")),
                pileColor = color(p.optString("color"), 0xFFE8F5FF.toInt()),
                edgeColor = color(p.optString("edgeColor"), 0xFFB5DBFF.toInt()),
                switch = o.optString("switch", "auto"),
                from = o.optString("from", "12-25"),
                to = o.optString("to", ""),
            )
        }.getOrNull()

        private fun color(s: String, fallback: Int): Int {
            val hex = s.removePrefix("#")
            val v = hex.toLongOrNull(16) ?: return fallback
            return when (hex.length) { 6 -> (0xFF000000L or v).toInt(); 8 -> v.toInt(); else -> fallback }
        }

        private fun colors(a: JSONArray?): List<Int> {
            val list = if (a == null) emptyList() else (0 until a.length()).map { color(a.optString(it), 0) }.filter { it != 0 }
            return list.ifEmpty { listOf(0xFF5AA9F0.toInt(), 0xFF7CC4FF.toInt(), 0xFFA9D8FF.toInt()) }
        }
    }
}

object HolidayRepo {
    /** 允许填「用户名/仓库名」或完整的 GitHub 网址；不合法返回 null */
    fun normalize(input: String): String? {
        val s = input.trim().removePrefix("https://").removePrefix("http://").removePrefix("github.com/")
            .trimEnd('/').removeSuffix(".git")
        return s.takeIf { Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(it) }
    }

    /**
     * 取仓库 main 分支里的 holiday.json。返回 null = 仓库里没有这个文件。
     * 先走 GitHub，连不上再走 jsDelivr（国内网络经常打不开 raw.githubusercontent.com）。
     */
    suspend fun fetch(repo: String): String? = withContext(Dispatchers.IO) {
        // HEAD = 默认分支（main / master 都行）；带时间戳避开缓存。jsDelivr 可能缓存半天，放最后
        val urls = listOf(
            "https://raw.githubusercontent.com/$repo/HEAD/holiday.json?t=${System.currentTimeMillis()}",
            "https://api.github.com/repos/$repo/contents/holiday.json",
            "https://cdn.jsdelivr.net/gh/$repo@main/holiday.json",
        )
        var error: IOException? = null
        for (u in urls) {
            try {
                val c = URL(u).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 8000
                c.useCaches = false
                c.setRequestProperty("User-Agent", "Echo")
                if (u.startsWith("https://api.")) c.setRequestProperty("Accept", "application/vnd.github.raw+json")
                try {
                    when (val code = c.responseCode) {
                        200 -> return@withContext c.inputStream.bufferedReader().use { r ->
                            val buf = CharArray(64 * 1024)
                            var n = 0
                            while (n < buf.size) { val got = r.read(buf, n, buf.size - n); if (got < 0) break; n += got }
                            String(buf, 0, n)
                        }
                        404 -> return@withContext null
                        else -> error = IOException("HTTP $code")
                    }
                } finally { c.disconnect() }
            } catch (e: IOException) {
                error = e
            }
        }
        throw error ?: IOException("网络错误")
    }
}
