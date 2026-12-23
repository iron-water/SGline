package sgline.app.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Page
import sgline.scene.Pt
import sgline.scene.Side
import sgline.scene.Stroke

class NotesOrganizeTest {

    private class Counter {
        var n = 0
        val prefixes = ArrayList<String>()
        val fresh: (String) -> String = { prefix ->
            prefixes.add(prefix)
            "$prefix${++n}"
        }
    }

    private fun path(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 6): List<Pt> =
        (0..steps).map { i -> Pt(x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps) }

    private fun text(
        id: String,
        body: String,
        top: Float = 40f,
        author: Author = Author.USER,
        kept: Boolean = true,
        side: Side = Side.FRONT,
        qa: String = "",
    ) = Obj(id, "text", Box(40f, top, 400f, top + 30f), body, author = author, side = side, qa = qa, kept = kept)

    private fun assertInsidePage(objects: List<Obj>) {
        for (obj in objects) {
            assertTrue("${obj.id} left ${obj.box.left}", obj.box.left >= 0f)
            assertTrue("${obj.id} top ${obj.box.top}", obj.box.top >= 0f)
            assertTrue("${obj.id} right ${obj.box.right}", obj.box.right <= PAGE_W)
            assertTrue("${obj.id} bottom ${obj.box.bottom}", obj.box.bottom <= PAGE_H)
            assertTrue("${obj.id} empty box", obj.box.width > 0f && obj.box.height > 0f)
        }
    }

    private fun assertNoOverlap(objects: List<Obj>) {
        val sorted = objects.sortedWith(compareBy({ it.box.top }, { it.box.left }))
        for (i in 1 until sorted.size) {
            assertTrue(
                "${sorted[i - 1].id} overlaps ${sorted[i].id}",
                sorted[i - 1].box.bottom <= sorted[i].box.top,
            )
        }
    }

    @Test
    fun organizeBuildsFreshFrontDraftWithSourcesAndMarksAiAdditions() {
        val pages = mapOf(
            1 to Page(
                listOf(
                    text("T1", "使用者寫的文字", 40f),
                    Obj("F1", "formula", Box(40f, 90f, 240f, 142f), "x^2+1"),
                    Obj("P1", "image", Box(40f, 160f, 240f, 300f), "pic.png"),
                    Stroke("S1", path(40f, 320f, 70f, 350f), line = "L1", started = 1),
                    Stroke("S2", path(70f, 320f, 40f, 350f), line = "L1", started = 2),
                    text("A1", "留下的回答", 320f, Author.AI, kept = true, qa = "Q7"),
                    text("A2", "臨時回答", 400f, Author.AI, kept = false, qa = "Q8"),
                    Stroke("M1", path(300f, 380f, 340f, 380f), author = Author.AI, qa = "Q7"),
                    text("B1", "背面草稿", 40f, Author.USER, kept = true, side = Side.BACK),
                ),
            ),
            2 to Page(listOf(text("T2", "第二頁的文字", 40f))),
        )
        val snapshot = pages.toMap()
        val counter = Counter()
        val edit = Notes.organize(pages, counter.fresh)

        assertEquals("organize", edit.action)
        assertTrue(edit.remove.isEmpty())
        assertEquals(null, edit.answer)
        assertEquals(snapshot, pages)
        assertTrue(edit.put.isNotEmpty())
        assertTrue(edit.put.all { it is Obj && it.side == Side.FRONT && it.kept })
        val objects = edit.put.filterIsInstance<Obj>()
        assertEquals(edit.put.size, objects.size)
        assertEquals(objects.size, objects.map { it.id }.toSet().size)
        assertEquals(objects.size, counter.n)
        assertInsidePage(objects)
        assertNoOverlap(objects)

        val sources = objects.map { it.source }.filter { it.isNotEmpty() }
        assertEquals(listOf("1#T1", "1#F1", "1#P1", "1#L1", "1#A1", "2#T2"), sources)

        val inkRef = objects.first { it.source == "1#L1" }
        assertEquals("source", inkRef.kind)
        assertEquals(Author.USER, inkRef.author)
        assertTrue(inkRef.body.contains("L1"))

        val answer = objects.first { it.source == "1#A1" }
        assertEquals(Author.AI, answer.author)
        assertEquals("留下的回答", answer.body)

        assertTrue(objects.none { it.body.contains("臨時回答") })
        assertTrue(objects.none { it.body.contains("背面草稿") })
        assertTrue(objects.none { it.source == "1#A2" || it.source == "1#M1" || it.source == "1#B1" })

        val additions = objects.filter { it.author == Author.AI && it.source.isEmpty() }
        assertEquals(3, additions.size)
        assertTrue(additions.any { it.body == "整理稿 · 第 1–2 页" })
        assertTrue(additions.any { it.body.startsWith("第 1 页 · ") && it.body.contains("文字 1") && it.body.contains("手写 1") })
        assertTrue(additions.any { it.body.startsWith("第 2 页 · ") })
    }

