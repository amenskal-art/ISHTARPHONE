package com.iqscanner.link

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * The scanner's frames made small, for the live stream to the PC and for the
 * tracking: read straight from the scanner's RGBX frames (R, G, B, X bytes a pixel).
 * Only the views the PC builds from are kept at full size.
 */
object Pixels {
    /** The live stream is at most this wide (1280 x 720 from a 4K scanner). */
    const val LIVE_MAX_W = 1280
    /** The tracking works on frames about this wide. */
    const val TRACK_W = 320
    /** The views already taken are looked for in pictures about this wide (ViewMatcher). */
    const val MATCH_W = 640

    private val LINEAR = DoubleArray(256) { Math.pow(it / 255.0, 2.2) }

    /**
     * The mean light of the middle of an ARGB picture (its middle 70 %, linear 0..1, every
     * 4th pixel): what 'Lock now' keeps the same (the PC's picture_stats "bright").
     */
    fun centerLight(argb: IntArray, w: Int, h: Int): Double {
        var sum = 0.0
        var n = 0
        val x0 = (w * 0.15).toInt()
        val x1 = (w * 0.85).toInt()
        val y0 = (h * 0.15).toInt()
        val y1 = (h * 0.85).toInt()
        var y = y0
        while (y < y1) {
            var x = x0
            val row = y * w
            while (x < x1) {
                val c = argb[row + x]
                val g = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                sum += LINEAR[g]
                n++
                x += 4
            }
            y += 4
        }
        return if (n > 0) sum / n else 0.0
    }

    /** The whole-number factor bringing width `w` to at most `maxW`. */
    fun factor(w: Int, maxW: Int) = max(1, (w + maxW - 1) / maxW)

    /** The whole-number factor bringing width `w` closest to `want`. */
    fun nearFactor(w: Int, want: Int) = max(1, (w + want / 2) / want)

    /**
     * RGBX w x h -> ARGB (w/f) x (h/f): each pixel the mean of the 2 x 2 pixels in the
     * middle of its f x f block (smooth, and a quarter of the reads of a full average).
     * rowA and rowB are scratch rows of at least w ints.
     */
    fun shrinkRgbx(src: ByteBuffer, w: Int, h: Int, f: Int, dst: IntArray, rowA: IntArray, rowB: IntArray) {
        val ib = src.duplicate().also { it.clear() }.order(ByteOrder.BIG_ENDIAN).asIntBuffer()
        val dw = w / f
        val dh = h / f
        val o0 = if (f >= 2) (f - 2) / 2 else 0
        for (y in 0 until dh) {
            ib.position((y * f + o0) * w)
            ib.get(rowA, 0, w)
            var o = y * dw
            if (f == 1) {
                for (x in 0 until dw) dst[o++] = argb(rowA[x])
                continue
            }
            ib.position((y * f + o0 + 1) * w)
            ib.get(rowB, 0, w)
            var sx = o0
            for (x in 0 until dw) {
                val p = rowA[sx]
                val q = rowA[sx + 1]
                val r = rowB[sx]
                val s = rowB[sx + 1]
                val red = ((p ushr 24) + (q ushr 24) + (r ushr 24) + (s ushr 24) + 2) shr 2
                val green = (((p ushr 16) and 0xFF) + ((q ushr 16) and 0xFF) + ((r ushr 16) and 0xFF) +
                    ((s ushr 16) and 0xFF) + 2) shr 2
                val blue = (((p ushr 8) and 0xFF) + ((q ushr 8) and 0xFF) + ((r ushr 8) and 0xFF) +
                    ((s ushr 8) and 0xFF) + 2) shr 2
                dst[o++] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
                sx += f
            }
        }
    }

    /** Magnification, in percent: as it is ... four times. */
    const val ZOOM_MIN = 100
    const val ZOOM_MAX = 400

    /**
     * The middle part of a w x h frame that fills the picture at `percent` magnification: x, y,
     * width, height (even numbers, the frame's own shape).
     */
    fun cropFor(w: Int, h: Int, percent: Int): IntArray {
        val z = percent.coerceIn(ZOOM_MIN, ZOOM_MAX)
        if (z == ZOOM_MIN) return intArrayOf(0, 0, w, h)
        val cw = (w * 100 / z) and 1.inv()
        val ch = (((cw.toLong() * h + w / 2) / w).toInt()) and 1.inv()
        return intArrayOf(((w - cw) / 2) and 1.inv(), ((h - ch) / 2) and 1.inv(), cw, ch)
    }

    /** How wide a scanner of `hfovDeg` sees at `percent` magnification. */
    fun zoomedFov(hfovDeg: Double, percent: Int): Double {
        val t = kotlin.math.tan(Math.toRadians(hfovDeg.coerceIn(20.0, 150.0) / 2.0)) * 100.0 / percent.coerceIn(ZOOM_MIN, ZOOM_MAX)
        return Math.toDegrees(2.0 * kotlin.math.atan(t))
    }

