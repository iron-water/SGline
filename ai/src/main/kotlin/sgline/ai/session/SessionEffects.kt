package sgline.ai.session

import org.json.JSONArray
import org.json.JSONObject

/** Interprets reducer effects while keeping the committed prefix and dispatch rules in Kotlin. */
internal class SessionEffects(
    private val previous: SessionImage,
    private val state: JSONObject,
    private val metadata: JSONObject,
    private val event: JSONObject,
    private val config: JSONObject,
    private val system: String,
    private val tools: String,
) {
    val messages = mutableListOf<String>()
    val effects = mutableListOf<JSONObject>()
    var reset = false
        private set

    private val eventType = event.getString("type")
    private val oldRound = previous.state.optJSONObject("round")
    private val round = state.optJSONObject("round")
    private val oldId = oldRound?.whole("id")
    private val oldCalls = oldRound?.optJSONArray("calls").objects()
    private var userAppended = false
    private var assistantAppended = false
    private var requested = false
    private val dispatched = mutableSetOf<String>()

    fun accept(effect: JSONObject) {
        when (effect.getString("type")) {
            "append" -> when (effect.getString("role")) {
                "user" -> appendUser(effect)
                "assistant" -> appendAssistant(effect)
                else -> throw IllegalArgumentException("invalid message role")
            }
            "rebase" -> rebase()
            "model" -> request(effect)
            "cancel" -> {
                require(eventType in setOf("ask", "cancel") && effect.whole("id") == oldId)
                effects += effect
            }
            "timer" -> {
                require(config.getBoolean("auto") && round == null)
                require(effect.whole("id") > 0 && effect.whole("id") == state.whole("timer"))
                require(effect.whole("ms") in 0L..60_000L)
                effects += effect
            }
            "apply", "query", "script" -> dispatchTool(effect)
            else -> throw IllegalArgumentException("invalid harness effect")
        }
    }

    fun check() {
        val before = previous.state.whole("req").coerceAtLeast(0)
        require(state.whole("req") == before + if (requested) 1 else 0)
        require(state.whole("timerId") >= 0 && state.whole("strokes") >= 0)
        for (key in listOf("fresh", "erased", "touch")) require(state.optJSONArray(key) != null)
        require(state.isNull("timer") || state.whole("timer") > 0)
        require(state.isNull("held") || state.optJSONObject("held") != null)
        require(state.isNull("round") || round != null)
        if (round != null) {
            require(round.whole("id") == state.whole("req"))
            require(round.opt("cause") in listOf("ask", "auto"))
            require(round.whole("count") in 1L..6L && round.whole("scriptFailures") >= 0 && round.whole("tokens") >= 0)
            if (!requested) {
                require(oldRound != null && round.whole("id") == oldId)
                require(round.opt("cause") == oldRound.opt("cause") && round.whole("count") == oldRound.whole("count"))
            }
            require(round.opt("more") is Boolean && round.optJSONArray("calls") != null)
            require(round.isNull("finish") || round.opt("finish") in listOf("ask", "end", "error", "restart", "cancel"))
            for (call in round.optJSONArray("calls").objects()) {
                require(call.opt("id") is String && call.opt("name") is String && call.opt("argumentsText") is String)
                require(call.opt("kind") in listOf("apply", "query", "script"))
                require(call.isNull("result") || call.optJSONObject("result")?.opt("ok") is Boolean)
            }
        }
        if (oldRound != null && round?.whole("id") != oldId) require(oldCalls.isEmpty() || assistantAppended)
    }

    private fun appendUser(effect: JSONObject) {
        require(!userAppended && !requested)
        val body = effect.getJSONObject("body").copyFields()
        val cause = body.getString("trigger")
        require(startAllowed(cause))
        val context = if (cause == "ask" && metadata.has("heldContext")) {
            metadata.optJSONObject("heldContext")
        } else {
            metadata.messageContext()
        }
        if (context != null && sameJson(body.opt("page"), context.opt("page"))) body.put("context", context)
        if (metadata.optBoolean("pagePending") && sameJson(body.opt("page"), metadata.opt("page"))) {
            appendPageSnapshot()
        }
        val crop = image(effect.opt("crop")) ?: image(event.opt("crop")) ?:
            image(metadata.opt("heldCrop")) ?: image(metadata.opt("crop"))
        messages += message("user", body.toString(), crop)
        metadata.remove("crop")
        metadata.remove("heldCrop")
        metadata.remove("heldContext")
        userAppended = true
    }

    private fun appendAssistant(effect: JSONObject) {
        require(!assistantAppended && !userAppended && !requested && oldRound != null)
        require(eventType in setOf("ask", "cancel", "end", "error", "result", "restart"))
        val calls = effect.getJSONArray("calls").objects()
        require(calls.size == oldCalls.size)
        val listed = JSONArray()
        val results = mutableListOf<String>()
        for ((call, original) in calls.zip(oldCalls)) {
            val id = call.getString("id")
            val name = call.getString("name")
            val arguments = call.getString("argumentsText")
            require(id == original.getString("id") && name == original.getString("name") && arguments == original.getString("argumentsText"))
            val result = call.getJSONObject("result")
            require(result.opt("ok") is Boolean)
            val function = JSONObject().put("name", name).put("arguments", arguments)
            listed.put(JSONObject().put("id", id).put("type", "function").put("function", function))
            results += JSONObject().put("role", "tool").put("tool_call_id", id).put("content", result.toString()).toString()
        }
        val assistant = JSONObject().put("role", "assistant").put("content", if (calls.isEmpty()) "" else JSONObject.NULL)
        if (calls.isNotEmpty()) assistant.put("tool_calls", listed)
        messages += assistant.toString()
        messages += results
        assistantAppended = true
    }

    private fun request(effect: JSONObject) {
        require(!requested && round != null && effect.whole("id") == round.whole("id"))
        val cause = round.getString("cause")
        val count = round.whole("count")
        require(cause == "ask" || (cause == "auto" && config.getBoolean("auto")))
        require(sameJson(effect.opt("page"), round.opt("page")))
        require(count in 1..config.getLong(if (cause == "auto") "roundsAuto" else "roundsAsk"))
        if (count == 1L) require(userAppended && startAllowed(cause))
        else {
            require(!userAppended && eventType in setOf("end", "result", "restart"))
            require(oldRound != null && oldRound.opt("cause") == cause && oldRound.whole("count") + 1 == count)
        }
        val transcript = JSONArray().put(JSONObject(system))
        if (!reset) previous.messages.forEach { transcript.put(JSONObject(it)) }
        messages.forEach { transcript.put(JSONObject(it)) }
        effects += effect.copyFields().put("messages", transcript).put("tools", JSONArray(tools))
            .put("generation", metadata.optInt("generation"))
        requested = true
    }

    private fun startAllowed(cause: String): Boolean = when (cause) {
        "ask" -> eventType == "ask" || (eventType in setOf("result", "restart") && previous.state.optJSONObject("held") != null)
        "auto" -> eventType == "timer" && oldRound == null && config.getBoolean("auto") &&
            previous.state.whole("timer") > 0 && previous.state.whole("timer") == event.whole("id") &&
            previous.state.whole("strokes") >= config.getLong("every")
        else -> false
    }

    private fun dispatchTool(effect: JSONObject) {
        val type = effect.getString("type")
        val name = effect.getString("name")
        val id = effect.getString("id")
        val args = effect.getJSONObject("arguments")
        require(oldId != null && effect.whole("req") == oldId && dispatched.add(id))
        require(sameJson(effect.opt("page"), oldRound?.opt("page")))
        val allowedType = when (name) {
            "mark", "write", "plot", "figure", "mindmap", "choice", "fill", "steps", "component" -> "apply"
            "look", "read_page", "search_notes", "ways" -> "query"
            "run" -> "script"
            else -> null
        }
        require(type == allowedType)
        when (eventType) {
            "call" -> {
                require(event.whole("req") == oldId && event.opt("id") == id && event.opt("name") == name && !effect.has("batch"))
                require(oldRound?.isNull("finish") == true && id.isNotBlank() && !id.startsWith('@'))
                require(oldCalls.none { it.opt("id") == id })
                val raw = if (event.has("arguments")) event.opt("arguments") else event.opt("args")
                val received = if (raw is String) JSONObject(raw) else raw as? JSONObject
                require(sameJson(args, received))
            }
            "result" -> {
                require(type == "apply" && event.whole("req") == oldId && event.opt("ok") == true)
                val script = oldCalls.find { it.opt("id") == event.opt("id") && it.opt("kind") == "script" }
                require(script != null && script.isNull("result") && script.isNull("ops") && effect.opt("batch") == script.opt("id"))
                val inputOps = event.optJSONArray("ops").objects()
                val index = inputOps.indices.find { id == "@${script.getString("id")}/$it" }
                require(index != null && operationMatches(inputOps[index], name, args))
            }
            "restart" -> {
                require(type == "apply")
                require(oldCalls.any { call ->
                    call.isNull("result") && (
                        (call.opt("kind") == "apply" && !effect.has("batch") && call.opt("id") == id && operationMatches(call, name, args)) ||
                            (effect.opt("batch") == call.opt("id") && call.optJSONArray("ops").objects().any {
                                it.isNull("result") && it.opt("id") == id && operationMatches(it, name, args)
                            })
                        )
                })
            }
            else -> throw IllegalArgumentException("tool effect without a matching event")
        }
        effects += effect
    }

    private fun rebase() {
        val tokens = maxOf(oldRound?.whole("tokens") ?: 0L, if (eventType == "end" && event.whole("req") == oldId) event.whole("tokens") else 0L)
        require(assistantAppended && !reset && !userAppended && !requested && tokens > config.getLong("rebaseAt"))
        val recent = (previous.messages.takeLast(16) + messages).takeLast(16)
            .mapNotNull { summaryLine(JSONObject(it)) }.joinToString("\n").takeLast(4_000)
        reset = true
        messages.clear()
        metadata.put("generation", metadata.optInt("generation") + 1)
        appendPageSnapshot(recent)
    }

    private fun appendPageSnapshot(summary: String? = null) {
        val page = metadata.optJSONObject("pageSnapshot") ?: JSONObject()
        val body = page.copyFields().apply {
            remove("image")
            remove("image_url")
            remove("crop")
            put("event", "page_snapshot")
            put("page", metadata.opt("page") ?: JSONObject.NULL)
            if (summary != null && summary.isNotBlank() && optString("summary").isBlank()) put("summary", summary)
        }
        messages += message("user", body.toString(), image(page))
        metadata.remove("pagePending")
    }

    private companion object {
        fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else List(length(), ::getJSONObject)

        fun operationMatches(op: JSONObject, name: String, args: JSONObject): Boolean =
            op.opt("name") == name && sameJson(op.optJSONObject("arguments"), args)

        fun sameJson(left: Any?, right: Any?): Boolean = when {
            left is JSONObject && right is JSONObject -> left.length() == right.length() &&
                left.keys().asSequence().all { right.has(it) && sameJson(left.opt(it), right.opt(it)) }
            left is JSONArray && right is JSONArray -> left.length() == right.length() &&
                (0 until left.length()).all { sameJson(left.opt(it), right.opt(it)) }
            left is Number && right is Number -> left.toDouble().isFinite() && left.toDouble() == right.toDouble()
            else -> left == right
        }

        fun image(value: Any?): String? = when (value) {
            is String -> value.takeIf(String::isNotBlank)
            is JSONObject -> image(value.opt("image") ?: value.opt("image_url") ?: value.opt("url"))
            else -> null
        }

        fun message(role: String, text: String, url: String?): String {
            val content = if (url == null) text else JSONArray()
                .put(JSONObject().put("type", "text").put("text", text))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
            return JSONObject().put("role", role).put("content", content).toString()
        }

        fun summaryLine(message: JSONObject): String? = when (message.getString("role")) {
            "assistant" -> message.optJSONArray("tool_calls").objects().joinToString(", ") {
                val function = it.getJSONObject("function")
                val arguments = function.getString("arguments").take(256)
                "${function.getString("name")} $arguments"
            }.takeIf(String::isNotBlank)
            "user" -> when (val content = message.opt("content")) {
                is String -> content.take(500)
                is JSONArray -> content.optJSONObject(0)?.optString("text")?.take(500)
                else -> null
            }
            else -> null
        }
    }
}
