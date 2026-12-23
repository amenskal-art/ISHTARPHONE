package com.iqscanner.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * Where things of the scan are on the screen: a view's place through the live picture's crop, the
 * picture moved on to the moment of drawing, and marks that hold still.
 */
class HudGeometryTest {
    private fun pose(r: DoubleArray) = Rot.pose(r)

    /** Turned `yaw` right and `pitch` up from the start (camera-to-world). */
    private fun turned(yaw: Double, pitch: Double): DoubleArray {
        val y = Math.toRadians(-yaw)
        val p = Math.toRadians(pitch)
        val ry = doubleArrayOf(cos(y), 0.0, sin(y), 0.0, 1.0, 0.0, -sin(y), 0.0, cos(y))
        val rx = doubleArrayOf(1.0, 0.0, 0.0, 0.0, cos(p), -sin(p), 0.0, sin(p), cos(p))
        return Rot.mul(Rot.mul(ry, rx), Rot.START)
    }

    @Test
    fun a_views_place_reaches_the_screen_where_the_live_view_shows_it() {
        // a view taken 8 degrees left and 5 down of where the scanner points now: the tracker's
        // homography for that (its small pixels), through the frame and the live view's crop,
        // must put a point of the view exactly where the screen shows that direction
        val rk = turned(-8.0, -5.0)
        val rn = turned(0.0, 0.0)
        val w = 320
        val h = 180
        val fw = 1920
        val fh = 1080
        val vw = 2400
        val vh = 1080                                   // a wide phone: the picture is cropped top and bottom
        val ft = (w / 2.0) / kotlin.math.tan(Math.toRadians(32.0))
        val track = Homog.ofRotation(Rot.mul(Rot.t(rn), rk), ft, w, h)!!
        val inView = HudCamera().also { it.setup(pose(rk), 64.0, fw, fh, fw, fh) }
        val onScreen = HudCamera().also { it.setup(pose(rn), 64.0, fw, fh, vw, vh) }
        val m = ViewWarp.screen(track, null, fw, fh, w, h, onScreen.scale, onScreen.ox, onScreen.oy)!!
        val a = FloatArray(2)
        val b = FloatArray(2)
        val q = DoubleArray(2)
        for (d in listOf(V3(0.1, -0.05, -1.0), V3(-0.3, 0.1, -1.0), V3(0.05, -0.25, -1.0))) {
            assertTrue(inView.project(d.x, d.y, d.z, a, 0))
            assertTrue(onScreen.project(d.x, d.y, d.z, b, 0))
            assertTrue(Homog.map(m, a[0].toDouble(), a[1].toDouble(), q))
            assertEquals(b[0].toDouble(), q[0], 0.01)
            assertEquals(b[1].toDouble(), q[1], 0.01)
        }
    }

    @Test
    fun a_turning_scanners_picture_is_moved_on_to_the_moment_of_drawing() {
        val r = turned(20.0, 10.0)
        val omega = doubleArrayOf(0.2, 1.4, -0.1)                   // rad/s, world
        val lead = 0.05
        val r2 = Rot.mul(Rot.exp(doubleArrayOf(omega[0] * lead, omega[1] * lead, omega[2] * lead)), r)
        val ahead = ViewWarp.ahead(r, omega, lead, 64.0, 320, 180)!!
        val ft = 160.0 / kotlin.math.tan(Math.toRadians(32.0))
        fun px(rot: DoubleArray, d: V3): DoubleArray {
            val bx = rot[0] * d.x + rot[3] * d.y + rot[6] * d.z
            val by = rot[1] * d.x + rot[4] * d.y + rot[7] * d.z
            val bz = rot[2] * d.x + rot[5] * d.y + rot[8] * d.z
            return doubleArrayOf(ft * bx / bz + 159.5, ft * by / bz + 89.5)
        }
        val d = V3(r[2] + 0.05, r[5] - 0.03, r[8]).unit()             // near the middle of the picture
        val p = px(r, d)
        val p2 = px(r2, d)
        val q = DoubleArray(2)
        assertTrue(Homog.map(ahead, p[0], p[1], q))
        assertEquals(p2[0], q[0], 1e-6)
        assertEquals(p2[1], q[1], 1e-6)
        assertNull(ViewWarp.ahead(r, omega, 0.0, 64.0, 320, 180))
    }

    @Test
    fun a_drawn_view_holds_still_and_follows_real_moves() {
        val st = Steady(1.0)
        val m0 = doubleArrayOf(1.2, 0.0, 30.0, 0.0, 1.2, 10.0, 0.0, 0.0, 1.0)
        fun shifted(dx: Double) = doubleArrayOf(1.2, 0.0, 30.0 + dx, 0.0, 1.2, 10.0, 0.0, 0.0, 1.0)
        val q = DoubleArray(2)
        st.apply(1, m0, 1920, 1080, 0.0)
        Homog.map(st.apply(1, shifted(0.4), 1920, 1080, 0.03), 100.0, 100.0, q)
        assertEquals(150.0, q[0], 1e-6)                             // a wobble: held still
        Homog.map(st.apply(1, shifted(10.0), 1920, 1080, 0.06), 100.0, 100.0, q)
        assertEquals(159.0, q[0], 1e-6)                             // a move: followed (less the dead band)
        Homog.map(st.apply(1, shifted(40.0), 1920, 1080, 1.0), 100.0, 100.0, q)
        assertEquals(190.0, q[0], 1e-6)                             // seen again later: where it is now
    }

    @Test
    fun a_views_grid_fades_out_at_its_border() {
        val w = 160
        val h = 90
        val p = ViewWarp.footprint(w, h)
        fun a(x: Int, y: Int) = p[y * w + x] ushr 24
        for (x in 0 until w) assertEquals(0, a(x, 0) + a(x, h - 1))
        for (y in 0 until h) assertEquals(0, a(0, y) + a(w - 1, y))
        assertEquals(255, a(w / 2, h / 2))
        assertEquals(255, a((ViewWarp.EDGE * w).toInt() + 1, h / 2))
        for (x in 1..(ViewWarp.EDGE * w).toInt()) assertTrue(a(x, h / 2) >= a(x - 1, h / 2))
    }
}
