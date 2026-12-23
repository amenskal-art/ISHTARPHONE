package com.iqscanner.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * 1.2.0: when a new segment is taken.  The scanner's own frames of a furnished room, along
 * known ways: a few degrees back and forth, a turn on the spot, away and back, and
 * around an object with "Walking around" on.  Up to 1.1.9.3 the last one, and even a few
 * degrees, gave one segment after another, and after looking away and back everything had
 * shifted.
 */
class SegmentsTest {
    /** A room 6 x 5 m and 2.6 m high with things standing in it; every side has its own texture. */
    private class Scene {
        private class Box(val x0: Double, val y0: Double, val z0: Double, val x1: Double, val y1: Double, val z1: Double, val n: Int)

        private val tex = ViewTracksTest.Wall(seed = 21)
        private val room = Box(-3.0, 0.0, -2.5, 3.0, 2.6, 2.5, 0)
        private val things = listOf(
            Box(-0.35, 0.0, -0.3, 0.35, 0.85, 0.3, 1),          // the object in the middle: a chest ...
            Box(-0.2, 0.85, -0.15, 0.15, 1.35, 0.2, 2),         // ... and what stands on it
            Box(-2.9, 0.0, -2.4, -2.1, 1.9, -1.9, 3), Box(1.6, 0.0, -2.45, 2.8, 0.8, -1.8, 4),
            Box(2.3, 0.0, 0.8, 2.95, 1.6, 2.2, 5), Box(-2.8, 0.0, 1.5, -1.5, 1.1, 2.4, 6))

        fun look(o: DoubleArray, dx: Double, dy: Double, dz: Double): Float {
            var best = Double.MAX_VALUE
            var side = 0
            var hit = room
            for (b in things) {
                val ex = 1 / (if (abs(dx) < 1e-9) 1e-9 else dx)
                val ey = 1 / (if (abs(dy) < 1e-9) 1e-9 else dy)
                val ez = 1 / (if (abs(dz) < 1e-9) 1e-9 else dz)
                val ax = min((b.x0 - o[0]) * ex, (b.x1 - o[0]) * ex)
                val bx = max((b.x0 - o[0]) * ex, (b.x1 - o[0]) * ex)
                val ay = min((b.y0 - o[1]) * ey, (b.y1 - o[1]) * ey)
                val by = max((b.y0 - o[1]) * ey, (b.y1 - o[1]) * ey)
                val az = min((b.z0 - o[2]) * ez, (b.z1 - o[2]) * ez)
                val bz = max((b.z0 - o[2]) * ez, (b.z1 - o[2]) * ez)
                val t0 = max(ax, max(ay, az))
                val t1 = min(bx, min(by, bz))
                if (t0 > 1e-6 && t0 < t1 && t0 < best) {
                    best = t0
                    hit = b
                    side = if (t0 == ax) 0 else if (t0 == ay) 1 else 2
                }
            }
            if (best == Double.MAX_VALUE) {
                // the room itself, from inside
                val tx = (if (dx > 0) room.x1 - o[0] else room.x0 - o[0]) / (if (abs(dx) < 1e-9) 1e-9 else dx)
                val ty = (if (dy > 0) room.y1 - o[1] else room.y0 - o[1]) / (if (abs(dy) < 1e-9) 1e-9 else dy)
                val tz = (if (dz > 0) room.z1 - o[2] else room.z0 - o[2]) / (if (abs(dz) < 1e-9) 1e-9 else dz)
                best = min(tx, min(ty, tz))
                side = if (best == tx) (if (dx > 0) 0 else 3) else if (best == ty) (if (dy > 0) 1 else 4) else (if (dz > 0) 2 else 5)
            }
            val x = o[0] + best * dx
            val y = o[1] + best * dy
            val z = o[2] + best * dz
            val s = hit.n * 1.37 + side * 0.71
            // each side a part of the texture of its own, and a brightness of its own
            val g = when (side % 3) {
                0 -> tex.look((z + s) % 3.9, y - 1.3 + 0.13 * hit.n)
                1 -> tex.look((x + s) % 3.9, z * 0.9 + 0.1 * hit.n)
                else -> tex.look(-((x + s) % 3.9), y - 1.2 - 0.11 * hit.n)
            }
            return g * (0.72f + 0.09f * ((hit.n + side) % 4))
        }
    }

