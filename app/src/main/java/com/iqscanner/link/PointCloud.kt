package com.iqscanner.link

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A 3D scan's point cloud for the phone's viewer, read from IQPC (made on the PC or in
 * the cloud: cloud/phone_api.py pack_cloud):
 *
 *     "IQPC", u32 version, u32 n, f32 centre x y z, f32 radius, n x f32 x y z, n x u8 r g b
 *
 * (little-endian; x right, y down, z ahead of the scan's first view).  Here: centred,
 * y up and z towards the viewer, ready for OpenGL, and stood upright: `turn` is the turn
 * that levelled it (Measurer.level; null: it was level, or nothing told).
 */
class PointCloud(val count: Int, /** x y z in turn. */ val xyz: FloatArray, val colors: ByteBuffer, val radius: Float,
                 val turn: DoubleArray? = null) {

    companion object {
        private const val HEAD = 28

        fun parse(data: ByteArray, upright: Boolean = true): PointCloud {
            if (data.size < HEAD || data[0] != 'I'.code.toByte() || data[1] != 'Q'.code.toByte() ||
                data[2] != 'P'.code.toByte() || data[3] != 'C'.code.toByte()) {
                throw IllegalArgumentException("not a 3D scan of ISHTAR")
            }
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            b.position(4)
            b.int                                       // version
            val n = b.int
            val cx = b.float
            val cy = b.float
            val cz = b.float
            val r = b.float
            if (n < 0 || HEAD.toLong() + n.toLong() * 15L > data.size) throw IllegalArgumentException("the 3D scan is cut short")
            val xyz = FloatArray(n * 3)
            b.asFloatBuffer().get(xyz)
            for (i in 0 until n) {
                xyz[3 * i] -= cx
                xyz[3 * i + 1] = -(xyz[3 * i + 1] - cy)        // y down -> up
                xyz[3 * i + 2] = -(xyz[3 * i + 2] - cz)        // ahead -> into the screen
            }
            val turn = if (upright) Measurer.level(xyz, n) else null
            if (turn != null) Measurer.turn(xyz, n, turn)
            val col = ByteBuffer.allocateDirect(n * 3).order(ByteOrder.nativeOrder())
            col.put(data, HEAD + n * 12, n * 3)
            col.flip()
            return PointCloud(n, xyz, col, if (r > 1e-6f && r.isFinite()) r else 1f, turn)
        }
    }
}
