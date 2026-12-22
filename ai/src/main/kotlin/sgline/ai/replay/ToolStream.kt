package sgline.ai.replay

import org.json.JSONException
import org.json.JSONObject

/** One event produced while parsing a streamed tool-call response. */
sealed interface ToolStreamEvent {
    /**
     * A completed tool call. The object always contains exactly `name` and
     * `arguments` (the arguments value is a [JSONObject]).
     */
    data class Call(val call: JSONObject) : ToolStreamEvent {
        val name: String get() = call.getString("name")
        val arguments: JSONObject get() = call.getJSONObject("arguments")
    }

    /**
     * A fault in the stream. [index] is the zero-based tool-call slot when the
     * fault belongs to a call, or `null` for stream-level faults. The parser
     * never throws for malformed data.
     */
    data class Error(val code: String, val message: String, val index: Int? = null) : ToolStreamEvent
}

/**
 * Incremental parser for the blueprint's tool-call stream:
 *
 * ```json
 * [{"name":"mark","arguments":{"target":"L17","style":"circle"}},
 *  {"name":"write","arguments":{"near":"L17","text":"..."}}]
 * ```
 *
 * Text may arrive in arbitrarily split chunks. A call is emitted the moment its
 * object closes, without waiting for later calls or the closing `]`, matching
 * "参数一收齐就执行". Structural faults and truncated streams are reported as
 * [ToolStreamEvent.Error] events instead of exceptions so callers (and tests)
 * can exercise bad arguments and broken connections safely.
 */
class ToolStream {
    private val buffer = StringBuilder()
    private var phase = Phase.START
    private var itemsSeen = 0

    /** True after [finish] has been called. */
    var isFinished: Boolean = false
        private set

    /** Appends a chunk and returns every event that became available. */
    fun feed(chunk: String): List<ToolStreamEvent> {
        if (isFinished) {
            return listOf(ToolStreamEvent.Error("closed", "tool stream is already finished"))
        }
        if (chunk.isNotEmpty()) buffer.append(chunk)
        return drain(endOfInput = false)
    }

    /**
     * Closes the stream. Unclosed arrays/objects produce a `truncated` error;
     * an entirely empty response produces no events (the model stayed silent).
     */
    fun finish(): List<ToolStreamEvent> {
        if (isFinished) return emptyList()
        val events = drain(endOfInput = true)
        isFinished = true
        buffer.setLength(0)
        return events
    }

    private enum class Phase { START, EXPECT_FIRST, EXPECT_NEXT, AFTER_ITEM, AFTER_ARRAY, FAILED }

    private fun drain(endOfInput: Boolean): List<ToolStreamEvent> {
        val events = ArrayList<ToolStreamEvent>()
        while (true) {
            when (phase) {
                Phase.FAILED -> {
                    buffer.setLength(0)
                    return events
                }
                Phase.START -> {
                    skipWhitespace()
                    if (buffer.isEmpty()) return events
                    if (buffer[0] != '[') {
                        events += ToolStreamEvent.Error("expected_array", "tool response must be a JSON array")
                        phase = Phase.FAILED
                        continue
                    }
                    buffer.deleteCharAt(0)
                    phase = Phase.EXPECT_FIRST
                }
                Phase.EXPECT_FIRST, Phase.EXPECT_NEXT -> {
                    skipWhitespace()
                    if (buffer.isEmpty()) {
                        if (endOfInput) {
                            events += ToolStreamEvent.Error(
                                "truncated", "tool stream ended before the array closed", itemsSeen,
                            )
                            phase = Phase.FAILED
                        }
                        return events
                    }
                    if (buffer[0] == ']' && phase == Phase.EXPECT_FIRST) {
                        buffer.deleteCharAt(0)
                        phase = Phase.AFTER_ARRAY
                        continue
                    }
                    if (buffer[0] != '{') {
                        events += ToolStreamEvent.Error(
                            "expected_object", "expected a tool call object", itemsSeen,
                        )
                        phase = Phase.FAILED
                        continue
                    }
                    val end = objectEnd(buffer)
                    if (end < 0) {
                        if (endOfInput) {
                            events += ToolStreamEvent.Error(
                                "truncated", "tool stream ended inside a tool call", itemsSeen,
                            )
                            phase = Phase.FAILED
                        }
                        return events
                    }
                    val text = buffer.substring(0, end)
                    buffer.delete(0, end)
                    events += parseCall(text, itemsSeen)
                    itemsSeen++
                    phase = Phase.AFTER_ITEM
                }
                Phase.AFTER_ITEM -> {
                    skipWhitespace()
                    if (buffer.isEmpty()) {
                        if (endOfInput) {
                            events += ToolStreamEvent.Error(
                                "truncated", "tool stream ended before the array closed", itemsSeen,
                            )
                            phase = Phase.FAILED
                        }
                        return events
                    }
                    when (buffer[0]) {
                        ',' -> {
                            buffer.deleteCharAt(0)
                            phase = Phase.EXPECT_NEXT
                        }
                        ']' -> {
                            buffer.deleteCharAt(0)
                            phase = Phase.AFTER_ARRAY
                        }
                        else -> {
                            events += ToolStreamEvent.Error(
                                "expected_comma_or_end",
                                "expected ',' or ']' after a tool call",
                                itemsSeen,
                            )
                            phase = Phase.FAILED
                        }
                    }
                }
                Phase.AFTER_ARRAY -> {
                    skipWhitespace()
                    if (buffer.isEmpty()) return events
                    val extra = buffer.toString().take(24)
                    events += ToolStreamEvent.Error(
                        "trailing_data", "unexpected data after the tool call array: $extra", itemsSeen,
                    )
                    buffer.setLength(0)
                    phase = Phase.FAILED
                    return events
                }
            }
        }
    }

    /** Returns the index just past the matching `}` starting at `text[0]`, or -1 when incomplete. */
    private fun objectEnd(text: CharSequence): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in 0 until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i + 1
                    }
                }
            }
        }
        return -1
    }

    private fun parseCall(text: String, index: Int): ToolStreamEvent {
        val obj = try {
            JSONObject(text)
        } catch (e: JSONException) {
            return ToolStreamEvent.Error(
                "invalid_json", "tool call #$index is not valid JSON: ${e.message}", index,
            )
        }
        val name = obj.opt("name")
        if (name !is String || name.isBlank()) {
            return ToolStreamEvent.Error(
                "invalid_name", "tool call #$index must have a non-blank string name", index,
            )
        }
        val arguments = obj.opt("arguments")
        if (arguments !is JSONObject) {
            return ToolStreamEvent.Error(
                "invalid_arguments", "tool call #$index arguments must be a JSON object", index,
            )
        }
        val call = JSONObject()
        call.put("name", name)
        call.put("arguments", arguments)
        return ToolStreamEvent.Call(call)
    }

    private fun skipWhitespace() {
        var i = 0
        while (i < buffer.length && isJsonSpace(buffer[i])) i++
        if (i > 0) buffer.delete(0, i)
    }

    private fun isJsonSpace(c: Char) = c == ' ' || c == '\n' || c == '\r' || c == '\t'
}
