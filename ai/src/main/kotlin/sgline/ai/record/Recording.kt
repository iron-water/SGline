package sgline.ai.record

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Reads the tool calls out of a response the user recorded earlier and picked locally.
 *
 * [parse] is pure data handling: the recording arrives as one string, nothing is read from
 * disk, fetched from the network, or sent anywhere, and the returned calls are **not** a live
 * model response. Callers that show or forward them must label them as a local recording
 * import ([NOTICE]); this object never adds fields that would suggest a fresh response.
 *
 * Three recording shapes are accepted:
 *  * an OpenAI-compatible chat completion JSON response with
 *    `choices[0].message.tool_calls` (or the legacy single `message.function_call`);
 *  * the same response as a Server-Sent Events stream (`data:` chunks whose
 *    `choices[0].delta.tool_calls` carry incremental name/arguments fragments, ended by
 *    `data: [DONE]` or a `finish_reason`);
 *  * a tool array: `[{"name": ..., "arguments": {...}}]` or OpenAI's `tool_calls` array
 *    (also accepted under a top-level `tool_calls` key).
 *
 * Every returned object has exactly `name` and `arguments` (a [JSONObject]) — the shape the
 * session `call` event and the offline replay use.
 *
 * The recording's first target number (the first non-blank `target` or `near` value among the
 * calls) is remapped to `target`, and every other place holding that same number is rewritten
 * with it, so later calls keep pointing at the line the caller chose. Other numbers, and text
 * that merely contains the number as a substring, are untouched.
 */
object Recording {
    /** Disclosure callers can show next to imported calls: local recording, not a live response. */
    const val NOTICE: String = "本地录制导入：只解析用户选取的已录响应数据，不是本次实时模型响应的结果。"

    private val TARGET_KEYS = listOf("target", "near")
    private val SSE_META_PREFIXES = listOf("event:", "id:", "retry:")
    private const val LEGACY_SLOT = -1

    /**
     * Parses one recorded response and returns its tool calls in order.
     *
     * @param text the recording the user picked: a chat completion JSON response, an SSE
     *        stream, or a tool array. A UTF-8 BOM is tolerated.
     * @param target the page item number the calls should point at; non-blank.
     * @return newly built `{name, arguments}` objects (empty when the recording contains no
     *         tool call, e.g. a plain-text reply or a silent stream).
     * @throws IllegalArgumentException when [target] is blank, the recording is empty,
     *         malformed, truncated, or has an unexpected shape.
     */
    fun parse(text: String, target: String): List<JSONObject> {
        require(target.isNotBlank()) { "target must not be blank" }
        val body = text.removePrefix("\uFEFF").trim()
        require(body.isNotEmpty()) { "recording text is empty" }
        val calls = when (body[0]) {
            '{' -> fromObject(body)
            '[' -> fromArray(body)
            else -> fromSse(body)
        }
        return remap(calls, target).map { it.toJson() }
    }

    // ---------------------------------------------------------------- JSON response / arrays

    private fun fromObject(text: String): List<RawCall> {
        val root = parseAny(text, "recording") as? JSONObject
            ?: throw IllegalArgumentException("recording must be a JSON object")
        rejectError(root)
        val direct = root.opt("tool_calls")
        if (direct != null && direct != JSONObject.NULL) return toolCallsArray(direct, "tool_calls")
        val choicesValue = root.opt("choices")
        if (choicesValue == null || choicesValue == JSONObject.NULL) {
            throw IllegalArgumentException(
                "recording is not an OpenAI chat completion response: missing choices",
            )
        }
        val choices = choicesValue as? JSONArray
            ?: throw IllegalArgumentException("recording choices must be an array")
        if (choices.length() == 0) throw IllegalArgumentException("recording response has no choices")
        if (choices.length() > 1) {
            throw IllegalArgumentException(
                "recording response has ${choices.length()} choices; only a single choice is supported",
            )
        }
        val choice = choices.optJSONObject(0)
            ?: throw IllegalArgumentException("recording choice #0 must be an object")
        val message = choice.optJSONObject("message")
            ?: throw IllegalArgumentException(
                "recording choice #0 has no message; a whole response is required, not a stream chunk",
            )
        val toolCalls = message.opt("tool_calls")
        if (toolCalls != null && toolCalls != JSONObject.NULL) {
            return toolCallsArray(toolCalls, "choices[0].message.tool_calls")
        }
        val functionCall = message.opt("function_call")
        if (functionCall != null && functionCall != JSONObject.NULL) {
            return listOf(functionCall(functionCall, "choices[0].message.function_call"))
        }
        // No tool call: the recorded model replied with text (or nothing). That is a valid
        // recording with zero calls, not an error.
        return emptyList()
    }

