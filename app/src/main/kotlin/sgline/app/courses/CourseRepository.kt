package sgline.app.courses

import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import sgline.app.courses.model.Course
import sgline.app.courses.model.CourseChapter
import sgline.app.courses.model.CourseCodec
import sgline.app.courses.model.CourseItem
import sgline.app.courses.model.CourseRules
import sgline.app.courses.model.CourseStore

/** UI and workers share the same compare-and-write boundary. Never hold it across a model call. */
internal class CourseRepository(private val root: File, private val now: () -> Long = System::currentTimeMillis) {
    private val store = CourseStore(root, clock = now)

    fun list(): List<Course> = synchronized(lock) {
        val courses = store.list()
        if (courses.any { it.id == Course.INBOX_ID }) courses else courses + Course.inbox()
    }

    fun create(title: String, summary: String = ""): Course = synchronized(lock) {
        require(title.isNotBlank()) { "请输入课程名称" }
        val course = Course(id = newCourseId(), title = title.trim(), summary = summary, updatedAt = now())
        store.save(course).also { notifyChanges() }
    }

    fun save(before: Course, edited: Course): Course = synchronized(lock) {
        require(edited.id == before.id && edited.title.isNotBlank())
        require(before.id != Course.INBOX_ID || edited.title == Course.INBOX_TITLE)
        checkCurrent(before)
        val next = CourseRules.sanitize(edited)
        if (next == before) return@synchronized before
        store.save(next.copy(updatedAt = nextTime(before)), snapshotBefore = true).also { notifyChanges() }
    }

    fun publish(before: Course, result: Course): Course = synchronized(lock) {
        require(before.id == result.id)
        checkCurrent(before)
        val time = nextTime(before)
        store.save(result.copy(updatedAt = time, lastOrganizedAt = time), snapshotBefore = true)
            .also { notifyChanges() }
    }

    fun delete(course: Course) = synchronized(lock) {
        require(course.id != Course.INBOX_ID) { "未归类不能删除" }
        checkCurrent(course)
        store.delete(course.id)
        notifyChanges()
    }

    fun history(id: String) = synchronized(lock) { store.snapshots(id) }

    /** Deleted courses have no entry in list(). Their latest snapshot supplies the original title. */
    fun deleted(): List<Course> = synchronized(lock) {
        File(root, ".history").listFiles().orEmpty().mapNotNull { dir ->
            if (!dir.isDirectory || File(root, "${dir.name}.json").exists()) return@mapNotNull null
            runCatching {
                val snap = store.snapshots(dir.name).first()
                CourseCodec.decode(File(dir, snap.name).readText()).takeIf { it.id == dir.name }
            }.getOrNull()
        }.sortedByDescending { it.updatedAt }
    }

    fun rollback(course: Course, name: String, deleted: Boolean = false): Course = synchronized(lock) {
        if (deleted) check(store.load(course.id) == null) { "课程已经恢复，请刷新" }
        else checkCurrent(course)
        require(store.snapshots(course.id).any { it.name == name }) { "快照已过期" }
        store.rollback(course.id, name).also { notifyChanges() }
    }

    /** Write the receiving course first. Even a process death between writes can only duplicate the item. */
    fun move(source: Course, itemId: String, target: Course, chapterId: String?): Course = synchronized(lock) {
        require(source.id != target.id)
        checkCurrent(source)
        checkCurrent(target)
        val item = source.items.getValue(itemId)
        require(itemId !in target.items) { "目标课程已有此条目" }
        val destination = target.withItem(item.copy(prereqs = emptyList()), chapterId)
        val saved = store.save(destination.copy(updatedAt = nextTime(target)))
        try {
            store.save(source.copy(items = source.items - itemId, updatedAt = nextTime(source)))
        } catch (error: Exception) {
            // The original item is intact. Restore the target where possible, retaining both snapshots.
            try { store.save(target) } catch (restoreError: Exception) { error.addSuppressed(restoreError) }
            throw error
        } finally {
            notifyChanges()
        }
        saved
    }

    private fun nextTime(course: Course) = maxOf(now(), course.updatedAt + 1)

    private fun checkCurrent(expected: Course) {
        val actual = store.load(expected.id) ?: if (expected.id == Course.INBOX_ID) Course.inbox() else null
        if (actual != expected) throw IOException("课程已在其他位置更新，请刷新后重试")
    }

    private companion object {
        val lock = Any()
        fun notifyChanges() { revisions.value++ }
    }
}

private val revisions = MutableStateFlow(0L)
internal val courseRevisions = revisions.asStateFlow()
internal fun newCourseId(): String = UUID.randomUUID().toString()

internal fun Course.withChapter(chapter: CourseChapter, position: Int): Course {
    val remaining = chapters.filterNot { it.id == chapter.id }.toMutableList()
    remaining.add(position.coerceIn(0, remaining.size), chapter)
    return copy(chapters = remaining.mapIndexed { index, entry -> entry.copy(order = index) })
}

/** Moving an item must remove its earlier membership before sanitize picks the first occurrence. */
internal fun Course.withItem(item: CourseItem, chapterId: String?, position: Int? = null): Course {
    val chapters = chapters.ifEmpty { listOf(CourseChapter(newCourseId(), "未分章")) }
    val destination = chapterId ?: chapters.first().id
    require(chapters.any { it.id == destination }) { "目标章节不存在" }
    return copy(items = items + (item.id to item), chapters = chapters.map { chapter ->
        val ids = (chapter.items - item.id).toMutableList()
        if (chapter.id == destination) {
            val old = chapter.items.indexOf(item.id).takeIf { it >= 0 }
            ids.add((position ?: old ?: ids.size).coerceIn(0, ids.size), item.id)
        }
        chapter.copy(items = ids)
    })
}
