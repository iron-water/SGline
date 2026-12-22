package sgline.scene

import org.junit.Assert.*
import org.junit.Test

class HistoryTest {
    @Test fun undoSurvivesRestartAndDoesNotDuplicateModelCalls() {
        val obj = Obj("F1", "formula", Box(0f,0f,20f,20f), "x", Author.AI, kept = false)
        val answer = Edit(listOf(obj), answer = QA("1", "L1", "[]"))
        val keep = Edit(listOf(obj.retain(true)))
        val edits = mutableListOf(answer, keep)
        edits += History(edits).undo()!!
        assertTrue(History(edits).page.exportable().isEmpty())
        edits += History(edits).undo()!!
        assertTrue(History(edits).page.items.isEmpty())
        repeat(2) { edits += History(edits).redo()!! }
        val final = History(edits)
        assertEquals(listOf(obj.retain(true)), final.page.exportable())
        assertEquals(listOf(answer.answer), final.page.answers)
        final.record(final.undo()!!)
        final.record(Edit(listOf(obj.copy(side = Side.BACK, kept = true))))
        assertNull(final.redo())
        assertTrue(final.page.exportable().isEmpty())
    }
}
