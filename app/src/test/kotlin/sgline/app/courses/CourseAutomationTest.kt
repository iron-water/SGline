package sgline.app.courses

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sgline.app.courses.model.CourseItem
import sgline.app.courses.model.CourseRef
import sgline.app.library.Library
import sgline.scene.Box
import sgline.scene.Edit
import sgline.scene.Obj
import sgline.scene.Side
import sgline.store.PageLog

class CourseAutomationTest {
    @get:Rule val temp = TemporaryFolder()
    private val repo by lazy { CourseRepository(File(temp.root, "courses")) }
    private val library by lazy { Library(File(temp.root, "notes")) }
    private val course by lazy { repo.create("数学") }
    private val book by lazy { library.create() }
    private val log by lazy { PageLog(library.page(book.id, 1)) }
    private val text = Obj("T1", "text", Box(0f, 0f, 30f, 30f), "允许摘录")
    private val access = object : CourseAccess {
        private val grants = mutableMapOf<String, Set<String>>()
        val offsets = mutableMapOf<String, Int>()
        override fun books(courseId: String) = grants[courseId].orEmpty()
        override fun setBooks(courseId: String, selected: Set<String>) { grants[courseId] = selected }
        override fun progress(courseId: String, book: String, page: Int, version: String) =
            offsets["$courseId/$book/$page/$version"] ?: 0
        override fun record(courseId: String, book: String, page: Int, version: String, count: Int) {
            offsets["$courseId/$book/$page/$version"] = count
        }
    }

    @Test fun unlinkedRevokedOrTrashedNotebooksNeverDispatch() = runBlocking {
        log.append(Edit(put = listOf(text)))
        val other = repo.create("其他")
        access.setBooks(other.id, setOf(book.id))
        organizeLinkedPages(course, repo, library, access, { true }) { _, _ -> error("wrong course") }
        access.setBooks(course.id, setOf(book.id))
        organizeLinkedPages(course, repo, library, access, { false }) { _, _ -> error("no trigger") }
        access.setBooks(course.id, emptySet())
        organizeLinkedPages(course, repo, library, access, { true }) { _, _ -> error("revoked") }
        access.setBooks(course.id, setOf(book.id))
        library.trash(book.id)
        organizeLinkedPages(course, repo, library, access, { true }) { _, _ -> error("trashed") }
        assertTrue(access.offsets.isEmpty())
    }

    @Test fun onlyGrantedStoredFrontReachesModelAndNonGrantedLocalQuotesSurvive() = runBlocking {
        val private = library.create()
        val privateRef = CourseRef("ref", "${private.id}#p1#T1", quote = "不应重发")
        val edited = repo.save(course, course.withItem(CourseItem("a", "条目", refs = listOf(privateRef)), null))
        PageLog(library.page(private.id, 1)).append(Edit(put = listOf(text.copy(body = "未授权笔记"))))
        log.append(Edit(put = listOf(text, text.copy(id = "B", side = Side.BACK, body = "背面草稿"),
            text.copy(id = "skip", kept = false, body = "临时回答"))))
        access.setBooks(course.id, setOf(book.id))
        var calls = 0
        organizeLinkedPages(edited, repo, library, access, { true }) { _, user ->
            calls++
            assertTrue(user.contains("允许摘录"))
            for (excluded in listOf("不应重发", "未授权笔记", private.id, "背面草稿", "临时回答")) {
                assertFalse(user.contains(excluded))
            }
            """{"items":{"a":{"refs":[{"src":"${book.id}#p1#T1"}]}},"summary":"已整理"}"""
        }
        val saved = repo.list().first()
        assertEquals(1, calls)
        assertEquals(listOf("不应重发", "允许摘录"), saved.items.getValue("a").refs.map { it.quote })
        organizeLinkedPages(saved, repo, library, access, { true }) { _, _ -> error("duplicate upload") }
        log.append(Edit(put = listOf(text.copy(body = "页面再次更新"))))
        organizeLinkedPages(saved, repo, library, access, { true }) { _, user ->
            calls++
            assertTrue(user.contains("页面再次更新"))
            """{"summary":"第二轮"}"""
        }
        assertEquals(2, calls)
    }

    @Test fun revocationWhileWaitingOrDuringResponseSuppressesWriteAndProgress() {
        log.append(Edit(put = listOf(text)))
        access.setBooks(course.id, setOf(book.id))
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                organizeLinkedPages(course, repo, library, access, { true }) { _, _ ->
                    access.setBooks(course.id, emptySet())
                    """{"summary":"过时结果"}"""
                }
            }
        }
        assertTrue(access.offsets.isEmpty())
        assertEquals(course, repo.list().first())
        access.setBooks(course.id, setOf(book.id))
        assertThrows(IOException::class.java) {
            runBlocking {
                organizeLinkedPages(course, repo, library, access, { true }) { _, _ -> throw IOException("offline") }
            }
        }
        assertTrue(access.offsets.isEmpty())
    }

    @Test fun largeFrontContinuesNextBatchAndEmptyBackOnlyPagesDoNotSend() = runBlocking {
        access.setBooks(course.id, setOf(book.id))
        log.append(Edit(put = listOf(text.copy(side = Side.BACK))))
        organizeLinkedPages(course, repo, library, access, { true }) { _, _ -> error("back only") }
        log.append(Edit(put = List(67) { text.copy(id = "X$it", body = "行-$it") }))
        val sizes = mutableListOf<Int>()
        repeat(3) {
            organizeLinkedPages(repo.list().first(), repo, library, access, { true }) { _, user ->
                sizes += user.lines().count { it.contains("#p1#X") }
                """{"summary":"已整理"}"""
            }
        }
        assertEquals(listOf(64, 3), sizes)
    }
}
