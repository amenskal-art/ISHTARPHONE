package com.iqscanner.link

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min

/**
 * The 3D viewer's picture: a scan's point cloud.  One finger turns it around, two fingers
 * pinch to zoom and move it; a double tap shows it whole again.  It turns around the
 * surface in the middle of the picture, and zooms to where the two fingers are.  Taps and
 * points taken hold of go to the measuring (`fingers`: ScanViewer).
 */
@SuppressLint("ViewConstructor")
class PointCloudView(ctx: Context) : GLSurfaceView(ctx) {

    /** What the measuring does with a finger. */
    interface Fingers {
        /** A finger came down: true when it takes hold of something there (nothing turns then). */
        fun grab(x: Float, y: Float): Boolean
        /** Held still for a moment: true to go on with it as with something taken hold of. */
        fun hold(x: Float, y: Float): Boolean
        fun drag(x: Float, y: Float)
        /** Let go of (`cancelled`: a second finger came, or the gesture was taken away). */
        fun drop(cancelled: Boolean)
        fun tap(x: Float, y: Float)
        /** A double tap: true when it is not for the view. */
        fun twice(): Boolean
    }

    var fingers: Fingers? = null
    /** After every move of the view (on the screen's thread). */
    var onMoved: (() -> Unit)? = null
    val cam = ViewCam()
    var cloud: PointCloud? = null
        private set

    /** The view now (ViewCam.matrix); a new array for every move. */
    @Volatile var matrix = FloatArray(16)
        private set
    /** The loupe: (x, y) looked at, (x, y) of its middle on the screen, its radius; null: none. */
    @Volatile var loupe: FloatArray? = null
        set(v) {
            field = v
            requestRender()
        }

    private val renderer = Renderer()

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun show(pc: PointCloud) {
        cloud = pc
        cam.radius = pc.radius.toDouble()
        cam.whole()
        queueEvent { renderer.upload(pc) }
        moved()
    }

    fun whole() {
        glide = null
        cam.whole()
        moved()
    }

    private var glide: Runnable? = null

    /** Turns to straight above (its walls along the picture's edges), or back to the side, in a moment. */
    fun look(walls: Double, above: Boolean) {
        val y0 = cam.yaw
        val p0 = cam.pitch
        // the closest way that has the walls upright
        val q = Math.PI / 2
        val y1 = if (above) walls + Math.round((y0 - walls) / q) * q else y0 + 0.6
        val p1 = if (above) ABOVE else 0.45
        pick(width / 2f, height / 2f, min(width, height) * 0.12f)?.let { cam.around(it) }
        val from = SystemClock.uptimeMillis()
        val step = object : Runnable {
            override fun run() {
                if (glide !== this) return
                val t = ((SystemClock.uptimeMillis() - from) / 260.0).coerceIn(0.0, 1.0)
                val k = t * t * (3 - 2 * t)
                cam.yaw = y0 + (y1 - y0) * k
                cam.pitch = p0 + (p1 - p0) * k
                moved()
                if (t < 1) postOnAnimation(this) else glide = null
            }
        }
        glide = step
        step.run()
    }

    private fun moved() {
        if (width > 0 && height > 0) matrix = cam.matrix(width, height)
        requestRender()
        onMoved?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        moved()
    }

    /** The scan point under (x, y), at most `radius` pixels away; null: nothing there. */
    fun pick(x: Float, y: Float, radius: Float): V3? {
        val pc = cloud ?: return null
        val i = Measurer.pick(pc.xyz, pc.count, matrix, width, height, x, y, radius)
        return if (i < 0) null else V3(pc.xyz[3 * i].toDouble(), pc.xyz[3 * i + 1].toDouble(), pc.xyz[3 * i + 2].toDouble())
    }

