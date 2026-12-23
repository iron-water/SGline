package sgline.canvas

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.PointF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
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

/** One view owns a single page side. Recreate it when changing documents or sides. */
class PaperView(context: Context) : FrameLayout(context) {
    /** Return the stroke added to the scene, or null for an edit that created no ink. */
    var onInk: ((List<Pt>, Brush, Long, Float?) -> Stroke?)? = null
    var onStroke: (List<Pt>, Brush, Long) -> Unit = { _, _, _ -> }
    var onToggleSeam: (Float) -> Unit = {}
    var seamDurationMillis = 280L
    var seamInterpolator: TimeInterpolator = PathInterpolator(.2f, 0f, 0f, 1f)
    var inputSeam: Float? = null
        internal set
    var onCursor: (Pt) -> Unit = {}
    var onContact: (Boolean) -> Unit = {}
    var onDisk: (Pt) -> Unit = {}
    var onTap: (Pt) -> Boolean = { false }
    private val ignoreHold: (Pt) -> Unit = {}
    var onHold: (Pt) -> Unit = ignoreHold
    /** Declining a hold preserves every sample, including the initial slow dot. */
    var onTryHold: ((Pt) -> Boolean)? = null
    internal val hasHoldHandler get() = onTryHold != null || onHold !== ignoreHold
    var onControlDrag: (Pt, Pt) -> Boolean = { _, _ -> false }
    var drawObject: (Canvas, Obj) -> Unit
        get() = drawing.drawObject
        set(value) {
            if (drawing.drawObject === value) return
            drawing.drawObject = value
            surface.invalidate()
        }

