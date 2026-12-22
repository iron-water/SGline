package sgline.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.PointF
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke as InkStroke
import kotlin.math.pow
import kotlin.math.round
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Brush
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.PAGE_W
import sgline.scene.Paper
import sgline.scene.Pt
import sgline.scene.Stroke

class PaperView(context: Context) : FrameLayout(context) {
    var onStroke: (List<Pt>, Brush, Long) -> Unit = { _, _, _ -> }
    var onCursor: (Pt) -> Unit = {}
    var onContact: (Boolean) -> Unit = {}
    var onDisk: (Pt) -> Unit = {}

    /** Return true to consume a short point press before it becomes a stroke. */
    var onTap: (Pt) -> Boolean = { false }
    private val ignoreHold: (Pt) -> Unit = {}

    /** A stationary finger or mouse press consumes the contact when a handler is installed. */
    var onHold: (Pt) -> Unit = ignoreHold
    internal val hasHoldHandler get() = onHold !== ignoreHold

    /** Receives the start and end of a drag. Return true to consume its ink or editing trail. */
    var onControlDrag: (Pt, Pt) -> Boolean = { _, _ -> false }
    var drawObject: (Canvas, Obj) -> Unit
        get() = drawing.drawObject
        set(value) {
            if (drawing.drawObject === value) return
            drawing.drawObject = value
            surface.invalidate()
        }

    internal var paperLayout = PaperLayout.of(null, 0f)
        private set
    internal var brush = Brush()
        private set
    internal var viewport = PaperViewport()
        private set
    private var nextViewport: PaperViewport? = null

