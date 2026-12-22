package sgline.ai.replay

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/**
 * Offline replay examples for the simulator and unit tests.
 *
 * The bundled fixture is explicitly a synthetic offline example derived from the
 * blueprint's tool-call examples. It is **not** a real model response and **not**
 * a real user sample; [notice] states this to callers that display it.
 *
 * The template stores the identifier placeholder `L17`. Every facade
 * ([calls], [payload], [chunks], [events]) replaces that placeholder with the
 * requested `target` so the replay points at whatever line the caller chose.
 * Calls use the fixed shape `{"name": ..., "arguments": {...}}`.
 */
class Replay private constructor(
    private val fixture: Fixture,
) {
    /**
     * Reads the packaged offline-example fixture from `assets/replay/examples.json`.
     *
     * @throws IllegalStateException when the asset is missing or cannot be read.
     */
    constructor(context: Context) : this(loadFromContext(context))

    /** Human-readable disclosure that this replay is an offline example only. */
    val notice: String get() = fixture.notice

    /** Public description of the synthetic example's origin (never a private path). */
    val source: String get() = fixture.source

    /** The single mathematical example shared by every verb's answer. */
    val example: String get() = fixture.example

    /** Always true: this facade never pretends to be a live model. */
    val isOfflineExample: Boolean get() = true

    /**
     * Returns the replayed tool calls for [verb], with the example number
     * replaced by [target]. Every item contains exactly `name` and `arguments`.
     *
     * Supported verbs: `ask`, `hint`, `check`, `explain`, `draw` (plus their
     * common Chinese aliases). An unsupported verb returns an empty list, which
     * mirrors a model choosing not to call any tool.
     *
     * @throws IllegalArgumentException when [target] is blank.
     */
    fun calls(verb: String, target: String): List<JSONObject> {
        require(target.isNotBlank()) { "target must not be blank" }
        val key = canonicalVerb(verb) ?: return emptyList()
        val template = fixture.verbs[key] ?: return emptyList()
        return template.calls.map { instantiate(it, target) }
    }

    /** Serialises the replayed calls as the model tool-call array text. */
    fun payload(verb: String, target: String): String {
        val array = JSONArray()
        for (call in calls(verb, target)) array.put(call)
        return array.toString()
    }

    /**
     * Splits [payload] into stream chunks of at most [chunkSize] characters.
     * Surrogate pairs are kept together. Used to exercise incremental parsing
     * and the offline replay pipe.
     */
    fun chunks(verb: String, target: String, chunkSize: Int = DEFAULT_CHUNK_SIZE): List<String> {
        require(chunkSize > 0) { "chunkSize must be positive" }
        return splitChunks(payload(verb, target), chunkSize)
    }

    /**
     * Feeds the chunked payload through [ToolStream] and returns all events.
     * A healthy replay yields only [ToolStreamEvent.Call] items.
     */
    fun events(verb: String, target: String, chunkSize: Int = DEFAULT_CHUNK_SIZE): List<ToolStreamEvent> {
        val stream = ToolStream()
        val out = ArrayList<ToolStreamEvent>()
        for (chunk in chunks(verb, target, chunkSize)) out += stream.feed(chunk)
        out += stream.finish()
        return out
    }

    private fun instantiate(template: CallTemplate, target: String): JSONObject {
        val call = JSONObject()
        call.put("name", template.name)
        call.put("arguments", substitute(template.arguments, target, fixture.placeholder))
        return call
    }

    private fun substitute(value: Any?, target: String, placeholder: String): Any? = when (value) {
        is String -> if (value == placeholder) target else value
        is JSONObject -> {
            val copy = JSONObject()
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                copy.put(key, substitute(value.opt(key), target, placeholder))
            }
            copy
        }
        is JSONArray -> {
            val copy = JSONArray()
            for (i in 0 until value.length()) copy.put(substitute(value.opt(i), target, placeholder))
            copy
        }
        else -> value
    }

    private class CallTemplate(val name: String, val arguments: JSONObject)

    private class VerbFixture(val note: String, val calls: List<CallTemplate>)

    private class Fixture(
        val placeholder: String,
        val notice: String,
        val source: String,
        val example: String,
        val verbs: Map<String, VerbFixture>,
    )

    companion object {
        const val ASSET_PATH = "replay/examples.json"

        /** Answers longer than this many characters are long answers (folded into the seam). */
        const val LONG_ANSWER_CHARS = 48

        const val DEFAULT_CHUNK_SIZE = 17

        /**
         * Builds a replay from fixture JSON text. Useful for tests and for
         * embedding a validated offline fixture without an Android Context.
         *
         * @throws IllegalArgumentException when the fixture is not a valid
         * offline-example manifest or is structurally broken.
         */
        fun fromJson(json: String): Replay = Replay(parseFixture(json))

        internal fun canonicalVerb(verb: String): String? = when (verb.trim().lowercase(Locale.ROOT)) {
            "ask", "question", "問", "问" -> "ask"
            "hint", "提示" -> "hint"
            "check", "檢查", "检查" -> "check"
            "explain", "解釋", "解释", "講解", "讲解" -> "explain"
            "draw", "plot", "畫圖", "画图" -> "draw"
            else -> null
        }

        private fun loadFromContext(context: Context): Fixture {
            val json = try {
                context.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
            } catch (e: Exception) {
                throw IllegalStateException("cannot read offline replay asset $ASSET_PATH", e)
            }
            return parseFixture(json)
        }

        private fun parseFixture(json: String): Fixture {
            val root = try {
                JSONObject(json)
            } catch (e: JSONException) {
                throw IllegalArgumentException("replay fixture is not valid JSON: ${e.message}", e)
            }
            require(root.opt("kind") == "offline-example") {
                "replay fixture must declare kind=offline-example"
            }
            require(root.opt("offline") == true) {
                "replay fixture must declare offline=true"
            }
            require(root.opt("synthetic") == true) {
                "replay fixture must declare synthetic=true"
            }
            require(root.opt("realModel") == false) {
                "replay fixture must declare realModel=false"
            }
            require(root.opt("realSample") == false) {
                "replay fixture must declare realSample=false"
            }
            val noticeValue = root.opt("notice") as? String
            val notice = noticeValue?.trim().orEmpty()
            require(notice.isNotEmpty()) { "replay fixture must include a visible offline-example notice" }
            val source = (root.opt("source") as? String).orEmpty().trim()
            require(!source.contains("docs/") && !source.contains("docs\\")) {
                "replay fixture source must be a public description without private docs paths"
            }
            val example = (root.opt("example") as? String).orEmpty().trim()
            val placeholderValue = root.opt("placeholder") as? String
            val placeholder = placeholderValue?.trim().orEmpty()
            require(placeholder.isNotEmpty()) { "replay fixture must include a non-empty placeholder" }
            val verbsObj = root.optJSONObject("verbs")
                ?: throw IllegalArgumentException("replay fixture must include a verbs object")
            val verbs = LinkedHashMap<String, VerbFixture>()
            val verbKeys = verbsObj.keys()
            while (verbKeys.hasNext()) {
                val verb = verbKeys.next()
                val canonical = canonicalVerb(verb)
                require(canonical == verb) { "replay fixture verb '$verb' is not a canonical verb name" }
                val entry = verbsObj.optJSONObject(verb)
                    ?: throw IllegalArgumentException("replay fixture verb '$verb' must be an object")
                val callsArr = entry.optJSONArray("calls")
                    ?: throw IllegalArgumentException("replay fixture verb '$verb' must include a calls array")
                require(callsArr.length() > 0) { "replay fixture verb '$verb' must include at least one call" }
                val calls = ArrayList<CallTemplate>(callsArr.length())
                for (i in 0 until callsArr.length()) {
                    val callObj = callsArr.optJSONObject(i)
                        ?: throw IllegalArgumentException("replay fixture verb '$verb' call #$i must be an object")
                    val name = callObj.opt("name")
                    require(name is String && name.isNotBlank()) {
                        "replay fixture verb '$verb' call #$i must have a non-blank name"
                    }
                    val arguments = callObj.opt("arguments") as? JSONObject
                        ?: throw IllegalArgumentException("replay fixture verb '$verb' call #$i arguments must be an object")
                    calls += CallTemplate(name, arguments)
                }
                verbs[verb] = VerbFixture(entry.optString("note").trim(), calls)
            }
            require(verbs.isNotEmpty()) { "replay fixture must include at least one verb" }
            return Fixture(placeholder, notice, source, example, verbs)
        }

        private fun splitChunks(text: String, size: Int): List<String> {
            if (text.isEmpty()) return emptyList()
            val chunks = ArrayList<String>()
            var i = 0
            while (i < text.length) {
                var end = minOf(i + size, text.length)
                if (end < text.length && end > i &&
                    Character.isHighSurrogate(text[end - 1]) &&
                    Character.isLowSurrogate(text[end])
                ) {
                    end++
                }
                chunks += text.substring(i, end)
                i = end
            }
            return chunks
        }
    }
}
