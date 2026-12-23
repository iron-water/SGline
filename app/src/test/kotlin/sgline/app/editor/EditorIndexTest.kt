package sgline.app.editor

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.app.route.EditorPanel
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Pt
import sgline.scene.QA
import sgline.scene.Side
import sgline.scene.Stroke

class EditorIndexTest {
    private val body = Obj("T1", "text", Box(10f, 16f, 310f, 42f), "章節標題\n正文")
    private val ink = Stroke("S1", listOf(Pt(20f, 8f)), line = "L1")

    @Test fun sixDrawerRoutesAndMenuShortcutLeaveModalCommandsAlone() {
        assertEquals(listOf("页面", "目录", "笔记本", "搜索", "问答", "更多"), DrawerPage.entries.map { it.label(sgline.app.i18n.UiLanguage.Chinese) })
        for (page in DrawerPage.entries) assertEquals(page, DrawerPage.from(page.panel))
        assertEquals(DrawerPage.Pages, DrawerPage.from(EditorPanel.Menu))
        assertNull(DrawerPage.from(EditorPanel.Correct))
        assertNull(DrawerPage.from(EditorPanel.Insert))
        assertNull(DrawerPage.from(EditorPanel.None))
    }

    @Test fun eitherPageChoosesTheSameSpread() {
        for (left in listOf(1, 3, 5, 17, 99)) {
            assertEquals(left to left + 1, pagePair(left))
            assertEquals(pagePair(left), pagePair(left + 1))
        }
    }

    @Test fun outlinePrioritizesTitlesAndFallsBackToInkLine() {
        assertEquals(IndexEntry(7, "T1", "章節標題"), Page(listOf(ink, body)).indexEntries(7, false).single())
        assertEquals("L1", Page(listOf(ink)).indexEntries(1, false).single().id)
        val scratch = body.copy(side = Side.BACK, qa = "private")
        val strip = body.copy(id = "T2", seam = 10f)
        val temporary = body.copy(id = "T3", kept = false, author = Author.AI)
        assertTrue(Page(listOf(scratch, strip, temporary)).indexEntries(1, false).isEmpty())
    }

    @Test fun inactivePagesAreReadOnceAndCurrentPageStaysLiveAcrossTabs() {
        val reads = mutableListOf<Int>()
        val index = BookIndexSnapshot.read(4, number = 2) { n ->
            reads += n
            if (n == 3) throw IOException("unreadable")
            Page(listOf(body.copy(qa = "Q$n")))
        }
        assertEquals(1, index.failed)
        assertEquals(listOf(1, 4), index.rows(Page(), false).map { it.number })
        assertEquals(listOf(1, 2, 4), index.rows(Page(listOf(ink)), false).map { it.number })
        val updated = Page(listOf(body.copy(qa = "Q2")))
        assertEquals(listOf("Q1", "Q2", "Q4"), index.rows(updated, true).map { it.answer })
        assertEquals(listOf(1, 3, 4), reads)
    }

    @Test(expected = CancellationException::class)
    fun closingTheDrawerCancelsItsScan() {
        BookIndexSnapshot.read(5, number = 1) { throw CancellationException() }
    }

    @Test fun answerIndexRetainsFoldedAnchorsAndExcludesBackAndDeletedReceipts() {
        val folded = body.copy(qa = "Q1", author = Author.AI, kept = false, seam = 10f, folded = true)
        val mark = ink.copy(qa = "Q1", author = Author.AI, kept = false)
        val page = Page(listOf(mark, folded, body.copy(id = "T2", side = Side.BACK, qa = "Q2")),
            listOf(QA("Q3:old", "T0", "[]")))
        assertEquals(listOf(IndexEntry(2, "T1", "章節標題", "Q1")), page.indexEntries(2, true))
    }
}
