package io.github.mikahatdichlieb.chesscam.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardFitTest {
    @Test
    fun recoversTheCornersOfATiltedBoard() {
        // A board seen at an angle: a8 (100, 100), h8 (500, 120), h1 (560, 520), a1 (40, 480)
        val h = arrayOf(doubleArrayOf(50.0, -7.5, 100.0), doubleArrayOf(2.5, 47.5, 100.0), doubleArrayOf(0.0, 0.0, 1.0))
        val rect = Roi(0.0, 0.0, 640.0, 640.0)
        val positions = FloatArray(64 * 3)
        for (i in 0 until 64) {
            val p = project(h, Point(i % 8 + 0.5, i / 8 + 0.5))
            positions[3 * i] = (p.x / 640).toFloat()
            positions[3 * i + 1] = (p.y / 640).toFloat()
            positions[3 * i + 2] = 0.005f
        }
        // A hand over two squares moves where the model puts them
        positions[0] = 0.9f
        positions[30] = 0.1f
        val fit = fitBoard(positions, rect)
        assertNotNull(fit)
        val expected = listOf(Point(100.0, 100.0), Point(500.0, 120.0), Point(440.0, 500.0), Point(40.0, 480.0))
        for (i in 0 until 4) {
            assertEquals(expected[i].x, fit!!.corners[i].x, 0.5)
            assertEquals(expected[i].y, fit.corners[i].y, 0.5)
        }
        assertEquals(62, fit!!.inliers)
        assertTrue(goodFit(fit))
    }
}
