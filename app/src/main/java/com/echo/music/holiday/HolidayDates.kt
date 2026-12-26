package com.echo.music.holiday

/** 开关和日期（纯 Kotlin）。日期写 月-日（每年都生效）或 年-月-日（只那一次） */
object HolidayDates {
    /** 补零并检查格式；不对返回 null */
    fun normalize(s: String): String? {
        val m = Regex("""(?:(\d{4})-)?(\d{1,2})-(\d{1,2})""").matchEntire(s.trim().removeSuffix("日").replace(Regex("[/.年月]"), "-")) ?: return null
        val (y, mo, d) = m.destructured
        if (mo.toInt() !in 1..12 || d.toInt() !in 1..31) return null
        val md = mo.padStart(2, '0') + "-" + d.padStart(2, '0')
        return if (y.isEmpty()) md else "$y-$md"
    }

    /**
     * switch: on = 一直开；off = 一直关；auto = 按日期。
     * today 是 yyyy-MM-dd。from 到 to 两头都算；月-日 可以跨年（12-24 到 01-02）。
     */
    fun active(switch: String, from: String, to: String, today: String): Boolean = when (switch.trim().lowercase()) {
        "on" -> true
        "auto" -> inRange(normalize(from), normalize(to.ifBlank { from }), today)
        else -> false
    }

    private fun inRange(a: String?, b: String?, today: String): Boolean {
        if (a == null || b == null) return false
        if (a.length == 10 && b.length == 10) return today >= a && today <= b
        val x = a.takeLast(5)
        val y = b.takeLast(5)
        val md = today.takeLast(5)
        return if (x <= y) md >= x && md <= y else md >= x || md <= y
    }
}
