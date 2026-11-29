package app.islanddrop.core

/**
 * Transfer speed and time left from (time, bytes done) samples over the last few seconds, so a single slow or
 * fast moment doesn't make the numbers jump. Plain Kotlin, unit-tested.
 */
class RateMeter(private val windowMs: Long = 4_000) {
    private val times = ArrayDeque<Long>()
    private val bytes = ArrayDeque<Long>()

    /** Bytes per second, 0 until there are two samples at least 300 ms apart. */
    var bytesPerSec = 0.0
        private set

    fun add(nowMs: Long, done: Long) {
        if (times.isNotEmpty() && done < bytes.last()) { times.clear(); bytes.clear() }   // a restart (resume)
        times.addLast(nowMs)
        bytes.addLast(done)
        while (times.size > 2 && nowMs - times.first() > windowMs) { times.removeFirst(); bytes.removeFirst() }
        val dt = nowMs - times.first()
        bytesPerSec = if (dt >= 300) (done - bytes.first()) * 1000.0 / dt else bytesPerSec
    }

    /** Seconds left for `total` bytes, or -1 when unknown (no speed yet, or stalled). */
    fun secondsLeft(done: Long, total: Long): Long {
        if (bytesPerSec < 1.0 || total <= 0) return -1
        val left = (total - done).coerceAtLeast(0)
        return Math.ceil(left / bytesPerSec).toLong()
    }
}

object Pretty {
    fun bytes(n: Long): String {
        if (n < 1024) return "$n B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = n / 1024.0
        var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return if (v >= 100) "%.0f %s".format(v, units[i]) else "%.1f %s".format(v, units[i])
    }

    fun speed(bytesPerSec: Double): String = if (bytesPerSec < 1) "" else bytes(bytesPerSec.toLong()) + "/s"

    /** "12 s left", "3 min left", "1 h 5 min left"; "" when unknown. */
    fun timeLeft(seconds: Long): String = when {
        seconds < 0 -> ""
        seconds < 60 -> "${maxOf(1, seconds)} s left"
        seconds < 3600 -> "${(seconds + 59) / 60} min left"
        else -> "${seconds / 3600} h ${(seconds % 3600 + 59) / 60} min left"
    }

    /** "4.2 MB/s · 12 s left", either part may be missing. */
    fun progressLine(bytesPerSec: Double, secondsLeft: Long): String =
        listOf(speed(bytesPerSec), timeLeft(secondsLeft)).filter { it.isNotEmpty() }.joinToString(" · ")
}
