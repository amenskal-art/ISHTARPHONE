package com.iqscanner.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** 1.2.0: the PC's measuring tools on a scan opened on the phone, on scans whose true sizes are known. */
class MeasureTest {
    /** A scan made up point by point, each off by the scanner's noise. */
    private class Cloud(seed: Long, private val noise: Double = 0.0) {
        val rng = Random(seed)
        val p = ArrayList<Float>()
        fun add(x: Double, y: Double, z: Double) {
            p.add((x + rng.nextGaussian() * noise).toFloat())
            p.add((y + rng.nextGaussian() * noise).toFloat())
            p.add((z + rng.nextGaussian() * noise).toFloat())
        }
        /** A rectangle: a corner and its two sides. */
        fun sheet(o: V3, a: V3, b: V3, n: Int, keep: (Double, Double) -> Boolean = { _, _ -> true }) {
            repeat(n) {
                val s = rng.nextDouble()
                val t = rng.nextDouble()
                if (keep(s, t)) (o + a * s + b * t).let { add(it.x, it.y, it.z) }
            }
        }
        fun xyz() = p.toFloatArray()
    }

    private fun v(x: Double, y: Double, z: Double) = V3(x, y, z)
    private val none = Measurer(FloatArray(0), 0)

    @Test
    fun distance_path_angle_and_radius() {
        val d = none.make(Tool.DISTANCE, listOf(v(0.0, 0.0, 0.0), v(3.0, 1.0, 4.0)))!!
        assertEquals(sqrt(26.0), d.value, 1e-9)
        assertEquals(5.0, d.fact("Horizontal"), 1e-9)
        assertEquals(1.0, d.fact("Vertical"), 1e-9)
        assertEquals(20.0, d.fact("Slope"), 1e-9)
        assertTrue(none.make(Tool.DISTANCE, listOf(v(0.0, 0.0, 0.0), v(0.0, 2.0, 0.0)))!!.fact("Slope").isNaN())    // upright

        val way = listOf(v(0.0, 0.0, 0.0), v(3.0, 0.0, 0.0), v(3.0, 0.0, 4.0))
        assertEquals(7.0, none.make(Tool.PATH, way)!!.value, 1e-9)
        val loop = none.make(Tool.PATH, way, closed = true)!!
        assertEquals(12.0, loop.value, 1e-9)
        assertEquals(5.0, loop.fact("Segment 3"), 1e-9)
        assertNull(none.make(Tool.PATH, way.take(1)))

        val a = none.make(Tool.ANGLE, listOf(v(2.0, 0.0, 0.0), v(0.0, 0.0, 0.0), v(1.0, 1.0, 0.0)))!!
        assertEquals(45.0, a.value, 1e-9)
        assertEquals(135.0, a.fact("Supplement"), 1e-9)
        assertNull(none.make(Tool.ANGLE, listOf(v(1.0, 0.0, 0.0), v(1.0, 0.0, 0.0), v(1.0, 1.0, 0.0))))

        // a pipe's rim, tilted in space
        val c = v(1.0, 2.0, -3.0)
        val e1 = v(1.0, 1.0, 0.0).unit()
        val e2 = v(1.0, -1.0, 2.0).unit()
        fun rim(t: Double) = c + e1 * (0.37 * cos(t)) + e2 * (0.37 * sin(t))
        val r = none.make(Tool.RADIUS, listOf(rim(0.3), rim(1.7), rim(4.0)))!!
        assertEquals(0.37, r.value, 1e-9)
        assertEquals(0.74, r.fact("Diameter"), 1e-9)
        assertEquals(PI * 0.37 * 0.37, r.fact("Disc area"), 1e-9)
        assertEquals(0.0, (r.at - c).length(), 1e-9)
        assertNull(none.make(Tool.RADIUS, listOf(v(0.0, 0.0, 0.0), v(1.0, 0.0, 0.0), v(2.0, 0.0, 0.0))))
    }

