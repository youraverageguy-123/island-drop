package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrivalsTest {
    @Test fun fiveFilesAreOneProgress() {
        val a = Arrivals()
        var last = 0f
        for (i in 0 until 5) {
            a.start("f$i", 100, 4 - i, (4 - i) * 100L)
            assertEquals(5, a.count)
            assertEquals(i + 1, a.place)
            assertEquals(500L, a.bytes)
            for (done in listOf(30L, 100L)) {
                a.progress("f$i", done)
                assertTrue("it only grows", a.fraction >= last)
                last = a.fraction
            }
            assertFalse(a.over)
            a.end("f$i", true)
            assertEquals("over with the last one", i == 4, a.over)
        }
        assertEquals(1f, a.fraction, 0.001f)
        assertTrue(a.ok)
    }

    @Test fun oneThatFailedIsNotForgotten() {
        val a = Arrivals()
        a.start("a", 10, 1, 10)
        a.end("a", false)
        a.start("b", 10, 0, 0)
        a.end("b", true)
        assertTrue(a.over)
        assertFalse(a.ok)
        a.start("a", 10, 0, 0)                      // the PC tried again
        assertFalse(a.over)
        a.end("a", true)
        assertTrue(a.over && a.ok)
        assertEquals(2, a.count)
    }

    @Test fun droppedFilesAndOddNumbers() {
        val a = Arrivals()
        a.start("a", 10, 1, 90)
        a.drop("a")
        assertEquals(1, a.count)
        assertFalse("one more was announced", a.over)
        a.start("b", 0, -3, -5)
        assertEquals("an empty file is there at once", 1f, a.fraction, 0f)
        a.progress("nobody", 5)
        a.end("nobody", false)
        a.end("b", true)
        assertTrue(a.over && a.ok)
    }

    @Test fun pagesOfAScanAreFoundAmongNewPictures() {
        val cam = "com.sec.android.app.camera"
        assertTrue(ScanPick.takes("DCIM/Camera/", cam, cam, false, false))
        assertTrue("a scanner that saves elsewhere", ScanPick.takes("Pictures/Scanned documents/", "some.scanner", cam, false, false))
        assertTrue("the owner isn't always told", ScanPick.takes("DCIM/Documents/", null, null, false, false))
        assertFalse(ScanPick.takes("DCIM/Screenshots/", null, cam, true, false))
        assertFalse(ScanPick.takes("Download/", "app.islanddrop", cam, false, true))
        assertFalse("a picture from a chat meanwhile", ScanPick.takes("Pictures/WhatsApp Images/", "com.whatsapp", cam, false, false))
    }

    @Test fun whatThePcSaysAboutTheFilesBehind() {
        val m = mapOf("id" to "aaaaaaaaaaa", "type" to "file", "name" to "a.mp4", "size" to 5.0, "mime" to "video/mp4", "t" to 1.0)
        assertEquals(0, LanMessage.of(m)!!.after)
        LanMessage.of(m + mapOf("after" to 4.0, "rest" to 2.8e8))!!.let { assertEquals(4, it.after); assertEquals(280_000_000L, it.rest) }
        for (bad in listOf<Any>(-1.0, 1e12, "4", Double.NaN)) LanMessage.of(m + mapOf("after" to bad, "rest" to bad))!!.let {
            assertEquals("$bad", 0, it.after)
        }
    }
}
