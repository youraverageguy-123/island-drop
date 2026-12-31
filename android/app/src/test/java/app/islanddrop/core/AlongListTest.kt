package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlongListTest {
    private fun item(k: String, p: Int? = null, s: Int = 0, left: Int? = null, timer: Boolean = false) = buildMap<String, Any?> {
        put("k", k); put("t", "File $k"); put("s", s.toDouble()); p?.let { put("p", it.toDouble()) }; left?.let { put("left", it.toDouble()) }; if (timer) put("timer", true)
    }

    @Test fun `it grows, gets ready with a sound, and goes`() {
        val a = AlongList()
        assertEquals(listOf(AlongList.Show(0, AlongList.Thing("a", "File a", 40, 0, false, null), false)), a.take(listOf(item("a", 40)), 0).show)
        assertTrue("the same again changes nothing", a.take(listOf(item("a", 40)), 1).show.isEmpty())
        assertFalse(a.take(listOf(item("a", 41)), 2).show.single().alert)
        val ready = a.take(listOf(item("a", 100, 3)), 3).show.single()
        assertTrue(ready.alert && ready.thing.ready)
        assertFalse(a.waiting)
        assertTrue("told again: no second sound", a.take(listOf(item("a", 100, 3)), 4).show.isEmpty())
        assertEquals(listOf(0), a.take(emptyList<Any>(), 5).gone)
    }

    @Test fun `each keeps its place, and a free place is used again`() {
        val a = AlongList()
        a.take(listOf(item("a", 1), item("b", 1), item("c", 1)), 0)
        val c = a.take(listOf(item("c", 2), item("d", 1), item("b", 1)), 1)
        assertEquals(setOf(2 to "c", 0 to "d"), c.show.map { it.slot to it.thing.key }.toSet())
        assertTrue("the place of a is d's now: nothing to take away", c.gone.isEmpty())
        a.take(listOf(item("a"), item("b"), item("c"), item("d"), item("e")), 2)
        assertEquals(3, a.now().size)
    }

    @Test fun `the timer counts by itself, also without the PC`() {
        val a = AlongList()
        assertEquals(60_000L, a.take(listOf(item("timer", left = 60, timer = true)), 0).show.single().thing.endsAt)
        assertTrue("half a minute later, the same end", a.take(listOf(item("timer", left = 31, timer = true)), 30_000).show.isEmpty())
        assertEquals("five minutes more", 330_000L, a.take(listOf(item("timer", left = 300, timer = true)), 30_000).show.single().thing.endsAt)
        assertNull(a.timeUp(200_000))
        val up = a.timeUp(330_000)!!
        assertTrue(up.alert && up.thing.ready)
        assertNull("once", a.timeUp(330_001))
        assertTrue("the PC says it too: no second sound", a.take(listOf(item("timer", 100, 3, 0, true)), 331_000).show.none { it.alert })
        assertNull("paused: it has no end", AlongList().take(listOf(item("timer", s = 1, left = 50, timer = true)), 0).show.single().thing.endsAt)
    }

    @Test fun `it says how far, how much and how fast`() {
        fun line(vararg more: Pair<String, Any?>) = AlongList.line(AlongList().take(listOf(mapOf("k" to "a", "t" to "Film", "s" to 0.0) + more), 0).show.single().thing)
        java.util.Locale.setDefault(java.util.Locale.ENGLISH)
        assertEquals("43%, 3 min left", line("p" to 43.0, "left" to 170.0, "d" to 5e8, "r" to 4e6))
        assertEquals("43%, 3.81 MB/s", line("p" to 43.0, "d" to 5e8, "r" to 4e6))
        assertEquals("43%", line("p" to 43.0))
        assertEquals("1.12 GB so far, 8.01 MB/s", line("d" to 1.2e9, "r" to 8.4e6))
        assertEquals("1.12 GB so far", line("d" to 1.2e9, "r" to 0.0))
        assertEquals("an older island on the PC", "On your PC", line())
        assertEquals("nonsense is left out", "On your PC", line("d" to -5.0, "r" to 1e300, "left" to -1.0))
        assertEquals("less than a minute left", AlongList.left(59)); assertEquals("90 min left", AlongList.left(5_390)); assertEquals("2 h left", AlongList.left(7_000))
        assertEquals("950 B", AlongList.size(950)); assertEquals("0.98 KB", AlongList.size(1_000))
    }

    @Test fun `swiped away stays away until there is news`() {
        val a = AlongList()
        a.take(listOf(item("a", 1), item("b", 1)), 0)
        a.hide("a")
        assertEquals(listOf("b"), a.take(listOf(item("a", 2), item("b", 2)), 1).show.map { it.thing.key })
        assertTrue(a.take(listOf(item("a", 3, 2), item("b", 2)), 2).show.single().alert)
        a.hide("a")
        a.take(listOf(item("b", 2)), 3)                       // over
        assertEquals("a new one of that name", listOf("a"), a.take(listOf(item("a", 1), item("b", 2)), 4).show.map { it.thing.key })
        assertEquals(listOf(0, 1), a.clear())
        assertTrue(a.now().isEmpty())
    }

    @Test fun `nonsense does no harm`() {
        val a = AlongList()
        val odd = listOf(null, 7.0, "x", emptyMap<String, Any>(), mapOf("k" to "", "t" to "a"), mapOf("k" to "a"), mapOf("k" to "a", "t" to " \n"), mapOf("k" to "y".repeat(65), "t" to "a"),
            mapOf("k" to "z", "t" to "T".repeat(500), "s" to 99.0, "p" to Double.NaN, "left" to -5.0, "timer" to "yes"))
        val c = a.take(odd, 0)
        assertEquals(AlongList.Thing("z", "T".repeat(80), null, 0, false, null), c.show.single().thing)
        assertEquals("the same twice", 1, AlongList().take(listOf(item("a", 1), item("a", 2)), 0).show.size)
    }
}
