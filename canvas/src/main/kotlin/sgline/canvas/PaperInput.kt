package sgline.canvas

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.strokes.MutableStrokeInputBatch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import sgline.scene.Brush
import sgline.scene.Editing
import sgline.scene.PAGE_W
import sgline.scene.Pt
import sgline.scene.Tool

internal class PaperInput(private val view: PaperView) {
    private sealed interface Gesture {
        sealed class Press(val id: Int, val stylus: Boolean, val time: Long, val startX: Float, val startY: Float) : Gesture {
            var dragged = false
            var holdChecked = false
        }

        class Trail(id: Int, stylus: Boolean, val brush: Brush, val section: PaperSection,
            time: Long, val started: Long, startX: Float, startY: Float, val first: Pt, val wet: InProgressStrokeId?) :
            Press(id, stylus, time, startX, startY) {
            val points = mutableListOf(first)
        }
        class Tap(id: Int, stylus: Boolean, time: Long, x: Float, y: Float) : Press(id, stylus, time, x, y)
        class Pan(val id: Int, var x: Float, var y: Float, val seam: Float?) : Gesture
        class Pinch(val first: Int, val second: Int, var sample: Span) : Gesture
        data object Held : Gesture
    }

    private data class Span(val x: Float, val y: Float, val size: Float)

    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    private val holdTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private var gesture: Gesture? = null
    private val hold = Runnable {
        (gesture as? Gesture.Press)?.let(::dispatchHold)
    }
    private var penContact: Int? = null
    private var cursor: Pt? = null
    private var lastPenHover = Long.MIN_VALUE
    private var barrelDown = false
    private var secondaryDown = false
    private val samples by lazy(LazyThreadSafetyMode.NONE) { MutableStrokeInputBatch() }
    private val guidePath = Path()
    private val dashes = DashPathEffect(floatArrayOf(4f, 3f), 0f)
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xff7d858e.toInt()
    }

    fun touch(event: MotionEvent) {
        val index = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancel()
                penContact = event.getPointerId(index).takeIf { event.isStylus(index) }
                if (event.isSecondaryMouse(index)) {
                    if (!secondaryDown) at(event, index)?.let(view.onDisk)
                    secondaryDown = true
                } else start(event, index)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.isStylus(index)) {
                    if (penContact != null) return
                    penContact = event.getPointerId(index)
                    cancel()
                    start(event, index)
                } else if (penContact == null && !recentPenHover(event)) {
                    view.removeCallbacks(hold)
                    pinch(event)
                }
            }
            MotionEvent.ACTION_MOVE -> move(event)
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val id = event.getPointerId(index)
                when (val current = gesture) {
                    is Gesture.Pinch -> if (id == current.first || id == current.second) {
                        gesture = null
                        pinch(event, index)
                    }
                    is Gesture.Press -> if (id == current.id) finish(event, index, current)
                    is Gesture.Pan -> if (id == current.id) gesture = null
                    Gesture.Held -> if (event.actionMasked == MotionEvent.ACTION_UP) gesture = null
                    null -> Unit
                }
                if (id == penContact) {
                    penContact = null
                    lastPenHover = event.eventTime
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) secondaryDown = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (penContact != null) lastPenHover = event.eventTime
                penContact = null
                secondaryDown = false
                barrelDown = false
                cancel()
            }
        }
    }

    fun hover(event: MotionEvent): Boolean {
        val stylus = event.isStylus(0)
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            if (stylus) lastPenHover = event.eventTime
            return stylus
        }
        val point = at(event, 0)
        if (stylus) {
            lastPenHover = event.eventTime
            syncBarrel(event.buttonState and PEN_BUTTONS != 0, point)
        }
        return stylus || point != null
    }

    fun generic(event: MotionEvent): Boolean {
        return when (event.actionMasked) {
            MotionEvent.ACTION_SCROLL -> {
                if (gesture is Gesture.Press || gesture == Gesture.Held) return true
                val scroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val horizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                if (event.metaState and KeyEvent.META_CTRL_ON != 0) {
                    view.moveViewport(event.x, event.y, event.x, event.y, 1.15f.pow(scroll))
                } else {
                    val step = 42f * view.resources.displayMetrics.density
                    val seam = section(event.x, event.y)?.seam
                    if (seam == null || !view.scrollSeam(seam, -scroll * step)) {
                        view.moveViewport(0f, 0f, horizontal * step, scroll * step, 1f)
                    }
                }
                at(event, 0)
                true
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                when {
                    event.isStylus(0) && event.actionButton and PEN_BUTTONS != 0 -> {
                        syncBarrel(event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS, at(event, 0))
                        val trail = gesture as? Gesture.Trail
                        val index = trail?.let { event.findPointerIndex(it.id) } ?: -1
                        if (trail != null && index >= 0) switchStylusTool(event, index, trail)
                        true
                    }
                    event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE &&
                        event.actionButton == MotionEvent.BUTTON_SECONDARY -> {
                        val down = event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS
                        if (down && !secondaryDown) at(event, 0)?.let(view.onDisk)
                        secondaryDown = down
                        true
                    }
                    else -> false
                }
            }
            else -> false
        }
    }

    fun openDisk(): Boolean {
        val point = cursor ?: pointAt(view.width / 2f, view.height / 2f) ?: return false
        view.onDisk(point)
        return true
    }

    fun cancel() {
        view.removeCallbacks(hold)
        val current = gesture
        gesture = null
        view.controls.pressed = null
        if (current is Gesture.Trail) current.wet?.let(view::cancelInk)
        view.invalidateGuide()
    }

    fun reset() {
        view.removeCallbacks(hold)
        gesture = null
        cursor = null
        penContact = null
        lastPenHover = Long.MIN_VALUE
        barrelDown = false
        secondaryDown = false
    }

    fun drawGuide(canvas: Canvas) {
        val current = gesture as? Gesture.Trail ?: return
        if (current.wet != null) return
        val last = current.points.last()
        val offset = current.section.offset
        val saved = canvas.save()
        canvas.clipRect(0f, current.section.viewTop, PAGE_W, current.section.viewBottom)
        if (current.brush.tool == Tool.LASSO) {
            guidePath.rewind()
            guidePath.moveTo(current.first.x, current.first.y + offset)
            for (point in current.points) guidePath.lineTo(point.x, point.y + offset)
            guide.pathEffect = dashes
            guide.strokeWidth = 1f
            canvas.drawPath(guidePath, guide)
        } else {
            guide.pathEffect = null
            guide.strokeWidth = .8f
            canvas.drawCircle(last.x, last.y + offset, Editing.ERASER_RADIUS, guide)
        }
        canvas.restoreToCount(saved)
    }

    private fun start(event: MotionEvent, index: Int) {
        val stylus = event.isStylus(index)
        if (event.isFinger(index) && recentPenHover(event)) return
        val id = event.getPointerId(index)
        val x = event.getX(index)
        val y = event.getY(index)
        val brush = effectiveBrush(event, index, stylus)
        val section = section(x, y)
        val button = view.controls.hit(x, y, stylus)
        if (button != null) {
            view.controls.pressed = button
            view.invalidateGuide()
        }
        if (brush.tool == Tool.PAN || event.buttonState and MotionEvent.BUTTON_TERTIARY != 0) {
            gesture = if (button == null) Gesture.Pan(id, x, y, section?.seam)
                else Gesture.Tap(id, stylus, event.eventTime, x, y)
            return
        }
        val point = at(event, index)
        if (point == null || section == null) {
            begin(Gesture.Tap(id, stylus, event.eventTime, x, y))
            return
        }
        val first = point.copy(pressure = pressure(event, index, stylus), tilt = tilt(event, index, stylus))
        view.requestUnbufferedDispatch(event)
        val wet = if (brush.tool == Tool.PEN || brush.tool == Tool.HIGHLIGHTER) view.startInk(first, brush, section) else null
        val started = System.currentTimeMillis() - (SystemClock.uptimeMillis() - event.eventTime).coerceAtLeast(0L)
        begin(Gesture.Trail(id, stylus, brush, section, event.eventTime, started, x, y, first, wet))
        if (wet == null) view.invalidateGuide()
    }

    private fun begin(press: Gesture.Press) {
        gesture = press
        if (!press.stylus && view.controls.pressed == null && view.hasHoldHandler && press is Gesture.Trail && press.wet != null) {
            val elapsed = (SystemClock.uptimeMillis() - press.time).coerceAtLeast(0L)
            view.postDelayed(hold, (holdTimeout - elapsed).coerceAtLeast(0L))
        }
    }

    private fun move(event: MotionEvent) {
        when (val current = gesture) {
            is Gesture.Press -> {
                val index = event.findPointerIndex(current.id)
                if (index < 0) return
                val wasDragged = current.dragged
                trackMovement(event, index, current)
                if (!wasDragged && current.dragged && current is Gesture.Trail && event.isFinger(index) &&
                    current.wet != null && beginScroll(event, index, current)) return
                if (current is Gesture.Trail && !switchStylusTool(event, index, current)) {
                    addSamples(event, index, current, ending = false)
                    report(current.points.last())
                }
            }
            is Gesture.Pan -> {
                val index = event.findPointerIndex(current.id)
                if (index < 0) return
                val x = event.getX(index)
                val y = event.getY(index)
                if (current.seam == null || !view.scrollSeam(current.seam, current.y - y)) {
                    view.moveViewport(current.x, current.y, x, y, 1f)
                }
                current.x = x
                current.y = y
                at(event, index)
            }
            is Gesture.Pinch -> {
                val first = event.findPointerIndex(current.first)
                val second = event.findPointerIndex(current.second)
                if (first < 0 || second < 0) return
                val next = span(event, first, second)
                val previous = current.sample
                view.moveViewport(previous.x, previous.y, next.x, next.y, next.size / previous.size)
                current.sample = next
            }
            Gesture.Held, null -> Unit
        }
    }

    private fun beginScroll(event: MotionEvent, index: Int, trail: Gesture.Trail): Boolean {
        val seam = trail.section.seam ?: return false
        val x = event.getX(index)
        val y = event.getY(index)
        val dy = trail.startY - y
        if (abs(dy) <= abs(x - trail.startX) || !view.scrollSeam(seam, dy)) return false
        cancel()
        gesture = Gesture.Pan(trail.id, x, y, seam)
        return true
    }

    private fun finish(event: MotionEvent, index: Int, press: Gesture.Press) {
        view.removeCallbacks(hold)
        if (event.flags and MotionEvent.FLAG_CANCELED != 0) {
            cancel()
            return
        }
        trackMovement(event, index, press)
        val button = view.controls.pressed
        if (button != null) {
            cancel()
            if (button == view.controls.hit(event.getX(index), event.getY(index), press.stylus)) {
                view.performClick()
                view.onToggleSeam(button)
            }
            return
        }
        if (press is Gesture.Trail) view.inputSeam = press.section.seam
        val elapsed = event.eventTime - press.time
        if (elapsed >= holdTimeout && dispatchHold(press)) {
            if (gesture == Gesture.Held) gesture = null
            return
        }
        val endX = event.getX(index)
        val endY = event.getY(index)
        val end = if (press is Gesture.Trail && section(endX, endY)?.seam == press.section.seam)
            hitPoint(endX, endY) else null
        val accepted = if (press.dragged && press is Gesture.Trail && press.wet != null) {
            val start = hitPoint(press.startX, press.startY)
            start != null && end != null && view.onControlDrag(start, end)
        } else if (!press.dragged && elapsed < holdTimeout && !press.stylus && press is Gesture.Trail && press.wet != null) {
            (end?.let(view.onTap) == true).also { if (it) view.performClick() }
        } else false
        if (gesture !== press) return
        if (accepted || press !is Gesture.Trail) {
            cancel()
            return
        }
        addSamples(event, index, press, ending = true)
        gesture = null
        val points = press.points.toList()
        if (press.wet == null) view.invalidateGuide()
        view.finishTrail(press.wet, points, press.brush, press.started, press.section)
        report(points.last())
    }

    private fun dispatchHold(press: Gesture.Press): Boolean {
        if (gesture !== press || press.dragged || press.holdChecked || press.stylus || !view.hasHoldHandler ||
            press !is Gesture.Trail || press.wet == null || view.controls.pressed != null) return false
        press.holdChecked = true
        view.inputSeam = press.section.seam
        val point = hitPoint(press.startX, press.startY) ?: return false
        val handled = view.onTryHold?.invoke(point) ?: run {
            view.onHold(point)
            true
        }
        if (!handled) return false
        cancel()
        gesture = Gesture.Held
        return true
    }

    private fun trackMovement(event: MotionEvent, index: Int, press: Gesture.Press) {
        if (press.dragged) return
        val pastSlop = hypot(press.startX - event.getX(index), press.startY - event.getY(index)) > slop ||
            (0 until event.historySize).any { history ->
                hypot(press.startX - event.getHistoricalX(index, history), press.startY - event.getHistoricalY(index, history)) > slop
            }
        if (pastSlop) {
            press.dragged = true
            if (view.controls.pressed != null) {
                view.controls.pressed = null
                view.invalidateGuide()
            }
            view.removeCallbacks(hold)
        }
    }

    private fun addSamples(event: MotionEvent, index: Int, current: Gesture.Trail, ending: Boolean) {
        val wet = current.wet
        if (wet != null) samples.clear()
        for (i in 0 until event.historySize) addSample(event, index, current, i, terminal = false)
        if (!ending) addSample(event, index, current, -1, terminal = false)
        if (wet != null && !samples.isEmpty()) view.addInk(wet, samples)
        if (ending) addSample(event, index, current, -1, terminal = true)
        if (wet == null) view.invalidateGuide()
    }

    private fun addSample(event: MotionEvent, index: Int, trail: Gesture.Trail, history: Int, terminal: Boolean) {
        val x = if (history < 0) event.getX(index) else event.getHistoricalX(index, history)
        val y = if (history < 0) event.getY(index) else event.getHistoricalY(index, history)
        if (!x.isFinite() || !y.isFinite()) return
        val previous = trail.points.last()
        val at = if (history < 0) event.eventTime else event.getHistoricalEventTime(history)
        val ms = (at - trail.time).coerceIn(previous.ms.toLong(), Int.MAX_VALUE.toLong() - 1).toInt()
        val point = Pt(view.viewport.paperX(x).coerceIn(0f, PAGE_W), trail.section.pageY(view.viewport.paperY(y)),
            pressure(event, index, trail.stylus, history, previous.pressure),
            tilt(event, index, trail.stylus, history), ms)
        if (terminal && trail.wet != null) {
            // The finish API takes a final input. Keep its timestamp distinct even for a tap.
            trail.points += point.copy(ms = maxOf(point.ms, previous.ms + 1))
        } else if (point.x != previous.x || point.y != previous.y || point.ms != previous.ms) {
            if (trail.wet != null) samples.append(point)
            trail.points += point
        }
    }

    private fun pinch(event: MotionEvent, excluded: Int = -1) {
        var first = -1
        for (index in 0 until event.pointerCount) {
            if (index == excluded || !event.isFinger(index)) continue
            if (first == -1) {
                first = index
            } else {
                cancel()
                gesture = Gesture.Pinch(event.getPointerId(first), event.getPointerId(index), span(event, first, index))
                return
            }
        }
    }

    private fun at(event: MotionEvent, index: Int): Pt? = pointAt(event.getX(index), event.getY(index))?.also(::report)

    private fun pointAt(x: Float, y: Float): Pt? {
        val section = section(x, y) ?: return null
        view.inputSeam = section.seam
        return Pt(view.viewport.paperX(x), section.pageY(view.viewport.paperY(y)))
    }

    private fun section(x: Float, y: Float): PaperSection? =
        view.paperLayout.inputSection(view.viewport.paperX(x), view.viewport.paperY(y))

    private fun report(point: Pt) {
        cursor = point
        view.onCursor(point)
    }

    private fun syncBarrel(pressed: Boolean, point: Pt?) {
        if (pressed && !barrelDown && penContact == null && gesture == null && point != null) view.onDisk(point)
        barrelDown = pressed
    }

    private fun effectiveBrush(event: MotionEvent, index: Int, stylus: Boolean): Brush {
        val selected = view.brush
        val erasing = stylus && (event.getToolType(index) == MotionEvent.TOOL_TYPE_ERASER ||
            event.buttonState and PEN_BUTTONS != 0 || barrelDown)
        return if (erasing) selected.copy(tool = Tool.ERASER) else selected
    }

    private fun switchStylusTool(event: MotionEvent, index: Int, trail: Gesture.Trail): Boolean {
        if (!trail.stylus || trail.brush.tool == Tool.ERASER || effectiveBrush(event, index, true).tool != Tool.ERASER) return false
        cancel()
        start(event, index)
        return true
    }

    private fun recentPenHover(event: MotionEvent): Boolean = event.eventTime - PEN_HOVER_GRACE_MS <= lastPenHover

    private fun span(event: MotionEvent, first: Int, second: Int): Span {
        val x = event.getX(first)
        val y = event.getY(first)
        val x2 = event.getX(second)
        val y2 = event.getY(second)
        return Span((x + x2) / 2f, (y + y2) / 2f, hypot(x - x2, y - y2).coerceAtLeast(1f))
    }

    private fun hitPoint(viewX: Float, viewY: Float): Pt? =
        view.paperLayout.pagePoint(view.viewport.paperX(viewX), view.viewport.paperY(viewY))

    private fun pressure(event: MotionEvent, index: Int, stylus: Boolean, history: Int = -1, fallback: Float = .5f): Float {
        if (!stylus) return .5f
        val raw = if (history < 0) event.getPressure(index) else event.getHistoricalPressure(index, history)
        return if (raw > 0f && raw.isFinite()) normalizedPressure(raw) else fallback
    }

    private fun tilt(event: MotionEvent, index: Int, stylus: Boolean, history: Int = -1): Float {
        if (!stylus) return 0f
        val raw = if (history < 0) event.getAxisValue(MotionEvent.AXIS_TILT, index)
            else event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, index, history)
        return normalizedTilt(raw)
    }

    private fun MotionEvent.isStylus(index: Int): Boolean =
        getToolType(index) == MotionEvent.TOOL_TYPE_STYLUS || getToolType(index) == MotionEvent.TOOL_TYPE_ERASER

    private fun MotionEvent.isFinger(index: Int): Boolean =
        getToolType(index) == MotionEvent.TOOL_TYPE_FINGER || getToolType(index) == MotionEvent.TOOL_TYPE_UNKNOWN

    private fun MotionEvent.isSecondaryMouse(index: Int): Boolean =
        getToolType(index) == MotionEvent.TOOL_TYPE_MOUSE && buttonState and MotionEvent.BUTTON_SECONDARY != 0

    private companion object {
        const val PEN_HOVER_GRACE_MS = 180L
        const val PEN_BUTTONS = MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY
    }
}