    // ------------------------------------------------------------ touch
    private var lastX = 0f
    private var lastY = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f
    private var twoFingers = false
    private var held = false
    private var turning = false
    private var second = false                              // (a double tap that is two taps)
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            cam.zoom(d.scaleFactor.toDouble(), d.focusX - width / 2.0, d.focusY - height / 2.0, height)
            moved()
            return true
        }
    }).apply { isQuickScaleEnabled = false }               // (a double tap and drag is no zoom here)

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (!held && !twoFingers) fingers?.tap(e.x, e.y)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            second = fingers?.twice() == true
            if (!second) whole()
            return true
        }

        override fun onDoubleTapEvent(e: MotionEvent): Boolean {
            // two points tapped quickly one after the other: the second is one like any other
            if (second && e.actionMasked == MotionEvent.ACTION_UP) {
                second = false
                if (!held && !twoFingers && !turning) fingers?.tap(e.x, e.y)
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!twoFingers && !turning && !held && fingers?.hold(e.x, e.y) == true) held = true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            glide = null
            twoFingers = false
            turning = false
            held = fingers?.grab(e.x, e.y) == true
        }
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && held) {
            held = false
            fingers?.drop(true)
        }
        if (!held) scaler.onTouchEvent(e)
        taps.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                lastX = e.x
                lastY = e.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                twoFingers = true
                lastMidX = (e.getX(0) + e.getX(1)) / 2f
                lastMidY = (e.getY(0) + e.getY(1)) / 2f
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // the finger that stays goes on turning, without a jump
                val keep = if (e.actionIndex == 0) 1 else 0
                if (keep < e.pointerCount) {
                    lastX = e.getX(keep)
                    lastY = e.getY(keep)
                }
                turning = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (held) {
                    fingers?.drag(e.x, e.y)
                } else if (e.pointerCount >= 2) {
                    val mx = (e.getX(0) + e.getX(1)) / 2f
                    val my = (e.getY(0) + e.getY(1)) / 2f
                    cam.move((mx - lastMidX).toDouble(), (my - lastMidY).toDouble(), height)
                    lastMidX = mx
                    lastMidY = my
                    moved()
                } else {
                    if (!turning && !twoFingers && kotlin.math.hypot(e.x - downX, e.y - downY) < slop) return true
                    if (!turning) {
                        // around the surface in the middle of the picture (nothing there: as it was)
                        turning = true
                        pick(width / 2f, height / 2f, min(width, height) * 0.12f)?.let { cam.around(it) }
                        lastX = e.x
                        lastY = e.y
                    }
                    cam.turn((e.x - lastX).toDouble(), (e.y - lastY).toDouble(), min(width, height))
                    lastX = e.x
                    lastY = e.y
                    moved()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (held) {
                held = false
                fingers?.drop(e.actionMasked == MotionEvent.ACTION_CANCEL)
            }
        }
        return true
    }

    // ------------------------------------------------------------ drawing
    private inner class Renderer : GLSurfaceView.Renderer {
        private var prog = 0
        private var aPos = 0
        private var aCol = 0
        private var uMvp = 0
        private var uSize = 0
        private var uMost = 0
        private var uClip = 0
        private val bufs = IntArray(2)
        private var count = 0
        private var pending: PointCloud? = null
        private var shown: PointCloud? = null
        private var w = 1
        private var h = 1
        private val flat = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        private val quad = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 0.9999f, 1f, -1f, 0.9999f, -1f, 1f, 0.9999f, 1f, 1f, 0.9999f))
            flip()
        }

        fun upload(pc: PointCloud) {
            pending = pc
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(BG[0], BG[1], BG[2], 1f)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            prog = program(VS, FS)
            aPos = GLES20.glGetAttribLocation(prog, "aPos")
            aCol = GLES20.glGetAttribLocation(prog, "aCol")
            uMvp = GLES20.glGetUniformLocation(prog, "uMvp")
            uSize = GLES20.glGetUniformLocation(prog, "uSize")
            uMost = GLES20.glGetUniformLocation(prog, "uMost")
            uClip = GLES20.glGetUniformLocation(prog, "uClip")
            GLES20.glGenBuffers(2, bufs, 0)
            count = 0
            if (pending == null) pending = shown               // back from another app: what was on it is gone
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            w = max(1, width)
            h = max(1, height)
            GLES20.glViewport(0, 0, w, h)
        }

        /** The points, a part at a time (OpenGL takes them from memory of its own kind only). */
        private fun send(pc: PointCloud) {
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, bufs[0])
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, pc.count * 12, null, GLES20.GL_STATIC_DRAW)
            val part = ByteBuffer.allocateDirect(PART * 12).order(ByteOrder.nativeOrder()).asFloatBuffer()
            var i = 0
            while (i < pc.count) {
                val k = min(PART, pc.count - i)
                part.clear()
                part.put(pc.xyz, 3 * i, 3 * k)
                part.flip()
                GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, i * 12, k * 12, part)
                i += k
            }
            pc.colors.position(0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, bufs[1])
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, pc.count * 3, pc.colors, GLES20.GL_STATIC_DRAW)
            count = pc.count
            shown = pc
        }

        override fun onDrawFrame(gl: GL10?) {
            pending?.let {
                pending = null
                send(it)
            }
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            val pc = shown
            if (count == 0 || pc == null) return
            val m = matrix
            GLES20.glUseProgram(prog)
            GLES20.glUniform3f(uClip, 0f, 0f, 0f)
            points(m, h * pc.radius * 0.0035f, 9f)
            val l = loupe ?: return
            // the loupe: the place under the finger, larger, in a disc beside it
            val side = (2 * l[4]).toInt()
            val x0 = (l[2] - l[4]).toInt()
            val y0 = h - (l[3] + l[4]).toInt()
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            GLES20.glScissor(x0, y0, side, side)
            GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
            GLES20.glViewport(x0, y0, side, side)
            GLES20.glUniform3f(uClip, x0 + side / 2f, y0 + side / 2f, l[4])
            GLES20.glUniformMatrix4fv(uMvp, 1, false, flat, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 12, quad)
            GLES20.glVertexAttrib3f(aCol, BG[0] * 1.6f, BG[1] * 1.6f, BG[2] * 1.6f)
            GLES20.glDepthMask(false)                          // (a ground colour only: every point is in front of it)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDepthMask(true)
            GLES20.glDisableVertexAttribArray(aPos)
            points(ViewCam.loupe(m, w, h, l[0], l[1], side, LOUPE_ZOOM), h * pc.radius * 0.0035f * LOUPE_ZOOM, 24f)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glViewport(0, 0, w, h)
        }

        private fun points(m: FloatArray, size: Float, most: Float) {
            GLES20.glUniformMatrix4fv(uMvp, 1, false, m, 0)
            GLES20.glUniform1f(uSize, size)
            GLES20.glUniform1f(uMost, most)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, bufs[0])
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 12, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, bufs[1])
            GLES20.glEnableVertexAttribArray(aCol)
            GLES20.glVertexAttribPointer(aCol, 3, GLES20.GL_UNSIGNED_BYTE, true, 3, 0)
            GLES20.glDrawArrays(GLES20.GL_POINTS, 0, count)
            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aCol)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        }

        private fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }

        private fun program(vs: String, fs: String): Int {
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(p)
            return p
        }
    }

    companion object {
        const val LOUPE_ZOOM = 3.5f
        private const val ABOVE = 1.5                              // (as far as the finger turns it: 86 degrees)
        private const val PART = 65_536
        private val BG = floatArrayOf(0.043f, 0.051f, 0.063f)
        private const val VS = """
            uniform mat4 uMvp;
            uniform float uSize;
            uniform float uMost;
            attribute vec3 aPos;
            attribute vec3 aCol;
            varying vec3 vCol;
            void main() {
                gl_Position = uMvp * vec4(aPos, 1.0);
                gl_PointSize = clamp(uSize / max(gl_Position.w, 0.0001), 1.0, uMost);
                vCol = aCol;
            }
        """
        private const val FS = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform vec3 uClip;
            varying vec3 vCol;
            void main() {
                if (uClip.z > 0.0 && distance(gl_FragCoord.xy, uClip.xy) > uClip.z) discard;
                gl_FragColor = vec4(vCol, 1.0);
            }
        """
    }
}