    @Test
    fun a_ceilings_height_over_a_noisy_floor() {
        val c = Cloud(1, noise = 0.012)
        c.sheet(v(-2.0, 0.0, -2.0), v(4.0, 0.0, 0.0), v(0.0, 0.0, 4.0), 60_000)
        c.sheet(v(-2.0, 2.71, -2.0), v(4.0, 0.0, 0.0), v(0.0, 0.0, 4.0), 60_000)
        val xyz = c.xyz()
        // the taps are single scan points, each off by the noise; the floor counts as a whole
        fun tap(k: Int) = v(xyz[3 * k].toDouble(), xyz[3 * k + 1].toDouble(), xyz[3 * k + 2].toDouble())
        fun nearest(x: Double, z: Double, up: Boolean): V3 {
            var best = -1
            var bd = 1e9
            for (i in 0 until xyz.size / 3) if ((xyz[3 * i + 1] > 1.0) == up) {
                val d = (xyz[3 * i] - x) * (xyz[3 * i] - x) + (xyz[3 * i + 2] - z) * (xyz[3 * i + 2] - z)
                if (d < bd) {
                    bd = d
                    best = i
                }
            }
            return tap(best)
        }
        val on = listOf(nearest(-1.5, -1.5, false), nearest(1.5, -1.2, false), nearest(0.2, 1.6, false))
        val roof = nearest(0.4, 0.1, true)
        val m = Measurer(xyz).make(Tool.PLANE, on + roof)!!
        println("height of the ceiling: %.4f (the point itself: %.4f)".format(m.value, roof.y))
        assertEquals(roof.y, m.value, 0.006)
        assertTrue(m.fact("Surface tilted") < 0.4)
    }

    @Test
    fun area_of_a_wall_with_another_room_behind_it() {
        val c = Cloud(2, noise = 0.01)
        c.sheet(v(-2.0, 0.0, 0.0), v(4.0, 0.0, 0.0), v(0.0, 2.5, 0.0), 80_000)
        c.sheet(v(-2.0, 0.0, -0.9), v(4.0, 0.0, 0.0), v(0.0, 2.5, 0.0), 80_000)      // 90 cm behind
        val m = Measurer(c.xyz()).make(Tool.AREA, listOf(v(-1.5, 0.25, 0.0), v(1.5, 0.25, 0.0), v(1.5, 2.25, 0.0), v(-1.5, 2.25, 0.0)))!!
        println("wall: %.3f m2 along it, %.3f flat".format(m.value, m.fact("Projected area")))
        assertEquals(6.0, m.fact("Projected area"), 1e-6)
        assertEquals(6.0, m.value, 0.06)
        assertEquals(10.0, m.fact("Perimeter"), 1e-9)
        assertTrue(m.fact("Coverage") > 97)
        assertTrue(m.fact("Seen from above").isNaN())                      // upright: nothing to see from above
        assertEquals("", m.note)
    }

    @Test
    fun area_of_sloping_and_of_wavy_land() {
        // a slope of 20 degrees, 10 m x 6 m along it
        val a = Math.toRadians(20.0)
        val c = Cloud(3, noise = 0.02)
        c.sheet(v(0.0, 0.0, 0.0), v(10.0 * cos(a), 10.0 * sin(a), 0.0), v(0.0, 0.0, 6.0), 90_000)
        val k = v(10.0 * cos(a), 10.0 * sin(a), 0.0)
        val s = Measurer(c.xyz()).make(Tool.AREA, listOf(v(0.0, 0.0, 0.0), k, k + v(0.0, 0.0, 6.0), v(0.0, 0.0, 6.0)))!!
        assertEquals(60.0, s.value, 0.6)
        assertEquals(60.0 * cos(a), s.fact("Seen from above"), 0.4)
        // waves 0.4 m high, 4 m long: the surface is larger than the map says
        val w = Cloud(4, noise = 0.01)
        repeat(160_000) {
            val x = w.rng.nextDouble() * 12
            val z = w.rng.nextDouble() * 8
            w.add(x, 0.4 * sin(2 * PI * x / 4), z)
        }
        var len = 0.0
        for (i in 0 until 12_000) {
            val g = 0.4 * 2 * PI / 4 * cos(2 * PI * (i + 0.5) / 1000 / 4)
            len += sqrt(1 + g * g) / 1000
        }
        val m = Measurer(w.xyz()).make(Tool.AREA, listOf(v(0.0, 0.0, 0.0), v(12.0, 0.0, 0.0), v(12.0, 0.0, 8.0), v(0.0, 0.0, 8.0)))!!
        println("waves: %.2f m2, truly %.2f; flat %.2f".format(m.value, 8 * len, m.fact("Projected area")))
        assertEquals(8 * len, m.value, 0.03 * 8 * len)
        assertEquals(96.0, m.fact("Projected area"), 1e-6)
    }