    @Test
    fun organizeReturnsEmptyEditWhenOnlyBackOrTemporaryContentExists() {
        val pages = mapOf(
            1 to Page(
                listOf(
                    text("B1", "背面草稿", 40f, Author.USER, kept = true, side = Side.BACK),
                    text("A2", "臨時回答", 80f, Author.AI, kept = false, qa = "Q8"),
                    Stroke("M1", path(40f, 120f, 80f, 120f), author = Author.AI, qa = "Q8"),
                ),
            ),
        )
        val edit = Notes.organize(pages) { prefix -> "$prefix-x" }
        assertEquals("organize", edit.action)
        assertTrue(edit.put.isEmpty())
        assertTrue(edit.remove.isEmpty())
        assertEquals(null, edit.answer)
        assertTrue(Notes.organize(emptyMap()) { prefix -> "$prefix-x" }.put.isEmpty())
    }

    @Test
    fun organizeStopsAtThePageBottomWithAnAiNoteAndKeepsEveryBoxInsideThePage() {
        val items = (1..60).map { i -> text("T$i", "第 $i 行文字", 20f + i * 12f) }
        val counter = Counter()
        val edit = Notes.organize(mapOf(1 to Page(items)), counter.fresh)
        val objects = edit.put.filterIsInstance<Obj>()

        assertTrue("only ${objects.size} objects", objects.size < 60)
        assertInsidePage(objects)
        assertNoOverlap(objects)

        val note = objects.last()
        assertTrue(note.body.contains("未排入"))
        assertEquals(Author.AI, note.author)
        assertEquals("", note.source)

        val placed = objects.count { it.source.isNotEmpty() }
        assertTrue("placed=$placed", placed in 1..59)
        assertTrue(note.body.contains("还有 ${60 - placed} 项"))
        assertEquals(60 - placed, items.count { original -> objects.none { it.source == "1#${original.id}" } })
    }

    @Test
    fun englishSummaryAndOverflowHaveRoomToWrapWithoutDroppingTextOrSources() {
        val items = listOf(
            text("T1", "原文"), text("T2", "Answer", author = Author.AI),
            Obj("P1", "image", Box(40f, 90f, 80f, 130f), "i.png"),
            Obj("C1", "figure", Box(40f, 140f, 200f, 290f), "{}"),
            Obj("F1", "formula", Box(40f, 300f, 120f, 340f), "x"),
        ) + (3..60).map { text("T$it", "source $it", 300f + it * 7) }
        val result = Notes.organize(mapOf(21 to Page(items)), sgline.app.i18n.UiLanguage.English, Counter().fresh)
        val objects = result.put.filterIsInstance<Obj>()
        assertInsidePage(objects)
        assertNoOverlap(objects)
        assertTrue(objects[1].body.startsWith("Page 21"))
        assertTrue(objects[1].box.height >= 52f)
        assertTrue(objects.any { it.body == "原文" && it.source == "21#T1" })
        val omitted = items.size - objects.count { it.source.isNotEmpty() }
        assertTrue(objects.last().body.contains("remaining $omitted items"))
        assertTrue(objects.last().box.height >= 52f)
    }

    @Test
    fun organizeUsesTheSameIdPrefixesAsOperations() {
        val pages = mapOf(
            1 to Page(
                listOf(
                    text("T1", "文字", 40f),
                    Obj("F1", "formula", Box(40f, 80f, 240f, 132f), "x"),
                    Obj("P1", "image", Box(40f, 140f, 240f, 260f), "a.png"),
                    Obj("C1", "choice", Box(40f, 280f, 500f, 478f), """{"question":"q","options":["a","b"]}"""),
                    Stroke("S1", path(40f, 500f, 80f, 500f), line = "L1", started = 1),
                ),
            ),
        )
        val counter = Counter()
        Notes.organize(pages, counter.fresh)
        assertEquals(listOf("T", "T", "T", "F", "P", "C", "C"), counter.prefixes)
    }
}
