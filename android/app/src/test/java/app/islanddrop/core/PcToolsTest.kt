package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

class PcToolsTest {
    private val now = 1_798_300_000_000L
    private val hour = 3600_000L

    private fun signal(size: Int = 25, at: Long = now + 48 * hour, dark: (Int, Int) -> Boolean = { x, y -> (x * 7 + y * 3) % 5 < 2 }): Map<String, Any?> {
        val b = ByteArray((size * size + 7) / 8)
        for (y in 0 until size) for (x in 0 until size) if (dark(x, y)) { val k = y * size + x; b[k shr 3] = (b[k shr 3].toInt() or (0x80 shr (k and 7))).toByte() }
        val bits = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        // Through the wire's own JSON, as the service gets it.
        return MiniJson.parse(MiniJson.write(mapOf("id" to "abcdefgh", "n" to 1, "of" to 1, "kind" to "cinema", "name" to "Ticket.pdf", "when" to "Sun, 27 Dec, 19:40",
            "seat" to "Row 7, Seat 12", "at" to at, "size" to size, "bits" to bits))).asMap()
    }

    @Test fun aTicketComesOutAsItWentIn() {
        for (size in listOf(21, 25, 61, 97)) {
            val t = Ticket.read(signal(size), "abcdefgh.1", now)!!
            for (y in 0 until size) for (x in 0 until size) assertEquals((x * 7 + y * 3) % 5 < 2, t.dark(x, y))
            val again = Ticket.read(MiniJson.parse(MiniJson.write(t.write())).asMap(), t.key, now)
            assertEquals(t, again)
        }
    }

    @Test fun whatIsNoTicketIsLeftAlone() {
        val good = signal()
        assertNotNull(Ticket.read(good, "k", now))
        for (bad in listOf("size" to 22.0, "size" to 0.0, "size" to 1e9, "size" to "25", "size" to Double.NaN, "bits" to "AAAA", "bits" to "!!!", "bits" to null, "bits" to 7.0,
            "at" to null, "at" to 0.0, "at" to -5.0, "at" to 1e300, "at" to (now - 25 * hour).toDouble(), "at" to (now + 501 * 24 * hour).toDouble()))
            assertNull("$bad", Ticket.read(good + bad, "k", now))
        val odd = Ticket.read(good + mapOf("name" to "a\u202Efdp.exe\n" + "x".repeat(500), "kind" to "<b>", "seat" to 5.0, "when" to null), "k", now)!!
        assertEquals("any", odd.kind)
        assertTrue(odd.name.length <= 80 && '\n' !in odd.name && '\u202E' !in odd.name)
        assertEquals("", odd.seat)
    }

    @Test fun damagedSignalsNeverThrow() {
        val r = Random(4)
        val keys = listOf("size", "bits", "at", "name", "kind", "when", "seat")
        repeat(20_000) {
            val m = signal().toMutableMap()
            repeat(1 + r.nextInt(3)) { m[keys[r.nextInt(keys.size)]] = when (r.nextInt(6)) { 0 -> null; 1 -> r.nextDouble() * 1e12; 2 -> ""; 3 -> "A".repeat(r.nextInt(300)); 4 -> listOf(1.0); else -> r.nextInt(100).toDouble() } }
            Ticket.read(m, "k", now)?.let { t -> for (i in 0 until t.size) t.dark(i, t.size - 1) }
        }
    }

    @Test fun ticketsStayUntilADayAfter() {
        fun t(key: String, at: Long, mark: Int) = Ticket.read(signal(at = at) { x, y -> (x + y * mark) % 7 == 0 }, key, at)!!
        val a = t("a", now + 5 * hour, 1)
        val b = t("b", now + 2 * hour, 2)
        val old = t("c", now - 30 * hour, 4)
        val last = t("d", now - 20 * hour, 5)
        assertEquals(listOf("d", "b", "a"), Ticket.keep(listOf(a, b, old, last, a.copy(key = "twice")), now).map { it.key })
        assertTrue(Ticket.due(b, now))
        assertFalse(Ticket.due(a, now))
        assertFalse(Ticket.due(last, now))
        assertTrue(Ticket.due(b, b.at + hour / 2))
    }

    @Test fun theBatteryAtRest() {
        val d = Drain()
        assertFalse(d.now(80, 0))                       // not at rest
        d.rest(80, 0)
        assertFalse(d.now(79, hour / 2))                // too short to say anything
        assertFalse(d.now(79, 2 * hour))                // one percent may be a rounding
        assertTrue(d.now(76, 2 * hour))
        assertEquals(2.0, d.rate, 0.01)
        assertTrue(d.now(72, 4 * hour))                 // goes on from there
        assertEquals(2.0, d.rate, 0.01)
        assertTrue(d.now(72, 8 * hour))                 // four hours without a change count, too
        assertTrue(d.rate in 1.0..1.5)
        d.stir()
        assertFalse(d.now(50, 12 * hour))
        d.rest(50, 12 * hour)
        assertFalse(d.now(60, 14 * hour))               // it was charged
        assertFalse(d.now(40, 16 * hour))
    }

