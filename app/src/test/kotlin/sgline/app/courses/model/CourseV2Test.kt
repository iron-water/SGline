package sgline.app.courses.model

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseV2Test {
    @Test
    fun `codec round trips editable course without losing fields`() {
        val original = Course(
            id = "math-analysis",
            title = "数学分析",
            summary = "正在复习函数项级数",
            updatedAt = 1000L,
            lastOrganizedAt = 900L,
            chapters = listOf(
                CourseChapter(
                    id = "ch-1",
                    title = "函数项级数",
                    order = 0,
                    prereqs = listOf("ch-0"),
                    status = CourseStatus.WEAK,
                    statusNote = "常忘检一致收敛",
                    statusLocked = true,
                    items = listOf("i-int"),
                ),
            ),
            items = mapOf(
                "i-int" to CourseItem(
                    id = "i-int",
                    title = "逐项积分定理",
                    prereqs = listOf(ItemPrereq("i-uni", "需要一致收敛")),
                    status = CourseStatus.WEAK,
                    statusNote = "漏检过 2 次",
                    statusLocked = true,
                    wiki = "每项连续 + 一致收敛 ⇒ 可交换积分与求和",
                    wikiLocked = true,
                    refs = listOf(
                        CourseRef(
                            id = "r1",
                            src = "book1#p5#L12",
                            tag = RefTag.WRONG,
                            by = RefAuthor.ME,
                            quote = "直接交换积分与求和",
                            at = 1000L,
                        ),
                    ),
                ),
            ),
        )
        val decoded = CourseCodec.decode(CourseCodec.encode(original))
        assertEquals(original.id, decoded.id)
        assertEquals(original.title, decoded.title)
        assertEquals(original.chapters.single().status, decoded.chapters.single().status)
        assertTrue(decoded.chapters.single().statusLocked)
        assertEquals("每项连续 + 一致收敛 ⇒ 可交换积分与求和", decoded.items.getValue("i-int").wiki)
        assertTrue(decoded.items.getValue("i-int").wikiLocked)
        assertEquals("book1#p5#L12", decoded.items.getValue("i-int").refs.single().src)
    }

    @Test
    fun `ai update respects user locks rejects back side and fabricated sources`() {
        val current = Course(
            id = "calc",
            title = "微积分",
            chapters = listOf(
                CourseChapter("ch1", "级数", 0, status = CourseStatus.WEAK, statusNote = "手改备注", statusLocked = true, items = listOf("i1")),
            ),
            items = mapOf(
                "i1" to CourseItem(
                    id = "i1",
                    title = "一致收敛",
                    status = CourseStatus.DONE,
                    statusNote = "我确定会了",
                    statusLocked = true,
                    wiki = "手写 Wiki",
                    wikiLocked = true,
                    refs = listOf(CourseRef("r0", "book1#p1#L1", RefTag.NOTE, RefAuthor.ME, "原笔迹")),
                ),
            ),
        )
        val proposed = Course(
            id = "calc",
            title = "微积分",
            summary = "已整理",
            chapters = listOf(
                CourseChapter("ch1", "AI 改名", 0, status = CourseStatus.TODO, statusNote = "AI 覆盖", items = listOf("i1", "i2")),
            ),
            items = mapOf(
                "i1" to CourseItem(
                    id = "i1",
                    title = "AI 改标题",
                    status = CourseStatus.TODO,
                    statusNote = "AI 备注",
                    wiki = "AI Wiki",
                    refs = listOf(
                        CourseRef("r-ok", "book1#p2#L3", RefTag.EXAMPLE, RefAuthor.ME, "合法例子"),
                        CourseRef("r-back", "book1#p2#back1", RefTag.NOTE, RefAuthor.ME, "背面草稿"),
                        CourseRef("r-fake", "book9#p99#L9", RefTag.WRONG, RefAuthor.ME, "编造来源"),
                    ),
                ),
                "i2" to CourseItem(
                    id = "i2",
                    title = "Weierstrass 判别法",
                    prereqs = listOf(ItemPrereq("i1", "给出一致收敛"), ItemPrereq("missing"), ItemPrereq("i2")),
                    status = CourseStatus.LEARNING,
                    wiki = "取 Mn >= |fn|",
                ),
            ),
        )
        val allowed = mapOf(
            "book1#p2#L3" to SourceMeta("book1#p2#L3", side = "front", by = RefAuthor.ME),
            "book1#p2#back1" to SourceMeta("book1#p2#back1", side = "back", by = RefAuthor.ME),
        )
        val result = CourseRules.applyAiUpdate(current, proposed, allowed, now = 5000L)
        assertEquals(2, result.rejectedRefs)
        assertTrue(result.skippedLockedFields >= 4)

        val ch = result.course.chapters.single()
        assertEquals(CourseStatus.WEAK, ch.status)
        assertEquals("手改备注", ch.statusNote)
        assertEquals("级数", ch.title)

        val i1 = result.course.items.getValue("i1")
        assertEquals(CourseStatus.DONE, i1.status)
        assertEquals("我确定会了", i1.statusNote)
        assertEquals("手写 Wiki", i1.wiki)
        assertEquals(setOf("book1#p1#L1", "book1#p2#L3"), i1.refs.map { it.src }.toSet())

        val i2 = result.course.items.getValue("i2")
        assertEquals(listOf("i1"), i2.prereqs.map { it.id })
        assertFalse(i2.statusLocked)
    }

    @Test
    fun `store snapshots and rolls back safely`() {
        val dir = Files.createTempDirectory("sgline-course-test").toFile()
        try {
            var clock = 100L
            val store = CourseStore(dir, maxSnapshots = 3) { clock++ }
            val v1 = Course(id = "algebra", title = "线性代数", summary = "第一版", updatedAt = 1L)
            store.save(v1)
            val v2 = v1.copy(summary = "第二版", updatedAt = 2L)
            store.save(v2)
            val snaps = store.snapshots("algebra")
            assertEquals(1, snaps.size)
            val restored = store.rollback("algebra", snaps.first().name)
            assertEquals("第一版", restored.summary)
            assertEquals(2, store.snapshots("algebra").size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `existing refs cannot bypass back side filter or spoof author`() {
        val current = Course(
            id = "calc",
            title = "微积分",
            items = mapOf(
                "i1" to CourseItem(
                    id = "i1",
                    title = "级数",
                    refs = listOf(
                        CourseRef("r-ai", "ai:turn1", RefTag.QA, RefAuthor.AI, "AI 的解释"),
                        CourseRef("r-back", "book1#p1#back9", RefTag.NOTE, RefAuthor.ME, "误存的背面"),
                    ),
                ),
            ),
        )
        val proposed = current.copy(
            items = mapOf(
                "i1" to current.items.getValue("i1").copy(
                    refs = listOf(
                        CourseRef("r-spoof", "ai:turn1", RefTag.EXAMPLE, RefAuthor.ME, "伪造成我写的"),
                        CourseRef("r-back2", "book1#p1#back9", RefTag.NOTE, RefAuthor.ME, "再次引用背面"),
                    ),
                ),
            ),
        )
        val allowed = mapOf("book1#p1#back9" to SourceMeta("book1#p1#back9", side = "back", by = RefAuthor.ME))
        val result = CourseRules.applyAiUpdate(current, proposed, allowed, now = 9000L)
        val refs = result.course.items.getValue("i1").refs
        assertTrue(refs.none { it.src == "book1#p1#back9" })
        assertTrue(refs.filter { it.src == "ai:turn1" }.all { it.by == RefAuthor.AI })
        assertTrue(result.rejectedRefs >= 2)
    }

    @Test
    fun `store snapshots do not collide across instances and reject wrong course id on rollback`() {
        val dir = Files.createTempDirectory("sgline-course-snap").toFile()
        try {
            val s1 = CourseStore(dir, maxSnapshots = 10) { 777L }
            val s2 = CourseStore(dir, maxSnapshots = 10) { 777L }
            val v1 = Course(id = "alpha", title = "A", summary = "v1")
            s1.save(v1)
            s1.save(v1.copy(summary = "v2"))
            s2.save(v1.copy(summary = "v3"))
            assertEquals(2, s1.snapshots("alpha").size)

            val foreignSnap = java.io.File(dir, ".history/alpha/99999999999999-0001-bad.json")
            foreignSnap.writeText(CourseCodec.encode(Course(id = "beta", title = "B")))
            val failed = runCatching { s1.rollback("alpha", foreignSnap.name) }.isFailure
            assertTrue(failed)
            assertEquals(null, s1.load("beta"))
            java.io.File(dir, "other.json").writeText(foreignSnap.readText())
            assertTrue(runCatching { s1.load("other") }.isFailure)
            assertEquals(listOf("alpha"), s1.list().map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `memory projection highlights matching and weak items without sidecar`() {
        val c = Course(
            id = "analysis",
            title = "数学分析",
            items = mapOf(
                "i1" to CourseItem(
                    id = "i1",
                    title = "逐项积分",
                    status = CourseStatus.WEAK,
                    statusNote = "常忘检一致收敛",
                    refs = listOf(CourseRef("r1", "b1#p5#L2", RefTag.WRONG, RefAuthor.ME, "直接换序积分")),
                ),
                "i2" to CourseItem(id = "i2", title = "实数完备性", status = CourseStatus.DONE, wiki = "确界原理"),
            ),
        )
        val text = CourseMemory.forDialogue(listOf(c), "逐项积分")
        assertTrue(text.contains("逐项积分"))
        assertTrue(text.contains("直接换序积分"))
        assertFalse(text.contains("实数完备性"))
    }
}
