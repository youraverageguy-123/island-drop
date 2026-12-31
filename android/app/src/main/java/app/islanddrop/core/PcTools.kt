package app.islanddrop.core

import java.util.Base64

/** A ticket the PC has found among its downloads: its code as dots, so it needs neither the internet nor the file to be shown. */
data class Ticket(val key: String, val name: String, val kind: String, val time: String, val seat: String, val at: Long, val size: Int, val bits: String) {
    private val dots: ByteArray by lazy { Base64.getUrlDecoder().decode(bits) }

    fun dark(x: Int, y: Int): Boolean {
        val k = y * size + x
        return dots[k shr 3].toInt() and (0x80 shr (k and 7)) != 0
    }

    fun write(): Map<String, Any?> = mapOf("key" to key, "name" to name, "kind" to kind, "when" to time, "seat" to seat, "at" to at, "size" to size, "bits" to bits)

    companion object {
        private const val DAY = 24 * 3600_000L
        private val KINDS = setOf("any", "cinema", "train", "flight", "bus")
        private fun line(v: Any?, most: Int) = (v as? String ?: "").filter { it.code >= 0x20 && it.code != 0x7F && it.code !in 0x202A..0x202E }.trim().take(most)

        /** One of a "ticket" signal (there "kind" is the signal's own name), or of the kept ones. Null: not a ticket, or one that is over. */
        fun read(m: Map<String, Any?>, key: String, now: Long): Ticket? {
            val size = (m["size"] as? Double)?.toInt() ?: return null
            if (size !in 21..97 || (size - 17) % 4 != 0) return null            // the sizes a QR code has
            val bits = m["bits"] as? String ?: return null
            if (runCatching { Base64.getUrlDecoder().decode(bits).size }.getOrNull() != (size * size + 7) / 8) return null
            val at = (m["at"] as? Double)?.takeIf { it > 0 && it < 4e12 }?.toLong() ?: return null
            if (at + DAY < now || at > now + 500 * DAY) return null
            return Ticket(key, line(m["name"], 80), ((m["sort"] ?: m["kind"]) as? String)?.takeIf { it in KINDS } ?: "any", line(m["when"], 60), line(m["seat"], 60), at, size, bits)
        }

        /** Those that still matter, the next one first. */
        fun keep(all: List<Ticket>, now: Long): List<Ticket> = all.filter { it.at + DAY > now }.distinctBy { it.bits }.sortedWith(compareBy({ it.at }, { it.key })).take(40)

        /** On the way to it, and at the door: from three hours before to one hour after it has begun. */
        fun due(t: Ticket, now: Long): Boolean = now >= t.at - 3 * 3600_000L && now <= t.at + 3600_000L
    }
}

/** What an hour of lying around costs the battery, in percent. Measured while the screen is dark and nothing charges. */
class Drain(var rate: Double = 0.0) {
    private var level = -1
    private var since = 0L

    fun rest(level: Int, now: Long) { this.level = level; since = now }
    fun stir() { level = -1 }

    /** The level has changed, or the rest is over. True: there is something new to tell. */
    fun now(level: Int, now: Long): Boolean {
        if (this.level < 0) return false
        val hours = (now - since) / 3_600_000.0
        val used = this.level - level
        if (used < 0) { stir(); return false }
        if (hours < 1.0 || (used < 2 && hours < 4.0)) return false
        val fresh = (used / hours).coerceIn(0.2, 20.0)
        rate = if (rate <= 0.0) fresh else rate * 0.6 + fresh * 0.4
        rest(level, now)
        return true
    }
}

/** Does it lie on its face? From a second of readings of its weight. */
class FaceSense {
    private var from = 0L
    private var way = 0

    fun begin() { way = 0 }

    /** x, y, z in m/s². True: on its face. False: turned over or picked up. Null: not sure yet. */
    fun feel(x: Float, y: Float, z: Float, now: Long): Boolean? {
        val is8 = if (z < -8.6f && z > -11.5f && kotlin.math.abs(x) < 2.6f && kotlin.math.abs(y) < 2.6f) 1 else if (z > -6.5f) 2 else 0
        if (is8 != way) { way = is8; from = now }
        return if (is8 == 1 && now - from >= 700) true else if (is8 == 2 && now - from >= 250) false else null
    }
}

/** When is the phone's position read, and what has changed? */
class FaceWatch {
    private val sense = FaceSense()
    private var until = 0L
    @Volatile var down = false
    @Volatile var lit = false
    @Volatile var close = false                  // something is right in front of the screen
    private val held = FloatArray(3)
    private var still = 0L

    fun begin() { sense.begin(); still = 0L }
    fun look(now: Long, ms: Long) { until = maxOf(until, now + ms) }
    fun reads(now: Long) = lit || now < until

    /** True or false when it was laid down or turned over just now. In the hand it goes on looking: it may still be on its way to the table. */
    fun feel(x: Float, y: Float, z: Float, now: Long): Boolean? {
        // Somebody who reads lying on their back holds the phone the same way. A table never trembles, a hand always does.
        if (still == 0L || kotlin.math.abs(x - held[0]) > 0.12f || kotlin.math.abs(y - held[1]) > 0.12f || kotlin.math.abs(z - held[2]) > 0.12f) { held[0] = x; held[1] = y; held[2] = z; still = now }
        val said = sense.feel(x, y, z, now) ?: return null
        if (said == down || (said && lit && !close && now - still < 2_000)) return null
        down = said
        until = 0
        return said
    }
}

object PhoneNumber {
    private val PLAIN = Regex("^\\+?[0-9]{5,15}$")
    fun valid(v: Any?): String? = (v as? String)?.takeIf { PLAIN.matches(it) }
}
