package com.iqscanner.link

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The live grid of one segment (1.2.0): a net of triangles on what the segment really shows.
 *
 * Its points lie on the edges in the picture (where walls, floor, doors and furniture meet),
 * on the corners of things, and evenly spread over the plain surfaces in between; so the
 * net follows the walls and the things in the room, or the house and the trees outside.
 * (Up to 1.1.9.3 the grid was a box-shaped room around the scanner, lined up with the walls
 * when they could be told: in a room that is no box, and outdoors, it lay anywhere.)
 *
 * And it says something: `seen` counts how many segments have each point.  A place seen from
 * one segment only (yellow) has no depth of its own yet; from two (green) or more (blue) the
 * 3D engine can measure it.
 *
 * u, v: 0..1 across and down the segment's picture.  `edges`: pairs of points; `strong`: the
 * edge runs along an edge in the picture.  `bend`: how far each point is now from where
 * the segment's plane would put it (things in front of a wall, once the scanner moves), in
 * the tracker's pixels of the live picture, x and y in turn.
 */
class SceneNet(@JvmField val id: Int, @JvmField val u: FloatArray, @JvmField val v: FloatArray, @JvmField val kind: ByteArray,
               @JvmField val edges: IntArray, @JvmField val strong: BooleanArray, @JvmField val tris: IntArray) {
    val n: Int get() = u.size
    @Volatile var seen: ByteArray = ByteArray(u.size) { 1 }
    @Volatile var bend: FloatArray = FloatArray(2 * u.size)

    /** The same net with its points moved by a homography m of the picture (w x h pixels, whole numbers in their middle). */
    fun through(m: DoubleArray, w: Int, h: Int): SceneNet {
        val q = DoubleArray(2)
        val nu = u.copyOf()
        val nv = v.copyOf()
        for (i in 0 until n) if (Homog.map(m, u[i] * w - 0.5, v[i] * h - 0.5, q)) {
            nu[i] = ((q[0] + 0.5) / w).toFloat()
            nv[i] = ((q[1] + 0.5) / h).toFloat()
        }
        return SceneNet(id, nu, nv, kind, edges, strong, tris)
    }

    /**
     * How far each point is from where the plane puts it, from the pairs found just now: (ax, ay)
     * in the segment's picture, (rx, ry) how far off each was in the live one (all in the net's
     * w x h pixels).  A point takes the mean of the pairs around it, the nearest most; with none
     * near it stays on the plane.
     */
    fun bendTo(ax: FloatArray, ay: FloatArray, rx: FloatArray, ry: FloatArray, m: Int, w: Int, h: Int) {
        val old = bend
        val out = FloatArray(2 * n)
        val s2 = (0.035f * w) * (0.035f * w)
        val far2 = (0.16f * w) * (0.16f * w)
        for (i in 0 until n) {
            val x = u[i] * w - 0.5f
            val y = v[i] * h - 0.5f
            var sx = 0f
            var sy = 0f
            var sw = 0.12f                         // the plane's own say
            for (j in 0 until m) {
                val dx = ax[j] - x
                val dy = ay[j] - y
                val d2 = dx * dx + dy * dy
                if (d2 > far2) continue
                val g = s2 / (s2 + d2)
                val k = g * g
                sw += k
                sx += k * rx[j]
                sy += k * ry[j]
            }
            out[2 * i] = old[2 * i] + 0.45f * (sx / sw - old[2 * i])
            out[2 * i + 1] = old[2 * i + 1] + 0.45f * (sy / sw - old[2 * i + 1])
        }
        bend = out
    }

    companion object {
        const val PLAIN: Byte = 0                // spread over a surface
        const val CORNER: Byte = 1
        const val EDGE: Byte = 2                 // on an edge in the picture

        const val STEP = 26                      // along an edge, one point every so many pixels (at 640 wide)
        const val GRID = 44                      // the points on plain surfaces
        const val MAX_LINES = 140
        const val MAX_POINTS = 330

        /** The net of a gray picture (w x h, about 640 wide); `f`: its points found by FeatureFinder. */
        fun of(id: Int, gray: ByteArray, w: Int, h: Int, f: Features): SceneNet {
            val k = w / 640f
            val lines = LineFinder(w, h).find(gray, 26f * k)
            val px = FloatArray(600)
            val py = FloatArray(600)
            val kind = ByteArray(600)
            val line = IntArray(600) { -1 }
            val also = IntArray(600) { -1 }                  // a corner lies on two edges
            var n = 0
            // the points so far, by cell, to keep new ones apart
            val cs = 16
            val cw = w / cs + 1
            val ch = h / cs + 1
            val cells = Array(cw * ch) { IntArray(0) }
            fun near(x: Float, y: Float, r: Float): Int {
                val x0 = max(0, ((x - r) / cs).toInt())
                val x1 = min(cw - 1, ((x + r) / cs).toInt())
                val y0 = max(0, ((y - r) / cs).toInt())
                val y1 = min(ch - 1, ((y + r) / cs).toInt())
                for (cy in y0..y1) for (cx in x0..x1) for (i in cells[cy * cw + cx]) {
                    if (hypot(px[i] - x, py[i] - y) < r) return i
                }
                return -1
            }
            fun free(x: Float, y: Float, r: Float) = x >= 0 && y >= 0 && x <= w - 1 && y <= h - 1 && near(x, y, r) < 0
            fun put(x: Float, y: Float, what: Byte, l: Int = -1) {
                if (n >= px.size) return
                px[n] = x
                py[n] = y
                kind[n] = what
                line[n] = l
                val c = min(ch - 1, (y / cs).toInt()) * cw + min(cw - 1, (x / cs).toInt())
                cells[c] = cells[c] + n
                n++
            }
            for ((i, s) in lines.take(MAX_LINES).withIndex()) {
                val len = hypot(s[2] - s[0], s[3] - s[1])
                val m = max(1, (len / (STEP * k)).roundToInt())
                for (j in 0..m) {
                    val x = s[0] + (s[2] - s[0]) * j / m
                    val y = s[1] + (s[3] - s[1]) * j / m
                    if (free(x, y, 11f * k)) put(x, y, EDGE, i)
                    else {
                        // a point of another edge where the two meet belongs to both
                        val o = near(x, y, 11f * k)
                        if (o >= 0 && line[o] >= 0 && line[o] != i && also[o] < 0 && abs((px[o] - s[0]) * (s[3] - s[1]) -
                                (py[o] - s[1]) * (s[2] - s[0])) < 4f * k * len) also[o] = i
                    }
                }
            }
            for (i in 0 until f.n) if (n < MAX_POINTS && free(f.x[i], f.y[i], 17f * k)) put(f.x[i], f.y[i], CORNER)
            val g = GRID * k
            var y = g * 0.5f
            var odd = false
            while (y < h) {
                var x = g * (if (odd) 1f else 0.5f)
                while (x < w) {
                    if (free(x, y, 0.62f * g)) put(x, y, PLAIN)
                    x += g
                }
                y += 0.87f * g
                odd = !odd
            }
            // around the border, so the net ends where the picture does
            for (i in 0..12) for (yy in floatArrayOf(2f, h - 3f)) {
                val x = 2f + (w - 5f) * i / 12
                if (free(x, yy, (if (i == 0 || i == 12) 6f else 20f) * k)) put(x, yy, PLAIN)
            }
            for (i in 1..6) for (xx in floatArrayOf(2f, w - 3f)) {
                val yy = 2f + (h - 5f) * i / 7
                if (free(xx, yy, 20f * k)) put(xx, yy, PLAIN)
            }
            val t = Delaunay.of(px, py, n)
            val es = LinkedHashSet<Int>()
            for (i in t.indices step 3) for (j in 0..2) {
                val a = t[i + j]
                val b = t[i + (j + 1) % 3]
                es.add(min(a, b) * 1024 + max(a, b))
            }
            val edges = IntArray(2 * es.size)
            val strong = BooleanArray(es.size)
            for ((i, e) in es.withIndex()) {
                val a = e / 1024
                val b = e % 1024
                edges[2 * i] = a
                edges[2 * i + 1] = b
                strong[i] = line[a] >= 0 && line[b] >= 0 && (line[a] == line[b] || line[a] == also[b] || also[a] == line[b] ||
                    also[a] >= 0 && also[a] == also[b])
            }
            return SceneNet(id, FloatArray(n) { (px[it] + 0.5f) / w }, FloatArray(n) { (py[it] + 0.5f) / h }, kind.copyOf(n),
                edges, strong, t)
        }
    }
}

