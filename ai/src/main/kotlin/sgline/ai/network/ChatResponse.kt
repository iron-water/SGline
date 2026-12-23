package sgline.ai.network

import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import org.json.JSONObject
import org.json.JSONTokener

/** Per-request decoder shared by full completions and streaming deltas. */
internal class ChatResponse(
    private val checkActive: () -> Unit,
    private val onText: (String) -> Unit,
    private val onCall: (JSONObject) -> Unit,
) {
    private val text = StringBuilder()
    private val calls = mutableMapOf<Int, PendingCall>()
    private val ids = mutableSetOf<String>()
    private var sawChoice = false
    private var finished = false
    private var prompt = 0
    private var completion = 0
    private var total = 0
    private var cached = 0

    fun read(input: InputStream, stream: Boolean): ChatResult {
        val reader = InputStreamReader(LimitedInput(input), Charsets.UTF_8.newDecoder()).buffered()
        if (stream) readEvents(reader) else accept(reader.readText().removePrefix("\uFEFF"), false)
        checkActive()
        if (!sawChoice) invalid()
        // Only a complete response can flush a call with malformed or missing arguments.
        // Session will turn it into a failed tool receipt without losing valid sibling calls.
        for ((index, call) in calls) if (!call.sent) dispatch(index, call)
        val sum = (prompt.toLong() + completion).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return ChatResult(text.toString(), total.takeIf { it > 0 } ?: sum, cached, prompt, completion)
    }

    private fun readEvents(reader: BufferedReader) {
        val data = StringBuilder()
        fun flush(): Boolean {
            val payload = data.toString().trim()
            data.setLength(0)
            if (payload == "[DONE]") return true
            if (payload.isNotEmpty()) accept(payload, true)
            return false
        }
        var first = true
        while (true) {
            checkActive()
            val line = reader.readLine() ?: break
            val field = if (first) line.removePrefix("\uFEFF") else line
            first = false
            when {
                field.isEmpty() -> if (flush()) return
                field.startsWith("data:") -> {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(field.substring(5).removePrefix(" "))
                }
                field.startsWith("event:") && field.substring(6).trim() == "error" -> serviceError()
                // Comments, heartbeats, id, retry and other SSE extension fields carry no delta.
            }
        }
        if (!flush() && !finished) throw ChatException("AI 回應中斷，未收到結束訊號")
    }

    private fun accept(payload: String, stream: Boolean) {
        checkActive()
        JsonDepth().feed(payload)
        val parser = JSONTokener(payload)
        val root = parser.nextValue() as? JSONObject ?: invalid()
        if (parser.nextClean() != '\u0000') invalid()
        if (!root.isNull("error") || root.opt("type") == "error") serviceError()
        root.optJSONObject("usage")?.let { usage ->
            prompt = usage.count("prompt_tokens") ?: prompt
            completion = usage.count("completion_tokens") ?: completion
            total = usage.count("total_tokens") ?: total
            cached = usage.count("prompt_cache_hit_tokens")
                ?: usage.optJSONObject("prompt_tokens_details")?.count("cached_tokens") ?: cached
        }
        val choices = root.optJSONArray("choices")
        if (stream && root.optJSONObject("usage") != null && (choices == null || choices.length() == 0)) return
        if (finished || choices == null || choices.length() != 1) invalid()
        val choice = choices.optJSONObject(0) ?: invalid()
        if (!choice.isNull("index") && choice.count("index") != 0) invalid()
        if (!choice.isNull("error")) serviceError()
        when (choice.opt("finish_reason")) {
            null, JSONObject.NULL -> Unit
            "stop", "tool_calls", "function_call" -> finished = true
            "length" -> throw ChatException("AI 回應超過長度上限")
            "content_filter" -> throw ChatException("AI 回應已被服務過濾")
            else -> serviceError()
        }
        val part = choice.optJSONObject(if (stream) "delta" else "message")
        if (stream && finished && choice.isNull("delta") && sawChoice) return
        if (part == null || (!part.isNull("role") && part.opt("role") != "assistant")) invalid()
        if (!part.isNull("error")) serviceError()
        sawChoice = true
        part.string("content")?.takeIf(String::isNotEmpty)?.let {
            text.append(it)
            checkActive()
            onText(it)
        }
        if (!part.isNull("tool_calls")) {
            val tools = part.optJSONArray("tool_calls") ?: invalid()
            for (slot in 0 until tools.length()) {
                val item = tools.optJSONObject(slot) ?: invalid()
                if (!item.isNull("type") && item.opt("type") != "function") invalid()
                val index = if (stream) item.count("index") ?: invalid() else slot
                appendCall(index, item.string("id"), item.optJSONObject("function"))
            }
        }
        if (!part.isNull("function_call")) {
            appendCall(0, "call_0", part.optJSONObject("function_call") ?: invalid())
        }
    }

    private fun appendCall(index: Int, id: String?, function: JSONObject?) {
        if (index !in 0 until 128) invalid()
        val call = calls.getOrPut(index) { PendingCall() }
        if (!id.isNullOrEmpty()) {
            if (call.id != null && call.id != id) invalid()
            call.id = id
        }
        val name = function?.string("name").orEmpty()
        val fragment = when (val raw = function?.opt("arguments")) {
            null, JSONObject.NULL -> ""
            is String, is JSONObject -> raw.toString()
            else -> invalid()
        }
        if (call.sent) {
            if (name.isNotEmpty() || fragment.isNotBlank()) invalid()
            return
        }
        if (call.name.length + name.length > 256 || call.arguments.length + fragment.length > 512 * 1024) invalid()
        call.name.append(name)
        call.arguments.append(fragment)
        call.depth.feed(fragment)
        if (call.id != null && call.name.isNotBlank() && call.depth.complete) dispatch(index, call)
    }

    private fun dispatch(index: Int, call: PendingCall) {
        val id = call.id ?: "call_$index"
        if (id.isBlank() || id.length > 256 || id.startsWith('@') || id.any(Char::isISOControl) ||
            call.name.isBlank() || !ids.add(id)
        ) invalid()
        call.sent = true
        checkActive()
        onCall(JSONObject().put("id", id).put("name", call.name.toString()).put("arguments", call.arguments.toString()))
    }

    private class PendingCall {
        var id: String? = null
        val name = StringBuilder()
        val arguments = StringBuilder()
        val depth = JsonDepth()
        var sent = false
    }

    private fun JSONObject.string(key: String): String? = if (isNull(key)) null else opt(key) as? String ?: invalid()

    private fun JSONObject.count(key: String): Int? = when (val value = opt(key)) {
        is Int -> value.takeIf { it >= 0 }
        is Long -> value.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
        else -> null
    }
}

