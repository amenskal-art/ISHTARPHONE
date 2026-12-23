package com.iqscanner.link

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * The HUD's maths, free of Android (checked on a computer): world directions to
 * screen points for the scanner's pose, and where each view lies on the screen.
 *
 * The live view fills its area (16:9, cropped, never bars): frame pixels map to the
 * screen by one scale and offset.  Camera coordinates: x right, y down, z forward.
 */
class HudCamera {
    var fw = 1920
        private set
    var fh = 1080
        private set
    var f = 1.0
        private set
    var scale = 1.0
        private set
    var ox = 0.0
        private set
    var oy = 0.0
        private set
    private var rx = 1.0
    private var ry = 0.0
    private var rz = 0.0
    private var dx = 0.0
    private var dy = -1.0
    private var dz = 0.0
    private var zx = 0.0
    private var zy = 0.0
    private var zz = -1.0

    fun setup(p: ScanPose, hfovDeg: Double, frameW: Int, frameH: Int, viewW: Int, viewH: Int) {
        fw = max(1, frameW)
        fh = max(1, frameH)
        f = (fw / 2.0) / tan(Math.toRadians(hfovDeg / 2.0))
        scale = max(viewW / fw.toDouble(), viewH / fh.toDouble())
        ox = (viewW - fw * scale) / 2.0
        oy = (viewH - fh * scale) / 2.0
        rx = p.right.x; ry = p.right.y; rz = p.right.z
        dx = -p.up.x; dy = -p.up.y; dz = -p.up.z
        zx = p.fwd.x; zy = p.fwd.y; zz = p.fwd.z
    }

    /** Screen pixels per radian near the centre. */
    val pxPerRad: Double get() = f * scale

    fun camX(x: Double, y: Double, z: Double) = x * rx + y * ry + z * rz
    fun camY(x: Double, y: Double, z: Double) = x * dx + y * dy + z * dz
    fun camZ(x: Double, y: Double, z: Double) = x * zx + y * zy + z * zz

    fun sx(cx: Double, cz: Double) = ox + (fw / 2.0 + f * cx / cz) * scale
    fun sy(cy: Double, cz: Double) = oy + (fh / 2.0 + f * cy / cz) * scale

    /** A world direction (or point, the scanner at the origin) on the screen; false when behind. */
    fun project(x: Double, y: Double, z: Double, out: FloatArray, at: Int, near: Double = 0.2): Boolean {
        val cz = camZ(x, y, z)
        if (cz < near) return false
        out[at] = sx(camX(x, y, z), cz).toFloat()
        out[at + 1] = sy(camY(x, y, z), cz).toFloat()
        return true
    }
}

/**
 * A view's frame pixels -> the screen: where the tracker says the view lies in the live
 * picture (its homography, in the tracker's small pixels), the picture's turn since that
 * frame was measured (to the moment of drawing, so the grid keeps up with the picture),
 * then the live view's scale and offset (HudCamera).
 */
object ViewWarp {
    /** Frame pixels (fw x fh, continuous) -> tracker pixels (w x h, pixel centres on whole numbers). */
    fun toTracker(fw: Int, fh: Int, w: Int, h: Int) =
        doubleArrayOf(w / fw.toDouble(), 0.0, -0.5, 0.0, h / fh.toDouble(), -0.5, 0.0, 0.0, 1.0)

    fun fromTracker(fw: Int, fh: Int, w: Int, h: Int): DoubleArray {
        val sx = fw / w.toDouble()
        val sy = fh / h.toDouble()
        return doubleArrayOf(sx, 0.0, 0.5 * sx, 0.0, sy, 0.5 * sy, 0.0, 0.0, 1.0)
    }

    /** The soft border of a view's grid (share of its size): neighbouring views blend there. */
    const val EDGE = 0.06

