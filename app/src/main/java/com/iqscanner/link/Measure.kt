package com.iqscanner.link

import org.json.JSONArray
import org.json.JSONObject
import java.util.Arrays
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * Measuring on a 3D scan (1.2.0): the PC's measuring tools, with the PC's names.
 *
 * Plain Kotlin without Android in it (checked on a computer: MeasureTest); the fingers, the
 * lines and the labels are in ScanViewer.  A scan's points are in metres, x right, y up
 * and z towards the viewer, turned so that its floor or ground lies level (Measurer.level).
 */

enum class Tool(val id: String, val title: String, /** Points it takes (at least, when `open`). */ val need: Int,
                /** Takes as many points as are tapped, until Done. */ val open: Boolean) {
    DISTANCE("distance", "Distance", 2, false),
    PATH("path", "Path", 2, true),
    ANGLE("angle", "Angle", 3, false),
    COORDINATE("coordinate", "Coordinate", 1, false),
    RADIUS("radius", "Radius / Diameter", 3, false),
    PLANE("plane", "Point to plane", 4, false),
    BOX("box", "Bounding box", 0, false),
    AREA("area", "Area", 3, true),
    VOLUME("volume", "Volume", 3, true);

    /** What to do next, with n points placed. */
    fun ask(n: Int): String = when (this) {
        DISTANCE -> if (n == 0) "Tap the first point" else "Tap the second point"
        PATH -> if (n < 2) "Tap the points along the way" else "Tap the next point, or Done"
        ANGLE -> arrayOf("Tap a point on the first side", "Tap the corner", "Tap a point on the second side")[min(n, 2)]
        COORDINATE -> "Tap a point"
        RADIUS -> "Tap three points on the rim (${min(n + 1, 3)} of 3)"
        PLANE -> if (n < 3) "Tap three points on a flat surface (${n + 1} of 3)" else "Tap the point to measure from that surface"
        BOX -> "The size of the whole scan"
        AREA -> if (n < 3) "Tap the corners around the area" else "Tap the next corner, or Done"
        VOLUME -> if (n < 3) "From above: tap the ground around the pile, pit or building" else "Tap the next corner, or Done"
    }

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** The unit lengths are shown in; areas and volumes follow it. */
enum class ShowUnit(val id: String, val label: String) {
    AUTO("auto", "Auto"), M("m", "m"), CM("cm", "cm"), MM("mm", "mm"), FT("ft", "ft"), IN("in", "in");

    fun next() = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** Numbers as people read them. */
class Units(val unit: ShowUnit = ShowUnit.AUTO) {
    private fun f(pattern: String, v: Double): String {
        val s = pattern.format(Locale.ROOT, v)
        return if (s.startsWith("-") && s.none { it in '1'..'9' }) s.substring(1) else s         // no "-0.00"
    }

    fun length(m: Double): String {
        if (!m.isFinite()) return "–"
        val a = abs(m)
        return when (unit) {
            ShowUnit.AUTO -> if (a < 0.9995) f("%.1f cm", m * 100) else if (a < 100) f("%.2f m", m) else f("%,.1f m", m)
            ShowUnit.M -> if (a < 10) f("%.3f m", m) else f("%,.2f m", m)
            ShowUnit.CM -> f("%,.1f cm", m * 100)
            ShowUnit.MM -> f("%,.0f mm", m * 1000)
            ShowUnit.FT -> f("%,.2f ft", m / FOOT)
            ShowUnit.IN -> f("%,.1f in", m / INCH)
        }
    }

    fun area(m2: Double): String {
        if (!m2.isFinite()) return "–"
        if (unit == ShowUnit.FT || unit == ShowUnit.IN) {
            val ft = m2 / (FOOT * FOOT)
            return when {
                unit == ShowUnit.IN && ft < 1 -> f("%.1f in²", m2 / (INCH * INCH))
                ft < 1000 -> f("%.2f ft²", ft)
                ft < 43_560 -> f("%,.0f ft²", ft)
                else -> f("%,.0f ft²", ft) + f(" (%.2f acres)", ft / 43_560)
            }
        }
        return when {
            m2 < 0.0995 -> f("%.0f cm²", m2 * 1e4)
            m2 < 1000 -> f("%.2f m²", m2)
            m2 < 10_000 -> f("%,.1f m²", m2)
            else -> f("%,.0f m²", m2) + f(" (%.3f ha)", m2 / 1e4)
        }
    }

    fun volume(m3: Double): String {
        if (!m3.isFinite()) return "–"
        if (unit == ShowUnit.FT || unit == ShowUnit.IN) {
            val ft = m3 / (FOOT * FOOT * FOOT)
            return if (abs(ft) < 1 && unit == ShowUnit.IN) f("%.1f in³", m3 / (INCH * INCH * INCH))
            else if (abs(ft) < 1000) f("%.2f ft³", ft) else f("%,.0f ft³", ft)
        }
        return if (abs(m3) < 0.0995) f("%.1f L", m3 * 1000) else if (abs(m3) < 1000) f("%.2f m³", m3) else f("%,.0f m³", m3)
    }

    fun show(x: Fact): String = when (x.what) {
        What.LENGTH -> length(x.value)
        What.AREA -> area(x.value)
        What.VOLUME -> volume(x.value)
        What.ANGLE -> f("%.1f°", x.value)
        What.PERCENT -> f("%.0f %%", x.value)
        What.SLOPE -> f("%.1f %%", x.value)
        What.COUNT -> f("%,.0f", x.value)
    }

    companion object {
        const val FOOT = 0.3048
        const val INCH = 0.0254
    }
}

enum class What { LENGTH, AREA, VOLUME, ANGLE, PERCENT, SLOPE, COUNT }

/** One figure of a measurement. */
class Fact(val name: String, val value: Double, val what: What)

/** A measurement: the points it was made with and what came out (the first figure is the one it is for). */
class Measured(val tool: Tool, val points: List<V3>, val facts: List<Fact>,
               /** More to draw: pairs of points. */ val lines: List<V3> = emptyList(),
               /** Where its label is. */ val at: V3,
               /** Something to know about the figure. */ val note: String = "",
               /** A path back to its start. */ val closed: Boolean = false,
               /** A volume up to the ceiling. */ val room: Boolean = false) {

    val value: Double get() = facts[0].value

    fun fact(name: String): Double = facts.firstOrNull { it.name == name }?.value ?: Double.NaN

    /** The figure on its label. */
    fun text(u: Units): String = when (tool) {
        Tool.COORDINATE -> facts.joinToString("  ") { "${it.name} ${u.show(it)}" }
        Tool.RADIUS -> "R ${u.show(facts[0])}  ·  Ø ${u.show(facts[1])}"
        Tool.BOX -> facts.take(3).joinToString(" × ") { u.show(it) }
        else -> u.show(facts[0])
    }
}

/** The measuring, on the points of a scan (x y z in turn). */
class Measurer(private val xyz: FloatArray, private val n: Int = xyz.size / 3) {

    /** The lowest ground (1 % of the points lie lower: strays): what heights are counted from. */
    val ground: Double by lazy { percentile(1, 0.01) }

    /** The view's turn that has the scan's walls upright and level in a view from above (radians). */
    val wallsYaw: Double by lazy { -Math.toRadians(walls().second) }

    /** Works a tool out from its points; null when they do not make one (too few, all on one line). */
    fun make(tool: Tool, p: List<V3>, closed: Boolean = false, room: Boolean = false): Measured? {
        if (p.size < tool.need) return null
        return when (tool) {
            Tool.DISTANCE -> distance(p[0], p[1])
            Tool.PATH -> path(p, closed && p.size > 2)
            Tool.ANGLE -> angle(p[0], p[1], p[2])
            Tool.COORDINATE -> coordinate(p[0])
            Tool.RADIUS -> radius(p.take(3))
            Tool.PLANE -> plane(p.take(3), p[3])
            Tool.BOX -> box()
            Tool.AREA -> area(p)
            Tool.VOLUME -> volume(p, room)
        }
    }

    private fun distance(a: V3, b: V3): Measured {
        val d = b - a
        val flat = sqrt(d.x * d.x + d.z * d.z)
        val facts = arrayListOf(Fact("Length", d.length(), What.LENGTH), Fact("Horizontal", flat, What.LENGTH),
            Fact("Vertical", abs(d.y), What.LENGTH))
        if (flat > 1e-6 && abs(d.y) / flat < 20) facts.add(Fact("Slope", abs(d.y) / flat * 100, What.SLOPE))
        return Measured(Tool.DISTANCE, listOf(a, b), facts, at = (a + b) * 0.5)
    }

    private fun path(p: List<V3>, closed: Boolean): Measured {
        val parts = (1 until p.size).map { (p[it] - p[it - 1]).length() } +
            if (closed) listOf((p[0] - p.last()).length()) else emptyList()
        val facts = arrayListOf(Fact("Total length", parts.sum(), What.LENGTH), Fact("Points", p.size.toDouble(), What.COUNT))
        parts.forEachIndexed { i, l -> facts.add(Fact("Segment ${i + 1}", l, What.LENGTH)) }
        return Measured(Tool.PATH, p, facts, at = (p[p.size - 1] + p[p.size - 2]) * 0.5, closed = closed)
    }

    private fun angle(a: V3, corner: V3, b: V3): Measured? {
        val u = a - corner
        val w = b - corner
        val lu = u.length()
        val lw = w.length()
        if (lu < 1e-6 || lw < 1e-6) return null
        val deg = angleDeg(u, w)
        // an arc between the arms, a third of the shorter one out
        val r = 0.35 * min(lu, lw)
        val e1 = u.unit()
        val across = w - e1 * w.dot(e1)
        val e2 = if (across.length() > 1e-9) across.unit() else V3.UP
        val arc = ArrayList<V3>()
        val steps = max(2, (deg / 6).toInt())
        fun on(k: Int): V3 = Math.toRadians(deg * k / steps).let { t -> corner + e1 * (r * cos(t)) + e2 * (r * sin(t)) }
        for (k in 0 until steps) {
            arc.add(on(k))
            arc.add(on(k + 1))
        }
        val half = Math.toRadians(deg / 2)
        return Measured(Tool.ANGLE, listOf(a, corner, b), listOf(Fact("Angle", deg, What.ANGLE),
            Fact("Supplement", 180 - deg, What.ANGLE), Fact("Arm 1", lu, What.LENGTH), Fact("Arm 2", lw, What.LENGTH)),
            arc, corner + e1 * (1.4 * r * cos(half)) + e2 * (1.4 * r * sin(half)))
    }

    /** X and Y from the middle of the scan, Z above its lowest ground (the PC's axes: Z up). */
    private fun coordinate(p: V3) = Measured(Tool.COORDINATE, listOf(p), listOf(Fact("X", p.x, What.LENGTH),
        Fact("Y", -p.z, What.LENGTH), Fact("Z", p.y - ground, What.LENGTH)), at = p,
        note = "From the middle of the scan; Z above its lowest ground")

    private fun radius(p: List<V3>): Measured? {
        val a = p[0]
        val u = p[1] - a
        val v = p[2] - a
        val w = u.cross(v)
        val w2 = w.dot(w)
        if (w2 < 1e-6 * u.dot(u) * v.dot(v) || w2 <= 0.0) return null          // on one line
        val c = a + (v.cross(w) * u.dot(u) + w.cross(u) * v.dot(v)) * (1.0 / (2 * w2))
        val r = (c - a).length()
        val e1 = (a - c).unit()
        val e2 = w.unit().cross(e1)
        val ring = ArrayList<V3>()
        fun on(k: Int): V3 = (2 * Math.PI * k / 64).let { t -> c + e1 * (r * cos(t)) + e2 * (r * sin(t)) }
        for (k in 0 until 64) {
            ring.add(on(k))
            ring.add(on(k + 1))
        }
        ring.add(c)
        ring.add(a)
        return Measured(Tool.RADIUS, p, listOf(Fact("Radius", r, What.LENGTH), Fact("Diameter", 2 * r, What.LENGTH),
            Fact("Circumference", 2 * Math.PI * r, What.LENGTH), Fact("Disc area", Math.PI * r * r, What.AREA)), ring, c)
    }

    private fun plane(on: List<V3>, q: V3): Measured? {
        val (c, nrm) = steady(on) ?: return null
        val d = (q - c).dot(nrm)
        val foot = q - nrm * d
        val tilt = angleDeg(nrm, V3.UP).let { min(it, 180 - it) }
        return Measured(Tool.PLANE, on + q, listOf(Fact("Distance", abs(d), What.LENGTH), Fact("Surface tilted", tilt, What.ANGLE)),
            listOf(on[0], on[1], on[1], on[2], on[2], on[0], q, foot), (q + foot) * 0.5, "Square to the surface")
    }

    // ------------------------------------------------------------------ surfaces
    /**
     * The plane through points tapped on a surface: a single scan point is off by the scan's
     * noise (a centimetre under a whole pile is a lot), so each one counts as the middle of the
     * points around it.  (Its point, its direction); null when they lie on one line.
     */
    private fun steady(p: List<V3>): Pair<V3, V3>? {
        val (_, nrm) = fitPlane(p) ?: return null
        val span = p.maxOf { a -> p.maxOf { b -> (a - b).length() } }
        return fitPlane(p.map { it + nrm * middle(it, nrm, 0.04 * span) })
    }

    /** How far, along `nrm`, the surface around p lies from p itself (the median of up to a few hundred points). */
    private fun middle(p: V3, nrm: V3, most: Double): Double {
        var r = most / 8
        while (true) {
            var c = 0
            var h = FloatArray(256)
            for (i in 0 until n) {
                val x = xyz[3 * i] - p.x
                if (abs(x) > r) continue
                val y = xyz[3 * i + 1] - p.y
                if (abs(y) > r) continue
                val z = xyz[3 * i + 2] - p.z
                if (x * x + y * y + z * z > r * r) continue
                if (c == h.size) h = h.copyOf(2 * c)
                h[c++] = (x * nrm.x + y * nrm.y + z * nrm.z).toFloat()
            }
            if (c >= 25 || r >= most) {
                if (c < 5) return 0.0
                Arrays.sort(h, 0, c)
                return h[c / 2].toDouble()
            }
            r *= 1.6
        }
    }

    /** Which of several layers over one spot (a floor, a table, a ceiling) is meant. */
    private enum class Layer { LOWEST, HIGHEST, NEAREST }

    private class Grid(val x0: Double, val y0: Double, val h: Double, val nx: Int, val ny: Int) {
        /** How much of each cell lies inside the outline (0 to 1), and the surface's height there. */
        val share = FloatArray(nx * ny)
        val z = FloatArray(nx * ny) { Float.NaN }
        var covered = 0.0                                  // the share of the outline that has points
        var points = 0
    }

    private fun flat(px: DoubleArray, py: DoubleArray): Double {
        var a = 0.0
        for (i in px.indices) {
            val j = (i + 1) % px.size
            a += px[i] * py[j] - px[j] * py[i]
        }
        return abs(a) / 2
    }

    private fun inside(px: DoubleArray, py: DoubleArray, x: Double, y: Double): Boolean {
        var c = false
        var j = px.size - 1
        for (i in px.indices) {
            if ((py[i] > y) != (py[j] > y) && x < (px[j] - px[i]) * (y - py[i]) / (py[j] - py[i]) + px[i]) c = !c
            j = i
        }
        return c
    }

    /**
     * The surface inside an outline, as heights on a grid: `o` its origin, `u` and `v` its
     * directions, `up` its height's; points farther than `reach` from it do not count.
     */
    private fun heights(corners: List<V3>, o: V3, u: V3, v: V3, up: V3, reach: Double, layer: Layer): Grid? {
        val px = DoubleArray(corners.size) { (corners[it] - o).dot(u) }
        val py = DoubleArray(corners.size) { (corners[it] - o).dot(v) }
        val ax = px.min()
        val bx = px.max()
        val ay = py.min()
        val by = py.max()
        val span = max(bx - ax, by - ay)
        if (span < 1e-6) return null
        var size = 4096
        var gx = FloatArray(size)
        var gy = FloatArray(size)
        var gz = FloatArray(size)
        var m = 0
        for (i in 0 until n) {
            val x = xyz[3 * i] - o.x
            val y = xyz[3 * i + 1] - o.y
            val z = xyz[3 * i + 2] - o.z
            val a = x * u.x + y * u.y + z * u.z
            if (a < ax || a > bx) continue
            val b = x * v.x + y * v.y + z * v.z
            if (b < ay || b > by) continue
            val c = x * up.x + y * up.y + z * up.z
            if (abs(c) > reach || !inside(px, py, a, b)) continue
            if (m == size) {
                size *= 2
                gx = gx.copyOf(size)
                gy = gy.copyOf(size)
                gz = gz.copyOf(size)
            }
            gx[m] = a.toFloat()
            gy[m] = b.toFloat()
            gz[m++] = c.toFloat()
        }
        if (m < 12) return null
        // cells of twenty points or so: the noise of single points evens out
        val h = (4.5 * sqrt(flat(px, py) / m)).coerceIn(span / 110, span / 8)
        val g = Grid(ax - h, ay - h, h, ceil((bx - ax) / h).toInt() + 2, ceil((by - ay) / h).toInt() + 2)
        val nx = g.nx
        val ny = g.ny
        g.points = m
        for (j in 0 until ny) for (i in 0 until nx) {
            var c = 0
            for (sy in 0..3) for (sx in 0..3) {
                if (inside(px, py, g.x0 + (i + (sx + 0.5) / 4) * h, g.y0 + (j + (sy + 0.5) / 4) * h)) c++
            }
            g.share[j * nx + i] = c / 16f
        }
        // the points of each cell, sorted by height
        val at = IntArray(nx * ny + 1)
        val cell = IntArray(m) { i ->
            ((gy[i] - g.y0) / h).toInt().coerceIn(0, ny - 1) * nx + ((gx[i] - g.x0) / h).toInt().coerceIn(0, nx - 1)
        }
        for (c in cell) at[c + 1]++
        for (c in 0 until nx * ny) at[c + 1] += at[c]
        val pos = at.copyOf()
        val sorted = FloatArray(m)
        for (i in 0 until m) sorted[pos[cell[i]]++] = gz[i]
        val gap = max(0.25, 3 * h)                         // nothing over this height: another layer begins
        for (c in 0 until nx * ny) {
            val a = at[c]
            val b = at[c + 1]
            if (b == a) continue
            Arrays.sort(sorted, a, b)
            g.z[c] = pickLayer(sorted, a, b, gap, layer)
        }
        settle(g, sorted, at, gap)
        if (layer == Layer.HIGHEST) {
            // a room's ceiling is never scanned everywhere: where only the floor or a table was, the
            // ceiling around it goes on
            val tops = g.z.filter { !it.isNaN() }.sorted()
            if (tops.isNotEmpty()) {
                val high = tops[(0.8 * (tops.size - 1)).toInt()]
                for (c in g.z.indices) if (g.z[c] < 0.5f * high) g.z[c] = Float.NaN
            }
        }
        var have = 0.0
        var all = 0.0
        for (c in 0 until nx * ny) {
            all += g.share[c]
            if (!g.z[c].isNaN()) have += g.share[c]
        }
        g.covered = if (all > 0) have / all else 0.0
        bridge(g)
        return g
    }

    private fun mid(s: FloatArray, lo: Int, hi: Int): Float {
        val k = hi - lo
        return if (k % 2 == 1) s[lo + k / 2] else 0.5f * (s[lo + k / 2 - 1] + s[lo + k / 2])
    }

    /** The middle height of one layer of a cell's points (sorted, from a up to b). */
    private fun pickLayer(s: FloatArray, a: Int, b: Int, gap: Double, layer: Layer): Float {
        val least = max(2, (b - a) / 12)                   // (a stray point or two is no layer)
        var best = Float.NaN
        var lo = a
        for (i in a + 1..b) {
            if (i < b && s[i] - s[i - 1] <= gap) continue
            if (i - lo >= least || b - a < 3) {
                val z = mid(s, lo, i)
                when (layer) {
                    Layer.LOWEST -> if (best.isNaN()) best = z
                    Layer.HIGHEST -> best = z
                    Layer.NEAREST -> if (best.isNaN() || abs(z) < abs(best)) best = z
                }
            }
            lo = i
        }
        return if (best.isNaN()) mid(s, a, b) else best
    }

    /**
     * A single cell on another layer than the ones all around it (hardly a point of theirs fell into
     * it, so the wall behind or the roof above was taken) goes back to theirs, or counts as a gap.
     */
    private fun settle(g: Grid, sorted: FloatArray, at: IntArray, gap: Double) {
        val old = g.z.copyOf()
        val near = FloatArray(8)
        for (j in 0 until g.ny) for (i in 0 until g.nx) {
            val c = j * g.nx + i
            if (old[c].isNaN()) continue
            var k = 0
            for (y in max(0, j - 1)..min(g.ny - 1, j + 1)) for (x in max(0, i - 1)..min(g.nx - 1, i + 1)) {
                val q = old[y * g.nx + x]
                if ((x != i || y != j) && !q.isNaN()) near[k++] = q
            }
            if (k < 4) continue
            Arrays.sort(near, 0, k)
            val around = mid(near, 0, k)
            if (abs(old[c] - around) <= gap || (0 until k).count { abs(near[it] - around) <= gap } < 0.75 * k) continue
            var best = Float.NaN
            var lo = at[c]
            for (e in at[c] + 1..at[c + 1]) {
                if (e < at[c + 1] && sorted[e] - sorted[e - 1] <= gap) continue
                val z = mid(sorted, lo, e)
                if (abs(z - around) <= gap && (best.isNaN() || abs(z - around) < abs(best - around))) best = z
                lo = e
            }
            g.z[c] = best
        }
    }

    /** Cells without points take the mean height of the ones around them, from the edges of a gap inwards. */
    private fun bridge(g: Grid) {
        var left = g.z.count { it.isNaN() }
        while (left > 0) {
            val old = g.z.copyOf()
            var did = 0
            for (j in 0 until g.ny) for (i in 0 until g.nx) {
                val c = j * g.nx + i
                if (!old[c].isNaN()) continue
                var s = 0f
                var k = 0
                for (y in max(0, j - 1)..min(g.ny - 1, j + 1)) for (x in max(0, i - 1)..min(g.nx - 1, i + 1)) {
                    val q = old[y * g.nx + x]
                    if (!q.isNaN()) {
                        s += q
                        k++
                    }
                }
                if (k > 0) {
                    g.z[c] = s / k
                    did++
                }
            }
            if (did == 0) return
            left -= did
        }
    }

    /** Two directions square to `up` and to each other. */
    private fun across(up: V3): Pair<V3, V3> {
        val u = (if (abs(up.x) < 0.8) V3(1.0, 0.0, 0.0) else V3(0.0, 0.0, 1.0)).cross(up).unit()
        return u to up.cross(u).unit()
    }

    /** The surface inside an outline: along the scan, flat, and as seen from above. */
    private fun area(p: List<V3>): Measured? {
        val (c, nrm) = fitPlane(p) ?: return null
        val (u, v) = across(nrm)
        val px = DoubleArray(p.size) { (p[it] - c).dot(u) }
        val py = DoubleArray(p.size) { (p[it] - c).dot(v) }
        val flat = flat(px, py)
        val span = max(px.max() - px.min(), py.max() - py.min())
        if (flat < 1e-6 * span * span) return null
        val round = p.indices.sumOf { (p[(it + 1) % p.size] - p[it]).length() }
        val g = heights(p, c, u, v, nrm, 0.35 * span, Layer.NEAREST)
        var real = flat
        var note = "Too few scan points inside: the flat area is shown"
        if (g != null && g.covered >= 0.25) {
            // a sloping cell is larger than it looks from the front
            var s = 0.0
            var cells = 0.0
            for (j in 0 until g.ny) for (i in 0 until g.nx) {
                val k = g.share[j * g.nx + i].toDouble()
                if (k <= 0) continue
                val zx = slope(g, i, j, 1, 0)
                val zy = slope(g, i, j, 0, 1)
                s += k * sqrt(1 + zx * zx + zy * zy)
                cells += k
            }
            if (cells > 0) {
                real = flat * s / cells
                note = if (g.covered < 0.6) "Scan points on %.0f %% of it: the gaps are bridged".format(Locale.ROOT, 100 * g.covered) else ""
            }
        }
        val facts = arrayListOf(Fact("Surface area", real, What.AREA), Fact("Projected area", flat, What.AREA))
        val above = abs(nrm.dot(V3.UP)) * flat
        if (above > 0.02 * flat && above < 0.99 * flat) facts.add(Fact("Seen from above", above, What.AREA))
        facts.add(Fact("Perimeter", round, What.LENGTH))
        g?.let {
            facts.add(Fact("Scan points", it.points.toDouble(), What.COUNT))
            facts.add(Fact("Coverage", 100 * it.covered, What.PERCENT))
        }
        return Measured(Tool.AREA, p, facts, at = middleOf(p), note = note)
    }

    /** Over two cells each way: the noise of single cells is no slope. */
    private fun slope(g: Grid, i: Int, j: Int, di: Int, dj: Int): Double {
        val i0 = max(0, i - 2 * di)
        val j0 = max(0, j - 2 * dj)
        val i1 = min(g.nx - 1, i + 2 * di)
        val j1 = min(g.ny - 1, j + 2 * dj)
        val d = ((i1 - i0) + (j1 - j0)) * g.h
        val s = if (d > 0) (g.z[j1 * g.nx + i1] - g.z[j0 * g.nx + i0]) / d else 0.0
        return if (s.isFinite()) s else 0.0
    }

    /**
     * What stands on the ground inside an outline tapped around it, and what is missing below it: the
     * ground is the plane through the corners.  `room`: up to the highest layer (the ceiling)
     * instead of the lowest (a pile, also under a roof).
     */
    private fun volume(p: List<V3>, room: Boolean): Measured? {
        val (c, nrm0) = steady(p) ?: return null
        val nrm = if (nrm0.dot(V3.UP) < 0) nrm0 * -1.0 else nrm0
        val up = if (nrm.dot(V3.UP) > 0.7) V3.UP else nrm      // on the ground: upright; on a wall: square to it
        val (u, v) = across(up)
        val span = p.maxOf { a -> p.maxOf { b -> (a - b).length() } }
        val g = heights(p, c, u, v, up, max(span, 8.0), if (room) Layer.HIGHEST else Layer.LOWEST) ?: return null
        val nu = nrm.dot(u)
        val nv = nrm.dot(v)
        val nn = nrm.dot(up)
        var above = 0.0
        var below = 0.0
        var top = 0.0
        var deep = 0.0
        var cells = 0.0
        for (j in 0 until g.ny) for (i in 0 until g.nx) {
            val k = g.share[j * g.nx + i].toDouble()
            if (k <= 0) continue
            // over the ground right under the cell
            val d = g.z[j * g.nx + i] + (nu * (g.x0 + (i + 0.5) * g.h) + nv * (g.y0 + (j + 0.5) * g.h)) / nn
            if (!d.isFinite()) continue
            cells += k
            if (d > 0) above += k * d else below -= k * d
            top = max(top, d)
            deep = max(deep, -d)
        }
        if (cells <= 0) return null
        val cell = g.h * g.h
        above *= cell
        below *= cell
        val ground = cells * cell
        val pit = below > above && !room
        val facts = arrayListOf(Fact("Volume", if (pit) below else above, What.VOLUME))
        if (room) facts.add(Fact("Mean height", above / ground, What.LENGTH))
        else {
            facts.add(Fact("Above the ground", above, What.VOLUME))
            facts.add(Fact("Below the ground", below, What.VOLUME))
        }
        facts.add(if (pit) Fact("Deepest point", deep, What.LENGTH) else Fact("Highest point", top, What.LENGTH))
        facts.add(Fact("Ground area", ground, What.AREA))
        facts.add(Fact("Scan points", g.points.toDouble(), What.COUNT))
        facts.add(Fact("Coverage", 100 * g.covered, What.PERCENT))
        // the space it fills: the outline again at its top (or its bottom), and the uprights
        val lift = up * if (pit) -deep else top
        val lines = ArrayList<V3>()
        for (i in p.indices) {
            val a = p[i] + lift
            lines.add(p[i])
            lines.add(a)
            lines.add(a)
            lines.add(p[(i + 1) % p.size] + lift)
        }
        val off = p.maxOf { abs((it - c).dot(nrm)) }
        val note = when {
            off > 0.04 * span -> "The corners do not lie on one plane: are all of them on the ground? Drag them, best from above"
            g.covered < 0.6 -> "Scan points on %.0f %% of it: the gaps are bridged".format(Locale.ROOT, 100 * g.covered)
            else -> ""
        }
        return Measured(Tool.VOLUME, p, facts, lines, middleOf(p) + lift, note, room = room)
    }

    private fun middleOf(p: List<V3>): V3 = p.reduce { a, b -> a + b } * (1.0 / p.size)

    // ------------------------------------------------------------------ the whole scan
    /** A part of the scan's points from above, and how its walls run there (degrees from x to z). */
    private fun walls(): Pair<FloatArray, Double> {
        val step = max(1, n / 60_000)
        val m = (n + step - 1) / step
        val p = FloatArray(2 * m) { xyz[3 * (it / 2) * step + 2 * (it % 2)] }
        var best = Double.MAX_VALUE
        var turn = 0.0
        fun tryAt(deg: Double) {
            val r = Math.toRadians(deg)
            val (u0, u1) = range(p, cos(r), sin(r))
            val (v0, v1) = range(p, -sin(r), cos(r))
            val s = (u1 - u0) * (v1 - v0)
            if (s < best) {
                best = s
                turn = deg
            }
        }
        if (m > 1) {
            for (k in 0 until 30) tryAt(3.0 * k)
            val near = turn
            for (d in doubleArrayOf(-2.0, -1.0, 1.0, 2.0)) tryAt(near + d)
        }
        return p to turn
    }

    /** Where points seen from above begin and end in the direction (cs, sn). */
    private fun range(p: FloatArray, cs: Double, sn: Double): Pair<Double, Double> {
        val t = FloatArray(p.size / 2) { (p[2 * it] * cs + p[2 * it + 1] * sn).toFloat() }
        Arrays.sort(t)
        return ends(t)
    }

    /** The smallest upright box around the scan, turned along its walls. */
    private fun box(): Measured? {
        if (n < 10) return null
        val (p, turn) = walls()
        val step = max(1, n / 60_000)
        val m = p.size / 2
        val cs = cos(Math.toRadians(turn))
        val sn = sin(Math.toRadians(turn))
        val (u0, u1) = range(p, cs, sn)
        val (v0, v1) = range(p, -sn, cs)
        val (y0, y1) = ends(FloatArray(m) { xyz[3 * it * step + 1] }.also { it.sort() })
        fun at(u: Double, v: Double, y: Double) = V3(u * cs - v * sn, y, u * sn + v * cs)
        val f = listOf(u0 to v0, u1 to v0, u1 to v1, u0 to v1)
        val lines = ArrayList<V3>()
        for (k in 0..3) {
            val (a0, b0) = f[k]
            val (a1, b1) = f[(k + 1) % 4]
            for (y in doubleArrayOf(y0, y1)) {
                lines.add(at(a0, b0, y))
                lines.add(at(a1, b1, y))
            }
            lines.add(at(a0, b0, y0))
            lines.add(at(a0, b0, y1))
        }
        val l = max(u1 - u0, v1 - v0)
        val w = min(u1 - u0, v1 - v0)
        val h = y1 - y0
        return Measured(Tool.BOX, emptyList(), listOf(Fact("Length", l, What.LENGTH), Fact("Width", w, What.LENGTH),
            Fact("Height", h, What.LENGTH), Fact("Diagonal", sqrt(l * l + w * w + h * h), What.LENGTH),
            Fact("Ground area", l * w, What.AREA), Fact("Box volume", l * w * h, What.VOLUME)),
            lines, at((u0 + u1) / 2, (v0 + v1) / 2, y1))
    }

    /**
     * Where the scan begins and ends along one direction (all its points there, sorted): single points
     * floating outside do not count, and a wall at the end counts by its middle, not by its noise.
     */
    private fun ends(t: FloatArray): Pair<Double, Double> {
        val m = t.size
        val a = t[(0.02 * (m - 1)).toInt()].toDouble()
        val b = t[(0.98 * (m - 1)).toInt()].toDouble()
        val step = (b - a) / 120
        if (step <= 0) return a to b
        fun below(v: Double): Int {                        // how many points lie before v
            var lo = 0
            var hi = m
            while (lo < hi) {
                val c = (lo + hi) / 2
                if (t[c] < v) lo = c + 1 else hi = c
            }
            return lo
        }
        val usual = 0.96 * m / 120
        fun end(from: Double, s: Double): Double {
            fun many(x: Double) = abs(below(x + s) - below(x)).toDouble()      // in the step from x outwards
            var x = from
            while (many(x) >= 0.08 * usual || many(x + s) >= 0.08 * usual) x += s
            val wall = (1..3).maxByOrNull { many(x - it * s) }!!
            if (many(x - wall * s) > 4 * usual) {
                val c = x - (wall - 0.5) * s
                val p = below(c - 1.5 * step)
                val q = below(c + 1.5 * step)
                return t[(p + q) / 2].toDouble()
            }
            val p = below(min(x, x - s))
            val q = below(max(x, x - s))
            if (q <= p) return x
            return t[(if (s > 0) q - 1 - (0.03 * (q - p)).toInt() else p + (0.03 * (q - p)).toInt())].toDouble()
        }
        return end(a, -step) to end(b, step)
    }

    private fun percentile(axis: Int, q: Double): Double {
        if (n == 0) return 0.0
        val step = max(1, n / 100_000)
        val a = FloatArray((n + step - 1) / step) { xyz[3 * it * step + axis] }
        Arrays.sort(a)
        return a[(q * (a.size - 1)).toInt()].toDouble()
    }

    companion object {
        /** The plane the points lie closest to: (their middle, its direction); null when they lie on a line. */
        fun fitPlane(p: List<V3>): Pair<V3, V3>? {
            if (p.size < 3) return null
            var c = V3(0.0, 0.0, 0.0)
            for (q in p) c += q
            c *= 1.0 / p.size
            val m = DoubleArray(9)
            for (q in p) {
                val d = q - c
                m[0] += d.x * d.x
                m[1] += d.x * d.y
                m[2] += d.x * d.z
                m[4] += d.y * d.y
                m[5] += d.y * d.z
                m[8] += d.z * d.z
            }
            m[3] = m[1]
            m[6] = m[2]
            m[7] = m[5]
            val (w, v) = eigen3(m)
            var lo = 0
            for (i in 1..2) if (w[i] < w[lo]) lo = i
            if (w.sorted()[1] <= 1e-6 * w.max()) return null
            return c to V3(v[lo], v[3 + lo], v[6 + lo]).unit()
        }

        /** Eigenvalues and eigenvectors (columns) of a symmetric 3 x 3 matrix (Jacobi). */
        private fun eigen3(m: DoubleArray): Pair<DoubleArray, DoubleArray> {
            val a = m.copyOf()
            val v = Rot.identity()
            for (sweep in 0 until 40) {
                val off = a[1] * a[1] + a[2] * a[2] + a[5] * a[5]
                if (off <= 1e-30 * (a[0] * a[0] + a[4] * a[4] + a[8] * a[8])) break
                for (p in 0..1) for (q in p + 1..2) {
                    val apq = a[p * 3 + q]
                    if (abs(apq) < 1e-300) continue
                    val th = (a[q * 3 + q] - a[p * 3 + p]) / (2 * apq)
                    val t = (if (th >= 0) 1.0 else -1.0) / (abs(th) + sqrt(th * th + 1))
                    val c = 1 / sqrt(t * t + 1)
                    val s = t * c
                    fun turn(x: DoubleArray, i: Int, j: Int) {
                        val e = x[i]
                        val f = x[j]
                        x[i] = c * e - s * f
                        x[j] = s * e + c * f
                    }
                    for (k in 0..2) turn(a, k * 3 + p, k * 3 + q)
                    for (k in 0..2) turn(a, p * 3 + k, q * 3 + k)
                    for (k in 0..2) turn(v, k * 3 + p, k * 3 + q)
                }
            }
            return doubleArrayOf(a[0], a[4], a[8]) to v
        }

        /**
         * The turn that stands a scan upright: its floor or ground (the widest flat surface with
         * nothing below it) lies level afterwards, as the PC puts an imported scan on the floor.
         * A scan's own up is only how the scanner was held at its first view, often looking
         * down.  null: no such surface, or level already.
         */
        fun level(xyz: FloatArray, n: Int = xyz.size / 3, seed: Long = 5): DoubleArray? {
            if (n < 200) return null
            val rng = Random(seed)
            val m = min(6000, n)
            val px = DoubleArray(m)
            val py = DoubleArray(m)
            val pz = DoubleArray(m)
            for (i in 0 until m) {
                val k = if (m == n) i else rng.nextInt(n)
                px[i] = xyz[3 * k].toDouble()
                py[i] = xyz[3 * k + 1].toDouble()
                pz[i] = xyz[3 * k + 2].toDouble()
            }
            fun wide(a: DoubleArray) = a.copyOf().let { it.sort(); it[(0.98 * (m - 1)).toInt()] - it[(0.02 * (m - 1)).toInt()] }
            val size = max(max(wide(px), wide(py)), wide(pz))
            val thr = 0.006 * size
            var best = 0.0
            var bn = V3.UP
            var bd = 0.0
            for (it in 0 until 900) {
                val i = rng.nextInt(m)
                val j = rng.nextInt(m)
                val k = rng.nextInt(m)
                val a = V3(px[i], py[i], pz[i])
                val w = (V3(px[j], py[j], pz[j]) - a).cross(V3(px[k], py[k], pz[k]) - a)
                if (w.length() < 1e-9) continue
                var nr = w.unit()
                if (nr.y < 0) nr *= -1.0
                // the scanner looks ahead or down, rarely up, and is held straight
                if (nr.y < 0.34 || abs(nr.x) > 0.5 || nr.z < -0.45) continue
                val d = nr.dot(a)
                var on = 0
                var under = 0
                for (q in 0 until m) {
                    val e = nr.x * px[q] + nr.y * py[q] + nr.z * pz[q] - d
                    if (e < thr) if (e > -thr) on++ else under++
                }
                val steep = ((0.77 - nr.y) / 0.43).coerceIn(0.0, 1.0)      // 40 degrees: 0, 70: 1
                val s = on * (1 - 0.5 * steep) - 2.0 * under
                if (s > best) {
                    best = s
                    bn = nr
                    bd = d
                }
            }
            if (best < 0.05 * m) return null
            // the plane of all the points on it
            for (round in 0..1) {
                val on = ArrayList<V3>()
                for (q in 0 until m) if (abs(bn.x * px[q] + bn.y * py[q] + bn.z * pz[q] - bd) < thr) on.add(V3(px[q], py[q], pz[q]))
                val (c, f0) = fitPlane(on) ?: break
                val f = if (f0.y < 0) f0 * -1.0 else f0
                if (angleDeg(f, bn) > 6) break
                bn = f
                bd = f.dot(c)
            }
            val ang = acos(bn.y.coerceIn(-1.0, 1.0))
            if (ang < 1e-3) return null
            val ax = bn.cross(V3.UP).unit()
            return Rot.exp(doubleArrayOf(ax.x * ang, ax.y * ang, ax.z * ang))
        }

        /** The points turned by r, in place. */
        fun turn(xyz: FloatArray, n: Int, r: DoubleArray) {
            for (i in 0 until n) {
                val x = xyz[3 * i]
                val y = xyz[3 * i + 1]
                val z = xyz[3 * i + 2]
                xyz[3 * i] = (r[0] * x + r[1] * y + r[2] * z).toFloat()
                xyz[3 * i + 1] = (r[3] * x + r[4] * y + r[5] * z).toFloat()
                xyz[3 * i + 2] = (r[6] * x + r[7] * y + r[8] * z).toFloat()
            }
        }

        fun turn(p: V3, r: DoubleArray?) = if (r == null) p else V3(r[0] * p.x + r[1] * p.y + r[2] * p.z,
            r[3] * p.x + r[4] * p.y + r[5] * p.z, r[6] * p.x + r[7] * p.y + r[8] * p.z)

        /**
         * The scan point meant by a finger at (sx, sy) of a w x h view: of the points within `radius`
         * pixels of it the frontmost surface, and there the one closest to the finger.  `mvp`: the
         * view (column by column); -1: nothing there.
         */
        fun pick(xyz: FloatArray, n: Int, mvp: FloatArray, w: Int, h: Int, sx: Float, sy: Float, radius: Float): Int {
            var idx = IntArray(256)
            var off = FloatArray(256)
            var deep = FloatArray(256)
            var c = 0
            val r2 = radius * radius
            for (i in 0 until n) {
                val x = xyz[3 * i]
                val y = xyz[3 * i + 1]
                val z = xyz[3 * i + 2]
                val cw = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15]
                if (cw <= 1e-6f) continue
                val u = ((mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12]) / cw * 0.5f + 0.5f) * w - sx
                if (u > radius || u < -radius) continue
                val v = (0.5f - (mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13]) / cw * 0.5f) * h - sy
                val d = u * u + v * v
                if (d > r2) continue
                if (c == idx.size) {
                    idx = idx.copyOf(2 * c)
                    off = off.copyOf(2 * c)
                    deep = deep.copyOf(2 * c)
                }
                idx[c] = i
                off[c] = d
                deep[c++] = cw
            }
            if (c == 0) return -1
            // (a stray point floating in front is no surface: the depth a tenth of the way in)
            val s = deep.copyOf(c)
            Arrays.sort(s)
            val near = s[(0.1 * (c - 1)).toInt()] * 1.03f
            var best = -1
            for (k in 0 until c) if (deep[k] <= near && (best < 0 || off[k] < off[best])) best = k
            return if (best < 0) -1 else idx[best]
        }

        // -------------------------------------------------------------- kept with the scan
        /** `back`: the turn from here to the file's own axes (a later version may level it differently). */
        fun toJson(items: List<Measured>, n: Int, back: DoubleArray?): String {
            val a = JSONArray()
            for (m in items) {
                val ps = JSONArray()
                for (p in m.points) turn(p, back).let { ps.put(JSONArray().put(it.x).put(it.y).put(it.z)) }
                a.put(JSONObject().put("tool", m.tool.id).put("points", ps).put("closed", m.closed).put("room", m.room))
            }
            return JSONObject().put("v", 1).put("of", n).put("items", a).toString()
        }

        /** The measurements kept with a scan of n points, worked out again (none, when it was built anew since). */
        fun fromJson(text: String, on: Measurer, n: Int, to: DoubleArray?): List<Measured> {
            val out = ArrayList<Measured>()
            val o = try { JSONObject(text) } catch (_: Exception) { return out }
            if (o.optInt("of", -1) != n) return out
            val a = o.optJSONArray("items") ?: return out
            for (i in 0 until a.length()) {
                val e = a.optJSONObject(i) ?: continue
                val t = Tool.of(e.optString("tool")) ?: continue
                val ps = e.optJSONArray("points") ?: continue
                val p = ArrayList<V3>()
                for (k in 0 until ps.length()) {
                    val q = ps.optJSONArray(k) ?: continue
                    val v = V3(q.optDouble(0), q.optDouble(1), q.optDouble(2))
                    if (v.x.isFinite() && v.y.isFinite() && v.z.isFinite()) p.add(turn(v, to))
                }
                on.make(t, p, e.optBoolean("closed"), e.optBoolean("room"))?.let { out.add(it) }
            }
            return out
        }

        /** All of them as text, to send. */
        fun report(name: String, items: List<Measured>, u: Units): String = buildString {
            append("ISHTAR – measurements of ").append(name).append('\n')
            items.forEachIndexed { i, m ->
                append('\n').append(i + 1).append(". ").append(m.tool.title).append(": ").append(m.text(u)).append('\n')
                if (m.tool != Tool.COORDINATE) for (f in m.facts) {
                    append("    ").append(f.name).append(": ").append(u.show(f)).append('\n')
                }
                if (m.note.isNotEmpty()) append("    ").append(m.note).append('\n')
            }
        }
    }
}