/**
 * Straight edges in a picture: neighbouring pixels whose brightness changes in the same
 * direction are gathered into a region, and a region that is long and thin is an edge (the
 * method of LSD, "a line segment detector", in short form).
 */
class LineFinder(private val w: Int, private val h: Int) {
    /** The edges at least minLen long, longest first: x0, y0, x1, y1 each. */
    fun find(gray: ByteArray, minLen: Float): List<FloatArray> {
        val soft = soften(gray)
        val n = w * h
        val mag = FloatArray(n)
        val ang = FloatArray(n)
        var top = 0f
        for (y in 0 until h - 1) for (x in 0 until w - 1) {
            val i = y * w + x
            val a = soft[i + w + 1] - soft[i]
            val b = soft[i + 1] - soft[i + w]
            val gx = 0.5f * (a + b)
            val gy = 0.5f * (a - b)
            val m = sqrt(gx * gx + gy * gy)
            mag[i] = m
            if (m > MIN_GRAD) ang[i] = atan2(gy, gx) else mag[i] = 0f
            if (m > top) top = m
        }
        // from the strongest pixels on
        val bins = 256
        val count = IntArray(bins + 1)
        val sc = (bins - 1) / max(1f, top)
        for (i in 0 until n) if (mag[i] > 0f) count[(mag[i] * sc).toInt()]++
        val start = IntArray(bins + 1)
        for (b in bins - 1 downTo 0) start[b] = start[b + 1] + count[b + 1]
        val total = start[0] + count[0]
        val order = IntArray(total)
        val at = start.copyOf()
        for (i in 0 until n) if (mag[i] > 0f) order[at[(mag[i] * sc).toInt()]++] = i
        val used = BooleanArray(n)
        val region = IntArray(n)
        val out = ArrayList<FloatArray>()
        val minPix = max(8, (minLen * 0.8f).toInt())
        for (o in 0 until total) {
            val seed = order[o]
            if (used[seed]) continue
            // the region: its direction is the mean of its pixels', and new ones must fit to it
            var c = 0
            region[c++] = seed
            used[seed] = true
            var sx = cos(ang[seed])
            var sy = sin(ang[seed])
            var dir = ang[seed]
            var r = 0
            while (r < c) {
                val i = region[r++]
                val x = i % w
                val y = i / w
                for (dy in -1..1) for (dx in -1..1) {
                    val xx = x + dx
                    val yy = y + dy
                    if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                    val j = yy * w + xx
                    if (used[j] || mag[j] == 0f || !near(ang[j], dir)) continue
                    used[j] = true
                    region[c++] = j
                    sx += cos(ang[j])
                    sy += sin(ang[j])
                    dir = atan2(sy, sx)
                }
            }
            if (c < minPix) continue
            // its middle, its long direction and how far it reaches along and across
            var m = 0.0
            var mx = 0.0
            var my = 0.0
            for (q in 0 until c) {
                val i = region[q]
                val g = mag[i].toDouble()
                m += g
                mx += g * (i % w)
                my += g * (i / w)
            }
            mx /= m
            my /= m
            var ixx = 0.0
            var iyy = 0.0
            var ixy = 0.0
            for (q in 0 until c) {
                val i = region[q]
                val g = mag[i].toDouble()
                val x = i % w - mx
                val y = i / w - my
                ixx += g * x * x
                iyy += g * y * y
                ixy += g * x * y
            }
            val th = 0.5 * atan2(2 * ixy, ixx - iyy)
            val ux = cos(th)
            val uy = sin(th)
            var l0 = 0.0
            var l1 = 0.0
            var w0 = 0.0
            var w1 = 0.0
            for (q in 0 until c) {
                val i = region[q]
                val x = i % w - mx
                val y = i / w - my
                val l = x * ux + y * uy
                val s = -x * uy + y * ux
                l0 = min(l0, l); l1 = max(l1, l)
                w0 = min(w0, s); w1 = max(w1, s)
            }
            val len = l1 - l0
            val wide = max(1.0, w1 - w0)
            if (len < minLen || wide > max(6.0, 0.12 * len) || c < DENSITY * len * wide) continue
            out.add(floatArrayOf((mx + l0 * ux + 0.5).toFloat(), (my + l0 * uy + 0.5).toFloat(), (mx + l1 * ux + 0.5).toFloat(),
                (my + l1 * uy + 0.5).toFloat()))
        }
        out.sortByDescending { hypot(it[2] - it[0], it[3] - it[1]) }
        return out
    }