    private fun fromArray(text: String): List<RawCall> {
        val array = parseAny(text, "tool array") as? JSONArray
            ?: throw IllegalArgumentException("tool array must be a JSON array")
        val calls = ArrayList<RawCall>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index)
                ?: throw IllegalArgumentException("tool array item #$index must be an object")
            calls += toolCall(item, "tool array item #$index")
        }
        return calls
    }

    private fun toolCallsArray(value: Any?, path: String): List<RawCall> {
        val array = value as? JSONArray ?: throw IllegalArgumentException("$path must be an array")
        val calls = ArrayList<RawCall>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index)
                ?: throw IllegalArgumentException("$path[$index] must be an object")
            calls += toolCall(item, "$path[$index]")
        }
        return calls
    }

    /** Accepts both a direct `{name, arguments}` call and OpenAI's `{type, function: {...}}`. */
    private fun toolCall(item: JSONObject, path: String): RawCall {
        val function = item.opt("function")
        if (function != null && function != JSONObject.NULL) {
            val type = item.opt("type")
            if (type != null && type != JSONObject.NULL && type != "function") {
                throw IllegalArgumentException("$path is not a function tool call (type=$type)")
            }
            return functionCall(function, "$path.function")
        }
        val name = item.opt("name")
        if (name !is String || name.isBlank()) {
            throw IllegalArgumentException("$path.name must be a non-blank string")
        }
        return RawCall(name, arguments(item, path))
    }

    private fun functionCall(value: Any?, path: String): RawCall {
        val function = value as? JSONObject
            ?: throw IllegalArgumentException("$path must be an object")
        val name = function.opt("name")
        if (name !is String || name.isBlank()) {
            throw IllegalArgumentException("$path.name must be a non-blank string")
        }
        return RawCall(name, arguments(function, path))
    }

    /** `arguments` is a JSON object in tool arrays and a JSON object string in OpenAI replies. */
    private fun arguments(holder: JSONObject, path: String): JSONObject {
        val raw = holder.opt("arguments")
        if (raw == null || raw == JSONObject.NULL) {
            throw IllegalArgumentException("$path.arguments must be a JSON object")
        }
        return when (raw) {
            is JSONObject -> raw
            is String -> {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) {
                    throw IllegalArgumentException("$path.arguments is empty; expected a JSON object")
                }
                parseAny(trimmed, "$path.arguments") as? JSONObject
                    ?: throw IllegalArgumentException("$path.arguments must be a JSON object")
            }
            else -> throw IllegalArgumentException("$path.arguments must be a JSON object or a JSON object string")
        }
    }

    private fun rejectError(container: JSONObject) {
        if (!container.has("error") || container.isNull("error")) return
        throw IllegalArgumentException("recorded response is an error: ${errorText(container.opt("error"))}")
    }

    private fun errorText(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "unknown"
        is JSONObject -> {
            val message = value.opt("message") as? String
            val code = value.opt("code")
            when {
                !message.isNullOrBlank() -> message.take(200)
                code != null && code != JSONObject.NULL -> code.toString().take(200)
                else -> value.toString().take(200)
            }
        }
        is String -> value.take(200)
        else -> value.toString().take(200)
    }

    private fun parseAny(text: String, what: String): Any {
        val tokener = JSONTokener(text)
        val value = try {
            tokener.nextValue()
        } catch (error: JSONException) {
            throw IllegalArgumentException("$what is not valid JSON: ${error.message}", error)
        }
        if (tokener.nextClean() != '\u0000') {
            throw IllegalArgumentException("$what has trailing data after the JSON value")
        }
        return value
    }

    // ---------------------------------------------------------------------------- SSE stream

    private fun fromSse(text: String): List<RawCall> {
        val stream = SseStream()
        val data = StringBuilder()
        var sawData = false
        var sawDone = false

        fun flush() {
            if (data.isEmpty()) return
            val payload = data.toString()
            data.setLength(0)
            val trimmed = payload.trim()
            if (sawDone) {
                if (trimmed.isEmpty()) return
                throw IllegalArgumentException("unexpected data after [DONE] in the recorded stream")
            }
            sawData = true
            if (trimmed.isEmpty()) return
            if (trimmed == "[DONE]") {
                sawDone = true
                return
            }
            stream.acceptChunk(trimmed)
        }

        for (line in text.lineSequence()) {
            when {
                line.isEmpty() -> flush()
                line.startsWith(":") -> Unit // SSE comment / keep-alive
                line.startsWith("data:") -> {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.removePrefix("data:").removePrefix(" "))
                }
                SSE_META_PREFIXES.any { line.startsWith(it) } -> Unit
                else -> throw IllegalArgumentException(
                    "recording is neither JSON nor an SSE stream (unexpected line: ${line.take(32)})",
                )
            }
        }
        flush()

        if (!sawData) {
            throw IllegalArgumentException("recording is neither JSON nor an SSE stream (no data lines)")
        }
        if (!sawDone && stream.finishReason == null) {
            throw IllegalArgumentException("SSE stream is truncated before [DONE] or finish_reason")
        }
        if (stream.finishReason == "length") {
            throw IllegalArgumentException("recorded response was truncated by the length limit (finish_reason=length)")
        }
        return stream.build()
    }

    private class SseStream {
        private class Piece {
            val name = StringBuilder()
            val arguments = StringBuilder()
        }

        private val pieces = LinkedHashMap<Int, Piece>()
        var finishReason: String? = null
            private set

        fun acceptChunk(payload: String) {
            val chunk = parseAny(payload, "SSE data") as? JSONObject
                ?: throw IllegalArgumentException("SSE data must be a JSON object")
            rejectError(chunk)
            val choicesValue = chunk.opt("choices")
            if (choicesValue == null || choicesValue == JSONObject.NULL) return
            val choices = choicesValue as? JSONArray
                ?: throw IllegalArgumentException("SSE data choices must be an array")
            for (index in 0 until choices.length()) {
                val choice = choices.optJSONObject(index)
                    ?: throw IllegalArgumentException("SSE data choices[$index] must be an object")
                acceptChoice(choice)
            }
        }

        private fun acceptChoice(choice: JSONObject) {
            val choiceIndex = choice.opt("index")
            if (choiceIndex != null && choiceIndex != JSONObject.NULL) {
                val number = (choiceIndex as? Number)?.toLong()
                    ?: throw IllegalArgumentException("SSE choice index must be a number")
                if (number != 0L) {
                    throw IllegalArgumentException("recorded stream carries choice index $number; only choice 0 is supported")
                }
            }
            val delta = choice.opt("delta")
            if (delta != null && delta != JSONObject.NULL) {
                val obj = delta as? JSONObject
                    ?: throw IllegalArgumentException("SSE choice delta must be an object")
                acceptDelta(obj)
            } else if (choice.has("message") && !choice.isNull("message")) {
                throw IllegalArgumentException("streamed chunk carries a message instead of a delta")
            }
            val reason = choice.opt("finish_reason")
            if (reason != null && reason != JSONObject.NULL) {
                if (reason !is String || reason.isBlank()) {
                    throw IllegalArgumentException("SSE choice finish_reason must be a non-blank string")
                }
                if (finishReason != null && finishReason != reason) {
                    throw IllegalArgumentException("conflicting finish_reason values in one recorded stream")
                }
                finishReason = reason
            }
        }

        private fun acceptDelta(delta: JSONObject) {
            val toolCalls = delta.opt("tool_calls")
            if (toolCalls != null && toolCalls != JSONObject.NULL) {
                val array = toolCalls as? JSONArray
                    ?: throw IllegalArgumentException("delta.tool_calls must be an array")
                for (slot in 0 until array.length()) {
                    val entry = array.optJSONObject(slot)
                        ?: throw IllegalArgumentException("delta.tool_calls[$slot] must be an object")
                    acceptToolCall(entry, slot)
                }
            }
            val legacy = delta.opt("function_call")
            if (legacy != null && legacy != JSONObject.NULL) {
                val function = legacy as? JSONObject
                    ?: throw IllegalArgumentException("delta.function_call must be an object")
                appendFunction(pieces.getOrPut(LEGACY_SLOT) { Piece() }, function, "delta.function_call")
            }
        }

        private fun acceptToolCall(entry: JSONObject, slot: Int) {
            val rawIndex = entry.opt("index")
            val index = when (rawIndex) {
                is Number -> rawIndex.toInt()
                null, JSONObject.NULL ->
                    throw IllegalArgumentException("delta.tool_calls[$slot] is missing the index")
                else -> throw IllegalArgumentException("delta.tool_calls[$slot] index must be a number")
            }
            if (index < 0) {
                throw IllegalArgumentException("delta.tool_calls[$slot] index must not be negative")
            }
            val type = entry.opt("type")
            if (type != null && type != JSONObject.NULL && type != "function") {
                throw IllegalArgumentException("delta.tool_calls[$slot] is not a function tool call (type=$type)")
            }
            val id = entry.opt("id")
            if (id != null && id != JSONObject.NULL && id !is String) {
                throw IllegalArgumentException("delta.tool_calls[$slot] id must be a string")
            }
            val piece = pieces.getOrPut(index) { Piece() }
            val function = entry.opt("function")
            if (function != null && function != JSONObject.NULL) {
                val obj = function as? JSONObject
                    ?: throw IllegalArgumentException("delta.tool_calls[$slot].function must be an object")
                appendFunction(piece, obj, "delta.tool_calls[$slot].function")
            }
        }

        private fun appendFunction(piece: Piece, function: JSONObject, path: String) {
            val name = function.opt("name")
            if (name != null && name != JSONObject.NULL) {
                if (name !is String) throw IllegalArgumentException("$path.name must be a string")
                piece.name.append(name)
            }
            val arguments = function.opt("arguments")
            if (arguments != null && arguments != JSONObject.NULL) {
                if (arguments !is String) throw IllegalArgumentException("$path.arguments must be a string")
                piece.arguments.append(arguments)
            }
        }

        fun build(): List<RawCall> {
            val calls = ArrayList<RawCall>(pieces.size)
            for ((index, piece) in pieces.entries.sortedBy { it.key }) {
                val name = piece.name.toString()
                if (name.isBlank()) {
                    throw IllegalArgumentException("streamed tool call #$index has no function name")
                }
                val raw = piece.arguments.toString().trim()
                if (raw.isEmpty()) {
                    throw IllegalArgumentException("streamed tool call #$index arguments are missing or truncated")
                }
                val arguments = parseAny(raw, "streamed tool call #$index arguments") as? JSONObject
                    ?: throw IllegalArgumentException("streamed tool call #$index arguments must be a JSON object")
                calls += RawCall(name, arguments)
            }
            return calls
        }
    }

    // ------------------------------------------------------------------------------- remapping

    private class RawCall(val name: String, val arguments: JSONObject) {
        fun toJson(): JSONObject = JSONObject().put("name", name).put("arguments", arguments)
    }

    private fun remap(calls: List<RawCall>, target: String): List<RawCall> {
        val recorded = firstTarget(calls) ?: return calls
        if (recorded == target) return calls
        return calls.map { RawCall(it.name, replaceInObject(it.arguments, recorded, target)) }
    }

    /** The first page-item number the recording points at, read from `target` / `near`. */
    private fun firstTarget(calls: List<RawCall>): String? {
        for (call in calls) {
            for (key in TARGET_KEYS) {
                val value = call.arguments.opt(key)
                if (value is String && value.isNotBlank()) return value
            }
        }
        return null
    }

    private fun replaceInObject(root: JSONObject, recorded: String, target: String): JSONObject =
        JSONObject().also { copy ->
            for (key in root.keys()) copy.put(key, replaceNumber(root.opt(key), recorded, target))
        }

    private fun replaceNumber(value: Any?, recorded: String, target: String): Any? = when (value) {
        is String -> if (value == recorded) target else value
        is JSONObject -> replaceInObject(value, recorded, target)
        is JSONArray -> JSONArray().also { copy ->
            for (index in 0 until value.length()) copy.put(replaceNumber(value.opt(index), recorded, target))
        }
        else -> value
    }
}