    internal var paperLayout = PaperLayout.of(emptyMap())
        private set
    internal var brush = Brush()
        private set
    internal var viewport = PaperViewport()
        private set
    private var nextViewport: PaperViewport? = null
    private var resizePending = false
    private var contact = false
    private var shown = false
    private var target = paperLayout
    private var animator: ValueAnimator? = null
    private var windows = emptyMap<Float, PaperWindow>()
    private val scroll = mutableMapOf<Float, Float>()
    internal val controls = SeamControls(resources.displayMetrics.density)
    private var paper = Paper.DOTS
    private var dark = false
    private var highlight: Box? = null
    private var highlightSeam: Float? = null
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
            drawing.draw(canvas, paperLayout, paper, dark, highlight, rasterScale, highlightSeam)
            input.drawGuide(canvas)
            canvas.restoreToCount(saved)
            controls.draw(canvas, paperLayout, viewport, dark)
        }
    }

    private data class PendingInk(val source: Stroke, val section: PaperSection)
    private val pending = linkedMapOf<InProgressStrokeId, PendingInk>()
    private var activeSection: PaperSection? = null
    private var nextPreviewId = 0L
    private val frozen get() = contact || pending.isNotEmpty()
    private val settleZoom = Runnable {
        val scale = rasterBucket(viewport.scale)
        if (rasterScale != scale) {
            rasterScale = scale
            surface.invalidate()
        }
    }
    private val prepareWetInk = Runnable { wet?.eagerInit() }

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
                val handoffs = mutableMapOf<String, InkStroke>()
                for ((id, stroke) in strokes) {
                    val entry = pending.remove(id) ?: continue
                    if (items.any { it == entry.source }) handoffs[entry.source.id] = stroke
                }
                updateDryInk(handoffs)
                layer.removeFinishedStrokes(strokes.keys)
                if (pending.isEmpty()) {
                    nextViewport?.let {
                        viewport = it
                        refreshViewport()
                    }
                    nextViewport = null
                    resumeLayout()
                }
            }
        })
        wet = layer
        addView(layer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        updateWetMask()
        return layer
    }

    /** The caller supplies all items on this side, including folded strips so their buttons remain reachable. */
    fun show(items: List<Item>, brush: Brush, paper: Paper, dark: Boolean, highlight: Box?, highlightSeam: Float? = null) {
        val strips = PaperLayout.windows(items, scroll)
        scroll.keys.retainAll(strips.keys)
        // A closed strip stays behind its shrinking clip during the exit animation. In old logs
        // multiple answers may share an anchor but have different fold states.
        val drawable = items.filterNot { item -> item.folded && item.seam?.let { strips[it]?.open } != false }
        present(drawable, brush, paper, dark, highlight, highlightSeam, strips, PaperLayout.expanded(strips), animate = shown)
    }

    /** Explicit single-opening geometry for clients supplying a prefiltered scene. */
    fun show(items: List<Item>, brush: Brush, paper: Paper, dark: Boolean, seam: Float?, gap: Float, highlight: Box?) {
        present(items, brush, paper, dark, highlight, null, emptyMap(), PaperLayout.of(seam, gap), animate = false)
    }

    private fun present(items: List<Item>, brush: Brush, paper: Paper, dark: Boolean, highlight: Box?,
        highlightSeam: Float?, windows: Map<Float, PaperWindow>, layout: PaperLayout, animate: Boolean) {
        val inkChanged = items != this.items || dark != this.dark
        val paperChanged = this.paper != paper || this.highlight != highlight || this.highlightSeam != highlightSeam
        val changed = windows != this.windows
        this.windows = windows
        this.items = items
        this.brush = brush
        this.paper = paper
        this.dark = dark
        this.highlight = highlight
        this.highlightSeam = highlightSeam
        shown = true
        if (layout != target) {
            target = layout
            stopAnimation()
            if (!frozen) resumeLayout(animate)
        }
        if (changed) positionControls()
        if (inkChanged) updateDryInk()
        else if (paperChanged || changed) surface.invalidate()
    }

    private fun stopAnimation() {
        animator?.cancel()
        animator = null
    }

    /** Ink's front buffer is in screen pixels. Keep the entire transform fixed until pen-up and handoff. */
    private fun resumeLayout(animate: Boolean = true) {
        if (frozen) return
        if (resizePending) resizeViewport()
        if (target == paperLayout || animator?.isRunning == true) return
        if (target.openings.size == paperLayout.openings.size && target.openings.all {
                paperLayout.openingAt(it.seam)?.gap == it.gap
            }) {
            applyLayout(target)
            return
        }
        if (!animate || !isAttachedToWindow || seamDurationMillis <= 0 || !ValueAnimator.areAnimatorsEnabled()) {
            applyLayout(target)
            return
        }
        val start = paperLayout
        val end = target
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = seamDurationMillis
            interpolator = seamInterpolator
            addUpdateListener { applyLayout(start.transition(end, it.animatedFraction)) }
        }
        animator = animation
        animation.start()
    }

    private fun applyLayout(layout: PaperLayout) {
        if (paperLayout == layout) return
        paperLayout = layout
        viewport.constrain(layout.height)
        positionControls()
        // A running animation has no wet strokes. The first pen-down reconstructs its exact clip.
        if (layout.openings.isEmpty()) updateWetMask()
        surface.invalidate()
    }

    internal fun scrollSeam(seam: Float, distance: Float): Boolean {
        val opening = target.openingAt(seam) ?: return false
        if (opening.maxScroll <= 0f) return false
        val delta = distance / viewport.scale
        target = target.scroll(seam, delta)
        scroll[seam] = requireNotNull(target.openingAt(seam)).scroll
        if (pending.isEmpty()) {
            stopAnimation()
            applyLayout(paperLayout.scroll(seam, delta))
            if (!contact) resumeLayout()
        }
        return true
    }

    private fun positionControls() = controls.position(paperLayout, windows, viewport, width, height)

    /** Position of a canonical point in window pixels, for an AndroidView overlay. */
    fun screenPoint(pt: Pt, seam: Float? = inputSeam): PointF {
        val location = IntArray(2)
        getLocationInWindow(location)
        val y = pt.y + paperLayout.objectOffset(pt.y, seam)
        return PointF(location[0] + viewport.viewX(pt.x), location[1] + viewport.viewY(y))
    }

    fun snapshot(): Bitmap = snapshot(items)
    fun snapshot(items: List<Item>): Bitmap = drawing.snapshot(items, paperLayout, paper, dark)
    fun snapshot(items: List<Item>, seam: Float?, gap: Float): Bitmap =
        drawing.snapshot(items, PaperLayout.of(seam, gap), paper, dark)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (frozen) {
            resizePending = true
            updateWetMask()
        } else resizeViewport()
    }

    private fun resizeViewport() {
        resizePending = false
        viewport.resize(width, height, paperLayout.height)
        rasterScale = rasterBucket(viewport.scale)
        positionControls()
        updateWetMask()
        surface.invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        wetLayer()
        post(prepareWetInk)
        resumeLayout(animate = false)
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        input.reset()
        contact = false
        inputSeam = null
        controls.pressed = null
        activeSection = null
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
            stopAnimation()
            contact = true
            onContact(true)
            requestFocus()
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        input.touch(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            contact = false
            onContact(false)
            parent?.requestDisallowInterceptTouchEvent(false)
            resumeLayout()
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
        activeSection = section
        val layer = wetLayer()
        if (paperLayout.openings.isNotEmpty()) updateWetMask()
        return layer.startStroke(first.inkInput(), style.brush(brush, dark),
            paperMatrix(viewport.scale, viewport.x, viewport.viewY(section.offset)))
    }

    internal fun addInk(id: InProgressStrokeId, points: MutableStrokeInputBatch) {
        checkNotNull(wet).addToStroke(points, id)
    }

    internal fun cancelInk(id: InProgressStrokeId) {
        activeSection = null
        wet?.cancelStroke(id)
    }

    internal fun finishTrail(id: InProgressStrokeId?, points: List<Pt>, brush: Brush, started: Long, section: PaperSection) {
        inputSeam = section.seam
        val commit = onInk
        val accepted = if (commit != null) commit(points, brush, started, section.seam) else {
            onStroke(points, brush, started)
            if (id == null) return
            items.lastOrNull { it is Stroke && it.author == Author.USER && it.started == started &&
                it.brush == brush && it.seam == section.seam && it.points == points } as? Stroke
                ?: Stroke("\u0000ink:${nextPreviewId++}", points, brush, started, seam = section.seam)
        }
        if (id == null) return
        if (accepted == null || wet == null) return cancelInk(id)
        activeSection = null
        pending[id] = PendingInk(accepted, section)
        // Use the host's committed ID immediately. The next authoritative show() supersedes this
        // copy, including undo or deletion. No wall-clock expiry can erase ink during a slow redraw.
        if (items.none { it.id == accepted.id }) items = items + accepted else updateDryInk()
        checkNotNull(wet).finishStroke(points.last().inkInput(), id)
    }

    internal fun invalidateGuide() = surface.invalidate()

    internal fun moveViewport(fromX: Float, fromY: Float, toX: Float, toY: Float, factor: Float) {
        if (pending.isNotEmpty()) {
            val queued = nextViewport ?: viewport.copy().also { nextViewport = it }
            queued.move(fromX, fromY, toX, toY, factor, paperLayout.height)
            return
        }
        viewport.move(fromX, fromY, toX, toY, factor, paperLayout.height)
        refreshViewport()
    }

    private fun refreshViewport() {
        positionControls()
        updateWetMask()
        surface.invalidate()
        removeCallbacks(settleZoom)
        postDelayed(settleZoom, 120)
    }

    private fun updateDryInk(handoffs: Map<String, InkStroke> = emptyMap()) {
        val hidden = pending.values.mapTo(mutableSetOf()) { it.source.id }
        val stored = items.filterIsInstance<Stroke>().filterNot { it.id in hidden }
        drawing.update(items, stored, dark, handoffs)
        surface.invalidate()
    }

    private fun updateWetMask() {
        val layer = wet ?: return
        val mask = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            val left = viewport.viewX(0f).coerceIn(0f, width.toFloat())
            val right = viewport.viewX(PAGE_W).coerceIn(0f, width.toFloat())
            addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            for (section in paperLayout.sections) {
                if (activeSection != null && activeSection != section && pending.values.none { it.section == section }) continue
                val top = viewport.viewY(section.viewTop).coerceIn(0f, height.toFloat())
                val bottom = viewport.viewY(section.viewBottom).coerceIn(0f, height.toFloat())
                if (bottom > top) addRect(left, top, right, bottom, Path.Direction.CW)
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
}
