package sgline.app

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.test.*
import sgline.app.i18n.UiLanguage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import sgline.app.courses.model.*
import sgline.app.route.AppRoute
import sgline.app.route.EditorPanel
import sgline.app.settings.PreferencesStore
import sgline.scene.*
import sgline.scene.Box

/** Opt-in evidence run on an empty, disposable emulator only. No account or network is used. */
class DeskEvidenceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    // The native animator has its own clock. Capture when a point below the seam
    // actually moves, then check that this frame was strictly between both endpoints.
    private fun captureSeamTransition(vm: Notebook) {
        val done = java.util.concurrent.CountDownLatch(1)
        val window = ui.activity.window
        val root = window.decorView
        val view = ui.runOnIdle {
            fun paper(node: android.view.View): sgline.canvas.PaperView? {
                if (node is sgline.canvas.PaperView) return node
                if (node is android.view.ViewGroup) {
                    for (i in 0 until node.childCount) paper(node.getChildAt(i))?.let { return it }
                }
                return null
            }
            checkNotNull(paper(root))
        }
        val frame = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val probe = Pt(20f, 324f)
        var start = 0f
        var middle = 0f
        var result = -1
        val observe = object : android.view.ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                val y = view.screenPoint(probe, null).y
                if (middle != 0f || start - y < 3f) return
                middle = y
                view.post {
                    view.viewTreeObserver.removeOnDrawListener(this)
                    android.view.PixelCopy.request(window, frame, { code -> result = code; done.countDown() }, view.handler)
                }
            }
        }
        ui.runOnIdle {
            start = view.screenPoint(probe, null).y
            view.viewTreeObserver.addOnDrawListener(observe)
            vm.toggleSeam(120f)
        }
        try {
            assertTrue("no native seam animation", done.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(android.view.PixelCopy.SUCCESS, result)
            SystemClock.sleep(360)
            val end = ui.runOnIdle { view.screenPoint(probe, null).y }
            assertTrue("seam positions $start > $middle > $end", start > middle && middle > end)
            val dir = File(instrumentation.targetContext.cacheDir, "desk-evidence").apply { mkdirs() }
            File(dir, "08-seam-motion.png").outputStream().use { check(frame.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            ui.runOnIdle { view.viewTreeObserver.removeOnDrawListener(observe) }
            frame.recycle()
        }
    }

    private fun cover(name: String, book: String, dark: Boolean) {
        waitFor("继续写")
        val tag = "cover-$book-1200"
        ui.waitUntil(10_000) { ui.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        // A semantics node can be ready before SurfaceFlinger presents the new
        // root. Validate and save exactly the same full display frame.
        val started = SystemClock.elapsedRealtime()
        var lastShade: Int
        var distinct: Int
        do {
            ui.mainClock.advanceTimeByFrame()
            ui.waitForIdle()
            val bounds = ui.onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            val bitmap = if (screenshot.config == Bitmap.Config.HARDWARE) screenshot.copy(Bitmap.Config.ARGB_8888, false) else screenshot
            try {
                val values = mutableSetOf<Int>()
                for (i in 1..48) for (j in 1..30) {
                    val x = (bounds.left + bounds.width * i / 50).toInt()
                    val y = (bounds.top + bounds.height * j / 32).toInt()
                    values += android.graphics.Color.green(bitmap.getPixel(x, y))
                }
                distinct = values.size
                lastShade = android.graphics.Color.green(bitmap.getPixel(bounds.center.x.toInt(), bounds.center.y.toInt()))
                if (distinct > 3 && (if (dark) lastShade < 105 else lastShade > 160)) {
                    saveFrame(name, screenshot)
                    return
                }
            } finally {
                if (bitmap !== screenshot) bitmap.recycle()
                screenshot.recycle()
            }
            SystemClock.sleep(32)
        } while (SystemClock.elapsedRealtime() - started < 3_000)
        fail("Cover $name did not appear in 3s, shades=$distinct center=$lastShade")
    }

    private fun saveFrame(name: String, image: Bitmap) {
        val dir = File(instrumentation.targetContext.cacheDir, "desk-evidence").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun shot(name: String, settle: Boolean = true) {
        if (settle) { ui.waitForIdle(); SystemClock.sleep(440) }
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { saveFrame(name, image) } finally { image.recycle() }
    }
    private fun tap(text: String) = ui.onNodeWithText(text).performClick()
    private fun waitFor(text: String) = ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun toggle(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()

    @Test fun navigateWriteFoldAndReopen() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("deskEvidence") == "true")
        val context = instrumentation.targetContext
        val store = CourseStore(File(context.filesDir, "courses"))
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[Notebook::class.java] }
        require(store.list().isEmpty() && vm.library.list().isEmpty() && !File(context.filesDir, "response.json").exists())
        val sections = listOf("数列与极限", "函数的连续性", "微分与切线")
        val concepts = listOf("收敛的定义", "介值定理", "导数的几何意义")
        store.save(Course(id = "analysis", title = "数学分析", summary = "从极限到微分", updatedAt = 1L,
            chapters = sections.mapIndexed { i, title -> CourseChapter("c$i", title, order = i,
                prereqs = if (i == 0) emptyList() else listOf("c${i-1}"), items = listOf("i$i")) },
            items = concepts.mapIndexed { i, title -> "i$i" to CourseItem("i$i", title,
                status = listOf(CourseStatus.DONE, CourseStatus.LEARNING, CourseStatus.TODO)[i],
                prereqs = if (i == 0) emptyList() else listOf(ItemPrereq("i${i-1}"))) }.toMap()))
        waitFor("新的一页")
        assertEquals(UiLanguage.Chinese, PreferencesStore(context).value.language)
        shot("01-shelf-light")
        ui.mainClock.autoAdvance = false
        try {
            tap("设置")
            ui.mainClock.advanceTimeBy(160)
            ui.waitForIdle()
            shot("01-tab-motion", false)
        } finally { ui.mainClock.autoAdvance = true }
        waitFor("保存设置"); shot("02-settings-light")
        val beforeLanguageChange = PreferencesStore(context).value
        tap("English"); waitFor("Language")
        assertEquals(beforeLanguageChange.copy(language = UiLanguage.English), PreferencesStore(context).value)
        ui.activityRule.scenario.recreate()
        waitFor("Language")
        ui.onNodeWithText("English").assertIsSelected()
        ui.onNodeWithText("Save settings").assertExists()
        ui.onAllNodesWithText("保存设置").assertCountEquals(0)
        shot("en-settings")
        tap("Courses"); waitFor("Chapters")
        ui.onNodeWithText("数学分析").assertIsDisplayed()
        ui.onNodeWithText("收敛的定义").assertIsDisplayed()
        shot("en-chapters")
        tap("Map"); waitFor("Prerequisite → Next"); shot("en-map")
        tap("Search"); waitFor("Keyboard"); shot("en-search")
        tap("Shelf"); waitFor("New page"); shot("en-shelf")
        tap("Settings"); waitFor("Language"); tap("简体中文"); waitFor("语言")
        assertEquals(beforeLanguageChange, PreferencesStore(context).value)
        toggle("外观与书写"); toggle("深色模式"); toggle("左手书写"); toggle("方格")
        shot("03-appearance-dark")
        with(PreferencesStore(context).value) { assertTrue(dark); assertTrue(left); assertEquals(Paper.GRID, paper) }
        tap("课程"); waitFor("收敛的定义"); shot("04-chapters-dark")
        tap("星图"); waitFor("先修 → 后续"); shot("05-prereqs-dark")
        tap("搜索"); shot("06-search-dark")
        tap("新的一页"); ui.waitUntil(15_000) { vm.route == AppRoute.Editor && !vm.busy }
        val doc = checkNotNull(vm.doc)
        val original = Obj("T101", "text", Box(48f, 52f, 536f, 93f), "第一章    极限与连续性")
        val terms = listOf(
            Obj("T102", "text", Box(48f, 141f, 542f, 184f), "给定任意正数 ε，先确定误差范围。", Author.AI, seam = 120f),
            Obj("T103", "text", Box(48f, 284f, 542f, 316f), "第二步    选择合适的邻域"),
            Obj("T104", "text", Box(48f, 369f, 542f, 420f), "只需检查邻域内各点的函数值。", Author.AI, seam = 350f),
        )
        ui.runOnIdle {
            vm.pin("证明函数在给定点连续，并说明所用条件。")
            vm.commit(Edit(listOf(original) + terms))
            vm.stroke(listOf(Pt(65f, 185f), Pt(89f, 196f), Pt(126f, 178f)), Brush(), 1L, 120f)
            vm.stroke(listOf(Pt(75f, 412f), Pt(103f, 422f), Pt(146f, 403f)), Brush(), 2L, 350f)
        }
        ui.waitUntil(10_000) { vm.pin.isNotBlank() && vm.revision > 0 }
        shot("07-seams-dark")
        assertEquals("", vm.message)
        assertFalse(vm.ready)
        assertFalse(File(doc.dir, "session.jsonl").exists())
        captureSeamTransition(vm)
        shot("09-one-folded")
        ui.runOnIdle {
            assertEquals(original, vm.page.items.first { it.id == original.id })
            assertFalse(vm.shown.any { it.seam == 120f }); assertTrue(vm.shown.any { it.seam == 350f })
            vm.toggleSeam(120f)
        }
        ui.onNodeWithContentDescription("侧栏").performClick(); shot("10-drawer")
        for (panel in listOf(EditorPanel.Pages, EditorPanel.Outline, EditorPanel.Books, EditorPanel.Find, EditorPanel.Qa, EditorPanel.More)) {
            ui.runOnIdle { vm.panel = panel }; shot("drawer-${panel.name}")
        }
        ui.runOnIdle { vm.back() }; ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        try {
            ui.onNodeWithContentDescription("背面").performClick()
            ui.mainClock.advanceTimeBy(112)
            ui.waitForIdle()
            shot("11-turn-motion", false)
        } finally { ui.mainClock.autoAdvance = true }
        ui.runOnIdle {
            assertEquals(Side.BACK, vm.side); assertTrue(vm.visible.isEmpty())
            vm.stroke(listOf(Pt(134f, 220f), Pt(152f, 267f), Pt(181f, 235f)), Brush(), 3L)
            assertFalse(vm.page.exportable().any { it.side == Side.BACK })
        }
        shot("12-back-pin")
        ui.onNodeWithContentDescription("正面").performClick(); ui.waitForIdle()
        ui.runOnIdle { vm.action("disk") }; shot("13-radial")
        ui.runOnIdle { vm.back(); vm.action("ask") }
        waitFor("去设置配置 AI"); shot("14-no-key")
        assertFalse(File(doc.dir, "session.jsonl").exists())
        assertFalse(vm.aiBusy)
        ui.runOnIdle { vm.needsKey = false; vm.shelf() }
        ui.waitUntil(15_000) { vm.route == AppRoute.Shelf && vm.books.any { it.id == doc.book.id && it.preview != null } }
        cover("15-shelf-dark", doc.book.id, dark = true)
        tap("设置"); waitFor("语言"); tap("English"); waitFor("Language")
        tap("Shelf"); waitFor("Continue writing"); shot("en-shelf-dark")
        ui.runOnIdle { vm.open(doc.book.id, doc.number) }
        ui.waitUntil(12_000) { vm.doc != null && !vm.busy }
        ui.onNodeWithContentDescription("Ask AI").assertIsDisplayed()
        ui.onNodeWithContentDescription("Sidebar").performClick()
        waitFor("Notebooks"); shot("en-drawer")
        tap("More"); waitFor("Export PDF")
        ui.runOnIdle { vm.back() }; ui.waitForIdle()
        ui.runOnIdle { vm.action("disk") }; shot("en-radial")
        ui.runOnIdle { vm.back(); vm.action("ask") }
        waitFor("Set up AI in Settings"); shot("en-no-key")
        tap("Set up AI in Settings"); waitFor("Language")
        tap("简体中文"); waitFor("语言"); toggle("外观与书写"); toggle("深色模式")
        tap("书架"); cover("16-shelf-light-cover", doc.book.id, dark = false)
        ui.runOnIdle { vm.open(doc.book.id, doc.number) }
        ui.waitUntil(12_000) { vm.doc != null && !vm.busy }
        assertEquals(2, vm.visible.filterIsInstance<Stroke>().count { it.seam != null })
        shot("17-seams-light")
        // This file is synthetic local input. Exercise the real session, native reducer and page log.
        val replay = File(context.filesDir, "response.json")
        val reply = "检查定义域，再比较左右极限。"
        replay.writeText("""[{"name":"write","arguments":{"near":"L17","text":"$reply"}}]""")
        try {
            ui.runOnIdle {
                vm.recorded = true
                vm.dialog?.configure()
                vm.select(listOf(vm.page.items.first { it.id == original.id }))
                vm.action("ask")
            }
            ui.waitUntil(15_000) { vm.page.answers.isNotEmpty() && !vm.aiBusy || vm.message.isNotEmpty() }
            assertEquals("", vm.message)
            val landed = vm.page.items.filterIsInstance<Obj>().single { it.body == reply }
            assertEquals(Author.AI, landed.author)
            assertFalse(landed.kept)
            assertEquals(original.id, vm.page.answers.last().target)
            assertTrue(sgline.store.PageLog(vm.library.page(doc.book.id, 1)).readPage().items.contains(landed))
            ui.runOnIdle { vm.resetSelection() }
            ui.onNodeWithContentDescription("展开题目").assertIsDisplayed()
            shot("17-replay")
        } finally {
            ui.runOnIdle { vm.sample() }
            ui.waitUntil(10_000) { !vm.recorded }
        }
        ui.runOnIdle { vm.organize() }
        ui.waitUntil(15_000) { vm.doc?.number == 2 && !vm.busy }
        val excerpts = vm.page.items.filterIsInstance<Obj>().filter { it.kind == "image" && it.source.startsWith("1#") }
        assertEquals(2, excerpts.size)
        assertTrue(excerpts.all { vm.library.asset(doc.book.id, it.body).length() > 0 })
        assertFalse(vm.page.items.filterIsInstance<Obj>().any { it.body == reply })
        ui.waitUntil(6_000) { vm.message.isEmpty() }
        ui.onNodeWithContentDescription("展开题目").assertIsDisplayed()
        shot("17-organized")
        instrumentation.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
        try {
            waitFor("第 1 页 · 点按书写")
            val sheet = ui.onNodeWithContentDescription("A4 书写区").fetchSemanticsNode().boundsInRoot
            val caption = ui.onNodeWithText("第 1 页 · 点按书写").fetchSemanticsNode().boundsInRoot
            assertTrue("Spread captions must not cover the manuscript", caption.top >= sheet.bottom)
            ui.onNodeWithContentDescription("展开题目").assertIsDisplayed()
            shot("18-landscape-spread")
        } finally { instrumentation.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE) }
    }
}
