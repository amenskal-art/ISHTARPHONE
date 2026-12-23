package com.iqscanner.link

import java.util.Random
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Points of one picture that can be told again in another picture of the same place, from
 * another angle or distance: where they are and what they look like (256 yes/no comparisons
 * of brightness around the point, four longs each).
 */
class Features(@JvmField val n: Int, @JvmField val x: FloatArray, @JvmField val y: FloatArray,
               @JvmField val d: LongArray)

/**
 * Finds the points (the PC uses OpenCV's ORB for it; this is the same method in plain Kotlin):
 * corners (FAST) at eight sizes of the picture, the best ones of every part of it (so they
 * are spread over walls, floor and things instead of piling up on one poster), each with the
 * direction its brightness leans to and its pattern of comparisons turned that way, so it
 * looks the same when the scanner is tilted.
 *
 * About 15 ms for a 640 x 360 picture on a phone.  Not to be shared between threads.
 */
class FeatureFinder(val w: Int, val h: Int, private val want: Int = 560) {
    private val levels: Int
    private val lw: IntArray
    private val lh: IntArray
    private val scale: FloatArray
    private val img: Array<ByteArray>                    // each size, as it is (corners, directions)
    private val soft: Array<ByteArray>                   // ... and softened (the comparisons)
    private val tmp = IntArray(w * h)
    private val score = FloatArray(w * h)                // corner strength, 0: none (one size at a time)
    private val row = IntArray(max(w, h) + 8)
    // candidates of all sizes
    private var cx = FloatArray(4096)
    private var cy = FloatArray(4096)
    private var cs = FloatArray(4096)
    private var cl = IntArray(4096)
    private var cn = 0

    init {
        val a = ArrayList<IntArray>()
        for (l in 0 until LEVELS) {
            val s = STEP.pow(l)
            val ww = (w / s).roundToInt()
            val hh = (h / s).roundToInt()
            if (ww < 4 * EDGE || hh < 3 * EDGE) break
            a.add(intArrayOf(ww, hh))
        }
        levels = a.size
        lw = IntArray(levels) { a[it][0] }
        lh = IntArray(levels) { a[it][1] }
        scale = FloatArray(levels) { w.toFloat() / lw[it] }
        img = Array(levels) { ByteArray(lw[it] * lh[it]) }
        soft = Array(levels) { ByteArray(lw[it] * lh[it]) }
    }

    /** The points of a gray picture (w x h, one byte a pixel). */
    fun find(gray: ByteArray): Features {
        gray.copyInto(img[0], 0, 0, w * h)
        for (l in 1 until levels) resize(img[l - 1], lw[l - 1], lh[l - 1], img[l], lw[l], lh[l])
        cn = 0
        for (l in 0 until levels) corners(l)
        // the strongest of every part of the picture
        val perCell = (want + CELLS_X * CELLS_Y - 1) / (CELLS_X * CELLS_Y)
        val order = (0 until cn).sortedByDescending { cs[it] }
        val taken = IntArray(CELLS_X * CELLS_Y)
        val pick = IntArray(min(cn, want))
        var n = 0
        for (pass in 0..1) {                             // (then the next best anywhere, up to `want`)
            for (i in order) {
                if (n >= pick.size) break
                if (cs[i] < 0f) continue
                val c = min(CELLS_Y - 1, (cy[i] * CELLS_Y / h).toInt()) * CELLS_X + min(CELLS_X - 1, (cx[i] * CELLS_X / w).toInt())
                if (pass == 0 && taken[c] >= perCell) continue
                if (pass == 1 && taken[c] >= 2 * perCell) continue
                taken[c]++
                cs[i] = -1f
                pick[n++] = i
            }
        }
        for (l in 0 until levels) soften(img[l], soft[l], lw[l], lh[l])
        val fx = FloatArray(n)
        val fy = FloatArray(n)
        val d = LongArray(4 * n)
        for (k in 0 until n) {
            val i = pick[k]
            fx[k] = cx[i]
            fy[k] = cy[i]
            describe(cl[i], cx[i], cy[i], d, 4 * k)
        }
        return Features(n, fx, fy, d)
    }