    companion object {
        const val W = 320
        const val H = 180
        const val HFOV = 64.0
        const val FPS = 15
        private val scene = Scene()
        private val F = W / tan(Math.toRadians(HFOV / 2))            // of the large picture (640 wide)

        /** At p, looking at q, upright. */
        private fun at(p: DoubleArray, q: DoubleArray): Pair<DoubleArray, DoubleArray> {
            val f = V3(q[0] - p[0], q[1] - p[1], q[2] - p[2]).unit()
            val r = f.cross(V3.UP).unit()
            val d = f.cross(r)
            return doubleArrayOf(r.x, d.x, f.x, r.y, d.y, f.y, r.z, d.z, f.z) to p
        }

        private fun large(r: DoubleArray, c: DoubleArray): ByteArray {
            val out = ByteArray(4 * W * H)
            for (v in 0 until 2 * H) for (u in 0 until 2 * W) {
                val x = (u + 0.5 - W) / F
                val y = (v + 0.5 - H) / F
                out[v * 2 * W + u] = scene.look(c, r[0] * x + r[1] * y + r[2], r[3] * x + r[4] * y + r[5], r[6] * x + r[7] * y + r[8])
                    .toInt().coerceIn(0, 255).toByte()
            }
            return out
        }

        private fun small(a: ByteArray): ByteArray = ByteArray(W * H) { i ->
            val o = 2 * (i / W) * 2 * W + 2 * (i % W)
            (((a[o].toInt() and 255) + (a[o + 1].toInt() and 255) + (a[o + 2 * W].toInt() and 255) + (a[o + 2 * W + 1].toInt() and 255) + 2) shr 2).toByte()
        }
    }

    /** One scan: the frames go in as on the phone (the matching every other one); what came out. */
    private inner class Scan(val guided: Boolean = false, trigger: Double = 0.65, val walking: Boolean = true) {
        val tr = VisualTracker(W, H).also { it.hfovDeg = HFOV }
        val aim = AimAssist().also {
            it.guided = guided
            it.overlapTrigger = trigger
            it.movingOn = walking
            it.hfovDeg = HFOV
        }
        val why = ArrayList<String>()
        val links = ArrayList<Double>()
        var frame = 0
        var lost = 0
        private var first: DoubleArray? = null

        fun feed(way: (Double) -> Pair<DoubleArray, DoubleArray>, seconds: Double) {
            val n = (seconds * FPS).toInt()
            for (i in 0 until n) one(way(i / (n - 1.0)))
        }

        private fun one(p: Pair<DoubleArray, DoubleArray>) {
            val big = large(p.first, p.second)
            if (frame % 2 == 0) tr.lookOnce(0)
            val t = 1_000_000_000L + frame * 1_000_000_000L / FPS
            tr.process(small(big), t)
            if (tr.wantsLarge()) tr.giveLarge(big, 2 * W, 2 * H, t)
            val ok = tr.state == VisualTracker.State.TRACKING
            if (!ok) lost++
            val seen = tr.seen?.takeIf { it.tNs == t }
            val r = aim.update(tr.pose(), t / 1_000_000, frame >= 4, ok, tr.sharp >= 0.55, tr.reason,
                Closeness.of(tr.tracks?.takeIf { it.tNs == t }, HFOV), seen)
            if (System.getProperty("trace") != null && frame % 4 == 0) println("  %d %s ov %.2f in %.2f #%d link %.2f par %.3f  hits %d  tracks %s".format(frame, aim.guide.status,
                seen?.overlap ?: -1.0, seen?.inside ?: -1.0, seen?.id ?: 0, seen?.link ?: -1.0, seen?.parallax ?: -1.0, tr.matched,
                tr.tracks?.items?.map { it.id }))
            if (r != null) {
                if (System.getProperty("trace") != null) println("  ---- $frame $r #${why.size + 1}")
                if (aim.views.isEmpty()) {
                    tr.reanchor()
                    first = p.first
                }
                why.add(r)
                links.add(seen?.overlap ?: 0.0)
                aim.recordView(if (ok) tr.pose() else null, t / 1_000_000, why.size)
                tr.addKeyframe(why.size)
            }
            last = p.first
            frame++
        }

        private var last: DoubleArray = Rot.START

        /** How far the scanner's direction is off by now, degrees (since the first segment). */
        fun drift() = Rot.diffDeg(tr.rotation(), Rot.mul(Rot.mul(Rot.START, Rot.t(first!!)), last))
    }

    private val stand = doubleArrayOf(-0.4, 1.5, 1.7)

