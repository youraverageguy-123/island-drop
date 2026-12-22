package app.islanddrop.core

import kotlin.math.sqrt

/**
 * Where the red dot is, from how the phone turned since the finger went down: it starts in the middle. Turning left and
 * right is measured around "up" in the room, tilting around the phone's own width, so it works however the phone is held.
 * Rotations are 3 x 3 matrices, row by row, from the phone to the room (as Android gives them).
 */
class Pointer(private val start: FloatArray) {
    var x = 0.5f
        private set
    var y = 0.5f
        private set

    fun turn(now: FloatArray) {
        // How the phone turned, seen from how it was held: start transposed x now.
        val r = FloatArray(9) { i -> (0..2).sumOf { k -> (start[k * 3 + i / 3] * now[k * 3 + i % 3]).toDouble() }.toFloat() }
        val s = sqrt((1f + r[0] + r[4] + r[8]).coerceAtLeast(0.0001f))          // twice the cosine of half the angle
        val v = floatArrayOf((r[7] - r[5]) / s, (r[2] - r[6]) / s, (r[3] - r[1]) / s)   // about the angle, in radians
        val up = start[6] * v[0] + start[7] * v[1] + start[8] * v[2]
        x = (0.5f - up / ACROSS).coerceIn(0f, 1f)
        y = (0.5f - v[0] / DOWN).coerceIn(0f, 1f)
    }

    companion object {
        private const val ACROSS = 0.70f     // 40 degrees from the left edge to the right one
        private const val DOWN = 0.44f       // 25 from the top to the bottom
    }
}
