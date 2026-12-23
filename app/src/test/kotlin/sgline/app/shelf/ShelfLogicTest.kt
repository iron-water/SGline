package sgline.app.shelf

import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfLogicTest {
    private val taipei: ZoneId = ZoneId.of("Asia/Taipei")
    private val utc: ZoneId = ZoneId.of("UTC")

    private fun at(y: Int, m: Int, d: Int, h: Int = 12, min: Int = 0): Long =
        ZonedDateTime.of(y, m, d, h, min, 0, 0, taipei).toInstant().toEpochMilli()

    private val now: Long = at(2026, 12, 22, 20, 0)

    private fun book(
        id: String,
        title: String = id,
        pages: Int = 3,
        updated: Long = now,
        preview: File? = null,
        trashed: Boolean = false,
    ) = Book(id = id, title = title, pages = pages, updated = updated, preview = preview, trashed = trashed)

    @Test
    fun aliveAndTrashedSplitAndSortByUpdatedDesc() {
        val books = listOf(
            book("a", updated = at(2026, 12, 20)),
            book("b", updated = at(2026, 12, 21)),
            book("c", updated = at(2026, 12, 19), trashed = true),
            book("d", updated = at(2026, 12, 18), trashed = true),
        )
        assertEquals(listOf("b", "a"), ShelfLogic.alive(books).map { it.id })
        assertEquals(listOf("c", "d"), ShelfLogic.trashed(books).map { it.id })
    }

    @Test
    fun aliveTieBreaksByIdForStableOrder() {
        val same = at(2026, 12, 21)
        val books = listOf(book("z", updated = same), book("m", updated = same), book("a", updated = same))
        assertEquals(listOf("a", "m", "z"), ShelfLogic.alive(books).map { it.id })
    }

    @Test
    fun continueWritingIsNewestAliveBook() {
        val books = listOf(
            book("old", updated = at(2026, 12, 10)),
            book("newest", updated = at(2026, 12, 21)),
            book("gone", updated = at(2026, 12, 22, 23, 50), trashed = true),
        )
        val continuing = ShelfLogic.continueWriting(books)
        assertEquals("newest", continuing?.id)
        assertNull(ShelfLogic.continueWriting(listOf(book("x", trashed = true))))
        assertNull(ShelfLogic.continueWriting(emptyList()))
    }

    @Test
    fun writtenTodayUsesLocalDateOfZone() {
        val books = listOf(
            book("todayEarly", updated = at(2026, 12, 22, 0, 5)),
            book("todayLate", updated = at(2026, 12, 22, 23, 55)),
            book("yesterday", updated = at(2026, 12, 21, 23, 59)),
            book("trashedToday", updated = at(2026, 12, 22, 9, 0), trashed = true),
        )
        assertEquals(
            listOf("todayLate", "todayEarly"),
            ShelfLogic.writtenToday(books, now, taipei).map { it.id },
        )
        // 同一時刻換時區，本地日期跟著換：台北 12/22 00:05 在 UTC 還是 12/21。
        val boundary = listOf(book("edge", updated = at(2026, 12, 22, 0, 5)))
        assertEquals(1, ShelfLogic.writtenToday(boundary, now, taipei).size)
        assertEquals(0, ShelfLogic.writtenToday(boundary, now, utc).size)
    }

    @Test
    fun dayLabelsTodayYesterdaySameYearAndOlder() {
        assertEquals("今天", ShelfLogic.day(at(2026, 12, 22, 0, 1), now, taipei))
        assertEquals("昨天", ShelfLogic.day(at(2026, 12, 21, 23, 59), now, taipei))
        assertEquals("3/5", ShelfLogic.day(at(2026, 3, 5, 8), now, taipei))
        assertEquals("2025/12/31", ShelfLogic.day(at(2025, 12, 31, 8), now, taipei))
    }

    @Test
    fun metaJoinsPagesAndDay() {
        val b = book("b", pages = 37, updated = at(2026, 12, 21, 9))
        assertEquals("37 页，昨天", ShelfLogic.meta(b, now, taipei))
        val negative = book("n", pages = -2, updated = now)
        assertEquals("0 页，今天", ShelfLogic.meta(negative, now, taipei))
    }

    @Test
    fun lastPageClampsToAtLeastOne() {
        assertEquals(1, ShelfLogic.lastPage(0))
        assertEquals(1, ShelfLogic.lastPage(-5))
        assertEquals(37, ShelfLogic.lastPage(37))
    }

    @Test
    fun displayTitleFallsBackForBlankTitle() {
        assertEquals("數學分析", ShelfLogic.displayTitle(book("x", title = "數學分析")))
        assertEquals("未命名", ShelfLogic.displayTitle(book("x", title = "")))
        assertEquals("未命名", ShelfLogic.displayTitle(book("x", title = "   ")))
    }

    @Test
    fun continueCaptionShowsTitleAndLastPage() {
        assertEquals(
            "函數列的一致收斂，第 3 页",
            ShelfLogic.continueCaption(book("x", title = "函數列的一致收斂", pages = 3)),
        )
        assertEquals("未命名，第 1 页", ShelfLogic.continueCaption(book("x", title = "", pages = 0)))
    }

    @Test
    fun todayHeadlineCountsBooks() {
        assertEquals("今天还没写", ShelfLogic.todayHeadline(0))
        assertEquals("今天写了 5 本", ShelfLogic.todayHeadline(5))
    }

    @Test
    fun cleanTitleTrimsAndRejectsBlank() {
        assertEquals("數學分析", ShelfLogic.cleanTitle("  數學分析  "))
        assertNull(ShelfLogic.cleanTitle(""))
        assertNull(ShelfLogic.cleanTitle("   "))
        assertNull(ShelfLogic.cleanTitle("\n\t"))
    }

    @Test
    fun spineToneIsStableAndInRange() {
        val ids = listOf("math", "ode", "prob", "notes", "a", "b", "數學分析", "")
        ids.forEach { id ->
            val tone = ShelfLogic.spineTone(book(id))
            assertTrue(tone in 0..3)
            assertEquals(tone, ShelfLogic.spineTone(book(id)))
        }
    }

    @Test
    fun previewFileIsCarriedThroughUntouched() {
        val file = File("pages/preview.png")
        val b = book("x", preview = file)
        assertSame(file, b.preview)
        assertEquals("x", ShelfLogic.alive(listOf(b)).single().id)
    }

    @Test
    fun actionsMatchFrozenContract() {
        assertEquals(
            listOf("trash", "restore", "rename", "search", "courses", "memory"),
            ShelfAction.ALL,
        )
        assertEquals(ShelfAction.TRASH, ShelfAction.ALL[0])
        assertEquals(ShelfAction.RESTORE, ShelfAction.ALL[1])
        assertEquals(ShelfAction.RENAME, ShelfAction.ALL[2])
        assertEquals(ShelfAction.SEARCH, ShelfAction.ALL[3])
        assertEquals(ShelfAction.COURSES, ShelfAction.ALL[4])
        assertEquals(ShelfAction.MEMORY, ShelfAction.ALL[5])
    }
}
