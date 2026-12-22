package sgline.ai.replay

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolStreamTest {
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

    private fun canonicalCall(call: ToolStreamEvent.Call): String =
        JSONObject.quote(call.name) + ":" + canonical(call.arguments)

    private fun canonicalCalls(events: List<ToolStreamEvent>): List<String> =
        events.filterIsInstance<ToolStreamEvent.Call>().map { canonicalCall(it) }

    private fun feedAll(text: String, chunkSize: Int): List<ToolStreamEvent> {
        val stream = ToolStream()
        val out = ArrayList<ToolStreamEvent>()
        if (text.isEmpty()) {
            out += stream.finish()
            return out
        }
        var i = 0
        while (i < text.length) {
            val end = minOf(i + chunkSize, text.length)
            out += stream.feed(text.substring(i, end))
            i = end
        }
        out += stream.finish()
        return out
    }

    private fun assertError(event: ToolStreamEvent, code: String, index: Int? = null) {
        assertTrue("expected Error, got $event", event is ToolStreamEvent.Error)
        val error = event as ToolStreamEvent.Error
        assertEquals(code, error.code)
        if (index != null) assertEquals(index, error.index)
        assertTrue(error.message.isNotBlank())
    }

    @Test
    fun emitsCallAsSoonAsItsArgumentsClose() {
        val stream = ToolStream()
        val first = """[{"name":"mark","arguments":{"target":"L17","style":"circle"}}"""
        val firstEvents = stream.feed(first)
        assertEquals(1, firstEvents.size)
        val mark = firstEvents.single() as ToolStreamEvent.Call
        assertEquals("mark", mark.name)
        assertEquals(setOf("name", "arguments"), keysOf(mark.call))
        assertEquals("L17", mark.arguments.getString("target"))
        assertEquals("circle", mark.arguments.getString("style"))

        val second = """{"name":"write","arguments":{"near":"L17","text":"a}b\"cd"}}"""
        val slash = second.indexOf('\\')
        assertTrue(slash > 0)
        assertTrue(stream.feed("," + second.substring(0, slash + 1)).isEmpty())
        val tail = stream.feed(second.substring(slash + 1) + "]")
        assertEquals(1, tail.size)
        val write = tail.single() as ToolStreamEvent.Call
        assertEquals("write", write.name)
        assertEquals("""a}b"cd""", write.arguments.getString("text"))
        assertEquals("L17", write.arguments.getString("near"))
        assertTrue(stream.finish().isEmpty())
        assertTrue(stream.isFinished)
    }

    @Test
    fun charByCharFeedingMatchesOneShotAndEmitsEarly() {
        val text = """[{"name":"mark","arguments":{"target":"L17","style":"circle"}},{"name":"write","arguments":{"near":"L17","text":"含 { 大括號 }、[中括號]、\"引號\" 和反斜線 \\ 的句子"}}]"""
        val oneShot = feedAll(text, text.length)
        val byChar = feedAll(text, 1)
        val byFive = feedAll(text, 5)
        assertTrue(oneShot.none { it is ToolStreamEvent.Error })
        assertEquals(canonicalCalls(oneShot), canonicalCalls(byChar))
        assertEquals(canonicalCalls(oneShot), canonicalCalls(byFive))
        assertEquals(2, canonicalCalls(oneShot).size)
        val decoded = (oneShot[1] as ToolStreamEvent.Call).arguments.getString("text")
        assertEquals("""含 { 大括號 }、[中括號]、"引號" 和反斜線 \ 的句子""", decoded)

        val stream = ToolStream()
        var firstCallAt = -1
        for ((index, ch) in text.withIndex()) {
            val events = stream.feed(ch.toString())
            if (firstCallAt < 0 && events.any { it is ToolStreamEvent.Call }) firstCallAt = index
        }
        assertTrue("first call was not emitted before the stream end", firstCallAt in 1 until text.length - 1)
        assertTrue(stream.finish().isEmpty())
    }

    @Test
    fun badArgumentShapesBecomeErrorsWithoutStoppingLaterCalls() {
        val text = """[{"name":"mark","arguments":"L17"},{"arguments":{}},{"name":"  ","arguments":{}},{"name":"write","arguments":[]},{"name":"unknown_tool","arguments":{"x":1}},{"name":"write","arguments":{"near":"L17","text":"ok"}}]"""
        val events = feedAll(text, 4)
        assertEquals(6, events.size)
        assertError(events[0], "invalid_arguments", 0)
        assertError(events[1], "invalid_name", 1)
        assertError(events[2], "invalid_name", 2)
        assertError(events[3], "invalid_arguments", 3)

        val unknown = events[4] as ToolStreamEvent.Call
        assertEquals("unknown_tool", unknown.name)
        assertEquals(1, unknown.arguments.getInt("x"))
        assertEquals(setOf("name", "arguments"), keysOf(unknown.call))

        val ok = events[5] as ToolStreamEvent.Call
        assertEquals("write", ok.name)
        assertEquals("ok", ok.arguments.getString("text"))
    }

    @Test
    fun malformedJsonIsReportedAndFollowingCallStillParses() {
        val text = """[{"name":"mark","arguments":{bad}},{"name":"write","arguments":{"near":"L1","text":"x"}}]"""
        val events = feedAll(text, 3)
        assertEquals(2, events.size)
        assertError(events[0], "invalid_json", 0)
        val ok = events[1] as ToolStreamEvent.Call
        assertEquals("write", ok.name)
        assertEquals("x", ok.arguments.getString("text"))
    }

    @Test
    fun extraCallFieldsAreDroppedSoOutputStaysFixedShape() {
        val text = """[{"id":"call_1","name":"mark","arguments":{"target":"L17"},"type":"function"}]"""
        val events = feedAll(text, 2)
        assertEquals(1, events.size)
        val call = events.single() as ToolStreamEvent.Call
        assertEquals(setOf("name", "arguments"), keysOf(call.call))
        assertEquals(setOf("target"), keysOf(call.call.getJSONObject("arguments")))
    }

    @Test
    fun brokenStreamReportsTruncatedAfterAlreadyEmittedCalls() {
        val stream = ToolStream()
        val events = stream.feed("""[{"name":"mark","arguments":{"target":"L17"}}""")
        assertEquals(1, events.size)
        assertTrue(events.single() is ToolStreamEvent.Call)
        val tail = stream.finish()
        assertEquals(1, tail.size)
        assertError(tail.single(), "truncated", 1)
        assertTrue(stream.finish().isEmpty())
        assertError(stream.feed("x").single(), "closed")
    }

    @Test
    fun truncationInsideCallAndArrayIsReported() {
        val insideCall = feedAll("""[{"name":"write","arguments":{"near":"L17","text":"abc""", 5)
        assertEquals(1, insideCall.size)
        assertError(insideCall.single(), "truncated", 0)

        val openArray = feedAll("[", 1)
        assertEquals(1, openArray.size)
        assertError(openArray.single(), "truncated", 0)

        val noClosingBracket = feedAll("""[{"name":"mark","arguments":{"target":"L1"}}""", 7)
        assertEquals(2, noClosingBracket.size)
        assertTrue(noClosingBracket[0] is ToolStreamEvent.Call)
        assertError(noClosingBracket[1], "truncated", 1)
    }

    @Test
    fun emptyResponseIsSilentRatherThanBroken() {
        assertTrue(feedAll("", 1).isEmpty())
        assertTrue(feedAll("  \n\t ", 1).isEmpty())
        assertTrue(feedAll("[]", 1).isEmpty())
        val stream = ToolStream()
        assertTrue(stream.feed(" ").isEmpty())
        assertTrue(stream.feed("\n").isEmpty())
        assertTrue(stream.finish().isEmpty())
    }

    @Test
    fun structuralFaultsAreReportedWithStableCodes() {
        val notArray = feedAll("""{"name":"mark","arguments":{}}""", 4)
        assertEquals(1, notArray.size)
        assertError(notArray.single(), "expected_array")

        val primitiveItem = feedAll("[1]", 1)
        assertEquals(1, primitiveItem.size)
        assertError(primitiveItem.single(), "expected_object", 0)

        val missingComma = feedAll("""[{"name":"mark","arguments":{}} {"name":"write","arguments":{}}]""", 6)
        assertEquals(2, missingComma.size)
        assertTrue(missingComma[0] is ToolStreamEvent.Call)
        assertError(missingComma[1], "expected_comma_or_end", 1)

        val trailingComma = feedAll("""[{"name":"mark","arguments":{}},]""", 6)
        assertEquals(2, trailingComma.size)
        assertTrue(trailingComma[0] is ToolStreamEvent.Call)
        assertError(trailingComma[1], "expected_object", 1)

        val trailingData = feedAll("""[{"name":"mark","arguments":{}}] junk""", 5)
        assertEquals(2, trailingData.size)
        assertTrue(trailingData[0] is ToolStreamEvent.Call)
        assertError(trailingData[1], "trailing_data", 1)
    }

    @Test
    fun faultRegressionNeverThrowsAndChunkBoundariesAgree() {
        val samples = listOf(
            "[]",
            "[",
            "]",
            "{",
            "[{}]",
            "[null]",
            "[[{\"name\":\"mark\"}]]",
            "[{\"name\":\"mark\"}]",
            "[{\"name\":\"mark\",\"arguments\":null}]",
            "[{\"name\":\"mark\",\"arguments\":{}}] trailing",
            "[{\"name\":\"mark\",\"arguments\":{\"t\":\"\\\"}\"}}]",
            "[{\"name\":\"mark\",\"arguments\":{\"t\":\"back\\\\slash\"}}]",
            "\uFEFF[]",
            "[{\"name\":\"write\",\"arguments\":{\"text\":\"ok\"}}]",
        )
        for (sample in samples) {
            val baseline = feedAll(sample, sample.length.coerceAtLeast(1))
            for (size in listOf(1, 2, 3, 7)) {
                val chunked = feedAll(sample, size)
                assertEquals("chunk size $size changed events for $sample", baseline.size, chunked.size)
                for (i in baseline.indices) {
                    val a = baseline[i]
                    val b = chunked[i]
                    assertEquals(a::class.java, b::class.java)
                    if (a is ToolStreamEvent.Call && b is ToolStreamEvent.Call) {
                        assertEquals(canonicalCall(a), canonicalCall(b))
                    }
                    if (a is ToolStreamEvent.Error && b is ToolStreamEvent.Error) {
                        assertEquals(a.code, b.code)
                        assertEquals(a.index, b.index)
                    }
                }
            }
        }
        val bom = feedAll("\uFEFF[]", 1)
        assertEquals(1, bom.size)
        assertError(bom.single(), "expected_array")
        val quotedBrace = feedAll("""[{"name":"mark","arguments":{"t":"\"}"}}]""", 1)
        assertEquals(1, quotedBrace.size)
        val call = quotedBrace.single() as ToolStreamEvent.Call
        assertEquals("\"}", call.arguments.getString("t"))
        assertNotEquals(0, call.name.length)
        assertFalse(call.arguments.has("missing"))
    }
}