    // ------------------------------------------------------------ sizes
    private fun resize(a: ByteArray, aw: Int, ah: Int, b: ByteArray, bw: Int, bh: Int) {
        val sx = aw.toFloat() / bw
        val sy = ah.toFloat() / bh
        for (x in 0 until bw) {
            val u = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, aw - 1.001f)
            row[x] = (u * 256f).toInt()
        }
        for (y in 0 until bh) {
            val v = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, ah - 1.001f)
            val y0 = v.toInt()
            val fy = ((v - y0) * 256f).toInt()
            val r0 = y0 * aw
            val r1 = r0 + aw
            val o = y * bw
            for (x in 0 until bw) {
                val q = row[x]
                val x0 = q shr 8
                val fx = q and 255
                val p = (a[r0 + x0].toInt() and 255) * (256 - fx) + (a[r0 + x0 + 1].toInt() and 255) * fx
                val r = (a[r1 + x0].toInt() and 255) * (256 - fx) + (a[r1 + x0 + 1].toInt() and 255) * fx
                b[o + x] = ((p * (256 - fy) + r * fy + 32768) shr 16).toByte()
            }
        }
    }

    /** a softened by the weights 1 2 3 4 3 2 1 each way (about a Gaussian of 1.7 pixels). */
    private fun soften(a: ByteArray, b: ByteArray, ww: Int, hh: Int) {
        for (y in 0 until hh) {
            val r = y * ww
            for (x in 0 until ww) {
                tmp[r + x] = if (x in 3 until ww - 3) {
                    val i = r + x
                    (a[i - 3].toInt() and 255) + (a[i + 3].toInt() and 255) + 2 * ((a[i - 2].toInt() and 255) + (a[i + 2].toInt() and 255)) +
                        3 * ((a[i - 1].toInt() and 255) + (a[i + 1].toInt() and 255)) + 4 * (a[i].toInt() and 255)
                } else 16 * (a[r + x].toInt() and 255)
            }
        }
        for (y in 0 until hh) {
            val r = y * ww
            if (y < 3 || y >= hh - 3) {
                for (x in 0 until ww) b[r + x] = (tmp[r + x] shr 4).toByte()
                continue
            }
            for (x in 0 until ww) {
                val i = r + x
                b[i] = ((tmp[i - 3 * ww] + tmp[i + 3 * ww] + 2 * (tmp[i - 2 * ww] + tmp[i + 2 * ww]) +
                    3 * (tmp[i - ww] + tmp[i + ww]) + 4 * tmp[i] + 128) shr 8).toByte()
            }
        }
    }

    // ------------------------------------------------------------ corners
    /** FAST: nine pixels in a row on the circle around it all brighter, or all darker. */
    private fun corners(l: Int) {
        val a = img[l]
        val ww = lw[l]
        val hh = lh[l]
        val o = IntArray(25) { CIRCLE[(it % 16) * 2] + CIRCLE[(it % 16) * 2 + 1] * ww }
        val o0 = o[0]
        val o4 = o[4]
        val o8 = o[8]
        val o12 = o[12]
        val from = cn
        score.fill(0f, 0, ww * hh)
        for (y in EDGE until hh - EDGE) {
            val r = y * ww
            for (x in EDGE until ww - EDGE) {
                val i = r + x
                val c = a[i].toInt() and 255
                val hi = c + THR
                val lo = c - THR
                // of the four points of the compass, two at least must differ the same way
                val p0 = a[i + o0].toInt() and 255
                val p8 = a[i + o8].toInt() and 255
                if (p0 in lo..hi && p8 in lo..hi) continue
                val p4 = a[i + o4].toInt() and 255
                val p12 = a[i + o12].toInt() and 255
                val br = (if (p0 > hi) 1 else 0) + (if (p4 > hi) 1 else 0) + (if (p8 > hi) 1 else 0) + (if (p12 > hi) 1 else 0)
                val dk = (if (p0 < lo) 1 else 0) + (if (p4 < lo) 1 else 0) + (if (p8 < lo) 1 else 0) + (if (p12 < lo) 1 else 0)
                if (br < 2 && dk < 2) continue
                var run = 0
                var hit = false
                if (br >= 2) for (k in 0 until 25) {
                    if ((a[i + o[k]].toInt() and 255) > hi) {
                        if (++run >= 9) {
                            hit = true
                            break
                        }
                    } else run = 0
                }
                if (!hit && dk >= 2) {
                    run = 0
                    for (k in 0 until 25) {
                        if ((a[i + o[k]].toInt() and 255) < lo) {
                            if (++run >= 9) {
                                hit = true
                                break
                            }
                        } else run = 0
                    }
                }
                if (hit) {
                    val s = harris(a, ww, i)
                    if (s > 0f) {
                        score[i] = s
                        add(x.toFloat(), y.toFloat(), s, l)
                    }
                }
            }
        }
        // only the strongest of its neighbours stays; places in the whole picture
        val k = scale[l]
        var n = from
        for (j in from until cn) {
            val x = cx[j].toInt()
            val y = cy[j].toInt()
            val i = y * ww + x
            val s = score[i]
            if (s < score[i - 1] || s <= score[i + 1] || s < score[i - ww - 1] || s < score[i - ww] || s < score[i - ww + 1] ||
                s <= score[i + ww - 1] || s <= score[i + ww] || s <= score[i + ww + 1]) continue
            cx[n] = (x + 0.5f) * k - 0.5f
            cy[n] = (y + 0.5f) * k - 0.5f
            cs[n] = s
            cl[n] = l
            n++
        }
        cn = n
    }

    private fun add(x: Float, y: Float, s: Float, l: Int) {
        if (cn == cx.size) {
            cx = cx.copyOf(2 * cn)
            cy = cy.copyOf(2 * cn)
            cs = cs.copyOf(2 * cn)
            cl = cl.copyOf(2 * cn)
        }
        cx[cn] = x
        cy[cn] = y
        cs[cn] = s
        cl[cn] = l
        cn++
    }

    /** Harris' measure of a corner over 7 x 7 pixels (an edge alone scores below zero). */
    private fun harris(a: ByteArray, ww: Int, i: Int): Float {
        var xx = 0
        var yy = 0
        var xy = 0
        for (dy in -3..3) {
            var q = i + dy * ww - 3
            for (dx in 0..6) {
                val gx = (a[q + 1].toInt() and 255) - (a[q - 1].toInt() and 255)
                val gy = (a[q + ww].toInt() and 255) - (a[q - ww].toInt() and 255)
                xx += gx * gx
                yy += gy * gy
                xy += gx * gy
                q++
            }
        }
        val p = xx.toFloat() * 1e-3f
        val q = yy.toFloat() * 1e-3f
        val r = xy.toFloat() * 1e-3f
        return p * q - r * r - 0.04f * (p + q) * (p + q)
    }

    // ------------------------------------------------------------ what a point looks like
    private fun describe(l: Int, px: Float, py: Float, out: LongArray, at: Int) {
        val a = img[l]
        val s = soft[l]
        val ww = lw[l]
        val k = 1f / scale[l]
        val x = ((px + 0.5f) * k - 0.5f).roundToInt()
        val y = ((py + 0.5f) * k - 0.5f).roundToInt()
        val c = y * ww + x
        // the direction its brightness leans to (the centre of mass of a disc)
        var m10 = 0
        var m01 = 0
        for (dy in -DISC..DISC) {
            val hw = DISC_W[abs(dy)]
            val r = c + dy * ww
            var sum = 0
            for (dx in -hw..hw) {
                val v = a[r + dx].toInt() and 255
                m10 += dx * v
                sum += v
            }
            m01 += dy * sum
        }
        val t = ((atan2(m01.toDouble(), m10.toDouble()) / (2 * Math.PI) * TURNS).roundToInt() + TURNS) % TURNS
        val pat = PATTERN[t]
        var o = 0
        for (q in 0..3) {
            var bits = 0L
            for (b in 0..63) {
                val v0 = s[c + pat[o] + pat[o + 1] * ww].toInt() and 255
                val v1 = s[c + pat[o + 2] + pat[o + 3] * ww].toInt() and 255
                if (v0 < v1) bits = bits or (1L shl b)
                o += 4
            }
            out[at + q] = bits
        }
    }

    companion object {
        const val LEVELS = 8
        const val STEP = 1.2
        const val THR = 11
        const val EDGE = 17
        const val DISC = 15
        const val TURNS = 30
        const val CELLS_X = 12
        const val CELLS_Y = 7

        private val CIRCLE = intArrayOf(0, -3, 1, -3, 2, -2, 3, -1, 3, 0, 3, 1, 2, 2, 1, 3, 0, 3, -1, 3, -2, 2, -3, 1, -3, 0,
            -3, -1, -2, -2, -1, -3)
        private val DISC_W = IntArray(DISC + 1) { sqrt((DISC * DISC + 0.5 * DISC) - it * it).toInt().coerceAtMost(DISC) }

        /** The 256 pairs of places compared, turned by 0, 12, 24 ... degrees: x0 y0 x1 y1 each. */
        private val PATTERN: Array<IntArray> = run {
            val r = Random(20261223)
            val p = DoubleArray(1024)
            var n = 0
            while (n < 1024) {
                val x0 = r.nextGaussian() * 5.6
                val y0 = r.nextGaussian() * 5.6
                val x1 = r.nextGaussian() * 5.6
                val y1 = r.nextGaussian() * 5.6
                if (x0 * x0 + y0 * y0 > 196 || x1 * x1 + y1 * y1 > 196) continue
                if ((x0 - x1) * (x0 - x1) + (y0 - y1) * (y0 - y1) < 9) continue
                p[n++] = x0
                p[n++] = y0
                p[n++] = x1
                p[n++] = y1
            }
            Array(TURNS) { t ->
                val a = 2 * Math.PI * t / TURNS
                val c = cos(a)
                val s = sin(a)
                IntArray(1024) { i ->
                    val x = p[i and 1022]
                    val y = p[(i and 1022) + 1]
                    (if (i and 1 == 0) x * c - y * s else x * s + y * c).roundToInt()
                }
            }
        }
    }
}