    @Test
    fun area_where_little_was_scanned_says_so() {
        val c = Cloud(5, noise = 0.005)
        c.sheet(v(0.0, 0.0, 0.0), v(4.0, 0.0, 0.0), v(0.0, 0.0, 4.0), 60_000) { s, _ -> s < 0.45 }
        val m = Measurer(c.xyz()).make(Tool.AREA, listOf(v(0.0, 0.0, 0.0), v(4.0, 0.0, 0.0), v(4.0, 0.0, 4.0), v(0.0, 0.0, 4.0)))!!
        assertEquals(16.0, m.value, 0.2)
        assertTrue(m.note, m.note.contains("bridged"))
        val e = Measurer(c.xyz()).make(Tool.AREA, listOf(v(10.0, 0.0, 0.0), v(14.0, 0.0, 0.0), v(14.0, 0.0, 4.0)))!!
        assertEquals(8.0, e.value, 1e-9)
        assertTrue(e.note, e.note.contains("Too few"))
    }

    /** Ground with a cone of sand 1.5 m high and 3 m in radius on it (`sign` -1: a pit). */
    private fun cone(seed: Long, sign: Double, tilt: Double = 0.0, roof: Boolean = false): FloatArray {
        val c = Cloud(seed, noise = 0.012)
        repeat(200_000) {
            val x = c.rng.nextDouble() * 12 - 6
            val z = c.rng.nextDouble() * 12 - 6
            val h = max(0.0, 1.5 * (1 - sqrt(x * x + z * z) / 3))
            c.add(x, sign * h + tilt * x, z)
        }
        if (roof) c.sheet(v(-6.0, 4.0, -6.0), v(12.0, 0.0, 0.0), v(0.0, 0.0, 12.0), 100_000)
        return c.xyz()
    }

    private fun around(r: Double, k: Int, tilt: Double = 0.0) = (0 until k).map {
        val t = 2 * PI * (it + 0.3) / k
        v(r * cos(t), tilt * r * cos(t), r * sin(t))
    }

    @Test
    fun volume_of_a_pile_and_of_a_pit() {
        val real = PI * 9 * 1.5 / 3
        for ((tilt, roof) in listOf(0.0 to false, 0.08 to false, 0.0 to true)) {
            val xyz = cone(6, 1.0, tilt, roof)
            val m = Measurer(xyz).make(Tool.VOLUME, around(4.0, 6, tilt))!!
            println("pile (ground tilted %.2f, under a roof: %s): %.2f m3, truly %.2f; top %.2f m, below %.2f".format(tilt, roof,
                m.value, real, m.fact("Highest point"), m.fact("Below the ground")))
            assertEquals(real, m.value, 0.03 * real)
            assertEquals(1.5, m.fact("Highest point"), 0.12)
            assertTrue(m.fact("Below the ground") < 0.02 * real)
            assertTrue(m.lines.size == 4 * 6)
        }
        val pit = Measurer(cone(7, -1.0)).make(Tool.VOLUME, around(4.0, 5))!!
        println("pit: %.2f m3, deepest %.2f".format(pit.value, pit.fact("Deepest point")))
        assertEquals(real, pit.value, 0.03 * real)
        assertEquals(1.5, pit.fact("Deepest point"), 0.12)
    }