    /** From one place, turned `yaw` to the right and `pitch` up, the place moved by d. */
    private fun turned(yaw: Double, pitch: Double, d: DoubleArray = DoubleArray(3)): Pair<DoubleArray, DoubleArray> {
        val y = Math.toRadians(yaw)
        val p = Math.toRadians(pitch)
        val c = doubleArrayOf(stand[0] + d[0], stand[1] + d[1], stand[2] + d[2])
        return at(c, doubleArrayOf(c[0] + sin(y) * cos(p), c[1] + sin(p), c[2] - cos(y) * cos(p)))
    }

    @Test
    fun a_few_degrees_and_a_step_aside_add_nothing() {
        // the hand is never still: some degrees and centimetres back and forth for ten seconds
        for (guided in listOf(false, true)) {
            val s = Scan(guided)
            s.feed({ u -> turned(4 * sin(u * 25), -8 + 3 * sin(u * 17), doubleArrayOf(0.05 * sin(u * 21), 0.03 * sin(u * 13), 0.04 * sin(u * 9))) }, 10.0)
            println("a hand that is not still (%s): %d segment(s) %s".format(if (guided) "aim assist" else "free", s.why.size, s.why))
            assertEquals(listOf("anchor"), s.why)
            assertEquals(0, s.lost)
        }
    }

    @Test
    fun a_turn_on_the_spot_takes_one_where_the_overlap_asks_for_it() {
        // half around at 64 degrees across: at 65 % overlap a new one every 22 degrees or so
        val s = Scan()
        s.feed({ _ -> turned(0.0, -5.0) }, 0.7)
        s.feed({ u -> turned(180 * u, -5.0) }, 14.0)
        println("half a turn: %d segments, linked by %s, off by %.2f degrees".format(s.why.size, s.links.drop(1).map { "%.2f".format(it) }, s.drift()))
        assertTrue("${s.why.size}", s.why.size in 7..11)
        for (l in s.links.drop(1)) assertTrue("$l", l in AimAssist.CONNECT_MIN..0.72)
        assertTrue(s.drift() < 2.0)
        // the lowest setting: fewer
        val low = Scan(trigger = 0.4)
        low.feed({ _ -> turned(0.0, -5.0) }, 0.7)
        low.feed({ u -> turned(180 * u, -5.0) }, 14.0)
        println("... at the lowest overlap: %d".format(low.why.size))
        assertTrue("${low.why.size}", low.why.size in 4..7 && low.why.size < s.why.size)
    }

    @Test
    fun looking_away_and_back_finds_everything_where_it_was() {
        val s = Scan()
        s.feed({ _ -> turned(0.0, -6.0) }, 0.7)
        s.feed({ u -> turned(100 * u, -6 + 8 * sin(u * 6)) }, 7.0)
        val there = s.why.size
        s.feed({ u -> turned(100 * (1 - u), -6 + 8 * sin((1 - u) * 6)) }, 7.0)
        s.feed({ _ -> turned(0.0, -6.0) }, 0.7)
        println("away and back: %d segments, %d of them on the way back; back at the start off by %.2f degrees".format(
            s.why.size, s.why.size - there, s.drift()))
        assertTrue("off by ${s.drift()} degrees", s.drift() < 0.7)
        assertTrue("new ones where all was scanned", s.why.size - there <= 1)
        // the first segment is seen again, as it was
        val seen = s.tr.seen!!
        assertEquals(1, seen.id)
        assertTrue("${seen.overlap}", seen.overlap > 0.93)
        assertTrue(s.tr.tracks!!.items.any { it.id == 1 && it.drawn })
    }

    @Test
    fun around_an_object_the_segments_follow_the_going_around() {
        // a third of the way around the chest, 1.5 m from it, always looking at it
        fun around(from: Double, to: Double): (Double) -> Pair<DoubleArray, DoubleArray> = { u ->
            val a = Math.toRadians(from + (to - from) * u)
            at(doubleArrayOf(1.5 * sin(a), 1.35, 1.5 * cos(a)), doubleArrayOf(0.0, 0.85, 0.0))
        }
        val s = Scan()
        s.feed(around(0.0, 0.0), 0.7)
        s.feed(around(0.0, 120.0), 13.0)
        val there = s.why.size
        println("a third around an object: %d segments, linked by %s".format(there, s.links.drop(1).map { "%.2f".format(it) }))
        assertTrue("$there", there in 4..9)
        for (l in s.links.drop(1)) assertTrue("not linked: $l", l > 0.1)
        assertEquals(0, s.lost)
        // back the same way: all of it is there already
        s.feed(around(120.0, 60.0), 6.0)
        println("... and halfway back: %d more".format(s.why.size - there))
        assertTrue("${s.why.size - there} more", s.why.size - there <= 1)
    }

