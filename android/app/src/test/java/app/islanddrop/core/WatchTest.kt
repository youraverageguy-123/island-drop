package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchTest {
    @Test fun `only a video and a second`() {
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=762s", Watch.address("dQw4w9WgXcQ", 762.9))
        assertEquals("https://www.youtube.com/watch?v=-_abcDEF012", Watch.address("-_abcDEF012", 0.0))
        for (odd in listOf(null, -5.0, 1e9, Double.NaN, "12", Double.POSITIVE_INFINITY)) assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", Watch.address("dQw4w9WgXcQ", odd))
        for (bad in listOf(null, "", "dQw4w9WgXc", "dQw4w9WgXcQ1", "dQw4w9WgXc&", "../../../ab", "dQw4w9WgXc\n", "dQw4w9WgXcQ\n", 5.0, "https://evil")) assertNull(Watch.address(bad, 1.0))
    }
}