    /**
     * The part `crop` (cropFor) of an RGBX frame w wide -> ARGB dw x dh, smoothly (each pixel between
     * its four neighbours; where the part is larger than the picture, two by two steps apart).
     * rowA and rowB: scratch rows of at least w ints.
     */
    fun magnifyRgbx(src: ByteBuffer, w: Int, crop: IntArray, dst: IntArray, dw: Int, dh: Int, rowA: IntArray, rowB: IntArray) {
        val ib = src.duplicate().also { it.clear() }.order(ByteOrder.BIG_ENDIAN).asIntBuffer()
        val cw = crop[2]
        val ch = crop[3]
        val at = IntArray(dw)
        val fr = IntArray(dw)
        for (x in 0 until dw) {
            val u = ((x + 0.5) * cw / dw - 0.5).coerceIn(0.0, cw - 1.001)
            at[x] = u.toInt()
            fr[x] = ((u - at[x]) * 256).toInt()
        }
        var a = rowA
        var b = rowB
        var ya = -1
        var yb = -1
        for (y in 0 until dh) {
            val v = ((y + 0.5) * ch / dh - 0.5).coerceIn(0.0, ch - 1.001)
            val y0 = v.toInt()
            val fy = ((v - y0) * 256).toInt()
            if (ya != y0) {
                if (yb == y0) {                           // the lower row becomes the upper one
                    val t = a
                    a = b
                    b = t
                    yb = ya
                } else {
                    ib.position((crop[1] + y0) * w + crop[0])
                    ib.get(a, 0, cw)
                }
                ya = y0
            }
            if (yb != y0 + 1) {
                ib.position((crop[1] + y0 + 1) * w + crop[0])
                ib.get(b, 0, cw)
                yb = y0 + 1
            }
            var o = y * dw
            for (x in 0 until dw) {
                val i = at[x]
                val fx = fr[x]
                val w11 = (fx * fy) shr 8
                val w10 = fx - w11
                val w01 = fy - w11
                val w00 = 256 - fx - w01
                val p = a[i]
                val q = a[i + 1]
                val r = b[i]
                val s = b[i + 1]
                val red = ((p ushr 24) * w00 + (q ushr 24) * w10 + (r ushr 24) * w01 + (s ushr 24) * w11 + 128) shr 8
                val green = (((p ushr 16) and 0xFF) * w00 + ((q ushr 16) and 0xFF) * w10 + ((r ushr 16) and 0xFF) * w01 +
                    ((s ushr 16) and 0xFF) * w11 + 128) shr 8
                val blue = (((p ushr 8) and 0xFF) * w00 + ((q ushr 8) and 0xFF) * w10 + ((r ushr 8) and 0xFF) * w01 +
                    ((s ushr 8) and 0xFF) * w11 + 128) shr 8
                dst[o++] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
    }

    /** One RGBX pixel (as a big-endian int) as opaque ARGB. */
    fun argb(rgbx: Int) = (0xFF shl 24) or (rgbx ushr 8)

    /** ARGB w x h -> gray (w/g) x (h/g): the mean brightness of each g x g block. */
    fun grayOf(argb: IntArray, w: Int, h: Int, g: Int, out: ByteArray) {
        val gw = w / g
        val gh = h / g
        val n = g * g
        for (y in 0 until gh) {
            for (x in 0 until gw) {
                var s = 0
                for (yy in 0 until g) {
                    var i = (y * g + yy) * w + x * g
                    for (xx in 0 until g) {
                        val c = argb[i++]
                        s += 77 * ((c shr 16) and 0xFF) + 150 * ((c shr 8) and 0xFF) + 29 * (c and 0xFF)
                    }
                }
                out[y * gw + x] = ((s / n) shr 8).toByte()
            }
        }
    }

    /** ARGB w x h -> (w/2) x (h/2), each pixel the mean of 2 x 2 (a slower link gets half the size). */
    fun halve(src: IntArray, w: Int, h: Int, dst: IntArray) {
        val dw = w / 2
        val dh = h / 2
        for (y in 0 until dh) {
            var i = 2 * y * w
            var o = y * dw
            for (x in 0 until dw) {
                val p = src[i]
                val q = src[i + 1]
                val r = src[i + w]
                val s = src[i + w + 1]
                val red = (((p shr 16) and 0xFF) + ((q shr 16) and 0xFF) + ((r shr 16) and 0xFF) + ((s shr 16) and 0xFF) + 2) shr 2
                val green = (((p shr 8) and 0xFF) + ((q shr 8) and 0xFF) + ((r shr 8) and 0xFF) + ((s shr 8) and 0xFF) + 2) shr 2
                val blue = ((p and 0xFF) + (q and 0xFF) + (r and 0xFF) + (s and 0xFF) + 2) shr 2
                dst[o++] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
                i += 2
            }
        }
    }

    /** Make every X byte of an RGBX frame 0xFF (opaque), when the scanner left it otherwise. */
    fun opaque(rgbx: ByteArray, n: Int) {
        if (n >= 4 && rgbx[3] == 0xFF.toByte() && rgbx[n - 1] == 0xFF.toByte()) return
        var i = 3
        while (i < n) {
            rgbx[i] = 0xFF.toByte()
            i += 4
        }
    }
}
