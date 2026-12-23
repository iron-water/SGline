package sgline.app.courses

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sgline.app.courses.model.Course
import sgline.app.courses.model.CourseChapter
import sgline.app.courses.model.CourseItem
import sgline.app.courses.model.CourseRef
import sgline.app.courses.model.CourseStatus
import sgline.app.courses.model.ItemPrereq
import sgline.app.courses.model.RefAuthor
import sgline.app.courses.model.RefTag
import sgline.app.library.Library
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Edit
import sgline.scene.Obj
import sgline.scene.Pt
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.store.PageLog

class CoursePipelineTest {
    @get:Rule val temp = TemporaryFolder()
    private var now = 100L
    private val repo by lazy { CourseRepository(File(temp.root, "courses")) { now++ } }
    private val box = Box(0f, 0f, 32f, 32f)
    private val one = CourseItem("one", "一致收敛", wiki = "笔记", wikiLocked = true,
        status = CourseStatus.WEAK, statusLocked = true, statusNote = "检查条件")
    private val second = CourseItem("second", "换序", prereqs = listOf(ItemPrereq("one", "先检查")))
    private val base = Course(id = "course", title = "分析", chapters = listOf(
        CourseChapter("c1", "级数", items = listOf("one", "second")), CourseChapter("c2", "积分", order = 1)),
        items = mapOf("one" to one, "second" to second))

    @Test fun sourceAddressesRejectPathsAmbiguityAndInvalidPageNumbers() {
        assertEquals("book-abc#p5#L12", CourseAddress.parse("book-abc#p5#L12")?.src)
        for (bad in listOf("../book#p1#L1", "b#p0#L1", "b#p2147483648#A", "b#p3#L1#back", "b#p3#")) {
            assertNull(CourseAddress.parse(bad))
        }
    }

    @Test fun pageSourcesAreKeptFrontOnlyAndInkTargetsAreStable() {
        val ink = Stroke("S1", listOf(Pt(10f, 20f)), line = "L4")
        val items = listOf(ink, ink.copy(id = "S2"), ink.copy(id = "S3", side = Side.BACK),
            Obj("T1", "text", box, "背面秘密", side = Side.BACK), Obj("T2", "text", box, "临时", kept = false),
            Obj("T3", "text", box, "AI 解答", author = Author.AI), Obj("P1", "image", box, "local.png"))
        val rows = CoursePage("book", 2, items).sources().associateBy { it.address.target }
        assertEquals(setOf("T3", "P1", "L4"), rows.keys)
        assertEquals(2, rows.getValue("L4").items.size)
        assertEquals(RefAuthor.AI, rows.getValue("T3").by)
        assertEquals(RefAuthor.ARTICLE, rows.getValue("P1").by)
        assertTrue(rows.getValue("P1").quote.isEmpty())
    }

