package app.islanddrop.core

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerTest {
    private fun rad(d: Double) = Math.toRadians(d)
    private fun x(a: Double) = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, cos(a), -sin(a)), doubleArrayOf(0.0, sin(a), cos(a)))
    private fun z(a: Double) = arrayOf(doubleArrayOf(cos(a), -sin(a), 0.0), doubleArrayOf(sin(a), cos(a), 0.0), doubleArrayOf(0.0, 0.0, 1.0))
    private operator fun Array<DoubleArray>.times(o: Array<DoubleArray>) = Array(3) { i -> DoubleArray(3) { j -> (0..2).sumOf { this[i][it] * o[it][j] } } }
    private fun f(m: Array<DoubleArray>) = FloatArray(9) { m[it / 3][it % 3].toFloat() }

    @Test fun `flat, tilted or upright, the dot goes where the phone goes`() {
        for (held in listOf(0.0, 35.0, 70.0, 90.0)) for (heading in listOf(0.0, 130.0, -80.0)) {
            val pose = z(rad(heading)) * x(rad(held))
            val p = Pointer(f(pose))
            p.turn(f(pose))
            assertEquals(0.5f, p.x, 0.001f); assertEquals(0.5f, p.y, 0.001f)
            p.turn(f(z(rad(-10.0)) * pose))                      // the body turns right
            assertEquals("$held $heading", 0.75f, p.x, 0.02f); assertEquals("$held $heading", 0.5f, p.y, 0.03f)
            p.turn(f(pose * x(rad(6.0))))                         // the top edge goes up
            assertEquals(0.5f, p.x, 0.03f); assertEquals(0.262f, p.y, 0.02f)
        }
    }

    @Test fun `it stays on the slide`() {
        val p = Pointer(f(x(0.4)))
        for (a in listOf(80.0, 170.0, 179.99, 180.0, -179.0, -90.0)) for (m in listOf(z(rad(a)) * x(0.4), x(rad(a)))) {
            p.turn(f(m))
            assertTrue(p.x in 0f..1f && p.y in 0f..1f)
        }
    }
}
