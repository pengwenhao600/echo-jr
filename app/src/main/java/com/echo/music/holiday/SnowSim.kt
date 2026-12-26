package com.echo.music.holiday

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** 下雪参数（长度单位 dp，速度 dp/秒） */
data class SnowConfig(
    val count: Int = 60,
    val minSize: Float = 3f,
    val maxSize: Float = 8.5f,
    val speedMin: Float = 30f,
    val speedMax: Float = 70f,
    val wind: Float = 6f,
    val pile: Boolean = true,
    val maxPile: Float = 8f,
    // 以下全部可在仓库 holiday.json 里改
    val hex: Float = 4f,         // 六角雪花占比
    val heart: Float = 3f,       // 爱心占比
    val irregular: Float = 3f,   // 不规则雪花占比
    val heartScale: Float = 0.85f,
    val lineWidth: Float = 1.1f,
    val opacity: Float = 0.82f,
    val sway: Float = 12f,       // 左右摆动
    val sizeBias: Float = 1.8f,  // 越大，小雪花越多；1 = 平均
    val dotBelow: Float = 3.2f,  // 小于这个半径画成圆点
    val pileSpeed: Float = 1.2f,   // 积雪每秒最多涨多少 dp
)

class Flake {
    var x = 0f; var y = 0f; var r = 0f; var speed = 0f
    var phase = 0f; var rot = 0f; var spin = 0f; var color = 0
}

/** 扫雪时飞出去的小雪块 */
class Debris(var x: Float, var y: Float, var vx: Float, var vy: Float, val r: Float, var life: Float)

/**
 * 雪花模拟（纯 Kotlin，不依赖 Android）。坐标单位 px，和整屏画布一致。
 * 底栏当成一个胶囊：雪落在它的上沿，按列记录积雪厚度；两端是圆弧，挂不住多少雪。
 */
class SnowSim(private val cfg: SnowConfig, private val density: Float, seed: Int = 7) {
    private val rnd = Random(seed)
    var width = 0f; private set
    var height = 0f; private set
    val flakes = ArrayList<Flake>()
    val debris = ArrayList<Debris>()
    val pile = FloatArray(COLS)          // 屏幕上看到的厚度
    private val target = FloatArray(COLS) // 落雪应达到的厚度，pile 慢慢涨上去

    var hasBar = false; private set
    var barLeft = 0f; private set
    var barTop = 0f; private set
    var barRight = 0f; private set
    var barBottom = 0f; private set

    private fun dp(v: Float) = v * density
    private fun between(a: Float, b: Float) = a + rnd.nextFloat() * (b - a)

    fun resize(w: Float, h: Float) {
        if (w == width && h == height) return
        width = w; height = h
        flakes.clear()
        if (w <= 0f || h <= 0f) return
        repeat(cfg.count) { flakes += Flake().also { spawn(it, anywhere = true) } }
    }

    fun setBar(left: Float, top: Float, right: Float, bottom: Float) {
        barLeft = left; barTop = top; barRight = right; barBottom = bottom
        hasBar = right - left > 1f && bottom - top > 1f
    }

    fun clearBar() { hasBar = false; pile.fill(0f); target.fill(0f); debris.clear() }

    private fun spawn(f: Flake, anywhere: Boolean) {
        // 小雪花多、大雪花少
        val t = rnd.nextFloat().pow(cfg.sizeBias)
        f.r = dp(cfg.minSize + (cfg.maxSize - cfg.minSize) * t)
        f.speed = dp(cfg.speedMin + (cfg.speedMax - cfg.speedMin) * (0.35f * rnd.nextFloat() + 0.65f * t))
        f.x = rnd.nextFloat() * width
        f.y = if (anywhere) rnd.nextFloat() * height else -f.r - rnd.nextFloat() * height * 0.15f
        f.phase = rnd.nextFloat() * 6.283f
        f.rot = rnd.nextFloat() * 6.283f
        f.spin = between(-0.8f, 0.8f)
        f.color = rnd.nextInt(1024)
    }

    private val colWidth: Float get() = (barRight - barLeft) / COLS
    fun colX(i: Int) = barLeft + (i + 0.5f) * colWidth
    private fun colOf(x: Float) = ((x - barLeft) / colWidth).toInt().coerceIn(0, COLS - 1)

    /** 胶囊上沿在 x 处的高度 */
    fun surface(x: Float): Float {
        val r = (barBottom - barTop) / 2f
        val d = min(x - barLeft, barRight - x).coerceIn(0f, r)
        return barTop + r - sqrt(max(0f, r * r - (r - d) * (r - d)))
    }