    @Test fun jumpsAndSelectionAreVerifiedAgainstRealFrontWithoutCreatingMissingPages() {
        val library = Library(temp.newFolder("notes"))
        val book = library.create()
        val text = Obj("T1", "text", box, "保存")
        val log = PageLog(library.page(book.id, 1))
        log.append(Edit(put = listOf(text)))
        val source = CoursePage(book.id, 1, listOf(text))
        val unsaved = source.copy(items = listOf(text, text.copy(id = "T2")))
        assertTrue(library.verifiedSources(unsaved).isEmpty())
        val ref = library.verifiedSources(source).single().address
        assertEquals("保存", library.resolveSource(ref.src).quote)
        assertThrows(IllegalArgumentException::class.java) { library.resolveSource("${book.id}#p2#T1") }
        assertFalse(library.page(book.id, 2).exists())
        log.append(Edit(remove = listOf(text.id)))
        assertTrue(library.verifiedSources(source).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { library.resolveSource(ref.src) }
        library.trash(book.id)
        assertThrows(IllegalArgumentException::class.java) { library.coursePage(book.id, 1) }
    }

    @Test fun partialRepliesKeepOmittedItemsAndProtectLocalAuthorshipAndLocks() {
        val source = CoursePage("b", 2, listOf(Obj("T", "text", box, "已验证", author = Author.AI))).sources()
        val update = courseUpdate(base, """{"items":{"one":{"status":"done","wiki":"改变","refs":[
            {"src":"b#p2#T","by":"me","tag":"qa","quote":"伪造","crop":"path"},
            {"src":"b#p9#T"}]}}}""", source, now)
        val item = update.course.items.getValue(one.id)
        assertEquals(one.status, item.status)
        assertEquals(one.wiki, item.wiki)
        assertEquals(one.statusNote, item.statusNote)
        assertEquals(2, update.skippedLockedFields)
        assertEquals(1, update.rejectedRefs)
        assertEquals("已验证", item.refs.single().quote)
        assertEquals("", item.refs.single().crop)
        assertEquals(RefAuthor.AI, item.refs.single().by)
        assertEquals(second, update.course.items[second.id])
        assertEquals(base.chapters, update.course.chapters)
    }

    @Test fun malformedOrMisaddressedModelOutputCannotReplaceACourse() {
        for (bad in listOf("{}", "{\"id\":\"elsewhere\",\"summary\":\"坏\"}", "{\"schemaVersion\":9}",
            "{\"items\":{\"one\":{\"status\":\"maybe\"}}}", "{\"items\":{\"new\":{}}}")) {
            assertThrows(IllegalArgumentException::class.java) { courseUpdate(base, bad, emptyList(), now) }
        }
    }

    @Test fun organizerUsesLiveModelShapeAndCreatesReversibleSnapshot() = runBlocking {
        val initial = repo.create("数学", "原有内容")
        var message = ""
        val organizer = CourseOrganizer(repo) { _, user ->
            message = user
            """{"summary":"完成","items":{"one":{"title":"收敛"}}}"""
        }
        val page = CoursePage("b", 1, listOf(Obj("T", "text", box, "摘录"),
            Obj("B", "text", box, "秘密", side = Side.BACK)))
        val saved = organizer.organize(initial, page.sources()).course
        assertTrue(message.contains("摘录"))
        assertFalse(message.contains("秘密"))
        assertEquals("完成", saved.summary)
        assertEquals(saved.updatedAt, saved.lastOrganizedAt)
        assertEquals("one", saved.chapters.single().items.single())
        val before = repo.history(initial.id).single()
        val rollback = repo.rollback(saved, before.name)
        assertEquals(initial.summary, rollback.summary)
        assertEquals(2, repo.history(initial.id).size)
    }

    @Test fun staleOrCancelledAiJobsNeverOverwriteEditsOrSavePartialResults() {
        val course = repo.create("数学", "内容")
        val other = CourseRepository(File(temp.root, "courses"))
        val job = CourseOrganizer(repo) { _, _ ->
            other.save(course, course.copy(summary = "手改"))
            """{"summary":"过时回答"}"""
        }
        assertThrows(IOException::class.java) { runBlocking { job.organize(course, emptyList()) } }
        val edited = repo.list().first()
        assertEquals("手改", edited.summary)
        val cancelled = CourseOrganizer(repo) { _, _ -> throw CancellationException() }
        assertThrows(CancellationException::class.java) { runBlocking { cancelled.organize(edited, emptyList()) } }
        assertEquals(1, repo.history(course.id).size)
        assertEquals(0L, repo.list().first().lastOrganizedAt)
    }

    @Test fun editAndMovePreserveOrderReferencesAndBothHistories() {
        val moved = base.withItem(one, "c2")
        assertEquals(listOf("second"), moved.chapters[0].items)
        assertEquals(listOf("one"), moved.chapters[1].items)
        val reordered = moved.withChapter(moved.chapters.last(), 0)
        assertEquals(listOf("c2", "c1"), reordered.chapters.map { it.id })
        val inbox = repo.list().single()
        val attached = one.copy(refs = listOf(CourseRef("ref", "book#p1#L2", RefTag.WRONG)))
        val result = repo.save(inbox, inbox.withItem(attached, null).withItem(second, null))
        val destination = repo.create("目标")
        val target = repo.move(result, one.id, destination, null)
        assertEquals(attached, target.items[one.id])
        assertTrue(repo.list().last().items.getValue(second.id).prereqs.isEmpty())
        assertEquals(1, repo.history(destination.id).size)
        assertEquals(1, repo.history(inbox.id).size)
        assertThrows(IllegalArgumentException::class.java) { repo.delete(repo.list().last()) }
    }

    @Test fun twentySnapshotsSurviveRepeatedUpdatesAndADeletedCourseCanBeRecovered() {
        var course = repo.create("线代")
        repeat(23) { index -> course = repo.save(course, course.copy(summary = "$index")) }
        assertEquals(20, repo.history(course.id).size)
        repo.delete(course)
        assertEquals(Course.INBOX_ID, repo.list().single().id)
        val deleted = repo.deleted().single()
        val snap = repo.history(course.id).first()
        assertEquals("22", repo.rollback(deleted, snap.name, deleted = true).summary)
        assertTrue(repo.deleted().isEmpty())
    }

    @Test fun cyclesDoNotHangTheStarMapAndIndependentNodesHaveNoInventedEdges() {
        val edges = linkedMapOf("a" to emptyList(), "b" to listOf("a"), "c" to listOf("d"), "d" to listOf("c"))
        val positions = graphPositions(edges)
        assertEquals(edges.keys, positions.keys)
        assertEquals(4, positions.values.distinct().size)
        assertTrue(positions.getValue("b").first > positions.getValue("a").first)
    }

    @Test fun dialogueWaysUseTheSamePrereqsAndRespectKnownAndCompletedItems() {
        val route = courseWays(listOf(base), "换序", emptyList())
        assertEquals("一致收敛", route.getJSONArray("need").getString(0))
        assertEquals("换序", route.getJSONArray("via").getString(0))
        val known = courseWays(listOf(base), second.id, listOf(one.id))
        assertEquals(0, known.getJSONArray("need").length())
        val updated = base.withItem(one.copy(status = CourseStatus.DONE), "c1")
        assertEquals(0, courseWays(listOf(updated), second.id, emptyList()).getJSONArray("need").length())
        assertEquals("c1", courseWays(listOf(base), "级数", emptyList()).getString("id"))
        assertEquals(0, courseWays(listOf(base), "无关", emptyList()).length())
    }

    @Test fun dialogueWaysReadPersistedPrereqsAndReflectEditsImmediately() {
        val initial = repo.create("数学分析")
        val goal = CourseItem("goal", "逐项积分", prereqs = listOf(ItemPrereq(second.id)))
        val saved = repo.save(initial, initial.copy(items = base.items + (goal.id to goal), chapters = base.chapters))
        val route = courseWays(repo.list(), goal.id, emptyList())
        assertEquals("数学分析", route.getString("course"))
        assertEquals("一致收敛", route.getJSONArray("need").getString(0))
        assertEquals("换序", route.getJSONArray("via").getString(0))
        assertEquals("逐项积分", route.getJSONArray("via").getString(1))
        repo.save(saved, saved.withItem(second.copy(status = CourseStatus.DONE), "c1"))
        val refreshed = courseWays(repo.list(), goal.title, emptyList())
        assertEquals(0, refreshed.getJSONArray("need").length())
        assertEquals(1, refreshed.getJSONArray("via").length())
        assertEquals(0, courseWays(repo.list(), " ", emptyList()).length())
    }

    @Test fun waysNeverMixNamesakesAcrossCoursesAndReportCycles() {
        val cyclic = base.withItem(one.copy(prereqs = listOf(ItemPrereq(second.id))), "c1")
        val other = base.copy(id = "another", title = "另一本")
        val result = courseWays(listOf(cyclic, other), second.title, emptyList())
        assertTrue(result.getBoolean("cycle"))
        val alternative = result.getJSONArray("alternatives").getJSONObject(0)
        assertEquals("另一本", alternative.getString("course"))
        assertEquals("一致收敛", alternative.getJSONArray("need").getString(0))
        assertFalse(alternative.has("cycle"))
    }

    @Test fun triggerRequiresOptInAndEitherThirtyMinutesIdleOrCharging() {
        val time = 2_000_000L
        assertFalse(shouldOrganize(false, false, true, 1L, time))
        assertFalse(shouldOrganize(true, false, false, 0L, time))
        assertFalse(shouldOrganize(true, true, false, time - 1_799_999, time))
        assertTrue(shouldOrganize(true, false, false, time - 1_800_000, time))
        assertTrue(shouldOrganize(true, true, true, time, time))
        assertFalse(shouldOrganize(false, true, false, 1L, time))
    }
}
