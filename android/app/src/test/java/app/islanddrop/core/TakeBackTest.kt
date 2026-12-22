package app.islanddrop.core

import app.islanddrop.core.TakeBack.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeBackTest {
    private var time = 1_000L
    private val back = TakeBack<String> { time }

    @Test fun `an untouched file goes back once`() {
        assertFalse(back.saved("a", "A"))
        assertEquals(Answer.Taken to "A", back.ask("a", false))
        assertEquals(Answer.Unknown to null, back.ask("a", false))
    }

    @Test fun `opened or copied it stays`() {
        back.saved("a", "A")
        back.used("a")
        assertEquals(Answer.Used to null, back.ask("a", false))
    }

    @Test fun `only for a moment`() {
        back.saved("a", "A")
        time += TakeBack.KEEP_MS + 1
        assertEquals(Answer.Used to null, back.ask("a", false))
    }

    @Test fun `another file is never touched`() {
        back.saved("a", "A")
        for (id in listOf("", "b", "../a", "A", "a ")) assertEquals(Answer.Unknown to null, back.ask(id, false))
        assertEquals(Answer.Taken to "A", back.ask("a", false))
    }

    @Test fun `asked for while it arrives`() {
        assertEquals(Answer.Taken to null, back.ask("a", true))
        assertTrue(back.saved("a", "A"))                         // too late to stop it: goes the moment it's saved
        assertFalse(back.saved("a", "A"))
        back.ask("b", true)
        assertTrue(back.gone("b"))
        assertFalse(back.gone("b"))
    }

    @Test fun `stays small`() {
        repeat(5_000) { back.ask("x$it", true); back.saved("y$it", "Y"); back.used("y$it") }
        assertEquals(Answer.Unknown to null, back.ask("y0", false))
        assertEquals(Answer.Used to null, back.ask("y4999", false))
    }
}
