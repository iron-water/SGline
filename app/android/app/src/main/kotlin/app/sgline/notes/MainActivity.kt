package app.sgline.notes

import android.view.MotionEvent
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel

class MainActivity : FlutterActivity() {
    private var stylusEvents: EventChannel.EventSink? = null
    private var eventSequence = 0L
    private var lastEventSignature: String? = null
    private var lastEventUptime = 0L

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        EventChannel(flutterEngine.dartExecutor.binaryMessenger, STYLUS_CHANNEL)
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    stylusEvents = events
                }

                override fun onCancel(arguments: Any?) {
                    stylusEvents = null
                }
            })
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        emitButtonEdge(event)
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        emitButtonEdge(event)
        return super.dispatchTouchEvent(event)
    }

    private fun emitButtonEdge(event: MotionEvent) {
        val actionIndex = event.actionIndex
        val toolType = event.getToolType(actionIndex)
        if (toolType != MotionEvent.TOOL_TYPE_STYLUS &&
            toolType != MotionEvent.TOOL_TYPE_ERASER) {
            return
        }
        val action = event.actionMasked
        if (action != MotionEvent.ACTION_BUTTON_PRESS &&
            action != MotionEvent.ACTION_BUTTON_RELEASE) {
            return
        }
        val button = event.actionButton
        if (button != MotionEvent.BUTTON_STYLUS_PRIMARY &&
            button != MotionEvent.BUTTON_STYLUS_SECONDARY) {
            return
        }
        val pointerId = event.getPointerId(actionIndex)
        val signature = "$action|$button|$pointerId|${event.eventTime}|${event.buttonState}"
        if (signature == lastEventSignature &&
            event.eventTime - lastEventUptime <= DUPLICATE_WINDOW_MS) {
            return
        }
        lastEventSignature = signature
        lastEventUptime = event.eventTime
        val density = resources.displayMetrics.density
        stylusEvents?.success(
            mapOf(
                "type" to if (action == MotionEvent.ACTION_BUTTON_PRESS) "press" else "release",
                "button" to button,
                "buttons" to event.buttonState,
                // rawX/rawY are screen coordinates; Dart converts them from
                // global coordinates into the canvas-local coordinate.
                "x" to event.rawX / density,
                "y" to event.rawY / density,
                "coordinateSpace" to "screen",
                "pointerId" to pointerId,
                "sequence" to eventSequence++,
                // MotionEvent.eventTime is uptime, while Dart uses epoch time.
                "time" to System.currentTimeMillis(),
                "source" to "android",
            ),
        )
    }

    companion object {
        private const val STYLUS_CHANNEL = "sgline/stylus_buttons"
        private const val DUPLICATE_WINDOW_MS = 48L
    }
}
