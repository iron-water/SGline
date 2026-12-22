package sgline.ai.record

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RecordingTest {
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
            JSONObject.quote(call.getString("name")) + ":" + canonical(call.getJSONObject("arguments"))
        }

    private fun assertFixedShape(calls: List<JSONObject>) {
        for (call in calls) {
            assertEquals(setOf("name", "arguments"), keysOf(call))
            assertTrue("arguments must be a JSON object", call.opt("arguments") is JSONObject)
            assertTrue(call.getString("name").isNotBlank())
        }
    }

    private fun rejected(text: String, target: String = "L9", fragment: String? = null) {
        try {
            Recording.parse(text, target)
            fail("expected IllegalArgumentException for: ${text.take(80)}")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().isNotBlank())
            if (fragment != null) {
                assertTrue(
                    "message '${error.message}' should mention '$fragment'",
                    error.message.orEmpty().contains(fragment, ignoreCase = true),
                )
            }
        }
    }

    // ------------------------------------------------------------------ recorded chat responses

    private val chatCompletion = """
        {
          "id": "chatcmpl-recording",
          "object": "chat.completion",
          "choices": [{
            "index": 0,
            "finish_reason": "tool_calls",
            "message": {
              "role": "assistant",
              "content": null,
              "tool_calls": [
                {"id":"call_1","type":"function","function":{"name":"mark","arguments":"{\"target\":\"L17\",\"style\":\"circle\"}"}},
                {"id":"call_2","type":"function","function":{"name":"write","arguments":"{\"near\":\"L17\",\"text\":\"先求逐點極限，再用控制收斂。\"}"}},
                {"id":"call_3","type":"function","function":{"name":"plot","arguments":"{\"near\":\"L17\",\"expr\":\"x^20\",\"x\":[0,1]}"}}
              ]
            }
          }]
        }
    """.trimIndent()

    @Test
    fun chatCompletionToolCallsAreNormalisedAndRemapped() {
        val calls = Recording.parse(chatCompletion, "L42")
        assertEquals(listOf("mark", "write", "plot"), calls.map { it.getString("name") })
        assertFixedShape(calls)

        val mark = calls[0].getJSONObject("arguments")
        assertEquals(setOf("target", "style"), keysOf(mark))
        assertEquals("L42", mark.getString("target"))
        assertEquals("circle", mark.getString("style"))

        val write = calls[1].getJSONObject("arguments")
        assertEquals("L42", write.getString("near"))
        assertEquals("先求逐點極限，再用控制收斂。", write.getString("text"))

        val plot = calls[2].getJSONObject("arguments")
        assertEquals("L42", plot.getString("near"))
        assertEquals("x^20", plot.getString("expr"))
        assertEquals(2, plot.getJSONArray("x").length())
        assertFalse("recorded number survived: ${canonicalCalls(calls)}", canonicalCalls(calls).contains("L17"))
    }

    @Test
    fun onlyTheFirstRecordedNumberIsRemappedEverywhere() {
        val text = """[
          {"name":"mark","arguments":{"target":"L17","style":"circle"}},
          {"name":"write","arguments":{"near":"L18","text":"另一個編號要保留"}},
          {"name":"write","arguments":{"near":"L17","known":["L17",{"ref":"L17"}],"note":"L170"}}
        ]"""
        val calls = Recording.parse(text, "F4.den")
        assertFixedShape(calls)
        assertEquals("F4.den", calls[0].getJSONObject("arguments").getString("target"))

        val second = calls[1].getJSONObject("arguments")
        assertEquals("L18", second.getString("near"))
        assertEquals("另一個編號要保留", second.getString("text"))

        val third = calls[2].getJSONObject("arguments")
        assertEquals("F4.den", third.getString("near"))
        val known = third.getJSONArray("known")
        assertEquals("F4.den", known.getString(0))
        assertEquals("F4.den", known.getJSONObject(1).getString("ref"))
        assertEquals("L170", third.getString("note"))
        assertFalse("L17 must be gone, L170 must stay: ${canonicalCalls(calls)}", canonicalCalls(calls).contains("\"L17\""))
    }

    @Test
    fun firstTargetPrefersTargetOverNearWithinOneCall() {
        val text = """[{"name":"write","arguments":{"target":"L2","near":"L3","text":"x"}}]"""
        val args = Recording.parse(text, "L9").single().getJSONObject("arguments")
        assertEquals("L9", args.getString("target"))
        assertEquals("L3", args.getString("near"))
    }

    @Test
    fun targetEqualToRecordedNumberChangesNothing() {
        val text = """[
          {"name":"mark","arguments":{"target":"L17","style":"circle"}},
          {"name":"write","arguments":{"near":"L17","text":"好"}}
        ]"""
        val calls = Recording.parse(text, "L17")
        assertEquals("L17", calls[0].getJSONObject("arguments").getString("target"))
        assertEquals("L17", calls[1].getJSONObject("arguments").getString("near"))
    }

    @Test
    fun toolArraysInBothShapesAndUnderToolCallsKeyAreEquivalent() {
        val plain = """[{"name":"mark","arguments":{"target":"L17","style":"circle"}},{"name":"write","arguments":"{\"near\":\"L17\",\"text\":\"好\"}"}]"""
        val openai = """[{"id":"call_a","type":"function","function":{"name":"mark","arguments":"{\"target\":\"L17\",\"style\":\"circle\"}"}},{"id":"call_b","type":"function","function":{"name":"write","arguments":"{\"near\":\"L17\",\"text\":\"好\"}"}}]"""
        val wrapped = """{"tool_calls":$openai}"""

        val fromPlain = Recording.parse(plain, "L3")
        val fromOpenai = Recording.parse(openai, "L3")
        val fromWrapped = Recording.parse(wrapped, "L3")
        assertEquals(canonicalCalls(fromPlain), canonicalCalls(fromOpenai))
        assertEquals(canonicalCalls(fromPlain), canonicalCalls(fromWrapped))
        assertEquals(2, fromPlain.size)
        assertFixedShape(fromPlain)
        assertEquals("L3", fromPlain[0].getJSONObject("arguments").getString("target"))
        assertEquals("L3", fromPlain[1].getJSONObject("arguments").getString("near"))
        assertEquals("好", fromPlain[1].getJSONObject("arguments").getString("text"))

        val unrelated = """[{"name":"search_notes","arguments":{"query":"控制收斂"}}]"""
        val kept = Recording.parse(unrelated, "L3").single().getJSONObject("arguments")
        assertEquals("控制收斂", kept.getString("query"))
        assertFalse("no number to remap must add nothing", kept.has("target"))
        assertFalse(kept.has("near"))
    }

    @Test
    fun legacyFunctionCallShapesAreAccepted() {
        val full = """{"choices":[{"index":0,"finish_reason":"function_call","message":{"role":"assistant","content":null,"function_call":{"name":"mark","arguments":"{\"target\":\"L17\",\"style\":\"circle\"}"}}}]}"""
        val calls = Recording.parse(full, "L8")
        assertEquals(listOf("mark"), calls.map { it.getString("name") })
        assertEquals("L8", calls[0].getJSONObject("arguments").getString("target"))

        val stream = listOf(
            """data: {"choices":[{"index":0,"delta":{"function_call":{"name":"mark","arguments":"{\"target\":"}}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{"function_call":{"arguments":"\"L17\",\"style\":\"circle\"}"}}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"function_call"}]}""",
            "",
            "data: [DONE]",
            "",
        ).joinToString("\n")
        val streamed = Recording.parse(stream, "L8")
        assertEquals(canonicalCalls(calls), canonicalCalls(streamed))
    }

    // --------------------------------------------------------------------------- SSE stream

    @Test
    fun sseStreamAssemblesIncrementalCallsAcrossChunks() {
        val text = listOf(
            """data: {"id":"rec","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"mark","arguments":""}}]}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"target\":\"L1"}}]}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"7\",\"style\":\"circle\"}"}}]}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"id":"call_b","type":"function","function":{"name":"wr"}}]}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"function":{"name":"ite","arguments":"{\"near\":\"L17\",\"text\":\"好\"}"}}]}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
            "",
            "data: [DONE]",
            "",
        ).joinToString("\n")
        val calls = Recording.parse(text, "L9")
        assertEquals(listOf("mark", "write"), calls.map { it.getString("name") })
        assertFixedShape(calls)
        assertEquals("L9", calls[0].getJSONObject("arguments").getString("target"))
        assertEquals("circle", calls[0].getJSONObject("arguments").getString("style"))
        assertEquals("L9", calls[1].getJSONObject("arguments").getString("near"))
        assertEquals("好", calls[1].getJSONObject("arguments").getString("text"))
        assertFalse(canonicalCalls(calls).contains("L17"))
    }

    @Test
    fun sseCommentsMetaLinesAndCrlfAreTolerated() {
        val chunk = """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"name":"mark","arguments":"{\"target\":\"L17\",\"style\":\"circle\"}"}}]}}]}"""
        val text = listOf(
            ": keep-alive",
            "",
            "event: message",
            "id: 1",
            "retry: 3000",
            "data: $chunk",
            "",
            "data: [DONE]",
            "",
        ).joinToString("\r\n")
        val calls = Recording.parse(text, "L4")
        assertEquals(listOf("mark"), calls.map { it.getString("name") })
        assertEquals("L4", calls.single().getJSONObject("arguments").getString("target"))
        assertEquals("circle", calls.single().getJSONObject("arguments").getString("style"))
    }

    @Test
    fun sseWithFinishReasonButWithoutDoneIsAccepted() {
        val text = listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"name":"mark","arguments":"{\"target\":\"L17\"}"}}]}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
        ).joinToString("\n")
        val calls = Recording.parse(text, "L5")
        assertEquals("L5", calls.single().getJSONObject("arguments").getString("target"))
    }

    @Test
    fun sseTruncationsAreRejected() {
        val open = listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"name":"mark","arguments":"{\"target\":\"L17\"}"}}]}}]}""",
            "",
        ).joinToString("\n")
        rejected(open, fragment = "truncated")

        val length = listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"name":"mark","arguments":"{\"target\":\"L17\"}"}}]}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"length"}]}""",
            "",
            "data: [DONE]",
        ).joinToString("\n")
        rejected(length, fragment = "length")

        val cut = listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"name":"write","arguments":"{\"near\":\"L17\",\"text\":\"abc"}}]}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
            "",
            "data: [DONE]",
        ).joinToString("\n")
        rejected(cut, fragment = "arguments")

        val cutNoFinish = listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"name":"write","arguments":"{\"near\":\"L17\","}}]}}]}""",
            "",
        ).joinToString("\n")
        rejected(cutNoFinish, fragment = "truncated")

        val afterDone = listOf(
            "data: [DONE]",
            "",
            """data: {"choices":[{"index":0,"delta":{"content":"late"}}]}""",
            "",
        ).joinToString("\n")
        rejected(afterDone, fragment = "[DONE]")
    }

    @Test
    fun malformedSseIsRejectedWithContext() {
        rejected("hello, not a stream", fragment = "neither JSON nor an SSE stream")
        rejected(": only comments\n\n", fragment = "SSE")
        rejected("data: {\"choices\":[\n", fragment = "JSON")

        val missingIndex = listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"function":{"name":"mark","arguments":"{}"}}]}}]}""",
            "",
            "data: [DONE]",
        ).joinToString("\n")
        rejected(missingIndex, fragment = "index")

        val nameless = listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{}"}}]}}]}""",
            "",
            "data: [DONE]",
        ).joinToString("\n")
        rejected(nameless, fragment = "name")

        val nonFunction = listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"type":"custom","function":{"name":"mark","arguments":"{}"}}]}}]}""",
            "",
            "data: [DONE]",
        ).joinToString("\n")
        rejected(nonFunction, fragment = "function")

        val secondChoice = listOf(
            """data: {"choices":[{"index":1,"delta":{}}]}""",
            "",
            "data: [DONE]",
        ).joinToString("\n")
        rejected(secondChoice, fragment = "choice 0")

        val errorChunk = listOf(
            """data: {"error":{"message":"overloaded","code":503}}""",
            "",
            "data: [DONE]",
        ).joinToString("\n")
        rejected(errorChunk, fragment = "overloaded")

        val messageChunk = listOf(
            """data: {"choices":[{"index":0,"message":{"role":"assistant","tool_calls":[]}}]}""",
            "",
            "data: [DONE]",
        ).joinToString("\n")
        rejected(messageChunk, fragment = "delta")
    }

    // ------------------------------------------------------------------ malformed / silent input

    @Test
    fun malformedResponsesAreRejectedWithReasons() {
        rejected("", fragment = "empty")
        rejected("   \n\t", fragment = "empty")
        rejected("{not json", fragment = "JSON")
        rejected("""{"id":"x"}""", fragment = "choices")
        rejected("""{"choices":[]}""", fragment = "choices")
        rejected("""{"choices":[{"index":0,"delta":{"content":"x"}}]}""", fragment = "message")
        rejected(
            """{"choices":[{"message":{"role":"assistant"}},{"message":{"role":"assistant"}}]}""",
            fragment = "choice",
        )
        rejected("""{"choices":[{"message":{"tool_calls":{}}}]}""", fragment = "array")
        rejected("""{"choices":[{"message":{"tool_calls":[1]}}]}""", fragment = "object")
        rejected(
            """{"choices":[{"message":{"tool_calls":[{"id":"a","type":"function","function":{"arguments":"{}"}}]}}]}""",
            fragment = "name",
        )
        rejected("""{"choices":[{"message":{"tool_calls":[{"name":"mark","arguments":"L17"}]}}]}""", fragment = "arguments")
        rejected("""{"choices":[{"message":{"tool_calls":[{"name":"mark","arguments":"{\"target\":"}]}}]}""", fragment = "arguments")
        rejected("""{"choices":[{"message":{"tool_calls":[{"name":"mark","arguments":"[]"}]}}]}""", fragment = "arguments")
        rejected("""{"choices":[{"message":{"tool_calls":[{"name":"mark","arguments":""}]}}]}""", fragment = "arguments")
        rejected(
            """{"choices":[{"message":{"tool_calls":[{"type":"custom","function":{"name":"mark","arguments":"{}"}}]}}]}""",
            fragment = "function",
        )
        rejected("""{"choices":[{"message":{"tool_calls":[]}}]} trailing""", fragment = "trailing")
        rejected("""{"error":{"message":"rate limited","code":429}}""", fragment = "rate limited")
        rejected("""[1]""", fragment = "object")
        rejected("""{"tool_calls":[{"name":"mark"}]}""", fragment = "arguments")
    }

    @Test
    fun blankTargetIsRejectedBeforeParsing() {
        val text = """[{"name":"mark","arguments":{"target":"L17"}}]"""
        for (target in listOf("", "   ", "\t\n")) {
            rejected(text, target = target, fragment = "target")
        }
    }

    @Test
    fun silentRecordingsReturnNoCalls() {
        assertEquals(
            emptyList<JSONObject>(),
            Recording.parse("""{"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"沒問題。"}}]}""", "L1"),
        )
        assertEquals(
            emptyList<JSONObject>(),
            Recording.parse("""{"choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[]}}]}""", "L1"),
        )
        assertEquals(
            emptyList<JSONObject>(),
            Recording.parse("""{"choices":[{"message":{"role":"assistant","content":null,"function_call":null}}]}""", "L1"),
        )
        assertEquals(emptyList<JSONObject>(), Recording.parse("[]", "L1"))
        assertEquals(emptyList<JSONObject>(), Recording.parse("data: [DONE]\n", "L1"))
        val streamed = listOf(
            """data: {"choices":[{"index":0,"delta":{"content":"純文字"}}]}""",
            "",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
            "",
            "data: [DONE]",
        ).joinToString("\n")
        assertEquals(emptyList<JSONObject>(), Recording.parse(streamed, "L1"))
    }

    // --------------------------------------------------------------------------------- misc

    @Test
    fun everyParseReturnsFreshIndependentObjects() {
        val text = """[{"name":"mark","arguments":{"target":"L17","style":"circle"}}]"""
        val first = Recording.parse(text, "L6")
        first[0].getJSONObject("arguments").put("target", "MUTATED")
        first[0].put("name", "broken")
        val second = Recording.parse(text, "L6")
        assertEquals("mark", second[0].getString("name"))
        assertEquals("L6", second[0].getJSONObject("arguments").getString("target"))
        assertEquals("circle", second[0].getJSONObject("arguments").getString("style"))
        assertNotEquals(first[0].getString("name"), second[0].getString("name"))
    }

    @Test
    fun utf8BomIsTolerated() {
        val calls = Recording.parse("\uFEFF[{\"name\":\"mark\",\"arguments\":{\"target\":\"L17\"}}]", "L2")
        assertEquals("L2", calls.single().getJSONObject("arguments").getString("target"))
    }

    @Test
    fun noticeStatesThisIsALocalRecordingImport() {
        assertTrue(Recording.NOTICE.isNotBlank())
        assertTrue(Recording.NOTICE.contains("录制"))
        assertTrue(Recording.NOTICE.contains("不是"))
    }
}
