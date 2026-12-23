package com.iqscanner.link

import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One view found in the live picture.
 *
 * `h` takes the view's pixels to the live picture's (both of the matcher's size).
 * `foot`: the share of the live picture that lies inside the view.  `parallax`: how far (a
 * share of the picture's width) things at another depth moved against the largest surface since
 * the view was taken: about 0 for a turn on the spot, more the further the scanner walked or
 * went around something; NaN: too few pairs to tell.  (ax, ay) -> (bx, by): the `n` pairs that agree, of `sight` points of
 * the view that should be in the live picture.  `narrow`: they all lie in a small part of what is in
 * sight of the view (a poster's edge at the side, a plain wall besides), around (cx, cy) in the
 * view: `h` says where that part is, and nothing about the rest.
 */
class ViewHit(@JvmField val id: Int, @JvmField val h: DoubleArray, @JvmField val foot: Double,
              @JvmField val parallax: Double, @JvmField val n: Int, @JvmField val sight: Int, @JvmField val ax: FloatArray,
              @JvmField val ay: FloatArray, @JvmField val bx: FloatArray, @JvmField val by: FloatArray,
              @JvmField val narrow: Boolean = false, @JvmField val cx: Double = 0.0, @JvmField val cy: Double = 0.0)

/**
 * Finds the views already taken in the live picture by what they show, wherever they are:
 * the PC's way (scanner/pose_assist.py, KeyframeMap): points matched by their looks, the
 * motion most of them share, and what moves differently.  Nothing has to be known about
 * where the scanner is, so after looking away (or losing track) a view is found exactly
 * where it is again.
 *
 * Works on a copy of the picture about 640 pixels wide, on a thread of its own, a few times a
 * second; the tracker (VisualTracker) follows the picture in between.
 */
class ViewMatcher(val w: Int, val h: Int) {
    private class View(val id: Int, val f: Features, val tiny: FloatArray)

    private val finder = FeatureFinder(w, h)
    private val views = LinkedHashMap<Int, View>()
    private val rng = Random(5)
    private val area = w.toDouble() * h
    private var qa = IntArray(1024)
    private var qb = IntArray(1024)

    /** The live picture's points and thumbnail, of the last `look`. */
    private var live: Features? = null
    private var liveTiny = FloatArray(0)

    val size: Int get() = views.size
    /** How many points the live picture has (few: a blur, a plain wall). */
    val livePoints: Int get() = live?.n ?: 0

    fun clear() = views.clear()

    fun has(id: Int) = views.containsKey(id)

    /** The picture looked at last becomes view `id`; its points (for the live grid). */
    fun add(id: Int): Features? {
        val f = live ?: return null
        views[id] = View(id, f, liveTiny)
        while (views.size > MAX_VIEWS) views.remove(views.keys.first())
        return f
    }

    /** Take in the live picture; then `find` looks for views in it. */
    fun look(gray: ByteArray) {
        live = finder.find(gray)
        liveTiny = tinyOf(gray)
    }

    /** The k views whose thumbnails look most like the live picture. */
    fun lookalikes(k: Int): List<Int> {
        if (views.isEmpty()) return emptyList()
        return views.values.map { v ->
            var s = 0f
            for (i in liveTiny.indices) s += v.tiny[i] * liveTiny[i]
            v.id to s
        }.sortedByDescending { it.second }.take(k).map { it.first }
    }

    /** View `id` in the live picture, or null when it is not (clearly) there. */
    fun find(id: Int): ViewHit? {
        val v = views[id] ?: return null
        val l = live ?: return null
        if (qa.size < l.n + v.f.n) {
            qa = IntArray(l.n + v.f.n)
            qb = IntArray(l.n + v.f.n)
        }
        val n = FeatureMatch.match(l, v.f, qa, qb)
        if (n < MIN_MATCHES) return null
        val ax = FloatArray(n) { v.f.x[qb[it]] }
        val ay = FloatArray(n) { v.f.y[qb[it]] }
        val bx = FloatArray(n) { l.x[qa[it]] }
        val by = FloatArray(n) { l.y[qa[it]] }
        return compare(id, v.f, ax, ay, bx, by, n)
    }

    /** The PC's comparison of a view with the live picture from their matched points. */
    private fun compare(id: Int, view: Features, ax: FloatArray, ay: FloatArray, bx: FloatArray, by: FloatArray,
                        n: Int): ViewHit? {
        val all = IntArray(n) { it }
        // 1) the motion most pairs share, loosely: a shift, a turn and one scale (it takes two
        //    pairs to guess it, so it is found even when most pairs are wrong)
        val inl = BooleanArray(n)
        val m = similarity(ax, ay, bx, by, all, n, LOOSE * w, 500, inl) ?: return null
        var c = inl.count { it }
        if (c < MIN_INLIERS) return null
        // 2) tightened to one plane (or a turn on the spot)
        val sub = IntArray(c)
        c = 0
        for (i in 0 until n) if (inl[i]) sub[c++] = i
        val sax = FloatArray(c) { ax[sub[it]] }
        val say = FloatArray(c) { ay[sub[it]] }
        val sbx = FloatArray(c) { bx[sub[it]] }
        val sby = FloatArray(c) { by[sub[it]] }
        val idx = IntArray(c)
        val fit = Homog.ransac(sax, say, sbx, sby, c, TIGHT * w, 160, rng, idx)
        var plane: DoubleArray? = null
        if (fit != null && fit.inliers >= MIN_INLIERS) {
            plane = fit.h
            val k = Homog.inliers(fit.h, sax, say, sbx, sby, c, TIGHT * w, idx)
            inl.fill(false)
            for (j in 0 until k) inl[sub[idx[j]]] = true
        }
        // from a small part of the view the plane's eight numbers are a guess everywhere else (its
        // grid leaned over, off the wall): a shift, a turn and a scale instead
        val support = support(ax, ay, inl, n)
        var narrow = false
        if (plane != null && isNarrow(m, bx, by, inl, n)) {
            narrow = true
            val on = IntArray(n)
            var o = 0
            for (i in 0 until n) if (inl[i]) on[o++] = i
            similarity(ax, ay, bx, by, on, o, 2 * TIGHT * w, 80, BooleanArray(n))?.let {
                plane = doubleArrayOf(it[0], -it[1], it[2], it[1], it[0], it[3], 0.0, 0.0, 1.0)
            }
        }
        // 3) a second group that moves on its own: something at another depth.  How far it is from
        //    where the first group's motion would put it is the parallax.
        var parallax = 0.0
        val first = inl.count { it }
        val need = max(12, (0.15 * first).toInt())
        if (plane != null && n - first >= need) {
            val rest = IntArray(n - first)
            var r = 0
            for (i in 0 until n) if (!inl[i]) rest[r++] = i
            val in2 = BooleanArray(n)
            if (similarity(ax, ay, bx, by, rest, r, 2 * TIGHT * w, 300, in2) != null) {
                val k = in2.count { it }
                if (k >= need) {
                    val d = DoubleArray(k)
                    val q = DoubleArray(2)
                    var j = 0
                    for (i in 0 until n) if (in2[i]) {
                        d[j++] = if (Homog.map(plane!!, ax[i].toDouble(), ay[i].toDouble(), q)) hypot(q[0] - bx[i], q[1] - by[i])
                        else w.toDouble()
                        inl[i] = true
                    }
                    d.sort()
                    parallax = d[k / 2] / w
                }
            }
        }
        val scale = hypot(m[0], m[1])
        if (scale < 0.4 || scale > 2.5) return null
        val hs = doubleArrayOf(m[0], -m[1], m[2], m[1], m[0], m[3], 0.0, 0.0, 1.0)
        val quad = Homog.quad(hs, w, h) ?: return null
        val foot = Homog.overlap(quad, w, h) / area
        val k = inl.count { it }
        val oax = FloatArray(k)
        val oay = FloatArray(k)
        val obx = FloatArray(k)
        val oby = FloatArray(k)
        var j = 0
        for (i in 0 until n) if (inl[i]) {
            oax[j] = ax[i]
            oay[j] = ay[i]
            obx[j] = bx[i]
            oby[j] = by[i]
            j++
        }
        val best = plane ?: hs
        val q = DoubleArray(2)
        var sight = 0
        for (i in 0 until view.n) {
            if (Homog.map(best, view.x[i].toDouble(), view.y[i].toDouble(), q) && q[0] >= FeatureFinder.EDGE &&
                q[1] >= FeatureFinder.EDGE && q[0] < w - FeatureFinder.EDGE && q[1] < h - FeatureFinder.EDGE) sight++
        }
        // (a few pairs of many: hardly the same place, whatever the one group of them says)
        if (parallax == 0.0 && k < SURE_PAIRS && k < SURE_SHARE * sight) parallax = Double.NaN
        return ViewHit(id, best, foot, parallax, k, max(k, sight), oax, oay, obx, oby, narrow, support[0], support[1])
    }

    /** The middle of the points that agree, in the view. */
    private fun support(ax: FloatArray, ay: FloatArray, inl: BooleanArray, n: Int): DoubleArray {
        var x = 0.0
        var y = 0.0
        var k = 0
        for (i in 0 until n) if (inl[i]) {
            x += ax[i]
            y += ay[i]
            k++
        }
        return doubleArrayOf(x / max(1, k), y / max(1, k))
    }

    /** Do the points that agree lie in a part of what is in sight of the view (placed by m) less than half as wide
     *  or as high? */
    private fun isNarrow(m: DoubleArray, bx: FloatArray, by: FloatArray, inl: BooleanArray, n: Int): Boolean {
        val p = DoubleArray(5)
        for (i in 0 until n) if (inl[i]) tally(p, bx[i].toDouble(), by[i].toDouble())
        val q = DoubleArray(5)
        for (j in 0..8) for (i in 0..12) {
            val x = (i + 0.5) / 13 * w
            val y = (j + 0.5) / 9 * h
            val u = m[0] * x - m[1] * y + m[2]
            val v = m[1] * x + m[0] * y + m[3]
            if (u >= 0 && v >= 0 && u < w && v < h) tally(q, u, v)
        }
        if (q[0] < 6 || p[0] < 3) return false
        return width(p, 1) < NARROW * width(q, 1) || width(p, 2) < NARROW * width(q, 2)
    }

    private fun tally(s: DoubleArray, x: Double, y: Double) {
        s[0] += 1.0
        s[1] += x
        s[2] += y
        s[3] += x * x
        s[4] += y * y
    }

    private fun width(s: DoubleArray, a: Int): Double {
        val mean = s[a] / s[0]
        return sqrt(max(0.0, s[a + 2] / s[0] - mean * mean))
    }

    /**
     * b = s R a + t for most of the pairs which[0 until n] (RANSAC on two pairs, then least
     * squares): (s cos, s sin, tx, ty), the pairs within thr into `inl`; null when none.
     */
    private fun similarity(ax: FloatArray, ay: FloatArray, bx: FloatArray, by: FloatArray, which: IntArray, n: Int,
                           thr: Double, maxIters: Int, inl: BooleanArray): DoubleArray? {
        if (n < 4) return null
        val thr2 = (thr * thr).toFloat()
        var best = 0
        var bc = 0f
        var bs = 0f
        var bt = 0f
        var bu = 0f
        var iters = maxIters
        var it = 0
        while (it < iters) {
            it++
            val i = which[rng.nextInt(n)]
            val j = which[rng.nextInt(n)]
            val dx = ax[j] - ax[i]
            val dy = ay[j] - ay[i]
            val l = dx * dx + dy * dy
            if (l < 64f) continue
            val ex = bx[j] - bx[i]
            val ey = by[j] - by[i]
            val c = (dx * ex + dy * ey) / l
            val s = (dx * ey - dy * ex) / l
            val z = c * c + s * s
            if (z < 0.12f || z > 7f) continue
            val t = bx[i] - (c * ax[i] - s * ay[i])
            val u = by[i] - (s * ax[i] + c * ay[i])
            var k = 0
            for (q0 in 0 until n) {
                val q = which[q0]
                val rx = c * ax[q] - s * ay[q] + t - bx[q]
                val ry = s * ax[q] + c * ay[q] + u - by[q]
                if (rx * rx + ry * ry < thr2) k++
            }
            if (k > best) {
                best = k
                bc = c
                bs = s
                bt = t
                bu = u
                // enough tries to have met two right pairs with 99 % certainty
                val p = k.toDouble() / n
                val e = 1.0 - p * p
                iters = min(maxIters, if (e < 1e-6) it else (Math.log(0.01) / Math.log(e)).toInt() + 1)
            }
        }
        if (best < 4) return null
        val m = doubleArrayOf(bc.toDouble(), bs.toDouble(), bt.toDouble(), bu.toDouble())
        for (round in 0..2) {
            var k = 0
            var mx = 0.0
            var my = 0.0
            var nx = 0.0
            var ny = 0.0
            for (q0 in 0 until n) {
                val q = which[q0]
                val rx = m[0] * ax[q] - m[1] * ay[q] + m[2] - bx[q]
                val ry = m[1] * ax[q] + m[0] * ay[q] + m[3] - by[q]
                inl[q] = rx * rx + ry * ry < thr2
                if (inl[q]) {
                    k++
                    mx += ax[q]; my += ay[q]; nx += bx[q]; ny += by[q]
                }
            }
            if (k < 4) return null
            if (round == 2) break
            mx /= k; my /= k; nx /= k; ny /= k
            var a = 0.0
            var b = 0.0
            var d = 0.0
            for (q0 in 0 until n) {
                val q = which[q0]
                if (!inl[q]) continue
                val x = ax[q] - mx
                val y = ay[q] - my
                val u = bx[q] - nx
                val v = by[q] - ny
                a += x * u + y * v
                b += x * v - y * u
                d += x * x + y * y
            }
            if (d < 1e-6) return null
            m[0] = a / d
            m[1] = b / d
            m[2] = nx - (m[0] * mx - m[1] * my)
            m[3] = ny - (m[1] * mx + m[0] * my)
        }
        return m
    }

    /** The picture in 32 x 18 points, its mean taken out, of length 1. */
    private fun tinyOf(g: ByteArray): FloatArray {
        val out = FloatArray(TINY_W * TINY_H)
        for (ty in 0 until TINY_H) for (tx in 0 until TINY_W) {
            val x0 = tx * w / TINY_W
            val x1 = max(x0 + 1, (tx + 1) * w / TINY_W)
            val y0 = ty * h / TINY_H
            val y1 = max(y0 + 1, (ty + 1) * h / TINY_H)
            var s = 0
            var n = 0
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) {
                    s += g[y * w + x].toInt() and 255
                    n++
                    x += 2
                }
                y += 2
            }
            out[ty * TINY_W + tx] = s.toFloat() / n
        }
        val mean = out.average().toFloat()
        var l = 0f
        for (i in out.indices) {
            out[i] -= mean
            l += out[i] * out[i]
        }
        l = sqrt(l)
        if (l > 1e-6f) for (i in out.indices) out[i] /= l
        return out
    }

    companion object {
        const val SURE_PAIRS = 60               // this many pairs in one group, or this share of what is in
        const val SURE_SHARE = 0.35             // sight: nothing moved against anything else
        const val NARROW = 0.45                   // recognised in less than this share of what is in sight, each way
        const val MIN_MATCHES = 18
        const val MIN_INLIERS = 14
        const val LOOSE = 0.05                    // of the width: the first, loose fit
        const val TIGHT = 0.015                   // ... one plane's motion
        const val MAX_VIEWS = 400
        const val TINY_W = 32
        const val TINY_H = 18
    }
}