    private var paper = Paper.DOTS
    private var dark = false
    private var highlight: Box? = null
    private var items = emptyList<Item>()
    private var rasterScale = 1f
    private val style = InkStyle()
    private val drawing = PaperDrawing(style)
    private val input = PaperInput(this)
    private var wet: InProgressStrokesView? = null
    private val surface = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(if (dark) 0xff151618.toInt() else 0xffd5dbe0.toInt())
            val saved = canvas.save()
            canvas.translate(viewport.x, viewport.y)
            canvas.scale(viewport.scale, viewport.scale)
            drawing.draw(canvas, paperLayout, paper, dark, highlight, rasterScale)
            input.drawGuide(canvas)
            canvas.restoreToCount(saved)
        }
    }

    private class PendingInk(val source: Stroke) {
        var persistedId: String? = null
        var finished: InkStroke? = null
        var expiresAt = 0L

        fun matches(other: Stroke): Boolean =
            other.author == Author.USER && other.started == source.started &&
                other.brush == source.brush && other.points == source.points
    }

    private val pending = linkedMapOf<InProgressStrokeId, PendingInk>()
    private var nextPreviewId = 0L
    private val settleZoom = Runnable {
        val scale = rasterBucket(viewport.scale)
        if (rasterScale != scale) {
            rasterScale = scale
            surface.invalidate()
        }
    }
    private val prepareWetInk = Runnable { wet?.eagerInit() }
    private val expireBridges = Runnable {
        val now = SystemClock.uptimeMillis()
        if (pending.values.removeAll { it.expiresAt in 1..now && it.persistedId == null }) updateDryInk()
    }

    init {
        isFocusableInTouchMode = true
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun wetLayer(): InProgressStrokesView {
        wet?.let { return it }
        val layer = InProgressStrokesView(context)
        layer.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        layer.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
            override fun onStrokesFinished(strokes: Map<InProgressStrokeId, InkStroke>) {
                val expires = SystemClock.uptimeMillis() + BRIDGE_MS
                for ((id, stroke) in strokes) {
                    pending[id]?.let {
                        it.finished = stroke
                        it.expiresAt = expires
                    }
                }
                updateDryInk()
                layer.removeFinishedStrokes(strokes.keys)
                if (pending.values.none { it.finished == null }) {
                    nextViewport?.let {
                        viewport = it
                        refreshViewport()
                    }
                    nextViewport = null
                }
            }
        })
        wet = layer
        addView(layer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        updateWetMask()
        return layer
    }

    /** Items are the caller's visible scene. Input callbacks use page coordinates. A tap, hold
     * or drag point on the inserted strip uses expanded Y to hit its pre-positioned objects. */
    fun show(items: List<Item>, brush: Brush, paper: Paper, dark: Boolean, seam: Float?, gap: Float, highlight: Box?) {
        val layout = PaperLayout.of(seam, gap)
        val layoutChanged = layout != paperLayout
        if (layoutChanged || dark != this.dark) input.cancel()
        val inkChanged = items != this.items || dark != this.dark
        val paperChanged = this.paper != paper || this.highlight != highlight
        this.items = items
        this.brush = brush
        this.paper = paper
        this.dark = dark
        this.highlight = highlight
        if (layoutChanged) {
            paperLayout = layout
            viewport.constrain(layout.height)
            nextViewport?.constrain(layout.height)
            updateWetMask()
        }
        if (inkChanged) updateDryInk()
        else if (layoutChanged || paperChanged) surface.invalidate()
    }

    /** Position of a canonical page point in window pixels, for an AndroidView overlay. */
    fun screenPoint(pt: Pt): PointF {
        val location = IntArray(2)
        getLocationInWindow(location)
        return PointF(location[0] + viewport.viewX(pt.x), location[1] + viewport.viewY(paperLayout.lift(pt.y)))
    }

    /** Full page at the current paper style and fold, independent of pan and zoom. */
    fun snapshot(): Bitmap = snapshot(items)

    /** Compose when the caller supplies a scene filtered for its destination. */
    fun snapshot(items: List<Item>, seam: Float? = paperLayout.seam, gap: Float = paperLayout.gap): Bitmap =
        drawing.snapshot(items, PaperLayout.of(seam, gap), paper, dark)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        input.cancel()
        nextViewport = null
        viewport.fit(w, h, paperLayout.height)
        rasterScale = rasterBucket(viewport.scale)
        updateWetMask()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        wetLayer()
        post(prepareWetInk)
    }

    override fun onDetachedFromWindow() {
        input.reset()
        onContact(false)
        removeCallbacks(prepareWetInk)
        removeCallbacks(settleZoom)
        // The authoring view in Ink 1.0.0 can crash when reattached on API 29–32.
        wet?.let { layer ->
            layer.clearFinishedStrokesListeners()
            removeView(layer)
        }
        wet = null
        nextViewport = null
        pending.clear()
        updateDryInk()
        drawing.clearTiles()
        super.onDetachedFromWindow()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            onContact(true)
            requestFocus()
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        input.touch(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            onContact(false)
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun onHoverEvent(event: MotionEvent): Boolean = input.hover(event) || super.onHoverEvent(event)

    override fun onGenericMotionEvent(event: MotionEvent): Boolean = input.generic(event) || super.onGenericMotionEvent(event)

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        diskShortcut(keyCode, event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (diskShortcut(keyCode, event)) return input.openDisk()
        return super.onKeyUp(keyCode, event)
    }

    internal fun startInk(first: Pt, brush: Brush, section: PaperSection): InProgressStrokeId {
        nextViewport = null
        return wetLayer().startStroke(first.inkInput(), style.brush(brush, dark),
            paperMatrix(viewport.scale, viewport.x, viewport.viewY(section.offset)))
    }

    internal fun addInk(id: InProgressStrokeId, points: MutableStrokeInputBatch) {
        checkNotNull(wet).addToStroke(points, id)
    }

    internal fun cancelInk(id: InProgressStrokeId) {
        wet?.cancelStroke(id)
    }

    internal fun finishInk(id: InProgressStrokeId, points: List<Pt>, brush: Brush, started: Long) {
        val preview = Stroke("\u0000ink:${nextPreviewId++}", points, brush, started)
        pending[id] = PendingInk(preview)
        checkNotNull(wet).finishStroke(points.last().inkInput(), id)
        onStroke(points, brush, started)
    }

    internal fun invalidateGuide() = surface.invalidate()

    internal fun moveViewport(fromX: Float, fromY: Float, toX: Float, toY: Float, factor: Float) {
        // Ink 1.0 retains its front buffer in screen pixels. Accumulate the gesture until the
        // finished marks are in our scene, then move those marks together with the paper.
        if (pending.values.any { it.finished == null }) {
            val queued = nextViewport ?: viewport.copy().also { nextViewport = it }
            queued.move(fromX, fromY, toX, toY, factor, paperLayout.height)
            return
        }
        viewport.move(fromX, fromY, toX, toY, factor, paperLayout.height)
        refreshViewport()
    }

    private fun refreshViewport() {
        updateWetMask()
        surface.invalidate()
        removeCallbacks(settleZoom)
        postDelayed(settleZoom, 120)
    }

    private fun updateDryInk() {
        val stored = items.filterIsInstance<Stroke>()
        val byId = stored.associateBy(Stroke::id)
        val claimed = mutableSetOf<String>()
        val hidden = mutableSetOf<String>()
        val bridges = mutableListOf<Stroke>()
        val handoffs = mutableMapOf<String, InkStroke>()
        var nextExpiry = Long.MAX_VALUE
        val waiting = pending.values.iterator()
        while (waiting.hasNext()) {
            val entry = waiting.next()
            val matching = entry.persistedId?.let { byId[it]?.takeIf(entry::matches) }
                ?: stored.firstOrNull { entry.persistedId == null && it.id !in claimed && entry.matches(it) }
            if (matching != null) {
                entry.persistedId = matching.id
                claimed += matching.id
            }
            val finished = entry.finished
            if (finished == null) {
                matching?.let { hidden += it.id }
                continue
            }
            if (matching != null) {
                handoffs[matching.id] = finished
                waiting.remove()
            } else if (entry.persistedId == null) {
                bridges += entry.source
                nextExpiry = minOf(nextExpiry, entry.expiresAt)
                handoffs[entry.source.id] = finished
            } else {
                waiting.remove()
            }
        }
        removeCallbacks(expireBridges)
        if (nextExpiry != Long.MAX_VALUE) {
            // Compose may publish the authoritative item after the native handoff.
            postDelayed(expireBridges, (nextExpiry - SystemClock.uptimeMillis()).coerceAtLeast(0L))
        }
        drawing.update(items, stored.filterNot { it.id in hidden } + bridges, dark, handoffs)
        surface.invalidate()
    }

    private fun updateWetMask() {
        val layer = wet ?: return
        val layout = paperLayout
        val mask = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            val left = viewport.viewX(0f).coerceIn(0f, width.toFloat())
            val right = viewport.viewX(PAGE_W).coerceIn(0f, width.toFloat())
            val top = viewport.viewY(0f).coerceIn(0f, height.toFloat())
            val bottom = viewport.viewY(layout.height).coerceIn(0f, height.toFloat())
            addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            val seam = layout.seam
            if (seam == null) {
                if (bottom > top) addRect(left, top, right, bottom, Path.Direction.CW)
            } else {
                val splitTop = viewport.viewY(seam).coerceIn(top, bottom)
                val splitBottom = viewport.viewY(seam + layout.gap).coerceIn(top, bottom)
                if (splitTop > top) addRect(left, top, right, splitTop, Path.Direction.CW)
                if (bottom > splitBottom) addRect(left, splitBottom, right, bottom, Path.Direction.CW)
            }
        }
        layer.maskPath = mask
    }

    private fun diskShortcut(keyCode: Int, event: KeyEvent): Boolean =
        keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_F10 && event.isShiftPressed

    private fun rasterBucket(scale: Float): Float {
        val steps = round(kotlin.math.log2(scale) * 2f)
        return 2f.pow(steps / 2f).coerceIn(.5f, 4f)
    }

    private companion object {
        const val BRIDGE_MS = 500L
    }
}