    @Test
    fun volume_of_a_room_up_to_a_ceiling_scanned_in_parts() {
        val c = Cloud(8, noise = 0.01)
        c.sheet(v(0.0, 0.0, 0.0), v(5.0, 0.0, 0.0), v(0.0, 0.0, 4.0), 80_000)
        c.sheet(v(0.0, 2.6, 0.0), v(5.0, 0.0, 0.0), v(0.0, 0.0, 4.0), 60_000) { s, t -> s < 0.7 || t < 0.4 }
        c.sheet(v(0.0, 0.0, 0.0), v(5.0, 0.0, 0.0), v(0.0, 2.6, 0.0), 50_000)
        c.sheet(v(0.0, 0.0, 0.0), v(0.0, 0.0, 4.0), v(0.0, 2.6, 0.0), 50_000)
        c.sheet(v(1.0, 0.75, 1.0), v(1.6, 0.0, 0.0), v(0.0, 0.0, 0.8), 9_000)                       // a table
        val floor = listOf(v(0.0, 0.0, 0.0), v(5.0, 0.0, 0.0), v(5.0, 0.0, 4.0), v(0.0, 0.0, 4.0))
        val m = Measurer(c.xyz()).make(Tool.VOLUME, floor, room = true)!!
        println("room: %.2f m3, truly 52.00; mean height %.2f; %s".format(m.value, m.fact("Mean height"), m.note))
        assertEquals(52.0, m.value, 1.6)
        assertTrue(m.room)
        assertEquals(20.0, m.fact("Ground area"), 0.1)
        // the same outline for what lies on the floor: next to nothing, not the ceiling
        assertTrue(Measurer(c.xyz()).make(Tool.VOLUME, floor)!!.value < 1.5)
    }

    @Test
    fun a_house_seen_from_outside() {
        // walls and a flat roof, nothing inside: 8 x 6 m, 3.2 m high, on its lot
        val c = Cloud(9, noise = 0.015)
        c.sheet(v(-8.0, 0.0, -7.0), v(16.0, 0.0, 0.0), v(0.0, 0.0, 14.0), 160_000) { s, t ->
            abs(s * 16 - 8) > 4 || abs(t * 14 - 7) > 3 }
        c.sheet(v(-4.0, 3.2, -3.0), v(8.0, 0.0, 0.0), v(0.0, 0.0, 6.0), 60_000)
        for (z in listOf(-3.0, 3.0)) c.sheet(v(-4.0, 0.0, z), v(8.0, 0.0, 0.0), v(0.0, 3.2, 0.0), 30_000)
        for (x in listOf(-4.0, 4.0)) c.sheet(v(x, 0.0, -3.0), v(0.0, 0.0, 6.0), v(0.0, 3.2, 0.0), 30_000)
        val m = Measurer(c.xyz()).make(Tool.VOLUME, listOf(v(-5.0, 0.0, -4.0), v(5.0, 0.0, -4.0), v(5.0, 0.0, 4.0), v(-5.0, 0.0, 4.0)))!!
        println("house: %.1f m3, truly 153.6; highest %.2f".format(m.value, m.fact("Highest point")))
        assertEquals(153.6, m.value, 6.0)
        val b = Measurer(c.xyz()).make(Tool.BOX, emptyList())!!
        assertEquals(16.0, b.fact("Length"), 0.2)
        assertEquals(14.0, b.fact("Width"), 0.2)
    }

    @Test
    fun the_whole_scans_box_follows_its_walls() {
        val a = Math.toRadians(33.0)
        val c = Cloud(10, noise = 0.004)
        val u = v(cos(a), 0.0, sin(a))
        val w = v(-sin(a), 0.0, cos(a))
        c.sheet(v(0.0, 0.0, 0.0), u * 5.0, w * 3.0, 60_000)
        c.sheet(v(0.0, 0.0, 0.0), u * 5.0, V3.UP * 2.5, 60_000)
        c.sheet(v(0.0, 0.0, 0.0), w * 3.0, V3.UP * 2.5, 60_000)
        repeat(60) { c.add(c.rng.nextDouble() * 30, c.rng.nextDouble() * 30, c.rng.nextDouble() * 30) }     // strays
        val m = Measurer(c.xyz()).make(Tool.BOX, emptyList())!!
        println("box: " + m.text(Units()))
        assertEquals(5.0, m.fact("Length"), 0.08)
        assertEquals(3.0, m.fact("Width"), 0.08)
        assertEquals(2.5, m.fact("Height"), 0.05)
        assertEquals(24, m.lines.size)
    }