/**
 * The 3D viewer's camera: looks at a point of the scan from a distance and turns around it.
 * The drawing, the labels and the picking all use this one.
 */
class ViewCam {
    var yaw = 0.6
    var pitch = 0.35
    var dist = 3.0
    var target = V3(0.0, 0.0, 0.0)
    var radius = 1.0

    /** The whole scan in view. */
    fun whole() {
        yaw = 0.6
        pitch = 0.35
        dist = radius * 2.6
        target = V3(0.0, 0.0, 0.0)
    }

    val right: V3 get() = V3(cos(yaw), 0.0, -sin(yaw))
    val up: V3 get() = V3(-sin(pitch) * sin(yaw), cos(pitch), -sin(pitch) * cos(yaw))

    /** From what it looks at to the eye. */
    val back: V3 get() = V3(cos(pitch) * sin(yaw), sin(pitch), cos(pitch) * cos(yaw))
    val eye: V3 get() = target + back * dist

    /** How much of the scene one pixel covers, at the distance of the target. */
    fun perPixel(h: Int) = 2 * dist * tan(Math.toRadians(FOV / 2)) / max(1, h)

    fun turn(dx: Double, dy: Double, side: Int) {
        val s = 3.2 / max(1, side)
        yaw -= dx * s
        pitch = (pitch + dy * s).coerceIn(-1.5, 1.5)
    }