/** Track escaped strings across deltas. Bound nesting before invoking the recursive platform parser. */
private class JsonDepth {
    private var depth = 0
    private var quoted = false
    private var escaped = false
    private var started = false
    val complete get() = started && !quoted && depth == 0

    fun feed(value: String) {
        for (ch in value) when {
            escaped -> escaped = false
            quoted && ch == '\\' -> escaped = true
            ch == '"' -> quoted = !quoted
            quoted -> Unit
            ch == '{' || ch == '[' -> {
                started = true
                if (++depth > 64) invalid()
            }
            ch == '}' || ch == ']' -> if (depth > 0) depth--
        }
    }
}

/** Bound readLine and readText even if the server never terminates a line. */
private class LimitedInput(input: InputStream) : FilterInputStream(input) {
    private var remaining = 8 * 1024 * 1024
    override fun read(): Int = super.read().also { if (it >= 0) debit(1) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        super.read(buffer, offset, length).also { if (it > 0) debit(it) }

    private fun debit(size: Int) {
        remaining -= size
        if (remaining < 0) throw ChatException("AI 回應過大")
    }
}

private fun invalid(): Nothing = throw ChatException("AI 回應格式錯誤")
private fun serviceError(): Nothing = throw ChatException("AI 服務未能完成請求")
