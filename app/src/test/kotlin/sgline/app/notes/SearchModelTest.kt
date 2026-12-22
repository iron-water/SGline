package sgline.app.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Pt
import sgline.scene.Stroke

class SearchModelTest {

    @Test
    fun highlightFindsEveryOccurrenceIgnoringCase() {
        val text = "abc AB abc"
        assertEquals(listOf(0..1, 4..5, 7..8), SearchModel.highlight(text, listOf("ab")))
    }

    @Test
    fun highlightMergesOverlappingAndAdjacentRanges() {
        val text = "abc AB abc"
        assertEquals(listOf(0..2, 4..5, 7..9), SearchModel.highlight(text, listOf("ab", "abc")))
    }

    @Test
    fun highlightHandlesMissingTermsAndEmptyInput() {
        assertTrue(SearchModel.highlight("", listOf("x")).isEmpty())
        assertTrue(SearchModel.highlight("abc", emptyList()).isEmpty())
        assertTrue(SearchModel.highlight("abc", listOf("zz", "")).isEmpty())
        assertEquals(listOf(2..2), SearchModel.highlight("abc", listOf("c")))
    }

    @Test
    fun blankMeansNoTextAndNoInk() {
        val ink = listOf(Stroke("s", listOf(Pt(1f, 1f))))
        assertTrue(SearchModel.isBlank("", emptyList()))
        assertTrue(SearchModel.isBlank("   ", emptyList()))
        assertFalse(SearchModel.isBlank("x", emptyList()))
        assertFalse(SearchModel.isBlank("", ink))
        assertFalse(SearchModel.isBlank("x", ink))
    }

    @Test
    fun fromLabelFallsBackToUnnamedNote() {
        assertEquals("數學分析，第 3 頁", SearchModel.from("數學分析", 3))
        assertEquals("未命名筆記，第 1 頁", SearchModel.from("  ", 1))
    }

    @Test
    fun summaryDescribesEachSearchState() {
        assertEquals("手寫式子或打字，找原筆跡和文字片段", SearchModel.summary(false, false, false, 0))
        assertEquals("正在搜尋…", SearchModel.summary(true, false, false, 0))
        assertEquals("沒有找到符合的內容", SearchModel.summary(false, true, false, 0))
        assertEquals("手寫和文章裡找到 5 段", SearchModel.summary(false, true, false, 5))
        assertEquals("搜尋未完成", SearchModel.summary(false, false, true, 0))
    }
}
