package sgline.ai.session

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import sgline.ai.QuickJs

private fun IllegalArgumentException.isEngineTimeout() =
    (cause ?: this).message == "JavaScript execution timed out"

internal data class HarnessAssets(val reducer: String, val script: String, val prompt: String, val tools: String) {
    constructor(context: Context) : this(
        context.harnessAsset("harness.js"), context.harnessAsset("script.js"),
        context.harnessAsset("prompt.txt"), context.harnessAsset("tools.json"),
    )
}

/** Owns one notebook's AI history. Run events on a worker and dispatch their effects in order. */
class Session internal constructor(
    dir: File,
    private val assets: HarnessAssets,
    private val eval: (String) -> String,
    private val globalHarnessDir: File? = null,
    private val courseHarnessDir: File? = null,
) {
    @JvmOverloads
    constructor(context: Context, dir: File, courseHarnessDir: File? = null) : this(
        dir, HarnessAssets(context), { source -> QuickJs.eval(source, timeoutMs = 50) },
        File(context.filesDir, "harness"), courseHarnessDir,
    )

    private val journal = SessionJournal(dir)
    private val tools = JSONArray(assets.tools).toString()
    private val system = JSONObject().put("role", "system").put("content", assets.prompt).toString()

    /** Persists settings for later events. Use a config event to dispatch a timer immediately. */
    fun configure(auto: Boolean, every: Int, talk: String) {
        require(every in 20..200) { "every must be between 20 and 200" }
        require(talk in TALK_MODES) { "invalid talk mode" }
        val event = JSONObject().put("type", "config").put("auto", auto).put("every", every).put("talk", talk)
        journal.commit(event) { current ->
            val metadata = current.metadata.copyFields()
            val settings = updateSettings(metadata, event)
            val config = configuration(settings)
            metadata.put("config", config)
            val changed = config.toString() != current.metadata.optJSONObject("config")?.toString()
            val state = if (!auto && current.state.whole("timer") > 0) {
                current.state.copyFields().put("timer", JSONObject.NULL)
            } else current.state
            SessionTransaction(state, metadata, emptyList(), false, changed, Unit)
        }
    }

    fun event(type: String, data: JSONObject = JSONObject()): List<JSONObject> {
        val keys = EVENT_FIELDS[type] ?: return emptyList()
        if (data.isBack() || PRIVATE_INPUTS.any { data.optJSONObject(it)?.isBack() == true }) return emptyList()
        val event = JSONObject().put("type", type)
        for (key in keys) if (data.has(key)) event.put(key, data.get(key))
        val context = event.optJSONObject("context")?.copyFields()
        if (context != null) {
            if (context.has("imageRef") && (context.opt("imageRef") as? String)?.isRelativeImageRef() != true) {
                context.put("imageRef", JSONObject.NULL)
            }
            event.put("context", context)
        }
        val page = event.pageNumber() ?: context?.pageNumber() ?: event.optJSONObject("snapshot")?.pageNumber()
        if (page != null) event.put("page", page)
        val isolated = JSONObject(event.toString())
        return journal.commit(isolated) { current ->
            val metadata = current.metadata.copyFields()
            if (!metadata.has("system")) metadata.put("system", system)
            if (!metadata.has("tools")) metadata.put("tools", tools)
            val settings = if (type == "config") updateSettings(metadata, isolated) else metadata.optJSONObject("settings")
            val config = configuration(settings)
            updatePage(metadata, isolated)
            val heldAsk = type == "ask" && current.state.optJSONObject("round") != null
            if (heldAsk || type == "cancel") {
                metadata.remove("heldCrop")
                metadata.remove("heldContext")
            }
            if (heldAsk) metadata.put("heldContext", metadata.messageContext() ?: JSONObject.NULL)
            val freshTimer = type == "timer" && current.state.whole("timer") > 0 && current.state.whole("timer") == isolated.whole("id")
            if (isolated.has("crop") && (type != "timer" || freshTimer)) {
                metadata.put(if (heldAsk) "heldCrop" else "crop", isolated.get("crop"))
            }

            val reducerEvent = isolated.copyFields().apply {
                remove("snapshot")
                remove("crop")
                remove("context")
                if (pageNumber() == null) remove("page")
                if (type == "call" && !argumentsCanBeParsed(this)) put("invalidArguments", true)
            }
            val input = JSONObject().put("state", current.state.takeIf { it.length() > 0 } ?: JSONObject.NULL)
                .put("event", reducerEvent).put("config", config).put("tools", JSONArray(metadata.getString("tools")))
            val replacement = readOverride()
            if (replacement != null && replacement.id != metadata.optString("failedOverride")) {
                val reduced = tryOverride(replacement, input, isolated, current, metadata, config)
                if (reduced != null) return@commit reduced
                metadata.put("failedOverride", replacement.id)
            } else if (replacement == null) {
                metadata.remove("failedOverride")
            }
            val profile = if (replacement == null) "builtin" else "builtin:${replacement.id}"
            reduce(assets.reducer, profile, input, isolated, current, metadata, config)
        }
    }

    /** Runs a script effect with a caller-supplied front-page snapshot and wraps its result event. */
    fun runScript(effect: JSONObject, page: JSONObject = JSONObject()): JSONObject {
        val result = JSONObject().put("req", effect.opt("req")).put("id", effect.opt("id"))
        val code = effect.optJSONObject("arguments")?.opt("code") as? String
        if (effect.optString("type") != "script" || code.isNullOrBlank() || page.isBack()) {
            return result.put("ok", false).put("error", "invalid script or page")
        }
        val input = JSONObject().put("code", code).put("page", page)
            .put("seed", effect.optInt("req") xor effect.optString("id").hashCode())
        return try {
            val output = invoke(assets.script, input)
            require(output.opt("ok") is Boolean) { "invalid script result" }
            for (key in SCRIPT_FIELDS) if (output.has(key)) result.put(key, output.get(key))
            result
        } catch (error: IllegalArgumentException) {
            result.put("ok", false).put("error", error.message ?: "script failed")
        } catch (_: JSONException) {
            result.put("ok", false).put("error", "invalid script result")
        }
    }

    private fun tryOverride(
        replacement: Override,
        input: JSONObject,
        event: JSONObject,
        current: SessionImage,
        metadata: JSONObject,
        config: JSONObject,
    ): SessionTransaction<List<JSONObject>>? = try {
        reduce(replacement.source, replacement.id, input, event, current, metadata, config)
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun reduce(
        source: String,
        profile: String,
        input: JSONObject,
        event: JSONObject,
        current: SessionImage,
        metadata: JSONObject,
        config: JSONObject,
    ): SessionTransaction<List<JSONObject>> {
        // The built-in reducer is pure and no effect has been dispatched yet. If its
        // wall-clock budget expires, a fresh VM can replay this exact input once.
        // Overrides and user scripts always have a single attempt.
        val reduced = try {
            invoke(source, input)
        } catch (failure: IllegalArgumentException) {
            if (!profile.startsWith("builtin") || !failure.isEngineTimeout()) throw failure
            invoke(source, input)
        }
        val state = reduced.getJSONObject("state")
        val effects = reduced.getJSONArray("effects")
        val nextMeta = metadata.copyFields().put("profile", profile).put("config", config)
        val checkpoint = profile != current.metadata.optString("profile") ||
            config.toString() != current.metadata.optJSONObject("config")?.toString()
        val batch = SessionEffects(current, state, nextMeta, event, config, metadata.getString("system"), metadata.getString("tools"))
        for (index in 0 until effects.length()) batch.accept(effects.getJSONObject(index))
        batch.check()
        return SessionTransaction(state, nextMeta, batch.messages, batch.reset, checkpoint, batch.effects)
    }

    private fun invoke(source: String, input: JSONObject): JSONObject {
        val expression = source.trim().removeSuffix(";")
        return JSONObject(eval("(\n$expression\n)(JSON.parse(${JSONObject.quote(input.toString())}))"))
    }

    private fun configuration(settings: JSONObject?): JSONObject = JSONObject(DEFAULT_CONFIG).also { config ->
        readConfig(globalHarnessDir)?.let { mergeConfig(config, it) }
        readConfig(courseHarnessDir)?.let { mergeConfig(config, it) }
        settings?.let { mergeConfig(config, it) }
    }

    private data class Override(val id: String, val source: String)

    private fun readOverride(): Override? {
        val course = readOptional(courseHarnessDir, "harness.js")
        val source = course ?: readOptional(globalHarnessDir, "harness.js") ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return Override("${if (course != null) "course" else "global"}:$digest", source)
    }

    private fun readConfig(dir: File?): JSONObject? {
        val text = readOptional(dir, "config.json") ?: return null
        return try {
            JSONObject(text)
        } catch (_: JSONException) {
            null
        }
    }

    private fun readOptional(dir: File?, name: String): String? = dir?.let {
        val file = File(it, name)
        try {
            file.takeIf { candidate -> candidate.isFile && candidate.length() <= 128 * 1024 }?.readText()
        } catch (_: IOException) {
            null
        }
    }

    private companion object {
        const val DEFAULT_CONFIG = """{"auto":false,"every":40,"pause":600,"talk":"quiet","length":"short","roundsAuto":2,"roundsAsk":6,"rebaseAt":60000}"""
        val CONFIG_FIELDS = listOf("auto", "every", "pause", "talk", "length", "roundsAuto", "roundsAsk")
        val TALK_MODES = listOf("quiet", "normal", "always")
        val PRIVATE_INPUTS = listOf("context", "snapshot", "crop")
        val SCRIPT_FIELDS = listOf("ok", "more", "value", "ops", "error", "line", "source")
        val EVENT_FIELDS = mapOf(
            "page" to listOf("page", "snapshot"),
            "ink" to listOf("strokes", "lines", "touch", "crop", "page", "context"),
            "erase" to listOf("lines", "crop"),
            "ask" to listOf("verb", "target", "text", "page", "touch", "crop", "snapshot", "context"),
            "config" to CONFIG_FIELDS,
            "timer" to listOf("id", "crop"),
            "call" to listOf("req", "id", "name", "arguments", "args"),
            "result" to SCRIPT_FIELDS + listOf("req", "id"),
            "end" to listOf("req", "tokens", "cachedTokens"),
            "error" to listOf("req", "error"),
            "restart" to emptyList(),
            "cancel" to emptyList(),
        )

        fun updatePage(metadata: JSONObject, event: JSONObject) {
            val snapshot = event.optJSONObject("snapshot")
            val context = event.optJSONObject("context")
            if (!event.has("page") && snapshot == null && context == null) return
            val oldPage = metadata.pageNumber()
            val page = event.pageNumber() ?: oldPage
            if (oldPage != null && page != oldPage) {
                val pinned = metadata.optJSONObject("pageSnapshot")?.opt("pinned")
                if (pinned == null || pinned == JSONObject.NULL) {
                    metadata.remove("pageSnapshot")
                    metadata.remove("pageHasContext")
                } else {
                    metadata.put("pageSnapshot", JSONObject().put("pinned", pinned).put("page", page))
                }
                metadata.remove("crop")
            }
            if (page != oldPage) metadata.put("pagePending", true)
            metadata.put("page", page ?: JSONObject.NULL)
            if (snapshot == null && context == null) return

            val previous = metadata.optJSONObject("pageSnapshot")
            val latest = previous?.copyFields() ?: JSONObject()
            for (source in listOfNotNull(snapshot, context)) {
                for (key in source.keys()) latest.put(key, source.get(key))
            }
            if (context?.has("imageRef") == true && context.isNull("imageRef")) latest.remove("imageRef")
            latest.put("page", page ?: JSONObject.NULL)
            if (previous == null || (!previous.hasImage() && latest.hasImage())) metadata.put("pagePending", true)
            metadata.put("pageSnapshot", latest)
            if (context != null) metadata.put("pageHasContext", true)
        }

        fun updateSettings(metadata: JSONObject, event: JSONObject): JSONObject {
            val settings = metadata.optJSONObject("settings")?.copyFields() ?: JSONObject()
            mergeConfig(settings, event)
            metadata.put("settings", settings)
            return settings
        }

        fun JSONObject.hasImage(): Boolean = !isNull("image") || !isNull("image_url")

        fun JSONObject.pageNumber(): Int? = whole("page").takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()

        fun String.isRelativeImageRef(): Boolean = isNotBlank() && '\\' !in this && ':' !in this &&
            split('/').all { it.isNotBlank() && it != "." && it != ".." }

        fun argumentsCanBeParsed(event: JSONObject): Boolean {
            val raw = (if (event.has("arguments")) event.opt("arguments") else event.opt("args")) as? String ?: return true
            return try {
                JSONObject(raw)
                true
            } catch (_: JSONException) {
                false
            }
        }

        fun mergeConfig(target: JSONObject, input: JSONObject) {
            for (key in CONFIG_FIELDS) {
                val value = input.opt(key)
                val valid = when (key) {
                    "auto" -> value is Boolean
                    "every" -> input.whole(key) in 20L..200L
                    "pause" -> input.whole(key) in 0L..60_000L
                    "roundsAuto" -> input.whole(key) in 1L..2L
                    "roundsAsk" -> input.whole(key) in 1L..6L
                    "talk" -> value in TALK_MODES
                    "length" -> value in listOf("short", "medium", "long")
                    else -> false
                }
                if (valid) target.put(key, value)
            }
        }
    }
}

internal fun JSONObject.copyFields(): JSONObject = JSONObject().also { copy ->
    for (key in keys()) copy.put(key, get(key))
}

internal fun JSONObject.whole(key: String): Long = when (val value = opt(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> -1L
}

internal fun JSONObject.messageContext(): JSONObject? = if (optBoolean("pageHasContext")) {
    optJSONObject("pageSnapshot")?.copyFields()?.apply {
        remove("image")
        remove("image_url")
        remove("crop")
    }
} else null

private fun JSONObject.isBack(): Boolean = opt("back") == true || optString("side").equals("back", true) ||
    optString("face").equals("back", true)

private fun Context.harnessAsset(name: String): String = assets.open("harness/$name").bufferedReader().use { it.readText() }
