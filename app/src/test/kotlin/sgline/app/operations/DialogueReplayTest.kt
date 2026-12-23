package sgline.app.operations

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import sgline.ai.record.Recording
import sgline.ai.replay.ToolStream
import sgline.ai.replay.ToolStreamEvent
import sgline.scene.*

/** Offline synthetic transcripts. No provider, key, device filesystem or user data is required. */
@RunWith(Parameterized::class)
class DialogueReplayTest(private val name: String, private val input: JSONObject) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> {
            val text = checkNotNull(DialogueReplayTest::class.java.getResourceAsStream("/replay/dialogue-replay-cases.json"))
                .bufferedReader().use { it.readText() }
            val cases = JSONObject(text).getJSONArray("cases")
            return List(cases.length()) { i ->
                val row = cases.getJSONObject(i)
                arrayOf(row.getString("id"), row)
            }
        }
    }

    private val paper = listOf(
        Stroke("S1", listOf(Pt(40f, 100f), Pt(66f, 120f)), line = "L17"),
        Stroke("S2", listOf(Pt(115f, 100f), Pt(145f, 120f)), line = "L17"),
        Stroke("S3", listOf(Pt(40f, 390f), Pt(72f, 410f)), line = "L21"),
        Stroke("S4", listOf(Pt(40f, 500f), Pt(72f, 520f)), line = "L25"),
        Stroke("S5", listOf(Pt(40f, 620f), Pt(72f, 640f)), line = "L29"),
        Obj("F4", "formula", Box(100f, 200f, 212f, 260f), "\\frac{x}{y}"),
        Obj("C1", "choice", Box(30f, 695f, 250f, 765f), ""),
        Obj("F9", "formula", Box(100f, 300f, 212f, 330f), "z", side = Side.BACK),
    )
    private val index = Targets.index(paper) + mapOf("F4.den" to Box(133f, 233f, 149f, 253f),
        "C1.option2" to Box(38f, 708f, 160f, 730f), "F9.den" to paper.last().box, "F9" to paper.last().box)
    private fun plan(calls: List<JSONObject>): Edit {
        var id = 100
        return Operations.plan(calls, paper, index) { "$it${++id}" }
    }
    private fun JSONArray.objects() = List(length(), ::getJSONObject)
    private fun JSONArray.strings() = List(length(), ::getString)
    private fun JSONObject.raw() = getString(if (has("rawSse")) "rawSse" else "rawRecording")
    private fun JSONObject.target(): String = getJSONObject("arguments").let { it.optString("near", it.optString("target")) }

    @Test fun replay() {
        when {
            input.has("sessionEffects") -> verifyPlacements()
            input.has("rawSse") -> {
                val expected = input.getJSONObject("expect")
                val target = expected.getString("firstTargetRemapTo")
                val calls = Recording.parse(input.raw(), target)
                assertEquals(expected.getJSONArray("callNames").strings(), calls.map { it.getString("name") })
                assertEquals(target, calls.first().target())
                assertFalse(calls.any { it.target() == expected.getString("forbiddenRemainingTarget") })
            }
            input.has("cases") -> input.getJSONArray("cases").objects().forEach(::reject)
            else -> {
                for (row in input.getJSONArray("silentCases").objects()) {
                    assertEquals(row.getInt("expectCallCount"), Recording.parse(row.raw(), "L17").size)
                }
                input.getJSONArray("errorCases").objects().forEach(::reject)
            }
        }
    }

    private fun verifyPlacements() {
        val expected = input.getJSONObject("expect")
        val effects = input.getJSONArray("sessionEffects").objects()
        val payload = input.opt("recordingPayload") ?: input.get("openAiEnvelope")
        val target = expected.optString("remapTo", effects.first().target())
        val calls = Recording.parse(payload.toString(), target)
        // The wire example contains both long writes and one mark. The full paper
        // transaction below additionally contains a formula and a second mark.
        if (input.has("openAiEnvelope")) {
            assertEquals(listOf("mark", "write", "write"), calls.map { it.getString("name") })
            assertEquals(listOf("L17", "L17", "L29"), calls.map { it.target() })
            val wire = calls.mapIndexed { i, call -> call.put("type", "apply").put("req", 2).put("id", "w$i") }
            assertEquals(2, plan(wire).put.mapNotNull { it.seam }.distinct().size)
        } else assertEquals(effects.map { it.getString("name") }, calls.map { it.getString("name") })
        assertEquals(target, calls.first().target())
        if (expected.has("remapFrom")) {
            assertFalse(calls.any { it.target() == expected.getString("remapFrom") })
            assertTrue(calls.map { it.target() }.containsAll(expected.getJSONArray("preservedTargets").strings()))
            assertTrue(calls.toString().contains(expected.getString("untouchedSubstring")))
        }
        val edit = plan(effects)
        val objects = edit.put.filterIsInstance<Obj>()
        assertEquals(paper.filter { it.side == Side.FRONT }, Page(paper).apply(edit).exportable())
        if (expected.has("answerId")) assertEquals(expected.getString("answerId"), edit.answer?.id)
        if (expected.has("formulaBody")) {
            assertEquals(expected.getString("answerTarget"), edit.answer?.target)
            assertEquals(expected.getString("formulaBody"), objects.single { it.kind == "formula" }.body)
            assertEquals(expected.getInt("inlineObjects"), objects.count { it.seam == null })
            assertEquals(expected.getInt("seamObjects"), objects.count { it.seam != null })
        }
        if (expected.has("minDistinctSeams")) {
            assertTrue(objects.mapNotNull { it.seam }.distinct().size >= expected.getInt("minDistinctSeams"))
            assertTrue(objects.any { it.body.codePointCount(0, it.body.length) > expected.getInt("longWriteCodePointsGt") })
        }
        if (expected.has("componentKind")) {
            val obj = objects.single { it.kind == expected.getString("componentKind") }
            assertEquals(expected.getBoolean("placedInSeam"), obj.seam != null)
            val field = when (obj.kind) { "choice" -> "option"; "fill" -> "blank"; else -> "step" }
            assertEquals(expected.getInt(field + "Count"), JSONObject(obj.body).getJSONArray(field + "s").length())
        }
    }

    private fun reject(row: JSONObject) {
        when {
            row.has("rawStream") -> {
                val stream = ToolStream()
                val events = row.getString("rawStream").chunked(3).flatMap(stream::feed) + stream.finish()
                assertEquals(row.getString("expectErrorCode"), events.filterIsInstance<ToolStreamEvent.Error>().single().code)
            }
            row.has("effect") || row.has("rawCall") -> {
                val effect = row.optJSONObject("effect") ?: row.getJSONObject("rawCall").put("type", "apply")
                val error = assertThrows(IllegalArgumentException::class.java) { plan(listOf(effect)) }
                val expected = row.getString(if (row.has("expectOperationsErrorContains"))
                    "expectOperationsErrorContains" else "expectErrorContains")
                assertTrue(expected.isNotBlank())
                assertTrue("$name $error", error.message.orEmpty().contains(expected))
            }
            row.has("events") -> {
                // SessionEffectsTest checks all three flags before evaluation. Here the planner also
                // has to reject both a draft object and its subtarget even with a stale index.
                val flags = row.getJSONArray("events").objects().map { event ->
                    event.keys().asSequence().single { it != "page" }
                }
                assertEquals(setOf("side", "face", "back"), flags.toSet())
                for (target in listOf("F9", "F9.den")) {
                    val effect = JSONObject().put("req", 13).put("id", "back").put("type", "apply").put("name", "mark")
                        .put("arguments", JSONObject().put("target", target))
                    assertThrows(IllegalArgumentException::class.java) { plan(listOf(effect)) }
                }
            }
            else -> {
                val error = assertThrows(IllegalArgumentException::class.java) { Recording.parse(row.raw(), "L17") }
                val expected = row.getString("expectErrorContains")
                assertTrue("$name ${row.getString("subId")} expected $expected, got $error",
                    expected.isNotBlank() && error.message.orEmpty().contains(expected, ignoreCase = true))
            }
        }
    }
}