    @Test
    fun corners_tapped_on_the_pile_itself_are_told() {
        // looked at from the side, the two at the back land on the pile's flank
        val p = around(4.0, 6).toMutableList()
        p[1] = v(0.6, 1.5 * (1 - 0.9 / 3), 0.67)
        p[2] = v(-0.6, 1.5 * (1 - 0.9 / 3), 0.67)
        val on = Measurer(cone(15, 1.0))
        val m = on.make(Tool.VOLUME, p)!!
        assertTrue(m.note, m.note.contains("one plane"))
        assertEquals("", on.make(Tool.VOLUME, around(4.0, 6))!!.note)
    }

    @Test
    fun the_view_from_above_has_the_walls_upright() {
        for (deg in listOf(0.0, 12.0, 33.0, 71.0)) {
            val a = Math.toRadians(deg)
            val c = Cloud(16, noise = 0.005)
            val u = v(cos(a), 0.0, sin(a))
            val w = v(-sin(a), 0.0, cos(a))
            c.sheet(v(0.0, 0.0, 0.0), u * 5.0, w * 3.0, 40_000)
            c.sheet(v(0.0, 0.0, 0.0), u * 5.0, V3.UP * 2.5, 40_000)
            val cam = ViewCam()
            cam.yaw = Measurer(c.xyz()).wallsYaw
            val off = abs(cam.right.dot(u)).let { minOf(it, sqrt(max(0.0, 1 - it * it))) }     // 0: along or square to the wall
            assertTrue("$deg: ${Math.toDegrees(off)}", off < 0.025)
        }
    }

    // ------------------------------------------------------------ standing upright
    private fun tilted(xyz: FloatArray, pitchDown: Double, roll: Double = 0.0): FloatArray {
        val a = xyz.copyOf()
        val r = Rot.mul(Rot.exp(doubleArrayOf(0.0, 0.0, Math.toRadians(roll))), Rot.exp(doubleArrayOf(Math.toRadians(pitchDown), 0.0, 0.0)))
        Measurer.turn(a, a.size / 3, r)
        return a
    }

    private fun room(seed: Long): FloatArray {
        val c = Cloud(seed, noise = 0.01)
        c.sheet(v(-2.5, 0.0, -4.0), v(5.0, 0.0, 0.0), v(0.0, 0.0, 4.0), 20_000)                    // the floor
        c.sheet(v(-2.5, 2.6, -4.0), v(5.0, 0.0, 0.0), v(0.0, 0.0, 4.0), 25_000)                    // the ceiling
        c.sheet(v(-2.5, 0.0, -4.0), v(5.0, 0.0, 0.0), v(0.0, 2.6, 0.0), 60_000)                    // the wall ahead
        c.sheet(v(-2.5, 0.0, -4.0), v(0.0, 0.0, 4.0), v(0.0, 2.6, 0.0), 30_000)
        c.sheet(v(-0.8, 0.75, -3.0), v(1.6, 0.0, 0.0), v(0.0, 0.0, 0.8), 14_000)                   // a table
        repeat(300) { c.add(c.rng.nextDouble() * 5 - 2.5, c.rng.nextDouble() * 4 - 1, -4 * c.rng.nextDouble()) }
        return c.xyz()
    }

    @Test
    fun a_scan_started_looking_down_is_stood_upright() {
        for ((down, roll) in listOf(0.0 to 0.0, 25.0 to 3.0, 45.0 to -4.0, 60.0 to 0.0, -15.0 to 2.0)) {
            val a = tilted(room(11), down, roll)
            val r = Measurer.level(a)
            if (r != null) Measurer.turn(a, a.size / 3, r)
            // the floor's own points (the first 20000) lie level now
            val floor = (0 until 20_000 step 7).map { v(a[3 * it].toDouble(), a[3 * it + 1].toDouble(), a[3 * it + 2].toDouble()) }
            val n = Measurer.fitPlane(floor)!!.second
            val off = angleDeg(n, V3.UP).let { minOf(it, 180 - it) }
            println("started %.0f down, rolled %.0f: the floor is %.2f degrees off level".format(down, roll, off))
            assertTrue("$down / $roll: $off", off < 0.35)
            // and the right side up: the ceiling above
            assertTrue(a[3 * 25_000 + 1] > floor[0].y + 2)
        }
    }

