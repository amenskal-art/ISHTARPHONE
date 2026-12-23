package com.iqscanner.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

/** 1.2.0: the magnification is made in the app (most scanners take the setting and do nothing). */
class MagnifyTest {
    @Test
    fun the_middle_of_the_frame_fills_the_picture() {
        assertArrayEquals(intArrayOf(0, 0, 1920, 1080), Pixels.cropFor(1920, 1080, 100))
        assertArrayEquals(intArrayOf(480, 270, 960, 540), Pixels.cropFor(1920, 1080, 200))
        assertArrayEquals(intArrayOf(720, 404, 480, 270), Pixels.cropFor(1920, 1080, 400))
        assertArrayEquals(intArrayOf(0, 0, 1920, 1080), Pixels.cropFor(1920, 1080, 20))          // never less than all
        assertArrayEquals(Pixels.cropFor(1920, 1080, 400), Pixels.cropFor(1920, 1080, 9000))
        for (p in 100..400 step 5) {
            val c = Pixels.cropFor(2560, 1440, p)
            assertTrue(c.all { it % 2 == 0 })
            assertTrue(c[0] >= 0 && c[1] >= 0 && c[0] + c[2] <= 2560 && c[1] + c[3] <= 1440)
            assertEquals(16.0 / 9, c[2].toDouble() / c[3], 0.02)
            assertEquals(2560 * 100.0 / p, c[2].toDouble(), 2.0)
        }
    }

    @Test
    fun the_field_of_view_narrows_with_it() {
        assertEquals(64.0, Pixels.zoomedFov(64.0, 100), 1e-9)
        assertEquals(34.71, Pixels.zoomedFov(64.0, 200), 0.02)
        assertEquals(17.76, Pixels.zoomedFov(64.0, 400), 0.02)
    }

    @Test
    fun the_magnified_picture_shows_the_same_things_larger() {
        // a frame whose colour says where it is
        val w = 640
        val h = 360
        val b = ByteBuffer.allocate(w * h * 4)
        for (y in 0 until h) for (x in 0 until w) {
            b.put((x * 255 / (w - 1)).toByte())
            b.put((y * 255 / (h - 1)).toByte())
            b.put(77)
            b.put(-1)
        }
        val crop = Pixels.cropFor(w, h, 250)
        val dw = 320
        val dh = 180
        val out = IntArray(dw * dh)
        Pixels.magnifyRgbx(b, w, crop, out, dw, dh, IntArray(w), IntArray(w))
        var worst = 0.0
        for (y in 0 until dh) for (x in 0 until dw) {
            val p = out[y * dw + x]
            assertEquals(0xFF, p ushr 24)
            assertEquals(77, p and 0xFF)
            val u = crop[0] + (x + 0.5) * crop[2] / dw - 0.5
            val v = crop[1] + (y + 0.5) * crop[3] / dh - 0.5
            worst = maxOf(worst, abs(((p shr 16) and 0xFF) - u * 255 / (w - 1)), abs(((p shr 8) and 0xFF) - v * 255 / (h - 1)))
        }
        assertTrue("off by $worst", worst < 1.6)
        // the whole frame made smaller goes the same way
        Pixels.magnifyRgbx(b, w, intArrayOf(0, 0, w, h), out, dw, dh, IntArray(w), IntArray(w))
        assertTrue((out[0] shr 16) and 0xFF < 3 && (out[dw - 1] shr 16) and 0xFF > 252)
    }
}