    @Test fun faceDown() {
        fun lie(vararg steps: Pair<Long, Triple<Float, Float, Float>>): Boolean? { val s = FaceSense(); s.begin(); var last: Boolean? = null; for ((t, v) in steps) { last = s.feel(v.first, v.second, v.third, t); if (last != null) return last }; return last }
        val down = Triple(0.2f, 0.3f, -9.8f)
        val up = Triple(0.1f, 0.2f, 9.8f)
        val hand = Triple(1.0f, 6.5f, 7.0f)
        val ear = Triple(-7.5f, 5.5f, -2.0f)
        assertEquals(true, lie(0L to down, 300L to down, 750L to down))
        assertNull(lie(0L to down, 300L to down))
        assertEquals(false, lie(0L to up, 300L to up))
        assertEquals(false, lie(0L to down, 300L to hand, 600L to hand))      // only turned over on the way into the hand
        assertEquals(false, lie(0L to ear, 400L to ear))                      // at the ear is not on its face
        val pocket = Triple(3.5f, -2.0f, -8.9f)
        assertNull(lie(0L to pocket, 900L to pocket, 2000L to pocket))        // leaning in a bag: not sure, nothing is said
    }

    @Test fun layingThePhoneDownIsSeenWithTheScreenOnAndOff() {
        val w = FaceWatch()
        fun feel(from: Long, to: Long, z: Float): List<Boolean> { val out = ArrayList<Boolean>(); var t = from; while (t <= to) { w.feel(0.3f, 0.2f, z, t)?.let { out.add(it) }; t += 200 }; return out }
        assertFalse(w.reads(0))
        w.lit = true
        assertTrue(w.reads(0))
        assertEquals(emptyList<Boolean>(), feel(0, 5_000, 7f))              // in the hand
        assertEquals(listOf(true), feel(5_200, 20_000, -9.8f))              // once, however long it lies there
        assertEquals(listOf(false), feel(20_200, 22_000, 9.8f))
        // Reading on one's back, for minutes
        val hand = Random(3)
        for (t in 23_000L..200_000L step 200) assertNull(w.feel(0.3f + hand.nextFloat() * 0.5f, 0.2f + hand.nextFloat() * 0.5f, -9.6f - hand.nextFloat() * 0.4f, t))
        w.feel(0f, 0f, 9.8f, 200_200)
        // The screen goes off first, then it is laid down
        w.lit = false
        w.look(230_000, 10_000)
        assertTrue(w.reads(234_000))
        assertEquals(emptyList<Boolean>(), feel(230_000, 234_000, 6f))      // still in the hand: it goes on looking
        assertTrue(w.reads(234_200))
        assertEquals(listOf(true), feel(234_200, 236_000, -9.8f))
        assertFalse(w.reads(236_200))                                       // seen, nothing is read any more
        w.look(250_000, 4_000)
        assertEquals(emptyList<Boolean>(), feel(250_000, 253_800, -9.8f))
        assertFalse(w.reads(254_001))
        w.look(260_000, 4_000)
        assertEquals(listOf(false), feel(260_000, 261_000, 9.8f))
    }

    /** What the PC really sends: one object, in which "kind" is the name of the message. */
    @Test fun aTicketIsKnownAsOne() {
        val dots = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(56))
        val sent = "{\"kind\":\"ticket\",\"id\":\"12345678-1\",\"n\":1,\"of\":1,\"sort\":\"cinema\",\"name\":\"Ticket.pdf\",\"when\":\"Sat 30 Jan, 19:40\",\"at\":${now + 48 * hour},\"seat\":\"Row 7, Seat 12\",\"size\":21,\"bits\":\"$dots\"}"
        val m = MiniJson.parse(sent).asMap()
        assertEquals("ticket", m["kind"])
        assertEquals("cinema", Ticket.read(m, "k", now)?.kind)
    }

    @Test fun onlyPlainNumbers() {
        assertEquals("+919876543210", PhoneNumber.valid("+919876543210"))
        assertEquals("112233", PhoneNumber.valid("112233"))
        for (bad in listOf(null, 5.0, "", "12", "*21*555#", "tel:123456", "123 456", "+", "1234567890123456", "123456,,1", "123456;555", "\u0661\u0662\u0663\u0664\u0665\u0666")) assertNull("$bad", PhoneNumber.valid(bad))
    }
}
