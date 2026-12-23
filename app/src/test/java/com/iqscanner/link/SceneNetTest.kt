package com.iqscanner.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 1.2.0: finding a segment again by what it shows (Features, ViewMatcher), and the live grid that
 * lies on the walls, doors and things in the picture (SceneNet).
 */
class SceneNetTest {
    companion object {
        const val W = 640
        const val H = 360
    }

    /** A room drawn flat: wall, floor, a door and a window, each its own brightness, with a little noise. */
    private fun room(seed: Long = 1): ByteArray {
        val rng = Random(seed)
        val out = ByteArray(W * H)
        for (y in 0 until H) for (x in 0 until W) {
            var g = if (y > 270) 90 else 175                       // the floor meets the wall at 270
            if (x < 150 && y <= 270) g = 145                       // a side wall, its edge upright at 150
            if (x in 300..400 && y in 90..270) g = 70              // the door
            if (x in 470..590 && y in 70..170) g = 235             // the window
            out[y * W + x] = (g + rng.nextGaussian() * 1.5).toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun textured(m: DoubleArray, gain: Float = 1f, seed: Long = 0): ByteArray {
        // a wall of blobs, seen through the picture's motion m (pixels -> pixels of the first picture)
        val out = ByteArray(W * H)
        val q = DoubleArray(2)
        val rng = Random(seed)
        for (y in 0 until H) for (x in 0 until W) {
            Homog.map(m, x.toDouble(), y.toDouble(), q)
            val g = tex.look((q[0] - W / 2.0) / 210.0, (H / 2.0 - q[1]) / 210.0) * gain + rng.nextGaussian() * 1.5
            out[y * W + x] = g.toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    private val tex by lazy { ViewTracksTest.Wall(seed = 31) }

    /** Turned by deg, scaled and shifted about the middle. */
    private fun motion(deg: Double, scale: Double, dx: Double, dy: Double): DoubleArray {
        val a = Math.toRadians(deg)
        val c = cos(a) * scale
        val s = sin(a) * scale
        val cx = W / 2.0
        val cy = H / 2.0
        return doubleArrayOf(c, -s, cx - c * cx + s * cy + dx, s, c, cy - s * cx - c * cy + dy, 0.0, 0.0, 1.0)
    }

    @Test
    fun a_view_is_found_wherever_it_is_in_the_picture() {
        val m = ViewMatcher(W, H)
        m.look(textured(Homog.identity()))
        assertTrue("${m.livePoints} points", m.livePoints > 250)
        assertNotNull(m.add(7))
        for ((k, how) in listOf(motion(0.0, 1.0, 0.0, 0.0) to 0.95, motion(12.0, 1.0, 60.0, -30.0) to 0.75,
            motion(-6.0, 1.35, 20.0, 10.0) to 0.5, motion(3.0, 1.0, 300.0, 40.0) to 0.4).withIndex()) {
            // the new picture's pixel p shows the first one's h(p): the view lies at the inverse
            m.look(textured(how.first, if (k == 1) 0.8f else 1f, k + 1L))
            val hit = m.find(7)
            assertNotNull("not found: $k", hit)
            val truth = Homog.inv(how.first)!!
            val off = Homog.dist(hit!!.h, truth, W, H)
            println("view %d: %d of %d points, off by %.2f px, inside %.2f, parallax %.3f".format(k, hit.n, hit.sight, off, hit.foot, hit.parallax))
            assertTrue("off by $off", off < 2.0)
            assertTrue("${hit.foot}", hit.foot > how.second - 0.12)
            assertTrue(hit.parallax < 0.01)
            assertEquals(7, m.lookalikes(1).single())
        }
        // another place: not found there
        val other = ByteArray(W * H) { i -> (120 + 60 * sin(i % W * 0.13) * cos(i / W * 0.21)).toInt().toByte() }
        m.look(other)
        assertNull(m.find(7))
        assertNull(m.find(99))
    }

    @Test
    fun things_at_two_depths_give_a_parallax() {
        // something in the middle moved 45 px more than the wall behind it: it is nearer
        val a = textured(Homog.identity())
        val m = ViewMatcher(W, H)
        m.look(a)
        m.add(1)
        val far = textured(motion(0.0, 1.0, 20.0, 0.0), seed = 2)
        val near = textured(motion(0.0, 1.0, 65.0, 0.0), seed = 3)
        m.look(ByteArray(W * H) { if (abs(it % W - W / 2) < 120 && abs(it / W - H / 2) < 130) near[it] else far[it] })
        val hit = m.find(1)!!
        println("two depths: parallax %.3f (45 px are %.3f)".format(hit.parallax, 45.0 / W))
        assertEquals(45.0 / W, hit.parallax, 0.012)
    }

    @Test
    fun how_much_of_the_picture_an_outline_covers() {
        val all = W.toDouble() * H
        fun of(m: DoubleArray) = Homog.overlap(Homog.quad(m, W, H)!!, W, H) / all
        assertEquals(1.0, of(Homog.identity()), 1e-9)
        assertEquals(0.5, of(motion(0.0, 1.0, W / 2.0, 0.0)), 1e-9)
        assertEquals(0.25, of(motion(0.0, 1.0, -W / 2.0, H / 2.0)), 1e-9)
        assertEquals(1.0, of(motion(0.0, 2.0, 0.0, 0.0)), 1e-9)
        assertEquals(0.25, of(motion(0.0, 0.5, 0.0, 0.0)), 1e-9)
        assertEquals(0.0, of(motion(0.0, 1.0, 2.0 * W, 0.0)), 1e-9)
        assertEquals(0.5625, of(motion(90.0, 1.0, 0.0, 0.0)), 1e-9)          // on its side: 360 of 640 across
    }

    // ------------------------------------------------------------ the net
    /** The share of a segment that lies within `r` pixels of the net's edges along lines. */
    private fun followed(net: SceneNet, x0: Double, y0: Double, x1: Double, y1: Double, r: Double): Double {
        var on = 0
        val n = 60
        for (i in 0 until n) {
            val x = x0 + (x1 - x0) * (i + 0.5) / n
            val y = y0 + (y1 - y0) * (i + 0.5) / n
            var best = 1e9
            for (e in net.strong.indices) if (net.strong[e]) {
                val a = net.edges[2 * e]
                val b = net.edges[2 * e + 1]
                val ax = net.u[a] * W - 0.5
                val ay = net.v[a] * H - 0.5
                val dx = net.u[b] * W - 0.5 - ax
                val dy = net.v[b] * H - 0.5 - ay
                val t = (((x - ax) * dx + (y - ay) * dy) / max(1e-9, dx * dx + dy * dy)).coerceIn(0.0, 1.0)
                best = min(best, hypot(ax + t * dx - x, ay + t * dy - y))
            }
            if (best <= r) on++
        }
        return on / n.toDouble()
    }

    @Test
    fun the_grid_follows_the_edges_of_walls_floor_door_and_window() {
        val g = room()
        val f = FeatureFinder(W, H).find(g)
        val net = SceneNet.of(3, g, W, H, f)
        println("the room's net: %d points, %d edges (%d along edges in the picture), %d triangles".format(net.n, net.strong.size,
            net.strong.count { it }, net.tris.size / 3))
        for ((what, s) in listOf("the side wall's edge" to doubleArrayOf(150.0, 10.0, 150.0, 260.0),
            "wall and floor" to doubleArrayOf(160.0, 270.5, 295.0, 270.5), "the door's left" to doubleArrayOf(300.0, 100.0, 300.0, 260.0),
            "the door's top" to doubleArrayOf(306.0, 90.0, 394.0, 90.0), "the window's top" to doubleArrayOf(476.0, 70.0, 584.0, 70.0),
            "the window's side" to doubleArrayOf(590.0, 76.0, 590.0, 164.0))) {
            val on = followed(net, s[0], s[1], s[2], s[3], 3.0)
            assertTrue("$what: ${(on * 100).toInt()} % followed", on > 0.85)
        }
        // no edges where there are none
        assertTrue(followed(net, 180.0, 40.0, 280.0, 60.0, 3.0) < 0.1)
        assertTrue(net.n in 120..SceneNet.MAX_POINTS + 120)
        for (i in 0 until net.n) assertTrue(net.u[i] in 0f..1f && net.v[i] in 0f..1f)
        // it covers the picture: every place lies in a triangle
        for (y in 15 until H step 30) for (x in 15 until W step 30) assertTrue("a hole at $x, $y", covered(net, x.toDouble(), y.toDouble()))
    }

    private fun covered(net: SceneNet, x: Double, y: Double): Boolean {
        for (t in net.tris.indices step 3) {
            fun px(k: Int) = net.u[net.tris[t + k]] * W - 0.5
            fun py(k: Int) = net.v[net.tris[t + k]] * H - 0.5
            fun side(a: Int, b: Int) = (px(b) - px(a)) * (y - py(a)) - (py(b) - py(a)) * (x - px(a))
            val s0 = side(0, 1)
            val s1 = side(1, 2)
            val s2 = side(2, 0)
            if ((s0 >= 0 && s1 >= 0 && s2 >= 0) || (s0 <= 0 && s1 <= 0 && s2 <= 0)) return true
        }
        return false
    }

    @Test
    fun a_plain_wall_gets_an_even_grid() {
        val g = ByteArray(W * H) { (180 + (it * 7919 % 3)).toByte() }
        val net = SceneNet.of(1, g, W, H, FeatureFinder(W, H).find(g))
        assertTrue("${net.n}", net.n in 100..260)
        assertEquals(0, net.strong.count { it })
        for (y in 15 until H step 45) for (x in 15 until W step 45) assertTrue(covered(net, x.toDouble(), y.toDouble()))
    }

    @Test
    fun edges_are_found_where_they_are() {
        val lines = LineFinder(W, H).find(room(5), 26f)
        // the side wall's edge: at x = 149.5, from the top to the floor
        val v = lines.filter { abs(it[0] - 149.5f) < 3 && abs(it[2] - 149.5f) < 3 }
        assertTrue("not found among ${lines.size}", v.isNotEmpty())
        val l = v.maxByOrNull { abs(it[3] - it[1]) }!!
        assertTrue("${l.toList()}", abs(l[0] - 149.5f) < 0.8 && abs(l[2] - 149.5f) < 0.8 && abs(l[3] - l[1]) > 240)
        assertTrue("noise taken for edges: ${lines.size}", lines.size < 24)
    }

    @Test
    fun triangles_have_no_point_inside_their_circle() {
        val rng = Random(8)
        val n = 150
        val x = FloatArray(n) { rng.nextInt(600).toFloat() }
        val y = FloatArray(n) { rng.nextInt(340).toFloat() }
        val t = Delaunay.of(x, y, n)
        assertTrue(t.size / 3 in n..2 * n)
        for (i in t.indices step 3) {
            val ax = x[t[i]].toDouble()
            val ay = y[t[i]].toDouble()
            val bx = x[t[i + 1]] - ax
            val by = y[t[i + 1]] - ay
            val cx = x[t[i + 2]] - ax
            val cy = y[t[i + 2]] - ay
            val d = 2 * (bx * cy - by * cx)
            if (abs(d) < 1e-3) continue
            val ux = (cy * (bx * bx + by * by) - by * (cx * cx + cy * cy)) / d
            val uy = (bx * (cx * cx + cy * cy) - cx * (bx * bx + by * by)) / d
            val r = hypot(ux, uy)
            if (r > 3000) continue                                    // (a sliver on the hull)
            for (k in 0 until n) if (k != t[i] && k != t[i + 1] && k != t[i + 2]) {
                assertTrue(hypot(x[k] - ax - ux, y[k] - ay - uy) > r - 0.12 - 0.002 * r)
            }
        }
        assertEquals(0, Delaunay.of(x, y, 2).size)
        // points on one line, or all in one place: no crash
        Delaunay.of(FloatArray(20) { it * 5f }, FloatArray(20) { 7f }, 20)
        Delaunay.of(FloatArray(20) { 5f }, FloatArray(20) { 7f }, 20)
    }

    @Test
    fun the_grid_bends_to_things_in_front_of_the_wall() {
        val g = room()
        val net = SceneNet.of(3, g, W, H, FeatureFinder(W, H).find(g))
        // the pairs around the door say: 20 px further to the right than the wall there
        val n = 60
        val ax = FloatArray(n) { if (it < 30) 310f + it * 2.6f else 20f + (it - 30) * 4f }
        val ay = FloatArray(n) { 100f + (it % 30) * 5f }
        val rx = FloatArray(n) { if (it < 30) 20f else 0f }
        repeat(12) { net.bendTo(ax, ay, rx, FloatArray(n), n, W, H) }
        fun at(x: Float, y: Float): Float {
            var best = 0
            for (i in 0 until net.n) if (hypot(net.u[i] * W - x, net.v[i] * H - y) < hypot(net.u[best] * W - x, net.v[best] * H - y)) best = i
            return net.bend[2 * best]
        }
        assertTrue("on the door: ${at(350f, 170f)}", at(350f, 170f) > 13f)
        assertTrue("on the wall: ${at(60f, 170f)}", abs(at(60f, 170f)) < 3f)
        assertTrue("far from all: ${at(620f, 340f)}", abs(at(620f, 340f)) < 1f)
    }
}
