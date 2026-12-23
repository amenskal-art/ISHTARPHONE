package com.iqscanner.link

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A scan opened in 3D on the phone: to look at, and (1.2.0) to measure with the PC's tools.
 *
 * Pick a tool below and tap the scan; hold the finger still to place a point exactly (a
 * loupe shows what is under it).  A measurement's points can be dragged afterwards, its label
 * taps open its figures.  Measurements are kept with the scan.  The view moves with a tool in
 * hand as without: one finger turns, two zoom and move.
 *
 * The maths is in Measure.kt, the picture in PointCloudView; everything here runs on the
 * screen's thread but reading the scan, areas and volumes (`work`).
 */
@SuppressLint("ViewConstructor")
class ScanViewer(private val act: Activity, private val sc: PhoneScan, private val prefs: PhonePrefs,
                 private val onExport: () -> Unit, private val onClose: () -> Unit) :
    FrameLayout(act), PointCloudView.Fingers {

    private val work = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var closed = false
    private val gl = PointCloudView(act)
    private val marks = Marks()
    private val file = File(sc.dir, "measures.json")

    private var meter: Measurer? = null
    private var units = Units(ShowUnit.of(prefs.unit))
    private var tool: Tool? = null
    private val pts = ArrayList<V3>()                       // of the measurement being made
    private var items: List<Measured> = emptyList()
    private val before = ArrayDeque<List<Measured>>()       // for Undo
    private var sel: Measured? = null
    private var busy = 0                                    // areas and volumes being worked out

    private val sub = label("Opening…", 11.5f, R.color.muted)
    private val hint = label("", 13f, R.color.text)
    private val hintRow = row()
    private val done = button("Done", R.style.Btn_Primary) { finish(closed = false) }
    private val topBtn = button("Top view", R.style.Btn) { topView() }
    private val toolChips = LinkedHashMap<Tool, TextView>()
    private val unitChip = chip("", 0) { nextUnit() }
    private val undoBtn = icon(R.drawable.ic_undo, "Undo") { undo() }
    private val deleteBtn = icon(R.drawable.ic_delete, "Delete") { delete() }
    private val shareBtn = button("Share", R.style.Btn) { share() }
    private val card = LinearLayout(act)
    private val cardBox = ScrollView(act)
    private lateinit var head: View                         // the bars: labels stay between them
    private lateinit var foot: View
    private var fromTop = false

    init {
        setBackgroundColor(Color.rgb(11, 13, 16))
        isClickable = true
        addView(gl, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(marks, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        gl.fingers = this
        gl.onMoved = { marks.invalidate() }
        topBar()
        bottomBar()
        cardView()
        refresh()
        aside {
            val pc = PointCloud.parse(sc.cloudFile.readBytes())
            val on = Measurer(pc.xyz, pc.count)
            val kept = try {
                if (file.isFile) Measurer.fromJson(file.readText(), on, pc.count, pc.turn) else emptyList()
            } catch (_: Exception) {
                emptyList()
            }
            shown {
                gl.show(pc)
                meter = on
                items = kept
                sub.text = "${"%,d".format(pc.count)} points  ·  ${act.getString(R.string.viewer_hint)}"
                refresh()
            }
        }
    }

    // ------------------------------------------------------------ from the app
    fun onResume() = gl.onResume()

    fun onPause() = gl.onPause()

    /** The back key: puts the tool down, closes the figures, and only then is it for the viewer. */
    fun back(): Boolean {
        if (tool != null || pts.isNotEmpty()) {
            putDown()
            return true
        }
        if (sel != null) {
            select(null)
            return true
        }
        return false
    }

    fun close() {
        closed = true
        gl.onPause()
        work.shutdown()
    }

    /** On the screen's thread again (unless the viewer was closed meanwhile). */
    private fun shown(what: () -> Unit) {
        ui.post { if (!closed) what() }
    }

    /** Off the screen's thread; what goes wrong is said. */
    private fun aside(what: () -> Unit) {
        try {
            work.execute {
                try {
                    what()
                } catch (_: OutOfMemoryError) {
                    shown { failed("it is too large for this phone") }
                } catch (e: Exception) {
                    shown { failed(e.message ?: "error") }
                }
            }
        } catch (_: RejectedExecutionException) {
            // (closed meanwhile)
        }
    }

    private fun failed(why: String) {
        if (meter == null) {
            toast("The 3D model could not be opened: $why")
            onClose()
        } else {
            busy = 0
            toast("That could not be measured: $why")
            refresh()
        }
    }

    // ------------------------------------------------------------ the tools
    private fun choose(t: Tool) {
        if (meter == null) return
        if (tool == t) {
            putDown()
            return
        }
        pts.clear()
        sel = null
        tool = t
        if (t == Tool.BOX) {
            // nothing to tap: the whole scan (and once is enough)
            tool = null
            val had = items.firstOrNull { it.tool == Tool.BOX }
            if (had != null) select(had) else make(t, emptyList(), closed = false, room = false) { add(it) }
        }
        refresh()
    }

    private fun putDown() {
        tool = null
        pts.clear()
        refresh()
    }

    override fun twice() = tool != null

    override fun tap(x: Float, y: Float) {
        val t = tool
        if (meter == null) return
        if (t == null || pts.isEmpty()) {
            val m = marks.labelAt(x, y)
            if (m != null) {
                select(m)
                return
            }
        }
        if (t == null) {
            select(null)
            return
        }
        if (closes(x, y)) {
            finish(closed = true)
            return
        }
        val p = under(x, y)
        if (p == null) {
            hint.text = "Nothing was scanned there: tap on the scan"
            return
        }
        place(p)
    }

    /** Back on the first point: the outline (or the way) is closed. */
    private fun closes(x: Float, y: Float): Boolean {
        val t = tool ?: return false
        if (!t.open || pts.size < 3) return false
        val s = ViewCam.project(gl.matrix, width, height, pts[0]) ?: return false
        return hypot(s[0] - x, s[1] - y) < dp(24)
    }

    private fun under(x: Float, y: Float): V3? = gl.pick(x, y, dp(9)) ?: gl.pick(x, y, dp(26))

    private fun place(p: V3) {
        val t = tool ?: return
        pts.add(p)
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (!t.open && pts.size >= t.need) finish(closed = false) else refresh()
    }

    private fun finish(closed: Boolean) {
        val t = tool ?: return
        if (pts.size < t.need) return
        val p = ArrayList(pts)
        pts.clear()
        make(t, p, closed && t == Tool.PATH, room = false) { add(it) }
        refresh()
    }

    /** Works a measurement out and hands it over; areas, volumes and planes off the screen's thread. */
    private fun make(t: Tool, p: List<V3>, closed: Boolean, room: Boolean, then: (Measured) -> Unit) {
        val on = meter ?: return
        val got = { m: Measured? ->
            if (m != null) then(m)
            else toast(when (t) {
                Tool.RADIUS, Tool.PLANE -> "The points lie on one line: tap them further apart"
                Tool.VOLUME -> "Too little was scanned there to measure a volume"
                else -> "These points do not make a measurement"
            })
        }
        if (t in QUICK) {
            got(on.make(t, p, closed, room))
            return
        }
        busy++
        refresh()
        aside {
            val m = on.make(t, p, closed, room)
            shown {
                busy = max(0, busy - 1)
                got(m)
                refresh()
            }
        }
    }

    private fun changed(now: List<Measured>) {
        before.addLast(items)
        while (before.size > 30) before.removeFirst()
        items = now
        save()
    }

    private fun add(m: Measured) {
        changed(items + m)
        sel = m
        refresh()
    }

    private fun swap(old: Measured, new: Measured) {
        changed(items.map { if (it === old) new else it })
        sel = new
        refresh()
    }

    private fun select(m: Measured?) {
        sel = m
        refresh()
    }

    private fun undo() {
        if (pts.isNotEmpty()) {
            pts.removeAt(pts.size - 1)
        } else if (before.isNotEmpty()) {
            items = before.removeLast()
            if (items.none { it === sel }) sel = null
            save()
        }
        refresh()
    }

    private fun delete() {
        val m = sel
        if (m != null) {
            changed(items.filter { it !== m })
            sel = null
            refresh()
        } else if (items.isNotEmpty()) {
            AlertDialog.Builder(act).setTitle("Clear all measurements?")
                .setMessage("The ${items.size} measurements of this scan are removed. Undo brings them back.")
                .setPositiveButton("Clear all") { _, _ ->
                    changed(emptyList())
                    sel = null
                    refresh()
                }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun ceilingTapped() {
        val m = sel?.takeIf { it.tool == Tool.VOLUME } ?: return
        make(Tool.VOLUME, m.points, closed = false, room = !m.room) { swap(m, it) }
    }

    /** From straight above, along the walls: outlines are tapped best there.  Again: back to the scan from the side. */
    private fun topView() {
        val on = meter ?: return
        fromTop = !fromTop
        topBtn.text = if (fromTop) "3D view" else "Top view"
        gl.look(on.wallsYaw, fromTop)
    }

    private fun nextUnit() {
        val u = units.unit.next()
        units = Units(u)
        prefs.unit = u.id
        refresh()
    }

    private fun save() {
        val pc = gl.cloud ?: return
        val now = items
        aside {
            try {
                if (now.isEmpty()) {
                    file.delete()
                } else {
                    val part = File(sc.dir, "measures.json.part")
                    part.writeText(Measurer.toJson(now, pc.count, pc.turn?.let { Rot.t(it) }))
                    part.renameTo(file)
                }
            } catch (_: java.io.IOException) {
                shown { toast("The measurements could not be saved: is the phone full?") }
            }
        }
    }

    private fun share() {
        if (items.isEmpty()) return
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Measurements – ${sc.name}")
            putExtra(Intent.EXTRA_TEXT, Measurer.report(sc.name, items, units))
        }
        try {
            act.startActivity(Intent.createChooser(i, "Send the measurements"))
        } catch (_: Exception) {
            toast("This phone has no app to send them with")
        }
    }

    // ------------------------------------------------------------ dragging a point
    private var editing: Measured? = null                   // the measurement the dragged point is of (null: the new one)
    private var moving = -1                                 // which of its points
    private val moved = ArrayList<V3>()                     // its points, as they are now
    private var live: Measured? = null                      // ... and its figures (the quick tools)
    private var aiming = false                              // a new point, placed when the finger lets go
    private var aim: V3? = null
    private var gx = 0f                                     // from the finger to the point
    private var gy = 0f
    private var startX = 0f
    private var startY = 0f
    private var started = false

    override fun grab(x: Float, y: Float): Boolean {
        val s = sel
        val of = if (pts.isNotEmpty()) pts else s?.points ?: return false
        var best = -1
        var bd = dp(22)
        var at: FloatArray? = null
        for ((i, p) in of.withIndex()) {
            val q = ViewCam.project(gl.matrix, width, height, p) ?: continue
            val d = hypot(q[0] - x, q[1] - y)
            if (d < bd) {
                bd = d
                best = i
                at = q
            }
        }
        val q = at ?: return false
        editing = if (pts.isNotEmpty()) null else s
        moving = best
        moved.clear()
        moved.addAll(of)
        gx = q[0] - x
        gy = q[1] - y
        startX = x
        startY = y
        started = false
        return true
    }

    override fun hold(x: Float, y: Float): Boolean {
        if (tool == null || meter == null) return false
        aiming = true
        gx = 0f
        gy = 0f
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        drag(x, y)
        return true
    }

    override fun drag(x: Float, y: Float) {
        val px = x + gx
        val py = y + gy
        if (aiming) {
            aim = under(px, py)
        } else {
            if (moving < 0) return
            if (!started && hypot(x - startX, y - startY) < dp(7)) return
            started = true
            under(px, py)?.let {
                moved[moving] = it
                val e = editing
                if (e == null) pts[moving] = it
                else live = if (e.tool in QUICK) meter?.make(e.tool, moved, e.closed, e.room) else null
            }
        }
        gl.loupe = loupeAt(px, py)
        marks.invalidate()
    }

    override fun drop(cancelled: Boolean) {
        gl.loupe = null
        val e = editing
        val was = aim
        val drew = started
        val k = moving
        val wasAiming = aiming
        aiming = false
        aim = null
        moving = -1
        editing = null
        started = false
        live = null
        if (wasAiming) {
            if (!cancelled) {
                if (was == null) hint.text = "Nothing was scanned there: tap on the scan" else place(was)
            }
        } else if (k >= 0) {
            if (!drew) {
                // only touched: a tap like any other (on the first point: the outline is closed)
                if (!cancelled) tap(startX, startY)
            } else if (e != null && !cancelled) {
                make(e.tool, ArrayList(moved), e.closed, e.room) { swap(e, it) }
            }
        }
        marks.invalidate()
    }

    /** (x, y) looked at, the loupe's middle and radius: above the finger, or beside it near the top. */
    private fun loupeAt(x: Float, y: Float): FloatArray {
        val r = dp(60)
        var cx = x
        var cy = y - dp(104)
        if (cy - r < dp(58)) {
            cy = max(y, r + dp(58))
            cx = if (x < width / 2f) x + dp(122) else x - dp(122)
        }
        return floatArrayOf(x, y, cx.coerceIn(r + dp(6), max(r + dp(6), width - r - dp(6))), cy, r)
    }

    // ------------------------------------------------------------ what the screen shows
    private fun refresh() {
        val t = tool
        for ((k, v) in toolChips) mark(v, k == t)
        unitChip.text = units.unit.label
        val s = sel
        done.visibility = if (t != null && t.open && pts.size >= t.need) View.VISIBLE else View.GONE
        hintRow.visibility = if (t != null || busy > 0) View.VISIBLE else View.GONE
        hint.text = if (busy > 0) "Measuring…" else t?.ask(pts.size)?.let {
            if (pts.isEmpty()) "$it  ·  hold still to aim" else it
        } ?: ""
        enable(undoBtn, pts.isNotEmpty() || before.isNotEmpty())
        enable(deleteBtn, s != null || items.isNotEmpty())
        deleteBtn.contentDescription = if (s != null) "Delete this measurement" else "Clear all measurements"
        shareBtn.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        fillCard(s)
        marks.invalidate()
    }

    private fun fillCard(m: Measured?) {
        cardBox.visibility = if (m == null || tool != null && pts.isNotEmpty()) View.GONE else View.VISIBLE
        card.removeAllViews()
        if (m == null) return
        val head = row()
        head.addView(label(m.tool.title, 12f, R.color.muted).also {
            it.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(icon(R.drawable.ic_close, "Close") { select(null) }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(30).toInt(), dp(30).toInt())
            it.setPadding(dp(6).toInt(), dp(6).toInt(), dp(6).toInt(), dp(6).toInt())
        })
        card.addView(head)
        card.addView(label(m.text(units), if (m.tool == Tool.BOX || m.tool == Tool.COORDINATE || m.tool == Tool.RADIUS) 15f else 20f,
            R.color.text).also { it.typeface = MEDIUM })
        for (f in m.facts) {
            if (f === m.facts[0] && m.tool !in SHOW_ALL) continue
            val r = row()
            r.setPadding(0, dp(3).toInt(), 0, 0)
            r.addView(label(f.name, 12f, R.color.muted).also {
                it.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            r.addView(label(units.show(f), 12f, R.color.text).also { it.gravity = Gravity.END })
            card.addView(r)
        }
        if (m.note.isNotEmpty()) card.addView(label(m.note, 11f, R.color.muted).also {
            it.setPadding(0, dp(6).toInt(), 0, 0)
        })
        if (m.tool == Tool.VOLUME) card.addView(chip("Up to the ceiling", 0) { ceilingTapped() }.also {
            mark(it, m.room)
            (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(8).toInt()
        })
    }

    private fun topBar() {
        val bar = row()
        bar.setPadding(dp(16).toInt(), dp(8).toInt(), dp(10).toInt(), dp(8).toInt())
        bar.setBackgroundColor(Color.argb(BAR, 11, 13, 16))
        bar.isClickable = true
        val texts = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(label(sc.name, 15f, R.color.text).also { it.typeface = MEDIUM })
        sub.maxLines = 1
        sub.ellipsize = TextUtils.TruncateAt.END
        texts.addView(sub)
        bar.addView(texts)
        bar.addView(topBtn)
        bar.addView(shareBtn)
        bar.addView(button("Export PLY", R.style.Btn) { onExport() })
        bar.addView(icon(R.drawable.ic_close, "Close") { onClose() })
        head = bar
        addView(bar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
    }

    private fun bottomBar() {
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        hintRow.setPadding(dp(12).toInt(), 0, dp(12).toInt(), dp(8).toInt())
        hint.apply {
            setPadding(dp(12).toInt(), dp(7).toInt(), dp(12).toInt(), dp(7).toInt())
            background = round(Color.argb(215, 12, 14, 18), 10f, 0)
        }
        hintRow.addView(hint)
        hintRow.addView(done.also { (it.layoutParams as LinearLayout.LayoutParams).marginStart = dp(8).toInt() })
        box.addView(hintRow)
        val bar = row()
        bar.setPadding(dp(10).toInt(), dp(5).toInt(), dp(6).toInt(), dp(5).toInt())
        bar.setBackgroundColor(Color.argb(BAR, 11, 13, 16))
        bar.isClickable = true
        val line = row()
        for (t in Tool.entries) line.addView(toolChip(t).also { toolChips[t] = it })
        bar.addView(HorizontalScrollView(act).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(line)
        })
        unitChip.contentDescription = "Unit"
        bar.addView(unitChip.also { (it.layoutParams as LinearLayout.LayoutParams).marginStart = dp(8).toInt() })
        bar.addView(undoBtn)
        bar.addView(deleteBtn)
        foot = bar
        box.addView(bar)
        addView(box, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun cardView() {
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(14).toInt(), dp(8).toInt(), dp(12).toInt(), dp(12).toInt())
        cardBox.apply {
            background = act.getDrawable(R.drawable.overlay_card_bg)
            isClickable = true
            isVerticalScrollBarEnabled = false
            addView(card)
        }
        // under the top bar, above the tools, as high as its figures need
        addView(cardBox, LayoutParams(dp(232).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).also {
            it.topMargin = dp(66).toInt()
            it.bottomMargin = dp(66).toInt()
            it.marginEnd = dp(10).toInt()
        })
    }

    // ------------------------------------------------------------ parts
    private fun dp(v: Int): Float = v * act.resources.displayMetrics.density

    private fun toast(t: String) = Toast.makeText(act, t, Toast.LENGTH_LONG).show()

    private fun row() = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun label(t: String, size: Float, color: Int) = TextView(act).apply {
        text = t
        textSize = size
        setTextColor(act.getColor(color))
    }

    private fun button(t: String, style: Int, what: () -> Unit) = Button(act, null, 0, style).apply {
        text = t
        isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .also { it.marginEnd = dp(8).toInt() }
        setOnClickListener { what() }
    }

    private fun icon(res: Int, what: String, action: () -> Unit) = ImageButton(act).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(act.getColor(R.color.text))
        setBackgroundResource(R.drawable.icon_btn_bg)
        contentDescription = what
        setPadding(dp(9).toInt(), dp(9).toInt(), dp(9).toInt(), dp(9).toInt())
        layoutParams = LinearLayout.LayoutParams(dp(40).toInt(), dp(40).toInt())
        setOnClickListener { action() }
    }

    private fun round(fill: Int, radius: Float, line: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius * act.resources.displayMetrics.density
        if (line != 0) setStroke(dp(1).toInt().coerceAtLeast(1), line)
    }

    private fun chip(t: String, res: Int, what: () -> Unit) = TextView(act).apply {
        text = t
        textSize = 12.5f
        gravity = Gravity.CENTER
        typeface = MEDIUM
        maxLines = 1
        minWidth = dp(40).toInt()
        setPadding(dp(11).toInt(), 0, dp(12).toInt(), 0)
        if (res != 0) {
            setCompoundDrawablesRelativeWithIntrinsicBounds(res, 0, 0, 0)
            compoundDrawablePadding = dp(6).toInt()
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38).toInt()).also { it.marginEnd = dp(6).toInt() }
        isClickable = true
        setOnClickListener { what() }
        mark(this, false)
    }

    /** A tool: its icon over its name, so that all of them fit side by side. */
    private fun toolChip(t: Tool) = chip(t.title, 0) { choose(t) }.apply {
        textSize = 10.5f
        minWidth = dp(48).toInt()
        setPadding(dp(7).toInt(), dp(5).toInt(), dp(7).toInt(), dp(4).toInt())
        setCompoundDrawablesRelativeWithIntrinsicBounds(0, ICONS.getValue(t), 0, 0)
        compoundDrawablePadding = dp(2).toInt()
        includeFontPadding = false
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46).toInt()).also { it.marginEnd = dp(4).toInt() }
        mark(this, false)
    }

    private fun mark(v: TextView, on: Boolean) {
        v.background = if (on) round(act.getColor(R.color.accent), 10f, 0)
        else round(act.getColor(R.color.card), 10f, act.getColor(R.color.border))
        val c = if (on) Color.WHITE else act.getColor(R.color.text)
        v.setTextColor(c)
        v.compoundDrawableTintList = ColorStateList.valueOf(c)
        v.isSelected = on
    }

    private fun enable(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.4f
    }

    // ------------------------------------------------------------ the marks over the picture
    /** The measurements' lines, points and labels, and the loupe's ring. */
    private inner class Marks : View(act) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = MEDIUM
        }
        private val path = Path()
        private val hits = ArrayList<Pair<Measured, RectF>>()
        private val seg = FloatArray(4)

        fun labelAt(x: Float, y: Float): Measured? =
            hits.lastOrNull { (_, r) -> x >= r.left - dp(6) && x <= r.right + dp(6) && y >= r.top - dp(8) && y <= r.bottom + dp(8) }?.first

        override fun onDraw(c: Canvas) {
            hits.clear()
            if (meter == null) return
            val m = gl.matrix
            val s = sel
            val l = gl.loupe
            c.save()
            if (l != null) {
                // nothing across the loupe
                path.rewind()
                path.addCircle(l[2], l[3], l[4], Path.Direction.CW)
                c.clipOutPath(path)
            }
            // first all lines, then all labels: no line runs through a figure
            val e = editing
            val now = if (e != null) live else s
            for (it in items) if (it !== s && it !== e) shape(c, m, it, false)
            if (now != null) shape(c, m, now, true)
            else if (e != null) outline(c, m, e.tool, moved, e.closed, true)
            tool?.let { t -> if (pts.isNotEmpty() || aim != null) unfinished(c, m, t) }
            for (it in items) if (it !== s && it !== e) value(c, m, it, false)
            if (now != null) value(c, m, now, true)
            c.restore()
            if (l != null) ring(c, l)
        }

        private fun shape(c: Canvas, m: FloatArray, x: Measured, on: Boolean) {
            // (the box around the whole scan and a volume's space stay in the background)
            val faint = x.tool == Tool.VOLUME || x.tool == Tool.BOX && !on
            pairs(c, m, x.lines, if (on) ACCENT else WHITE, if (faint) 1.3f else 2f, if (!faint) 255 else if (x.tool == Tool.BOX) 110 else 170)
            outline(c, m, x.tool, x.points, x.closed, on)
        }

        private fun value(c: Canvas, m: FloatArray, x: Measured, on: Boolean) {
            val at = ViewCam.project(m, width, height, x.at) ?: return
            // (what is far outside the picture has no label at its edge)
            if (at[0] < -dp(20) || at[0] > width + dp(20) || at[1] < -dp(20) || at[1] > height + dp(20)) return
            val up = if (x.tool == Tool.COORDINATE) dp(20) else if (x.tool == Tool.BOX || x.tool == Tool.VOLUME) dp(12) else 0f
            hits.add(x to label(c, x.text(units), at[0], at[1] - up, on))
        }

        /** The points of a measurement and the lines between them, as its tool has them. */
        private fun outline(c: Canvas, m: FloatArray, t: Tool, p: List<V3>, closed: Boolean, on: Boolean) {
            val col = if (on) ACCENT else WHITE
            if ((t == Tool.AREA || t == Tool.VOLUME) && p.size > 2) flat(c, m, p, if (on) 70 else 45)
            val to = when (t) {
                Tool.DISTANCE, Tool.PATH, Tool.ANGLE, Tool.AREA, Tool.VOLUME -> p.size - 1
                else -> 0
            }
            for (i in 0 until to) stroke(c, m, p[i], p[i + 1], col, 2.2f, 255)
            if (p.size > 2 && (t == Tool.AREA || t == Tool.VOLUME || closed)) stroke(c, m, p.last(), p[0], col, 2.2f, 255)
            for (q in p) dot(c, m, q, if (on) 6f else 3.5f, if (on) WHITE else col, if (on) ACCENT else 0)
        }

        private fun unfinished(c: Canvas, m: FloatArray, t: Tool) {
            val p = ArrayList(pts)
            aim?.let { p.add(it) }
            for (i in 0 until p.size - 1) if (t != Tool.RADIUS && t != Tool.PLANE || i < 2) stroke(c, m, p[i], p[i + 1], ACCENT, 2.2f, 255)
            if (t.open && t != Tool.PATH && p.size > 2) stroke(c, m, p.last(), p[0], ACCENT, 1.3f, 130)
            for ((i, q) in p.withIndex()) {
                // the first one, larger, once a tap on it closes the outline
                dot(c, m, q, if (i == 0 && t.open && p.size > 2) 8f else 6f, WHITE, ACCENT)
            }
            if (p.size > 1 && t != Tool.RADIUS && t != Tool.PLANE) {
                val a = p[p.size - 2]
                val b = p[p.size - 1]
                ViewCam.project(m, width, height, (a + b) * 0.5)?.let { label(c, units.length((b - a).length()), it[0], it[1], false) }
            }
        }

        /** A line in space, cut where it goes behind the eye. */
        private fun cut(m: FloatArray, a: V3, b: V3): Boolean {
            val wa = m[3] * a.x + m[7] * a.y + m[11] * a.z + m[15]
            val wb = m[3] * b.x + m[7] * b.y + m[11] * b.z + m[15]
            val near = 1e-3 * max(1.0, max(wa, wb))
            if (wa < near && wb < near) return false
            val p = if (wa < near) a + (b - a) * ((near - wa) / (wb - wa)) else a
            val q = if (wb < near) b + (a - b) * ((near - wb) / (wa - wb)) else b
            val s = ViewCam.project(m, width, height, p) ?: return false
            val e = ViewCam.project(m, width, height, q) ?: return false
            seg[0] = s[0]
            seg[1] = s[1]
            seg[2] = e[0]
            seg[3] = e[1]
            return true
        }

        private fun stroke(c: Canvas, m: FloatArray, a: V3, b: V3, color: Int, width: Float, alpha: Int) {
            if (!cut(m, a, b)) return
            val d = resources.displayMetrics.density
            line.color = Color.argb(alpha * 130 / 255, 0, 0, 0)      // a dark edge: seen on any scan
            line.strokeWidth = (width + 2f) * d
            c.drawLine(seg[0], seg[1], seg[2], seg[3], line)
            line.color = color
            line.alpha = alpha
            line.strokeWidth = width * d
            c.drawLine(seg[0], seg[1], seg[2], seg[3], line)
        }

        private fun pairs(c: Canvas, m: FloatArray, p: List<V3>, color: Int, width: Float, alpha: Int) {
            for (i in 0 until p.size - 1 step 2) stroke(c, m, p[i], p[i + 1], color, width, alpha)
        }

        private fun flat(c: Canvas, m: FloatArray, p: List<V3>, alpha: Int) {
            path.rewind()
            for ((i, q) in p.withIndex()) {
                val s = ViewCam.project(m, width, height, q) ?: return
                if (i == 0) path.moveTo(s[0], s[1]) else path.lineTo(s[0], s[1])
            }
            path.close()
            fill.color = ACCENT
            fill.alpha = alpha
            c.drawPath(path, fill)
        }

        private fun dot(c: Canvas, m: FloatArray, p: V3, r: Float, color: Int, edge: Int) {
            val s = ViewCam.project(m, width, height, p) ?: return
            val d = resources.displayMetrics.density
            fill.color = if (edge != 0) edge else Color.argb(150, 0, 0, 0)
            c.drawCircle(s[0], s[1], (r + if (edge != 0) 0f else 1.2f) * d, fill)
            fill.color = color
            c.drawCircle(s[0], s[1], (if (edge != 0) r * 0.55f else r) * d, fill)
        }

        /** A value on the picture, centred on (x, y); always whole and between the bars. */
        private fun label(c: Canvas, t: String, x0: Float, y0: Float, on: Boolean): RectF {
            words.textSize = 13f * resources.displayMetrics.scaledDensity
            val w = words.measureText(t) / 2 + dp(8)
            val h = dp(12)
            val x = x0.coerceIn(w + dp(4), max(w + dp(4), width - w - dp(4)))
            val lo = head.height + h + dp(4)
            val y = y0.coerceIn(lo, max(lo, height - foot.height - h - dp(4)))
            val r = RectF(x - w, y - h, x + w, y + h)
            fill.color = Color.argb(222, 12, 14, 18)
            c.drawRoundRect(r, dp(7), dp(7), fill)
            line.strokeWidth = dp(1) * if (on) 1.6f else 1f
            line.color = if (on) ACCENT else Color.argb(90, 255, 255, 255)
            c.drawRoundRect(r, dp(7), dp(7), line)
            c.drawText(t, x, y - (words.descent() + words.ascent()) / 2, words)
            return r
        }

        private fun ring(c: Canvas, l: FloatArray) {
            val x = l[2]
            val y = l[3]
            val r = l[4]
            line.color = Color.argb(150, 0, 0, 0)
            line.strokeWidth = dp(4)
            c.drawCircle(x, y, r, line)
            val on = if (aiming) aim != null else true
            line.color = if (on) WHITE else act.getColor(R.color.danger)
            line.strokeWidth = dp(2)
            c.drawCircle(x, y, r, line)
            // the cross marks the scan point that is meant (it may lie a little beside the finger)
            val p = if (aiming) aim else moved.getOrNull(moving)
            val s = p?.let { ViewCam.project(ViewCam.loupe(gl.matrix, width, height, l[0], l[1], (2 * r).toInt(), PointCloudView.LOUPE_ZOOM),
                (2 * r).toInt(), (2 * r).toInt(), it) } ?: return
            val cx = x - r + s[0]
            val cy = y - r + s[1]
            if (hypot(cx - x, cy - y) > r - dp(6)) return
            for ((w, col) in arrayOf(3.6f to Color.argb(170, 0, 0, 0), 1.7f to ACCENT)) {
                line.color = col
                line.strokeWidth = w * resources.displayMetrics.density
                c.drawLine(cx - dp(13), cy, cx - dp(4), cy, line)
                c.drawLine(cx + dp(4), cy, cx + dp(13), cy, line)
                c.drawLine(cx, cy - dp(13), cx, cy - dp(4), line)
                c.drawLine(cx, cy + dp(4), cx, cy + dp(13), line)
            }
        }
    }

    companion object {
        /** Worked out at once, also while a point is dragged. */
        private val QUICK = setOf(Tool.DISTANCE, Tool.PATH, Tool.ANGLE, Tool.COORDINATE, Tool.RADIUS)
        /** All figures in the list (their label shows several at once). */
        private val SHOW_ALL = setOf(Tool.COORDINATE, Tool.RADIUS, Tool.BOX)
        private val ICONS = mapOf(Tool.DISTANCE to R.drawable.ic_m_distance, Tool.PATH to R.drawable.ic_m_path,
            Tool.ANGLE to R.drawable.ic_m_angle, Tool.COORDINATE to R.drawable.ic_m_coordinate,
            Tool.RADIUS to R.drawable.ic_m_radius, Tool.PLANE to R.drawable.ic_m_plane, Tool.BOX to R.drawable.ic_m_box,
            Tool.AREA to R.drawable.ic_m_area, Tool.VOLUME to R.drawable.ic_m_volume)
        private val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        private const val WHITE = Color.WHITE
        private const val BAR = 222                                // how opaque the bars are
        private val ACCENT = Color.rgb(77, 163, 255)               // the PC's colour for what is selected
    }
}
