package sgline.app.notes

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sgline.app.library.Library
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Edit
import sgline.scene.Obj
import sgline.scene.Pt
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.store.PageLog

class NotesSearchTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var library: Library

    @Before
    fun setUp() {
        library = Library(File(temp.root, "notes"))
    }

    private fun write(bookId: String, number: Int, edit: Edit) {
        library.ensurePage(bookId, number)
        PageLog(library.page(bookId, number)).append(edit)
    }

    private fun text(id: String, body: String, top: Float = 40f, side: Side = Side.FRONT) =
        Obj(id, "text", Box(40f, top, 400f, top + 30f), body, side = side)

    private fun path(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 10): List<Pt> =
        (0..steps).map { i -> Pt(x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps) }

    private fun xQuery() = listOf(
        Stroke("q1", path(0f, 0f, 30f, 30f)),
        Stroke("q2", path(30f, 0f, 0f, 30f)),
    )

    @Test
    fun textSearchFindsFrontTextFormulaAndComponentsButNotTheBack() {
        val book = library.create()
        library.rename(book.id, "數學分析")
        val front = text("T1", "一致收斂的定義：同一個 N 對所有 x 都夠用", 40f)
        val formula = Obj("F1", "formula", Box(40f, 90f, 240f, 142f), "\\frac{x^n}{n}")
        val component = Obj(
            "C1", "choice", Box(40f, 160f, 500f, 358f),
            """{"near":"L1","question":"哪個是逐項積分的前提？","options":["一致收斂","逐點收斂"]}""",
        )
        val back = text("T9", "背面的秘密草稿", 200f, Side.BACK)
        write(book.id, 1, Edit(listOf(front, formula, component, back), action = "test"))

        val trashed = library.create()
        library.rename(trashed.id, "回收筒的書")
        write(trashed.id, 1, Edit(listOf(text("T1", "一致收斂")), action = "test"))
        library.trash(trashed.id)

        val hits = Notes.search(library, "一致收斂", emptyList())
        assertEquals(listOf("T1", "C1"), hits.map { it.id })
        assertTrue(hits.all { it.book == book.id && it.number == 1 })
        assertTrue(hits[0].snippet.contains("一致收斂"))

        assertTrue(Notes.search(library, "秘密", emptyList()).isEmpty())
        assertTrue(Notes.search(library, "草稿", emptyList()).isEmpty())

        assertEquals(listOf("F1"), Notes.search(library, "x^n", emptyList()).map { it.id })
        assertEquals(listOf("F1"), Notes.search(library, "fracx", emptyList()).map { it.id })
        assertEquals(listOf("C1"), Notes.search(library, "逐項積分", emptyList()).map { it.id })
        assertEquals(listOf("C1"), Notes.search(library, "一致 逐點", emptyList()).map { it.id })
    }

    @Test
    fun inkSearchMatchesShapesByLineAndExcludesTheBack() {
        val book = library.create()
        val first = Stroke("S1", path(40f, 100f, 70f, 130f), line = "L1", started = 1000)
        val second = Stroke("S2", path(70f, 100f, 40f, 130f), line = "L1", started = 1100)
        val vertical = Stroke("S3", path(200f, 100f, 200f, 140f), line = "L2", started = 2000)
        val back = Stroke("S9", path(40f, 500f, 70f, 530f), line = "L9", side = Side.BACK, started = 3000)
        write(book.id, 1, Edit(listOf(first, second, vertical, back), action = "ink"))

        val hits = Notes.search(library, "", xQuery())
        assertEquals(listOf("L1"), hits.map { it.id })
        assertEquals(1, hits.single().number)
        assertEquals(book.id, hits.single().book)
        assertTrue(hits.single().snippet.contains("L1"))
    }

    @Test
    fun inkHitsComeBeforeTextHits() {
        val book = library.create()
        val ink = listOf(
            Stroke("S1", path(40f, 100f, 70f, 130f), line = "L1", started = 1000),
            Stroke("S2", path(70f, 100f, 40f, 130f), line = "L1", started = 1100),
        )
        write(book.id, 1, Edit(ink + text("T1", "x 的積分", 300f), action = "test"))

        val hits = Notes.search(library, "x", xQuery())
        assertEquals(listOf("L1", "T1"), hits.map { it.id })
    }

    @Test
    fun strokeWithoutLineNumberIsFoundByItsOwnId() {
        val book = library.create()
        val single = Stroke("S7", path(40f, 100f, 70f, 130f))
        write(book.id, 1, Edit(listOf(single), action = "ink"))

        val hits = Notes.search(library, "", listOf(Stroke("q1", path(0f, 0f, 30f, 30f))))
        assertEquals(listOf("S7"), hits.map { it.id })
    }

    @Test
    fun temporaryFrontAnswerIsSearchable() {
        val book = library.create()
        val temp = Obj(
            "C1", "text", Box(300f, 300f, 500f, 340f), "臨時回答的關鍵詞",
            author = Author.AI, qa = "Q1", kept = false,
        )
        write(book.id, 1, Edit(listOf(temp), action = "answer"))
        assertEquals(listOf("C1"), Notes.search(library, "關鍵詞", emptyList()).map { it.id })
    }

    @Test
    fun brokenPageIsSkippedAndLaterPagesStillSearch() {
        val book = library.create()
        write(book.id, 1, Edit(listOf(text("T1", "第一頁的關鍵字")), action = "test"))
        library.ensurePage(book.id, 2)
        library.page(book.id, 2).writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9))
        write(book.id, 3, Edit(listOf(text("T3", "第三頁的關鍵字")), action = "test"))

        val hits = Notes.search(library, "關鍵字", emptyList())
        assertEquals(listOf("T1", "T3"), hits.map { it.id })
        assertEquals(listOf(1, 3), hits.map { it.number })
    }

    @Test
    fun laterPageHitsCarryTheirPageNumber() {
        val book = library.create()
        write(book.id, 2, Edit(listOf(text("T2", "第二頁的關鍵字")), action = "test"))

        val hits = Notes.search(library, "關鍵字", emptyList())
        assertEquals(1, hits.size)
        assertEquals(2, hits.single().number)
        assertEquals("T2", hits.single().id)
        assertEquals(book.id, hits.single().book)
    }

    @Test
    fun blankQueryReturnsNothing() {
        val book = library.create()
        write(book.id, 1, Edit(listOf(text("T1", "內容")), action = "test"))
        assertTrue(Notes.search(library, "  ", emptyList()).isEmpty())
        assertTrue(Notes.search(library, "", emptyList()).isEmpty())
    }
}