    /** A view's footprint with that border, alpha only: where its grid covers newer views'. */
    fun footprint(w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val fy = min(y, h - 1 - y) / (EDGE * h)
            for (x in 0 until w) {
                val e = min(min(x, w - 1 - x) / (EDGE * w), fy).coerceIn(0.0, 1.0)
                out[y * w + x] = (e * e * (3.0 - 2.0 * e) * 255.0).roundToInt() shl 24
            }
        }
        return out
    }

    /**
     * The picture's turn over `leadS` seconds at the turning speed omega (world, rad/s) of a
     * scanner at rot (camera-to-world), as a homography of the tracker's picture; null: none.
     */
    fun ahead(rot: DoubleArray, omega: DoubleArray, leadS: Double, hfovDeg: Double, w: Int, h: Int): DoubleArray? {
        if (leadS <= 0.0) return null
        // the turning speed in the scanner's own axes: R^T omega
        val cx = rot[0] * omega[0] + rot[3] * omega[1] + rot[6] * omega[2]
        val cy = rot[1] * omega[0] + rot[4] * omega[1] + rot[7] * omega[2]
        val cz = rot[2] * omega[0] + rot[5] * omega[1] + rot[8] * omega[2]
        if (cx * cx + cy * cy + cz * cz < 1e-10) return null
        val m = Rot.exp(doubleArrayOf(-cx * leadS, -cy * leadS, -cz * leadS))   // what was ahead turns back
        val f = (w / 2.0) / tan(Math.toRadians(hfovDeg / 2.0))
        return Homog.ofRotation(m, f, w, h)
    }

    /** A view's frame pixels -> screen pixels (null when it degenerates). */
    fun screen(track: DoubleArray, ahead: DoubleArray?, fw: Int, fh: Int, w: Int, h: Int,
               scale: Double, ox: Double, oy: Double): DoubleArray? {
        var m = Homog.mul(track, toTracker(fw, fh, w, h))
        if (ahead != null) m = Homog.mul(ahead, m)
        m = Homog.mul(fromTracker(fw, fh, w, h), m)
        m = Homog.mul(doubleArrayOf(scale, 0.0, ox, 0.0, scale, oy, 0.0, 0.0, 1.0), m)
        return Homog.norm(m)
    }
}

/**
 * Keeps a drawn view still while the scanner is held still: moves of its corners smaller
 * than `deadPx` are ignored, larger ones followed at once less that much (the PC's
 * MESH_DEADBAND: no shimmer from the tracker's last fraction of a pixel, no lag).
 */
class Steady(var deadPx: Double) {
    private class State(val q: DoubleArray, var t: Double)
    private val states = HashMap<Int, State>()
    private val q = DoubleArray(8)

    fun apply(id: Int, m: DoubleArray, fw: Int, fh: Int, tS: Double): DoubleArray {
        val xs = doubleArrayOf(0.0, fw.toDouble(), fw.toDouble(), 0.0)
        val ys = doubleArrayOf(0.0, 0.0, fh.toDouble(), fh.toDouble())
        for (k in 0..3) if (!Homog.map(m, xs[k], ys[k], q, 2 * k)) return m
        val st = states[id]
        if (st == null || tS - st.t > 0.3 || tS < st.t) {
            states[id] = State(q.copyOf(), tS)
            return m
        }
        var big = 0.0
        for (k in 0..7) big = max(big, abs(q[k] - st.q[k]))
        val g = if (big > 1e-9) max(0.0, 1.0 - deadPx / big) else 0.0
        for (k in 0..7) st.q[k] += g * (q[k] - st.q[k])
        st.t = tS
        val dx = DoubleArray(4) { st.q[2 * it] }
        val dy = DoubleArray(4) { st.q[2 * it + 1] }
        return Homog.fromQuad(xs, ys, dx, dy) ?: m
    }

    /** Forget views not drawn for a while. */
    fun trim(tS: Double) {
        states.entries.removeAll { tS - it.value.t > 2.0 }
    }

    fun clear() = states.clear()
}