    fun move(dx: Double, dy: Double, h: Int) {
        val k = perPixel(h)
        target = target - right * (dx * k) + up * (dy * k)
    }

    /** k > 1: closer.  What lies under (fx, fy), counted from the middle of the view, stays there. */
    fun zoom(k: Double, fx: Double, fy: Double, h: Int) {
        val a = perPixel(h)
        dist = (dist / k).coerceIn(radius * 0.02, radius * 20)
        val b = perPixel(h)
        target = target + right * (fx * (a - b)) - up * (fy * (a - b))
    }

    /** Turns around the depth of p from now on; nothing in the picture moves. */
    fun around(p: V3) {
        val e = eye
        val d = (e - p).dot(back)
        if (d < radius * 0.02 || d > radius * 20) return
        target = e - back * d
        dist = d
    }

    /** The view for OpenGL (column by column): what it puts where on the screen. */
    fun matrix(w: Int, h: Int, m: FloatArray = FloatArray(16)): FloatArray {
        val near = max(radius * 0.002, dist * 0.02)
        val far = (target.length() + dist + radius * 8)
        val fy = 1 / tan(Math.toRadians(FOV / 2))
        val fx = fy * h / max(1, w)
        val e = eye
        val r = right
        val u = up
        val b = back
        val v = arrayOf(doubleArrayOf(r.x, r.y, r.z, -r.dot(e)), doubleArrayOf(u.x, u.y, u.z, -u.dot(e)),
            doubleArrayOf(b.x, b.y, b.z, -b.dot(e)))
        val p10 = (far + near) / (near - far)
        val p14 = 2 * far * near / (near - far)
        for (c in 0..3) {
            m[4 * c] = (fx * v[0][c]).toFloat()
            m[4 * c + 1] = (fy * v[1][c]).toFloat()
            m[4 * c + 2] = (p10 * v[2][c] + if (c == 3) p14 else 0.0).toFloat()
            m[4 * c + 3] = (-v[2][c]).toFloat()
        }
        return m
    }

    companion object {
        const val FOV = 55.0

        /** Where a point shows in a w x h view: (x, y, depth); null behind the eye. */
        fun project(m: FloatArray, w: Int, h: Int, p: V3): FloatArray? {
            val cw = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]
            if (cw <= 1e-4) return null
            val x = (m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12]) / cw
            val y = (m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13]) / cw
            return floatArrayOf(((x * 0.5 + 0.5) * w).toFloat(), ((0.5 - y * 0.5) * h).toFloat(), cw.toFloat())
        }

        /** The view through a loupe: `zoom` times larger around (sx, sy), for a square `side` pixels wide. */
        fun loupe(m: FloatArray, w: Int, h: Int, sx: Float, sy: Float, side: Int, zoom: Float): FloatArray {
            val cx = 2 * sx / w - 1
            val cy = 1 - 2 * sy / h
            val kx = zoom * w / side
            val ky = zoom * h / side
            val o = m.copyOf()
            for (c in 0..3) {
                o[4 * c] = kx * (m[4 * c] - cx * m[4 * c + 3])
                o[4 * c + 1] = ky * (m[4 * c + 1] - cy * m[4 * c + 3])
            }
            return o
        }
    }
}