    @Test
    fun a_wall_alone_is_not_laid_on_the_floor() {
        val c = Cloud(12, noise = 0.01)
        c.sheet(v(-3.0, -1.0, -4.0), v(6.0, 0.0, 0.0), v(0.0, 3.0, 0.0), 40_000)
        assertNull(Measurer.level(c.xyz()))
        // a facade with a strip of ground before it: the ground counts
        c.sheet(v(-3.0, -1.0, -4.0), v(6.0, 0.0, 0.0), v(0.0, 0.0, 1.5), 9_000)
        val a = tilted(c.xyz(), 12.0)
        val r = Measurer.level(a)!!
        assertEquals(12.0, Rot.angleDeg(r), 0.6)
    }

    // ------------------------------------------------------------ the view and the finger
    @Test
    fun the_finger_finds_the_front_surface() {
        val c = Cloud(13, noise = 0.002)
        c.sheet(v(-1.0, -1.0, 0.0), v(2.0, 0.0, 0.0), v(0.0, 2.0, 0.0), 40_000)
        c.sheet(v(-1.0, -1.0, -1.0), v(2.0, 0.0, 0.0), v(0.0, 2.0, 0.0), 40_000)                  // a wall behind
        val xyz = c.xyz()
        val cam = ViewCam()
        cam.radius = 1.5
        cam.whole()
        cam.yaw = 0.3
        cam.pitch = 0.2
        val w = 1600
        val h = 900
        val m = cam.matrix(w, h)
        for (q in listOf(v(0.0, 0.0, 0.0), v(0.6, -0.4, 0.0), v(-0.7, 0.7, 0.0))) {
            val s = ViewCam.project(m, w, h, q)!!
            val i = Measurer.pick(xyz, xyz.size / 3, m, w, h, s[0], s[1], 24f)
            assertTrue(i >= 0)
            val p = v(xyz[3 * i].toDouble(), xyz[3 * i + 1].toDouble(), xyz[3 * i + 2].toDouble())
            assertTrue("${(p - q).length()}", (p - q).length() < 0.03)
            assertTrue(p.z > -0.1)
        }
        assertEquals(-1, Measurer.pick(xyz, xyz.size / 3, m, w, h, 5f, 5f, 24f))
    }

    @Test
    fun zooming_and_turning_keep_their_place() {
        val cam = ViewCam()
        cam.radius = 4.0
        cam.whole()
        val w = 1920
        val h = 1080
        cam.turn(120.0, -60.0, h)
        cam.move(80.0, 40.0, h)
        // what is under two fingers stays under them while they spread
        val q = cam.target + cam.right * 0.9 + cam.up * 0.5
        val s0 = ViewCam.project(cam.matrix(w, h), w, h, q)!!
        cam.zoom(2.5, s0[0] - w / 2.0, s0[1] - h / 2.0, h)
        val s1 = ViewCam.project(cam.matrix(w, h), w, h, q)!!
        assertEquals(s0[0], s1[0], 0.5f)
        assertEquals(s0[1], s1[1], 0.5f)
        // turning around a point nearer by: the picture does not jump, and the point stays put
        val near = cam.target + cam.back * (0.4 * cam.dist)
        val before = cam.matrix(w, h).copyOf()
        cam.around(near)
        for (p in listOf(q, v(0.0, 0.0, 0.0), near)) {
            val a = ViewCam.project(before, w, h, p)!!
            val b = ViewCam.project(cam.matrix(w, h), w, h, p)!!
            assertEquals(a[0], b[0], 0.05f)
            assertEquals(a[1], b[1], 0.05f)
        }
        cam.turn(300.0, 100.0, h)
        val c = ViewCam.project(cam.matrix(w, h), w, h, near)!!
        assertEquals(w / 2f, c[0], 0.5f)
        assertEquals(h / 2f, c[1], 0.5f)
        // the loupe: the place under the finger in its middle, four times larger
        val m = cam.matrix(w, h)
        val p0 = cam.target
        val p1 = cam.target + cam.right * 0.02
        val a0 = ViewCam.project(m, w, h, p0)!!
        val a1 = ViewCam.project(m, w, h, p1)!!
        val lm = ViewCam.loupe(m, w, h, a0[0], a0[1], 300, 4f)
        val b0 = ViewCam.project(lm, 300, 300, p0)!!
        val b1 = ViewCam.project(lm, 300, 300, p1)!!
        assertEquals(150f, b0[0], 0.1f)
        assertEquals(150f, b0[1], 0.1f)
        assertEquals(4 * (a1[0] - a0[0]), b1[0] - b0[0], 0.2f)
    }

