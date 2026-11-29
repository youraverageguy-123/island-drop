package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiLogicTest {
    @Test fun rateMeterAveragesOverTheWindow() {
        val r = RateMeter(windowMs = 4_000)
        r.add(0, 0)
        assertEquals("no speed from one sample", 0.0, r.bytesPerSec, 0.0)
        assertEquals(-1, r.secondsLeft(0, 1000))
        r.add(1_000, 1_000_000)
        assertEquals(1_000_000.0, r.bytesPerSec, 1.0)
        r.add(2_000, 2_000_000)
        assertEquals(1_000_000.0, r.bytesPerSec, 1.0)
        assertEquals("8 MB left at 1 MB/s", 8L, r.secondsLeft(2_000_000, 10_000_000))
        // A burst doesn't swing the speed to the burst's rate: it's averaged over the window.
        r.add(2_500, 4_000_000)
        assertTrue(r.bytesPerSec in 1_500_000.0..2_000_000.0)
        // Old samples fall out of the window.
        r.add(10_000, 4_000_000)
        r.add(11_000, 4_000_000)
        assertEquals("stalled: no speed, no time left", -1, r.secondsLeft(4_000_000, 10_000_000))
    }

    @Test fun rateMeterRestartsWhenBytesGoBack() {
        val r = RateMeter()
        r.add(0, 5_000_000)
        r.add(1_000, 6_000_000)
        r.add(2_000, 100)          // a resumed transfer counting from its part again
        r.add(3_000, 1_000_100)
        assertEquals(1_000_000.0, r.bytesPerSec, 1.0)
    }

    @Test fun prettyText() {
        assertEquals("512 B", Pretty.bytes(512))
        assertEquals("1.5 KB", Pretty.bytes(1536))
        assertEquals("7.1 MB", Pretty.bytes(7_444_000))
        assertEquals("120 MB", Pretty.bytes(120L * 1024 * 1024))
        assertEquals("4.0 MB/s", Pretty.speed(4.0 * 1024 * 1024))
        assertEquals("", Pretty.speed(0.0))
        assertEquals("1 s left", Pretty.timeLeft(0))
        assertEquals("45 s left", Pretty.timeLeft(45))
        assertEquals("2 min left", Pretty.timeLeft(61))
        assertEquals("1 h 5 min left", Pretty.timeLeft(3600 + 4 * 60 + 1))
        assertEquals("", Pretty.timeLeft(-1))
        assertEquals("4.0 MB/s · 12 s left", Pretty.progressLine(4.0 * 1024 * 1024, 12))
        assertEquals("", Pretty.progressLine(0.0, -1))
    }

    @Test fun historyFilters() {
        assertTrue(HistoryFilter.All.matches("in", "application/pdf", false))
        assertTrue(HistoryFilter.Received.matches("in", "image/jpeg", false))
        assertFalse(HistoryFilter.Received.matches("out", "image/jpeg", false))
        assertTrue(HistoryFilter.Sent.matches("out", "text/plain", true))
        assertTrue(HistoryFilter.Images.matches("in", "image/png", false))
        assertTrue(HistoryFilter.Images.matches("in", "video/mp4", false))
        assertFalse(HistoryFilter.Images.matches("in", "application/pdf", false))
        assertTrue(HistoryFilter.Files.matches("in", "application/pdf", false))
        assertFalse(HistoryFilter.Files.matches("in", "image/png", false))
        assertFalse("text isn't a file", HistoryFilter.Files.matches("in", "text/plain", true))
        assertTrue(HistoryFilter.Text.matches("out", "text/plain", true))
    }

    @Test fun historySearch() {
        assertTrue(HistorySearch.matches("", "anything.pdf", null))
        assertTrue(HistorySearch.matches("invoice", "Invoice March.pdf", null))
        assertTrue("every word, any order", HistorySearch.matches("march invoice", "Invoice March.pdf", null))
        assertFalse(HistorySearch.matches("invoice april", "Invoice March.pdf", null))
        assertTrue("searches the text too", HistorySearch.matches("wifi", "Text from PC", "The WiFi password is on the fridge"))
        assertTrue("ignores accents", HistorySearch.matches("cafe", "Café menu.jpg", null))
        assertTrue("ignores extra spaces", HistorySearch.matches("  café   menu ", "Cafe menu.jpg", null))
    }

    @Test fun entryIds() {
        assertTrue(EntryIds.valid("3f2c1a9e-1b2c-4d5e-8f90-123456789abc"))
        assertTrue(EntryIds.valid("send-123456789"))
        assertFalse(EntryIds.valid(null))
        assertFalse(EntryIds.valid(""))
        assertFalse(EntryIds.valid("../history.json"))
        assertFalse(EntryIds.valid("a/b"))
        assertFalse(EntryIds.valid("x".repeat(65)))
    }
}
