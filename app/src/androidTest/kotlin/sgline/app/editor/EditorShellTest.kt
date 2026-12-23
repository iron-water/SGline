package sgline.app.editor

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import sgline.app.SGlineFontFamily
import sgline.app.design.SGlineTheme
import sgline.app.library.Library
import sgline.app.route.EditorPanel
import sgline.app.shelf.Book
import sgline.canvas.PaperView
import sgline.scene.Box
import sgline.scene.Brush
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Paper
import sgline.scene.Side

class EditorShellTest {
    @get:Rule val compose = createComposeRule()

    @Test fun componentListFailureCanRetryWithoutClosingEditor() {
        val reads = AtomicInteger()
        compose.setContent {
            SGlineTheme(false, SGlineFontFamily) {
                ComponentPicker(list = {
                    if (reads.incrementAndGet() == 1) throw IOException("unreadable")
                    listOf("元件一")
                }, close = {}, choose = {})
            }
        }
        fun awaitText(label: String) = compose.waitUntil(5_000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        awaitText("重試")
        compose.onNodeWithText("重試").performClick()
        awaitText("元件一")
        compose.onNodeWithText("元件一").assertIsDisplayed()
        assertEquals(2, reads.get())
    }

    @Test fun contextChangesKeepTheNativeWritingSurfaceAndPinSurvivesTurningOver() {
        val state = mutableStateOf(EditorState(
            panel = EditorPanel.None, side = Side.FRONT, brush = Brush(), paper = Paper.DOTS,
            ready = false, left = false, dark = false, mine = false, diskEnabled = true,
            aiBusy = false, recorded = false, aiPreview = { "" }, autoEvery = null, pin = "", selection = emptyList(), answer = emptyList(),
        ))
        val views = mutableListOf<PaperView>()
        val paper = EditorPaper(
            bind = { views.add(it) }, update = {}, cursor = { sgline.scene.Pt(0f, 0f) }, cursorSeam = { null },
            rewind = {}, clearSelection = {}, unpin = {}, image = { null },
            preview = { _, _, _, _ -> android.graphics.Bitmap.createBitmap(2, 3, android.graphics.Bitmap.Config.ARGB_8888) },
        )
        val nav = EditorNavigation(
            library = Library(File("unused")), book = Book("one", "測試", 2, 0), number = 2,
            currentPage = { Page() }, open = { _, _ -> }, jump = { _, _, _ -> }, chooseAnswer = {},
            panel = { state.value = state.value.copy(panel = it) },
            command = { if (it == "back") state.value = state.value.copy(side = Side.BACK) },
        )
        compose.setContent { SGlineTheme(false, SGlineFontFamily) { EditorShell(nav, state.value, paper) { _, _ -> } } }
        fun PaperView.geometry(): List<Int> {
            val origin = IntArray(2)
            getLocationInWindow(origin)
            return origin.toList() + listOf(width, height)
        }
        val first = compose.runOnIdle { views.single() }
        val initial = compose.runOnIdle { first.geometry() }
        val text = Obj("T1", "text", Box(60f, 80f, 220f, 112f), "題目")
        val base = state.value
        for (variant in listOf(
            base.copy(selection = listOf(text)), base.copy(answer = listOf(text.copy(qa = "Q1"))),
            base.copy(aiBusy = true), base.copy(needsKey = true), base.copy(notice = "提示"),
            base.copy(savingError = true), base.copy(panel = EditorPanel.Correct), base.copy(panel = EditorPanel.More),
            base.copy(pin = "釘住的問題"),
        )) {
            compose.runOnIdle { state.value = variant }
            compose.runOnIdle {
                assertSame(first, views.single())
                assertEquals(initial, first.geometry())
            }
        }
        val pinned = compose.onNodeWithText("釘住的問題").fetchSemanticsNode().boundsInRoot
        val sheet = compose.onNodeWithContentDescription("A4 書寫區").fetchSemanticsNode().boundsInRoot
        assertTrue("Pin must follow the active page", sheet.contains(pinned.center))
        compose.runOnIdle { state.value = state.value.copy(diskEnabled = false, panel = EditorPanel.Disk) }
        compose.runOnIdle { assertEquals(EditorPanel.None, state.value.panel) }
        compose.onNodeWithContentDescription("背面").performClick()
        compose.onNodeWithContentDescription("正面").assertIsDisplayed()
        compose.onNodeWithText("釘住的問題").assertIsDisplayed()
        compose.runOnIdle { assertEquals(initial, views.last().geometry()) }
    }
}