    @Test
    fun what_is_seen_says_turned_or_walked() {
        val s = Scan()
        s.feed({ _ -> turned(0.0, -12.0) }, 1.0)
        s.feed({ u -> turned(13 * u, -12.0) }, 2.0)
        val turn = s.tr.seen!!
        println("turned 13 degrees: overlap %.2f, link %.2f, parallax %.3f".format(turn.overlap, turn.link, turn.parallax))
        assertEquals(1 - 13 / 64.0, turn.overlap, 0.06)
        assertTrue(turn.parallax < 0.02)
        assertTrue(turn.link > 0.35)
        val w = Scan(trigger = 0.05)
        w.feed({ _ -> turned(8.0, -12.0) }, 1.0)
        w.feed({ u -> turned(8 - 20 * u, -12.0, doubleArrayOf(0.75 * u, 0.0, 0.0)) }, 5.0)
        val walk = w.tr.seen!!
        println("walked 75 cm aside, still looking at it: overlap %.2f, link %.2f, parallax %.3f, turned %.2f".format(
            walk.overlap, walk.link, walk.parallax, walk.turn))
        assertTrue(walk.parallax > 0.04)
        assertTrue(walk.overlap < walk.inside)
    }

    // ------------------------------------------------------------ the rules, on their own
    private fun seen(t: Long, overlap: Double, id: Int = 1, inside: Double = overlap, turn: Double = overlap, link: Double = 1.0,
                     parallax: Double = 0.0) = VisualTracker.Seen(t * 1_000_000, overlap, id, inside, turn, link, parallax)

    private val ahead = Rot.pose(Rot.START)

    private fun started(guided: Boolean, trigger: Double = 0.65) = AimAssist().also {
        it.guided = guided
        it.overlapTrigger = trigger
        it.recordView(ahead, 1000, 1)
    }

    /** `ms` of frames that all see the same; the reason for a segment, if one is asked for. */
    private fun hold(a: AimAssist, from: Long, ms: Long, s: (Long) -> VisualTracker.Seen?): String? {
        var t = from
        while (t < from + ms) {
            t += 33
            a.update(ahead, t, true, true, seen = s(t))?.let { return it }
        }
        return null
    }

    @Test
    fun aim_assist_asks_for_another_place_only_when_walked() {
        // much of the picture is new, but turning explains it: the targets see to that
        assertNull(hold(started(true), 2000, 1500) { seen(it, 0.55, turn = 0.57) })
        // turning does not explain it: walked along, or around
        val a = started(true)
        assertEquals("moved", hold(a, 2000, 1500) { seen(it, 0.55, turn = 0.9, inside = 0.9) })
        assertEquals("NEW PLACE  ·  SCANNING", a.guide.title)
        assertEquals(1, a.movedViews)
        assertEquals("moved", hold(started(true), 2000, 1500) { seen(it, 0.6, turn = 0.62, parallax = 0.09) })
        // switched off: never
        val off = started(true)
        off.movingOn = false
        assertNull(hold(off, 2000, 1500) { seen(it, 0.3, turn = 0.9, inside = 0.9, parallax = 0.1) })
        // one frame that says so is nothing
        assertNull(hold(started(true), 2000, 1500) { if (it % 7 == 0L) seen(it, 0.5, turn = 0.9) else seen(it, 0.95) })
    }

    @Test
    fun a_segment_is_taken_before_the_link_to_the_scan_is_gone() {
        // hardly recognised any more though in the middle of the picture (its sides turned away)
        assertEquals("auto", hold(started(false, 0.4), 2000, 1500) { seen(it, 0.9, link = 0.03) })
        assertNull(hold(started(false, 0.4), 2000, 1500) { seen(it, 0.9, link = 0.4) })
        // slipping off: the last moment what is seen still belongs to the scan
        val a = started(false, 0.4)
        assertNull(hold(a, 2000, 600) { seen(it, 0.6, link = 0.4) })
        assertEquals("auto", hold(a, 2600, 600) { seen(it, 0.05) })
        // jumped somewhere else: nothing to link to; go back first
        val b = started(false, 0.4)
        assertNull(hold(b, 2000, 600) { seen(it, 0.95) })
        assertNull(hold(b, 2600, 2500) { seen(it, 0.05) })
        assertEquals("NOT CONNECTED", b.guide.title)
        assertNotNull(b.guide.sub)
    }
}