/** Which points of one picture are which of another. */
object FeatureMatch {
    const val RATIO = 0.8f                    // clearly better than the second best ...
    const val MAX_BITS = 64                   // ... and at most this many of the 256 comparisons differ

    /**
     * The points of `a` found among those of `b`: pairs (index in a, index in b) into qa and qb
     * (at least a.n long), each point of b used once.  Returns how many.
     */
    fun match(a: Features, b: Features, qa: IntArray, qb: IntArray): Int {
        if (a.n == 0 || b.n < 2) return 0
        val da = a.d
        val db = b.d
        val bestOf = IntArray(b.n) { -1 }             // for each point of b: which of a took it ...
        val bestD = IntArray(b.n) { 999 }             // ... at which difference
        for (i in 0 until a.n) {
            val o = 4 * i
            val a0 = da[o]
            val a1 = da[o + 1]
            val a2 = da[o + 2]
            val a3 = da[o + 3]
            var d0 = 999
            var d1 = 999
            var j0 = -1
            var q = 0
            for (j in 0 until b.n) {
                var d = java.lang.Long.bitCount(a0 xor db[q]) + java.lang.Long.bitCount(a1 xor db[q + 1])
                if (d < d1) {
                    d += java.lang.Long.bitCount(a2 xor db[q + 2]) + java.lang.Long.bitCount(a3 xor db[q + 3])
                    if (d < d0) {
                        d1 = d0
                        d0 = d
                        j0 = j
                    } else if (d < d1) d1 = d
                }
                q += 4
            }
            if (d0 <= MAX_BITS && d0 < RATIO * d1 && d0 < bestD[j0]) {
                bestD[j0] = d0
                bestOf[j0] = i
            }
        }
        var n = 0
        for (j in 0 until b.n) if (bestOf[j] >= 0) {
            qa[n] = bestOf[j]
            qb[n] = j
            n++
        }
        return n
    }
}
