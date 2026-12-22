package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SentBackTest {
    private var t = 1_000_000L
    private val s = SentBack { t }

    @Test fun offeredOnlyForAsLongAsThePcSays() {
        s.sent("m1", "k1")
        assertTrue(s.open.value.isEmpty())
        assertNull(s.ask("k1"))
        s.offered("m1", 120.0)
        assertEquals(mapOf("k1" to t + 120_000), s.open.value)
        t += 120_000
        assertNull(s.ask("k1"))
    }

    @Test fun thePcMayBeFasterThanOurOwnList() {
        s.offered("m1", 60.0)
        assertTrue(s.open.value.isEmpty())
        s.sent("m1", "k1")
        assertEquals("m1", s.ask("k1"))
    }

    @Test fun askedOnceAnsweredOnce() {
        s.sent("m1", "k1"); s.offered("m1", 60.0)
        assertNull("nobody asked", s.answered("m1"))
        assertEquals("m1", s.ask("k1"))
        assertTrue("the button is gone meanwhile", s.open.value.isEmpty())
        assertNull(s.ask("k1"))
        assertEquals("k1", s.answered("m1"))
        assertNull(s.answered("m1"))
        assertTrue(s.open.value.isEmpty())
        assertFalse(s.silent("m1"))
    }

    @Test fun withoutAnAnswerItCanBeTriedAgainAndALateOneCounts() {
        s.sent("m1", "k1"); s.offered("m1", 60.0)
        s.ask("k1")
        assertTrue(s.silent("m1"))
        assertEquals(setOf("k1"), s.open.value.keys)
        assertEquals("k1", s.answered("m1"))
        assertTrue(s.open.value.isEmpty())
    }

    @Test fun oddTimes() {
        s.sent("m1", "k1")
        for (odd in listOf(0.0, -5.0, Double.NaN)) { s.offered("m1", odd); assertTrue(s.open.value.isEmpty()) }
        s.offered("m1", 1e18)
        assertEquals(t + 600_000, s.open.value["k1"])
    }

    @Test fun doesNotGrowForever() {
        repeat(1000) { s.offered("m$it", 60.0); s.sent("m$it", "k$it") }
        assertEquals(200, s.open.value.size)
        assertEquals("m999", s.ask("k999"))
    }
}