    private fun near(a: Float, b: Float): Boolean {
        var d = abs(a - b)
        if (d > PI) d = (2 * PI - d).toFloat()
        return d < TOLERANCE
    }

    private fun soften(g: ByteArray): FloatArray {
        val a = FloatArray(w * h)
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) {
                val c = g[r + x].toInt() and 255
                val l = g[r + max(0, x - 1)].toInt() and 255
                val q = g[r + min(w - 1, x + 1)].toInt() and 255
                val l2 = g[r + max(0, x - 2)].toInt() and 255
                val q2 = g[r + min(w - 1, x + 2)].toInt() and 255
                a[r + x] = (6 * c + 4 * (l + q) + l2 + q2) / 16f
            }
        }
        val b = FloatArray(w * h)
        for (y in 0 until h) {
            val r = y * w
            val u = max(0, y - 1) * w
            val d = min(h - 1, y + 1) * w
            val u2 = max(0, y - 2) * w
            val d2 = min(h - 1, y + 2) * w
            for (x in 0 until w) b[r + x] = (6 * a[r + x] + 4 * (a[u + x] + a[d + x]) + a[u2 + x] + a[d2 + x]) / 16f
        }
        return b
    }

    companion object {
        const val MIN_GRAD = 4.5f
        const val TOLERANCE = 0.39f                 // 22.5 degrees
        const val DENSITY = 0.45
    }
}