    /** x 处最多能积多厚：越靠两端越薄 */
    fun capacity(x: Float): Float {
        val r = (barBottom - barTop) / 2f
        val d = min(x - barLeft, barRight - x).coerceIn(0f, r)
        return dp(cfg.maxPile) * (d / r).pow(0.8f)
    }

    private fun deposit(col: Int, amount: Float) {
        for (k in -6..6) {
            val c = col + k
            if (c !in 0 until COLS) continue
            val w = 1f - abs(k) / 7f
            target[c] = min(capacity(colX(c)), target[c] + amount * w * w)
        }
    }

    fun step(dt: Float) {
        if (width <= 0f) return
        for (f in flakes) {
            val before = f.y
            f.phase += dt * 1.4f
            f.rot += f.spin * dt
            f.y += f.speed * dt
            f.x += (dp(cfg.wind) + sin(f.phase) * dp(cfg.sway)) * dt
            if (f.x < -f.r) f.x += width + 2 * f.r
            if (f.x > width + f.r) f.x -= width + 2 * f.r
            if (cfg.pile && hasBar && f.x > barLeft && f.x < barRight) {
                val c = colOf(f.x)
                val s = surface(f.x) - pile[c]
                if (before < s && f.y >= s) {
                    deposit(c, dp(cfg.pileSpeed * 2f))
                    spawn(f, anywhere = false)
                    continue
                }
            }
            if (f.y - f.r > height) spawn(f, anywhere = false)
        }
        // 先抹平目标厚度，再让积雪匀速缓慢上升（上升速度见 pileSpeed）
        if (hasBar) {
            var prev = target[0]
            val k = min(1f, dt * 4f)
            for (i in 0 until COLS) {
                val cur = target[i]
                val avg = (prev + cur + target[min(i + 1, COLS - 1)]) / 3f
                target[i] = min(capacity(colX(i)), cur + (avg - cur) * k)
                prev = cur
                pile[i] = min(target[i], pile[i] + dp(cfg.pileSpeed) * dt)
            }
        }
        var i = debris.size - 1
        while (i >= 0) {
            val d = debris[i]
            d.life -= dt
            d.vy += dp(700f) * dt
            d.x += d.vx * dt
            d.y += d.vy * dt
            if (d.life <= 0f) debris.removeAt(i)
            i--
        }
    }

    /** 手指是否按在积雪上 */
    fun isSnowAt(x: Float, y: Float): Boolean {
        if (!hasBar || x < barLeft || x > barRight) return false
        val h = pile[colOf(x)]
        val s = surface(x)
        return h > dp(2f) && y >= s - h - dp(14f) && y <= s + dp(5f)
    }

    /** 手指从 (x0,y0) 划到 (x1,y1)：路过的积雪扫掉。返回扫掉的量 */
    fun sweep(x0: Float, y0: Float, x1: Float, y1: Float): Float {
        if (!hasBar) return 0f
        var removed = 0f
        val dist = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
        val steps = (dist / dp(6f)).toInt().coerceIn(1, 60)
        val reach = dp(16f)
        val push = ((x1 - x0) * 8f).coerceIn(-dp(260f), dp(260f))
        for (n in 0..steps) {
            val x = x0 + (x1 - x0) * n / steps
            val y = y0 + (y1 - y0) * n / steps
            if (x < barLeft - reach || x > barRight + reach) continue
            val s = surface(x.coerceIn(barLeft, barRight))
            if (y < s - dp(cfg.maxPile) - dp(18f) || y > s + dp(12f)) continue
            for (c in 0 until COLS) {
                val d = abs(colX(c) - x)
                if (d > reach || pile[c] <= 0f) continue
                val cut = min(pile[c], dp(cfg.maxPile) * (1f - d / reach))
                pile[c] -= cut
                    target[c] = pile[c]
                removed += cut
                if (cut > dp(1.5f) && debris.size < 90 && rnd.nextFloat() < 0.5f) {
                    debris += Debris(
                        colX(c), surface(colX(c)) - pile[c],
                        push + between(-dp(60f), dp(60f)), -between(dp(60f), dp(200f)),
                        dp(between(1.2f, 3f)), between(0.4f, 0.8f)
                    )
                }
            }
        }
        return removed
    }

    companion object { const val COLS = 64 }
}
