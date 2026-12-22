package sgline.app.knowledge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StarryJournalTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun appendsPlainRecordsAndRetainsDeviceIdentity() {
        val root = File(temporary.root, "starry")
        val journal = StarryJournal(root)
        assertTrue(journal.read().raw.isEmpty())
        assertFalse(root.exists())
        val device = journal.device()
        journal.append(raw = listOf(row("raw1"), row("raw2")), ops = listOf(row("op1"), row("op2")))
        journal.append(memory = JSONObject().put("text", "第一行\n第二行"))

        val reopened = StarryJournal(root)
        assertEquals(device, reopened.device())
        val entries = reopened.read()
        assertEquals(listOf("raw1", "raw2"), entries.raw.map { it.getString("id") })
        assertEquals(listOf("op1", "op2"), entries.ops.map { it.getString("id") })
        assertEquals("第一行\n第二行", entries.memory.single().getString("text"))
        assertEquals(2, File(root, "raw-$device.jsonl").readLines().size)
        assertFalse(File(root, ".pending").exists())
    }

    @Test fun recoversBothStreamsAfterAnInterruptedBatch() {
        val root = temporary.newFolder()
        val journal = StarryJournal(root)
        val device = journal.device()
        journal.append(raw = listOf(row("safe-source")), ops = listOf(row("safe-op")))
        val raw = File(root, "raw-$device.jsonl")
        val ops = File(root, "ops-$device.jsonl")
        val pending = File(root, ".pending")
        pending.writeText(JSONObject().put(raw.name, raw.length()).put(ops.name, ops.length()).toString())
        raw.appendText(row("uncommitted-source").toString() + "\n")
        ops.appendText("{\"id\":\"uncommitted")

        val recovered = StarryJournal(root)
        assertEquals("safe-source", recovered.read().raw.single().getString("id"))
        assertEquals("safe-op", recovered.read().ops.single().getString("id"))
        assertFalse(pending.exists())
        recovered.append(raw = listOf(row("next-source")), ops = listOf(row("next-op")))
        assertEquals(listOf("safe-op", "next-op"), recovered.read().ops.map { it.getString("id") })
    }

    @Test fun readsOtherDeviceStreamsWithoutTouchingTheirIncompleteTail() {
        val root = temporary.newFolder()
        val other = File(root, "ops-pc.jsonl")
        val content = row("clean").toString() + "\n" + row("unfinished")
        other.writeText(content)
        val journal = StarryJournal(root)
        journal.append(ops = listOf(row("local")))
        assertEquals(setOf("clean", "local"), journal.read().ops.map { it.getString("id") }.toSet())
        assertEquals(content, other.readText())
    }

    private fun row(id: String) = JSONObject().put("id", id)
}