    // ------------------------------------------------------------ kept, shown and sent
    @Test
    fun measurements_come_back_with_the_scan() {
        val xyz = cone(14, 1.0)
        val n = xyz.size / 3
        val on = Measurer(xyz)
        val r = Rot.exp(doubleArrayOf(0.3, 0.1, -0.2))
        val items = listOf(on.make(Tool.VOLUME, around(4.0, 6))!!, on.make(Tool.DISTANCE, around(2.0, 2))!!,
            on.make(Tool.PATH, around(2.0, 4), closed = true)!!, on.make(Tool.BOX, emptyList())!!)
        val text = Measurer.toJson(items, n, Rot.t(r))
        // the file's own axes: turned back, whatever levels the scan next time
        val back = Measurer.fromJson(text, on, n, r)
        assertEquals(4, back.size)
        for ((a, b) in items.zip(back)) {
            assertEquals(a.tool, b.tool)
            assertEquals(a.value, b.value, 1e-6 * max(1.0, a.value))
        }
        assertTrue(back[2].closed)
        // the scan was built anew since, or the file is damaged: none, and no crash
        assertTrue(Measurer.fromJson(text, on, n + 1, r).isEmpty())
        assertTrue(Measurer.fromJson(text.dropLast(9), on, n, r).isEmpty())
        assertTrue(Measurer.fromJson("", on, n, null).isEmpty())
        val rep = Measurer.report("House", items, Units())
        assertTrue(rep, rep.contains("House") && rep.contains("1. Volume: 14.") && rep.contains("Ground area"))
    }

    @Test
    fun numbers_read_as_people_write_them() {
        val u = Units()
        assertEquals("45.3 cm", u.length(0.453))
        assertEquals("2.35 m", u.length(2.3456))
        assertEquals("123.5 m", u.length(123.456))
        assertEquals("0.0 cm", u.length(-0.0001))
        assertEquals("1.00 m", u.length(0.9999))
        assertEquals("500 cm²", u.area(0.05))
        assertEquals("12.35 m²", u.area(12.345678))
        assertEquals("25,000 m² (2.500 ha)", u.area(25_000.0))
        assertEquals("27.0 L", u.volume(0.027))
        assertEquals("14.14 m³", u.volume(14.137))
        assertEquals("2.346 m", Units(ShowUnit.M).length(2.3456))
        assertEquals("2,346 mm", Units(ShowUnit.MM).length(2.3456))
        assertEquals("7.70 ft", Units(ShowUnit.FT).length(2.3456))
        assertEquals("92.3 in", Units(ShowUnit.IN).length(2.3456))
        assertEquals("107.64 ft²", Units(ShowUnit.FT).area(10.0))
        assertEquals("–", u.length(Double.NaN))
        assertEquals(ShowUnit.AUTO, ShowUnit.of("nonsense"))
        assertEquals(ShowUnit.AUTO, ShowUnit.IN.next())
        for (t in Tool.entries) for (n in 0..5) assertTrue(t.ask(n).isNotEmpty())
        assertNotNull(Tool.of("area"))
        assertNull(Tool.of("nothing"))
    }
}
