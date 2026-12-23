package sgline.ai.session

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionEffectsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun replacementPromptCannotChangeTheExistingPrefix() {
        val directory = temporary.newFolder()
        val fixture = HarnessAssets("builtin", "script", "first prompt", "[]")
        val original = Session(directory, fixture, ::reduce)
        var request = original.event("ask").single()
        val fixedPrefix = request.getJSONArray("messages").getJSONObject(0).toString()
        var prefix = strings(request.getJSONArray("messages"))
        val tools = request.getJSONArray("tools").toString()
        repeat(51) { index ->
            val session = if (index < 25) original else Session(directory, fixture.copy(prompt = "new prompt", tools = "[{}]"), ::reduce)
            assertTrue(session.event("end", obj("req" to request.getLong("id"))).isEmpty())
            request = session.event("ask", obj("target" to "L${index + 1}")).single()
            val next = strings(request.getJSONArray("messages"))
            assertEquals(prefix, next.take(prefix.size))
            assertEquals(fixedPrefix, next.first())
            assertEquals(tools, request.getJSONArray("tools").toString())
            prefix = next
        }
    }

    @Test fun pageSnapshotsAndCropsStayInTheAppendOnlyPrefix() {
        val directory = temporary.newFolder()
        val session = Session(directory, HarnessAssets("builtin", "script", "prompt", "[]"), ::reduce)
        val full = "data:image/png;base64,FULL"
        val crop = "data:image/png;base64,CROP"
        session.event("page", obj("page" to 2, "snapshot" to obj("image" to full)))
        val first = session.event("ask", obj("page" to 2, "crop" to crop)).single().getJSONArray("messages")
        assertEquals(3, first.length())
        fun image(messages: JSONArray, index: Int): String = messages.getJSONObject(index).getJSONArray("content")
            .getJSONObject(1).getJSONObject("image_url").getString("url")
        assertEquals(full, image(first, 1))
        assertEquals(crop, image(first, 2))
        session.event("end", obj("req" to 1))
        session.event("page", obj("page" to 2, "snapshot" to obj("image" to "updated")))
        val second = session.event("ask", obj("page" to 2)).single().getJSONArray("messages")
        assertEquals(5, second.length())
        assertEquals(strings(first), strings(second).take(first.length()))
        assertEquals(full, image(second, 1))
        assertEquals(crop, image(second, 2))
    }

    @Test fun configurationPersistsWithoutDispatchingAnEffect() {
        val directory = temporary.newFolder()
        val assets = HarnessAssets("builtin", "script", "prompt", "[]")
        val session = Session(directory, assets, { error("configure must not call the reducer") })
        session.configure(auto = true, every = 20, talk = "normal")
        val reopened = Session(directory, assets, ::reduce)
        val first = reopened.event("ask").single()
        assertEquals("normal", latestUser(first).getString("talk"))
        reopened.event("end", obj("req" to first.getLong("id")))
        reopened.configure(auto = false, every = 200, talk = "always")
        val second = reopened.event("ask").single()
        assertEquals("always", latestUser(second).getString("talk"))
        val stored = JSONObject(directory.resolve("session.snapshot.json").readText())
            .getJSONObject("metadata").getJSONObject("settings")
        assertFalse(stored.getBoolean("auto"))
        assertEquals(200, stored.getInt("every"))
    }

    @Test fun inkContextSurvivesReopeningAndUpdatesOnlyNewMessages() {
        val directory = temporary.newFolder()
        val assets = HarnessAssets("builtin", "script", "prompt", "[]")
        val session = Session(directory, assets, ::reduce)
        val bounds = obj("left" to 10, "top" to 20, "right" to 30, "bottom" to 40)
        val lines = JSONArray().put(obj("id" to "L17", "box" to bounds))
        val reference = "assets/ink.png"
        val context = obj("page" to 2, "pinned" to "题目一", "lines" to lines, "imageRef" to reference)
        assertTrue(session.event("ink", obj("context" to context)).isEmpty())
        context.put("pinned", "modified by caller")
        val reopened = Session(directory, assets, ::reduce)
        val first = reopened.event("ask", obj(
            "target" to "L17", "context" to obj("image" to "data:image/png;base64,FULL"),
        )).single()
        assertEquals(2, first.getInt("page"))
        val firstContext = latestUser(first).getJSONObject("context")
        assertEquals(2, firstContext.getInt("page"))
        assertEquals("题目一", firstContext.getString("pinned"))
        assertEquals(bounds.toString(), firstContext.getJSONArray("lines").getJSONObject(0).getJSONObject("box").toString())
        assertEquals(reference, firstContext.getString("imageRef"))
        reopened.event("end", obj("req" to first.getLong("id")))
        val second = reopened.event("ask", obj("context" to obj("pinned" to "新钉题", "imageRef" to JSONObject.NULL))).single()
        val secondContext = latestUser(second).getJSONObject("context")
        assertEquals("新钉题", secondContext.getString("pinned"))
        assertFalse(secondContext.has("imageRef"))
        val earlier = strings(first.getJSONArray("messages"))
        assertEquals(earlier, strings(second.getJSONArray("messages")).take(earlier.size))
        reopened.event("end", obj("req" to second.getLong("id")))
        val newPage = reopened.event("ask", obj("context" to obj("page" to 3))).single()
        val newContext = latestUser(newPage).getJSONObject("context")
        assertEquals(3, newPage.getInt("page"))
        assertEquals("新钉题", newContext.getString("pinned"))
        assertFalse(newContext.has("lines"))
        assertFalse(newContext.has("imageRef"))
    }

    @Test fun backsideEventsNeverEnterTheJournalOrEvaluator() {
        val directory = temporary.newFolder()
        val session = Session(directory, HarnessAssets("builtin", "script", "prompt", "[]"), { error("unexpected evaluation") })
        // The UI and recorded events use three spellings of the draft flag.
        for (event in listOf(obj("side" to "back"), obj("face" to "back"), obj("back" to true))) {
            event.put("page", 1).put("lines", JSONArray().put("private"))
            assertTrue(session.event("ink", event).isEmpty())
            assertTrue(session.event("ask", event).isEmpty())
        }
        assertTrue(session.event("ask", obj("snapshot" to obj("side" to "back"))).isEmpty())
        assertTrue(session.event("ask", obj("context" to obj("side" to "BACK", "pinned" to "private"))).isEmpty())
        assertFalse(directory.resolve("session.jsonl").exists())
    }

    @Test fun invalidCourseReducerFallsBackUntilItsFileChanges() {
        val directory = temporary.newFolder()
        val course = temporary.newFolder()
        val replacement = course.resolve("harness.js").apply { writeText("bad") }
        val attempts = mutableListOf<String>()
        val session = Session(directory, HarnessAssets("builtin", "script", "prompt", "[]"), { source ->
            val name = source.lineSequence().drop(1).first()
            attempts += name
            when (name) {
                "bad" -> throw IllegalArgumentException("syntax error")
                "unprompted" -> {
                    val input = parseInput(source)
                    scriptedResult(input.getJSONObject("state"), obj("type" to "ask")).toString()
                }
                else -> reduce(source)
            }
        }, courseHarnessDir = course)
        session.event("ink")
        session.event("ink")
        replacement.writeText("unprompted")
        assertTrue(session.event("ink").isEmpty())
        replacement.writeText("valid")
        assertEquals(1L, session.event("ask").single().getLong("id"))
        assertEquals(listOf("bad", "builtin", "builtin", "unprompted", "builtin", "valid"), attempts)
    }

    private fun reduce(source: String): String {
        val input = parseInput(source)
        val state = input.optJSONObject("state") ?: obj(
            "req" to 0L, "timerId" to 0, "strokes" to 0, "fresh" to JSONArray(), "erased" to JSONArray(), "touch" to JSONArray(),
        )
        return scriptedResult(state, input.getJSONObject("event"), input.getJSONObject("config").getString("talk")).toString()
    }

    private fun scriptedResult(state: JSONObject, event: JSONObject, talk: String = "quiet"): JSONObject {
        val effects = JSONArray()
        if (event.has("page")) state.put("page", event.get("page"))
        val page = state.opt("page") ?: JSONObject.NULL
        when (event.getString("type")) {
            "ask" -> {
                val id = state.getLong("req") + 1
                state.put("req", id)
                state.put("round", obj("id" to id, "cause" to "ask", "count" to 1, "scriptFailures" to 0,
                    "tokens" to 0, "calls" to JSONArray(), "more" to false, "page" to page))
                effects.put(obj("type" to "append", "role" to "user", "body" to obj(
                    "trigger" to "ask", "target" to event.optString("target"), "page" to page, "talk" to talk,
                )))
                effects.put(obj("type" to "model", "id" to id, "page" to page))
            }
            "end" -> {
                state.remove("round")
                effects.put(obj("type" to "append", "role" to "assistant", "calls" to JSONArray()))
            }
        }
        return obj("state" to state, "effects" to effects)
    }

    private fun parseInput(source: String): JSONObject {
        val payload = source.substringAfter("\n)(JSON.parse(").removeSuffix("))")
        return JSONObject(JSONArray("[$payload]").getString(0))
    }

    private fun latestUser(request: JSONObject): JSONObject {
        val messages = request.getJSONArray("messages")
        return JSONObject(messages.getJSONObject(messages.length() - 1).getString("content"))
    }

    private fun strings(array: JSONArray): List<String> = List(array.length()) { array.getJSONObject(it).toString() }

    private fun obj(vararg pairs: Pair<String, Any>): JSONObject = JSONObject().apply {
        for ((key, value) in pairs) put(key, value)
    }
}
