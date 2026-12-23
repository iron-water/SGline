package sgline.ai.session

import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionJournalTest {
    @get:Rule val temporary = TemporaryFolder()

    private val assets = HarnessAssets("builtin", "script", "system", "[]")
    private val idle = """{"state":{"req":0,"timerId":0,"strokes":0,"fresh":[],"erased":[],"touch":[],"round":null,"held":null,"timer":null},"effects":[]}"""

    @Test fun reducerTimeoutRetriesBeforeWritingExactlyOneTransaction() {
        val dir = temporary.newFolder()
        val inputs = mutableListOf<String>()
        val session = Session(dir, assets, { expression ->
            inputs.add(expression)
            if (inputs.size == 1) throw IllegalArgumentException("line", IllegalArgumentException("JavaScript execution timed out"))
            idle
        })
        assertTrue(session.event("restart").isEmpty())
        assertEquals(2, inputs.size)
        assertEquals(inputs.first(), inputs.last())
        assertEquals(1, File(dir, "session.jsonl").readLines().count { JSONObject(it).has("event") })
    }

    @Test fun reducerRetryIsBoundedAndScriptsAreNeverRetried() {
        for ((message, attempts) in listOf("JavaScript execution timed out" to 2, "invalid operation" to 1)) {
            val dir = temporary.newFolder()
            var calls = 0
            val session = Session(dir, assets, { calls++; throw IllegalArgumentException(message) })
            assertTrue(runCatching { session.event("restart") }.isFailure)
            assertEquals(attempts, calls)
            assertTrue(File(dir, "session.jsonl").readLines().none { JSONObject(it).has("event") })
            val script = JSONObject("""{"type":"script","arguments":{"code":"return 0"}}""")
            assertFalse(session.runScript(script).getBoolean("ok"))
            assertEquals(attempts + 1, calls)
        }
    }

    @Test fun checkpointAndTailRestoreTheSamePrefix() {
        val directory = temporary.newFolder()
        val journal = SessionJournal(directory)
        val expected = mutableListOf<String>()
        for (index in 1..205) {
            val message = json("text" to "式子 $index", "role" to "user").toString()
            val seen = journal.commit(json("type" to "ask")) { current ->
                SessionTransaction(json("index" to index), current.metadata, listOf(message), false, false, current.messages)
            }
            assertEquals(expected, seen)
            expected += message
        }
        val checkpoint = File(directory, "session.snapshot.json")
        assertEquals(200L, JSONObject(checkpoint.readText()).getLong("seq"))
        val reopened = SessionJournal(directory).inspect()
        assertEquals(expected, reopened.messages)
        assertEquals(205, reopened.state.getInt("index"))
        assertEquals(206, File(directory, "session.jsonl").readLines().size)

        checkpoint.writeText("corrupt checkpoint")
        val rebuilt = SessionJournal(directory).inspect()
        assertEquals(reopened.messages, rebuilt.messages)
        assertEquals(reopened.state.toString(), rebuilt.state.toString())
    }

    @Test fun truncatesOnlyAnUncommittedTail() {
        val directory = temporary.newFolder()
        val journal = SessionJournal(directory)
        journal.commit(json("type" to "ink")) { current ->
            SessionTransaction(json("s" to 1), current.metadata, emptyList(), false, true, Unit)
        }
        val file = File(directory, "session.jsonl")
        val valid = file.readText()
        file.appendText("{\"seq\":2,\"message\":\"残")
        val image = SessionJournal(directory).inspect()
        assertEquals(1, image.state.getInt("s"))
        assertTrue(file.readText().startsWith(valid))
        assertFalse(file.readText().contains("残"))
        assertEquals(2, file.readLines().size)

        file.appendText("not a record\n")
        SessionJournal(directory).inspect()
        assertFalse(file.readText().contains("not a record"))
        assertEquals(3, file.readLines().size)
    }

    @Test fun checkpointCannotBeUsedForADifferentLog() {
        val from = temporary.newFolder()
        val into = temporary.newFolder()
        SessionJournal(from).commit(json("type" to "ink")) { current ->
            SessionTransaction(json("kind" to "A"), current.metadata, emptyList(), false, true, Unit)
        }
        SessionJournal(into).commit(json("type" to "ink")) { current ->
            SessionTransaction(json("kind" to "B"), current.metadata, emptyList(), false, false, Unit)
        }
        File(from, "session.snapshot.json").copyTo(File(into, "session.snapshot.json"), overwrite = true)
        assertEquals("B", SessionJournal(into).inspect().state.getString("kind"))
    }

    @Test fun twoInstancesRefreshAndARebasePreservesTheHistoricalLog() {
        val directory = temporary.newFolder()
        val first = SessionJournal(directory)
        val second = SessionJournal(directory)
        first.commit(json("type" to "ask")) { current ->
            SessionTransaction(json("old" to 1), current.metadata, listOf("old prompt"), false, true, Unit)
        }
        second.commit(json("type" to "end")) { current ->
            assertEquals(listOf("old prompt"), current.messages)
            assertEquals(1, current.state.getInt("old"))
            SessionTransaction(json("new" to true), json("generation" to 1), listOf("new snapshot"), true, false, Unit)
        }
        val current = first.inspect()
        assertEquals(listOf("new snapshot"), current.messages)
        assertFalse(current.state.has("old"))
        assertTrue(current.state.getBoolean("new"))
        assertTrue(File(directory, "session.jsonl").readText().contains("old prompt"))
    }

    @Test fun interiorCorruptionLeavesTheLogIntact() {
        val directory = temporary.newFolder()
        val journal = SessionJournal(directory)
        journal.inspect()
        journal.inspect()
        val file = File(directory, "session.jsonl")
        val rows = file.readLines()
        val corrupted = "invalid\n${rows[1]}\n"
        file.writeText(corrupted)
        try {
            SessionJournal(directory).inspect()
            fail("an invalid record before committed data must fail recovery")
        } catch (_: IOException) {
            assertEquals(corrupted, file.readText())
        }
    }

    private fun SessionJournal.inspect(): SessionImage = commit(json("type" to "restart")) { image ->
        SessionTransaction(image.state, image.metadata, emptyList(), false, false, image)
    }

    private fun json(vararg pairs: Pair<String, Any>): JSONObject = JSONObject().apply {
        for ((key, value) in pairs) put(key, value)
    }
}