/** The triangles between points of the plane with no other point inside their circles (Bowyer and Watson). */
object Delaunay {
    /** Three point numbers a triangle. */
    fun of(px: FloatArray, py: FloatArray, n: Int): IntArray {
        if (n < 3) return IntArray(0)
        val rng = Random(3)
        // (a hair off their places: points on one line or one circle have no answer of their own)
        val x = DoubleArray(n + 3)
        val y = DoubleArray(n + 3)
        var x0 = Double.MAX_VALUE
        var x1 = -Double.MAX_VALUE
        var y0 = Double.MAX_VALUE
        var y1 = -Double.MAX_VALUE
        for (i in 0 until n) {
            x[i] = px[i] + 0.02 * (rng.nextDouble() - 0.5)
            y[i] = py[i] + 0.02 * (rng.nextDouble() - 0.5)
            x0 = min(x0, x[i]); x1 = max(x1, x[i])
            y0 = min(y0, y[i]); y1 = max(y1, y[i])
        }
        val s = 60 * max(x1 - x0, max(y1 - y0, 1.0))
        val cx = 0.5 * (x0 + x1)
        val cy = 0.5 * (y0 + y1)
        x[n] = cx - s; y[n] = cy - s
        x[n + 1] = cx + s; y[n + 1] = cy - s
        x[n + 2] = cx; y[n + 2] = cy + s
        // triangles: three points, the middle of their circle and its radius squared
        var cap = 8 * n + 64
        var t = IntArray(3 * cap)
        var ox = DoubleArray(cap)
        var oy = DoubleArray(cap)
        var or = DoubleArray(cap)
        var c = 0
        fun add(a: Int, b: Int, d: Int) {
            val ax = x[a]
            val ay = y[a]
            val bx = x[b] - ax
            val by = y[b] - ay
            val dx = x[d] - ax
            val dy = y[d] - ay
            val q = 2 * (bx * dy - by * dx)
            if (abs(q) < 1e-12) return
            val b2 = bx * bx + by * by
            val d2 = dx * dx + dy * dy
            val ux = (dy * b2 - by * d2) / q
            val uy = (bx * d2 - dx * b2) / q
            if (c == cap) {
                cap *= 2
                t = t.copyOf(3 * cap)
                ox = ox.copyOf(cap)
                oy = oy.copyOf(cap)
                or = or.copyOf(cap)
            }
            t[3 * c] = a
            t[3 * c + 1] = b
            t[3 * c + 2] = d
            ox[c] = ax + ux
            oy[c] = ay + uy
            or[c] = ux * ux + uy * uy
            c++
        }
        add(n, n + 1, n + 2)
        var hole = IntArray(256)
        for (p in 0 until n) {
            // the triangles whose circle the new point is in make a hole; it is joined to the hole's border
            var hn = 0
            var i = 0
            while (i < c) {
                val dx = x[p] - ox[i]
                val dy = y[p] - oy[i]
                if (dx * dx + dy * dy < or[i]) {
                    if (hn + 6 > hole.size) hole = hole.copyOf(2 * hole.size)
                    for (j in 0..2) {
                        hole[hn++] = t[3 * i + j]
                        hole[hn++] = t[3 * i + (j + 1) % 3]
                    }
                    c--
                    t[3 * i] = t[3 * c]
                    t[3 * i + 1] = t[3 * c + 1]
                    t[3 * i + 2] = t[3 * c + 2]
                    ox[i] = ox[c]
                    oy[i] = oy[c]
                    or[i] = or[c]
                } else i++
            }
            var e = 0
            while (e < hn) {
                val a = hole[e]
                val b = hole[e + 1]
                var twice = false
                var f = 0
                while (f < hn) {
                    if (f != e && ((hole[f] == a && hole[f + 1] == b) || (hole[f] == b && hole[f + 1] == a))) {
                        twice = true
                        break
                    }
                    f += 2
                }
                if (!twice) add(a, b, p)
                e += 2
            }
        }
        val out = IntArray(3 * c)
        var m = 0
        for (i in 0 until c) {
            if (t[3 * i] >= n || t[3 * i + 1] >= n || t[3 * i + 2] >= n) continue
            out[m++] = t[3 * i]
            out[m++] = t[3 * i + 1]
            out[m++] = t[3 * i + 2]
        }
        return out.copyOf(m)
    }
}
