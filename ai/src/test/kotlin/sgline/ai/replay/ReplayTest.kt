package sgline.ai.replay

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class ReplayTest {
    private fun readAsset(name: String): String {
        val candidates = listOf(
            File("src/main/assets/replay/$name"),
            File("ai/src/main/assets/replay/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("missing replay asset $name")
        return file.readText(Charsets.UTF_8)
    }

    private fun replay(): Replay = Replay.fromJson(readAsset("examples.json"))

    private fun keysOf(obj: JSONObject): Set<String> {
        val keys = LinkedHashSet<String>()
        val it = obj.keys()
        while (it.hasNext()) keys += it.next()
        return keys
    }

    private fun canonical(value: Any?): String {
        if (value == null || value == JSONObject.NULL) return "null"
        return when (value) {
            is JSONObject -> keysOf(value).sorted().joinToString(prefix = "{", postfix = "}") { key ->
                JSONObject.quote(key) + ":" + canonical(value.opt(key))
            }
            is JSONArray -> (0 until value.length()).joinToString(prefix = "[", postfix = "]") { i ->
                canonical(value.opt(i))
            }
            is String -> JSONObject.quote(value)
            is Boolean -> value.toString()
            is Number -> value.toString()
            else -> JSONObject.quote(value.toString())
        }
    }

    private fun canonicalCalls(calls: List<JSONObject>): String =
        calls.joinToString(prefix = "[", postfix = "]") { call ->
            canonical(call.getJSONObject("arguments"))
                .let { JSONObject.quote(call.getString("name")) + ":" + it }
        }

    private fun assertRejected(json: String) {
        try {
            Replay.fromJson(json)
            fail("fixture should have been rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun fixtureExplicitlyDeclaresOfflineExample() {
        val root = JSONObject(readAsset("examples.json"))
        assertEquals("offline-example", root.getString("kind"))
        assertTrue(root.getBoolean("offline"))
        assertTrue(root.getBoolean("synthetic"))
        assertFalse(root.getBoolean("realModel"))
        assertFalse(root.getBoolean("realSample"))
        val notice = root.getString("notice")
        assertTrue(notice.contains("不是真实模型输出"))
        assertTrue(notice.contains("不是真实样本"))
        val example = root.getString("example")
        val replay = replay()
        assertEquals(notice, replay.notice)
        assertEquals(example, replay.example)
        assertTrue(replay.example.contains("fₙ(x) = xⁿ"))
        assertTrue(replay.example.contains("[0, 1]"))
        assertTrue(replay.source.isNotBlank())
        assertTrue(replay.source.contains("公开"))
        assertFalse(replay.source.contains("docs/"))
        assertFalse(replay.source.contains("docs\\"))
        assertFalse(replay.source.contains("rewrite-blueprint"))
        assertTrue(replay.isOfflineExample)
    }

    @Test
    fun ordinaryAskHasMarkShortWriteAndLongWrite() {
        val calls = replay().calls("ask", "L42")
        assertEquals(listOf("mark", "write", "write"), calls.map { it.getString("name") })
        for (call in calls) {
            assertEquals(setOf("name", "arguments"), keysOf(call))
        }
        val mark = calls[0].getJSONObject("arguments")
        assertEquals(setOf("target", "style"), keysOf(mark))
        assertEquals("L42", mark.getString("target"))
        assertEquals("circle", mark.getString("style"))

        val shortArgs = calls[1].getJSONObject("arguments")
        val longArgs = calls[2].getJSONObject("arguments")
        assertEquals(setOf("near", "text"), keysOf(shortArgs))
        assertEquals(setOf("near", "text"), keysOf(longArgs))
        assertEquals("L42", shortArgs.getString("near"))
        assertEquals("L42", longArgs.getString("near"))
        val shortText = shortArgs.getString("text")
        val longText = longArgs.getString("text")
        assertTrue(shortText.isNotEmpty())
        assertTrue(longText.isNotEmpty())
        assertNotEquals(shortText, longText)
        assertTrue(shortText.length <= Replay.LONG_ANSWER_CHARS)
        assertTrue(longText.length > Replay.LONG_ANSWER_CHARS)
        assertTrue(shortText.contains("控制收斂"))
        assertTrue(shortText.contains("不必一致收斂"))
        assertTrue(longText.contains("控制收斂定理"))
        assertTrue(longText.contains("充分條件"))
        assertTrue(longText.contains("不是必要條件"))
        assertTrue(longText.contains("xⁿ"))
        assertFalse(canonicalCalls(calls).contains("L17"))
    }

    @Test
    fun everyVerbStartsWithMarkOnExactTarget() {
        val replay = replay()
        for (verb in listOf("ask", "hint", "check", "explain", "draw")) {
            val calls = replay.calls(verb, "F4.den")
            assertTrue("$verb returned no calls", calls.isNotEmpty())
            assertEquals("$verb first call", "mark", calls[0].getString("name"))
            val args = calls[0].getJSONObject("arguments")
            assertEquals("$verb mark target", "F4.den", args.getString("target"))
            assertEquals("circle", args.getString("style"))
            assertFalse("$verb kept placeholder", canonicalCalls(calls).contains("L17"))
        }
    }

    @Test
    fun hintCheckAndExplainFollowTheirSemantics() {
        val replay = replay()
        val hint = replay.calls("hint", "L7.2")
        assertEquals(listOf("mark", "write"), hint.map { it.getString("name") })
        val hintText = hint[1].getJSONObject("arguments").getString("text")
        assertEquals("L7.2", hint[1].getJSONObject("arguments").getString("near"))
        assertTrue(hintText.isNotEmpty())
        assertTrue(hintText.length <= Replay.LONG_ANSWER_CHARS)
        assertTrue(hintText.contains("逐點極限"))
        assertTrue(hintText.contains("控制收斂"))

        val check = replay.calls("check", "L7.2")
        assertEquals(listOf("mark", "write"), check.map { it.getString("name") })
        val checkText = check[1].getJSONObject("arguments").getString("text")
        assertEquals("L7.2", check[1].getJSONObject("arguments").getString("near"))
        assertTrue(checkText.contains("反例"))
        assertTrue(checkText.contains("∫₀¹ x dx"))
        assertTrue(checkText.contains("1/2"))
        assertTrue(checkText.contains("1/n = 1"))
        assertTrue(checkText.contains("1/(n+1)"))
        assertTrue(checkText.length <= Replay.LONG_ANSWER_CHARS)

        val explain = replay.calls("explain", "L7.2")
        assertEquals(listOf("mark", "write"), explain.map { it.getString("name") })
        val explainText = explain[1].getJSONObject("arguments").getString("text")
        assertEquals("L7.2", explain[1].getJSONObject("arguments").getString("near"))
        assertTrue(explainText.length > Replay.LONG_ANSWER_CHARS)
        assertTrue(explainText.contains("控制收斂定理"))
        assertTrue(explainText.contains("不一致收斂"))
        assertTrue(explainText.contains("充分條件"))
        assertTrue(explainText.contains("不是必要條件"))

        assertNotEquals(hintText, checkText)
        assertNotEquals(hintText, explainText)
        assertNotEquals(checkText, explainText)
    }

    @Test
    fun answersShareUnifiedExampleAndRejectWrongNecessityClaim() {
        val replay = replay()
        val forbidden = listOf("先證明一致收斂", "才能把極限移到積分", "需要一致收斂", "要先證明")
        for (verb in listOf("ask", "hint", "check", "explain", "draw")) {
            val texts = replay.calls(verb, "L3")
                .filter { it.getString("name") == "write" }
                .map { it.getJSONObject("arguments").getString("text") }
            assertTrue("$verb has no write text", texts.isNotEmpty())
            for (text in texts) {
                for (bad in forbidden) {
                    assertFalse("$verb still contains wrong claim '$bad': $text", text.contains(bad))
                }
            }
        }
        assertTrue(replay.calls("ask", "L3")[2].getJSONObject("arguments").getString("text").contains("控制收斂定理"))
        assertTrue(replay.calls("hint", "L3")[1].getJSONObject("arguments").getString("text").contains("fₙ"))
        assertTrue(replay.calls("check", "L3")[1].getJSONObject("arguments").getString("text").contains("∫₀¹ x dx"))
        val explainText = replay.calls("explain", "L3")[1].getJSONObject("arguments").getString("text")
        assertTrue(explainText.contains("fₙ") && explainText.contains("xⁿ"))
        val drawText = replay.calls("draw", "L3")[1].getJSONObject("arguments").getString("text")
        assertTrue(drawText.contains("fₙ") && drawText.contains("xⁿ"))
    }

    @Test
    fun drawUsesPlotWithTargetSubstitution() {
        val calls = replay().calls("draw", "L18.4")
        assertEquals(listOf("mark", "write", "plot"), calls.map { it.getString("name") })
        assertEquals("L18.4", calls[0].getJSONObject("arguments").getString("target"))
        assertEquals("L18.4", calls[1].getJSONObject("arguments").getString("near"))
        val caption = calls[1].getJSONObject("arguments").getString("text")
        assertTrue(caption.isNotEmpty())
        assertTrue(caption.length <= Replay.LONG_ANSWER_CHARS)
        val plot = calls[2].getJSONObject("arguments")
        assertEquals(setOf("near", "expr", "x"), keysOf(plot))
        assertEquals("L18.4", plot.getString("near"))
        assertTrue(plot.getString("expr").isNotBlank())
        val x = plot.getJSONArray("x")
        assertEquals(2, x.length())
        assertEquals(0.0, x.getDouble(0), 0.0)
        assertEquals(1.0, x.getDouble(1), 0.0)
        assertFalse(canonicalCalls(calls).contains("L17"))
    }

    @Test
    fun unsupportedVerbIsSilentAndBlankTargetIsRejected() {
        val replay = replay()
        assertTrue(replay.calls("formula", "L1").isEmpty())
        assertTrue(replay.calls("", "L1").isEmpty())
        assertTrue(replay.calls("   ", "L1").isEmpty())
        for (verb in listOf("ask", "hint", "check", "explain", "draw")) {
            try {
                replay.calls(verb, "  ")
                fail("blank target should be rejected for $verb")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().isNotBlank())
            }
        }
        try {
            replay.chunks("ask", "L1", 0)
            fail("non-positive chunk size should be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun aliasesResolveToCanonicalVerbs() {
        val replay = replay()
        assertEquals(
            canonicalCalls(replay.calls("ask", "L9")),
            canonicalCalls(replay.calls("問", "L9")),
        )
        assertEquals(
            canonicalCalls(replay.calls("ask", "L9")),
            canonicalCalls(replay.calls("  Question ", "L9")),
        )
        assertEquals(
            canonicalCalls(replay.calls("check", "L9")),
            canonicalCalls(replay.calls("  CHECK ", "L9")),
        )
        assertEquals(
            canonicalCalls(replay.calls("check", "L9")),
            canonicalCalls(replay.calls("檢查", "L9")),
        )
        assertEquals(
            canonicalCalls(replay.calls("draw", "L9")),
            canonicalCalls(replay.calls("plot", "L9")),
        )
        assertEquals(
            canonicalCalls(replay.calls("explain", "L9")),
            canonicalCalls(replay.calls("講解", "L9")),
        )
    }

    @Test
    fun callsReturnFreshMutableCopies() {
        val replay = replay()
        val first = replay.calls("ask", "L5")
        first[0].getJSONObject("arguments").put("target", "MUTATED")
        first[1].getJSONObject("arguments").put("text", "changed")
        first[2].put("name", "broken")
        val second = replay.calls("ask", "L5")
        assertEquals("L5", second[0].getJSONObject("arguments").getString("target"))
        assertNotEquals("changed", second[1].getJSONObject("arguments").getString("text"))
        assertEquals("write", second[2].getString("name"))
        assertTrue(second[2].getJSONObject("arguments").getString("text").length > Replay.LONG_ANSWER_CHARS)
    }

    @Test
    fun chunkedReplayStreamsSameCallsAsDirectCall() {
        val replay = replay()
        for (verb in listOf("ask", "hint", "check", "explain", "draw")) {
            val direct = replay.calls(verb, "L23")
            val payload = replay.payload(verb, "L23")
            assertEquals(payload, replay.chunks(verb, "L23", 3).joinToString(""))
            for (size in listOf(1, 7, 64, 4096)) {
                val events = replay.events(verb, "L23", size)
                assertTrue("$verb/$size had faults: $events", events.none { it is ToolStreamEvent.Error })
                val streamed = events.filterIsInstance<ToolStreamEvent.Call>().map { it.call }
                assertEquals("$verb/$size call count", direct.size, streamed.size)
                assertEquals("$verb/$size calls", canonicalCalls(direct), canonicalCalls(streamed))
            }
        }
        assertEquals(3, replay.events("ask", "L23", 1).filterIsInstance<ToolStreamEvent.Call>().size)
    }

    @Test
    fun fixturesThatPretendToBeRealOrLoseDisclosureAreRejected() {
        val base = readAsset("examples.json")
        assertRejected("{not json")
        assertRejected(mutate(base) { it.put("kind", "model-response") })
        assertRejected(mutate(base) { it.put("offline", false) })
        assertRejected(mutate(base) { it.put("synthetic", false) })
        assertRejected(mutate(base) { it.put("realModel", true) })
        assertRejected(mutate(base) { it.put("realSample", true) })
        assertRejected(mutate(base) { it.put("realModel", "false") })
        assertRejected(mutate(base) { it.put("offline", "true") })
        assertRejected(mutate(base) { it.remove("realModel") })
        assertRejected(mutate(base) { it.remove("realSample") })
        assertRejected(mutate(base) { it.remove("notice") })
        assertRejected(mutate(base) { it.remove("verbs") })
        assertRejected(mutate(base) { it.put("source", "docs/fixtures/private-response.json") })
        assertRejected(mutate(base) { it.put("source", "private\\docs\\blueprint.md") })
        assertRejected(
            mutate(base) { root ->
                val verbs = root.getJSONObject("verbs")
                verbs.getJSONObject("ask").put("calls", JSONArray())
            },
        )
        assertRejected(
            mutate(base) { root ->
                val verbs = root.getJSONObject("verbs")
                verbs.put("alias_not_canonical", verbs.getJSONObject("ask"))
            },
        )
        assertRejected(
            mutate(base) { root ->
                val verbs = root.getJSONObject("verbs")
                val ask = verbs.getJSONObject("ask")
                val calls = ask.getJSONArray("calls")
                calls.getJSONObject(0).put("arguments", "not-an-object")
            },
        )
    }

    private fun mutate(base: String, change: (JSONObject) -> Unit): String {
        val root = JSONObject(base)
        change(root)
        return root.toString()
    }
}
