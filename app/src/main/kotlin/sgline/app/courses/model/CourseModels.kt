package sgline.app.courses.model

/** Mastery state for a course chapter or item. Only 4 intuitive states; AI proposes, user locks. */
enum class CourseStatus(val wire: String, val label: String) {
    TODO("todo", "未开始"),
    LEARNING("learning", "学习中"),
    WEAK("weak", "薄弱/常错"),
    DONE("done", "已掌握");

    companion object {
        fun fromWire(value: String?): CourseStatus =
            entries.firstOrNull { it.wire == value } ?: TODO
    }
}

/** Lightweight visual group tag for references inside an item Wiki. Does not drive a state machine. */
enum class RefTag(val wire: String, val label: String) {
    DEF("def", "定义"),
    EXAMPLE("example", "例子"),
    WRONG("wrong", "错题"),
    QA("qa", "问答"),
    NOTE("note", "笔记");

    companion object {
        fun fromWire(value: String?): RefTag =
            entries.firstOrNull { it.wire == value } ?: NOTE
    }
}

/** Origin speaker of a reference excerpt so AI text never masquerades as the user's own understanding. */
enum class RefAuthor(val wire: String, val label: String) {
    ME("me", "我"),
    ARTICLE("article", "原文"),
    AI("ai", "AI");

    companion object {
        fun fromWire(value: String?): RefAuthor =
            entries.firstOrNull { it.wire == value } ?: ME
    }
}

/** Directed prerequisite edge between items, optionally carrying a short human-readable reason. */
data class ItemPrereq(val id: String, val why: String = "")

/** Verified pointer back to a real front-side source record (notebook item or reading passage). */
data class CourseRef(
    val id: String,
    val src: String,
    val tag: RefTag = RefTag.NOTE,
    val by: RefAuthor = RefAuthor.ME,
    val quote: String = "",
    val crop: String = "",
    val at: Long = 0L,
)

/** Editable chapter inside a [Course]. */
data class CourseChapter(
    val id: String,
    val title: String,
    val order: Int = 0,
    val prereqs: List<String> = emptyList(),
    val status: CourseStatus = CourseStatus.TODO,
    val statusNote: String = "",
    val statusLocked: Boolean = false,
    val items: List<String> = emptyList(),
)

/** Editable knowledge item inside a [Course] (merges the former topic, Wiki, and AI memory node). */
data class CourseItem(
    val id: String,
    val title: String,
    val prereqs: List<ItemPrereq> = emptyList(),
    val status: CourseStatus = CourseStatus.TODO,
    val statusNote: String = "",
    val statusLocked: Boolean = false,
    val wiki: String = "",
    val wikiLocked: Boolean = false,
    val refs: List<CourseRef> = emptyList(),
)

/** Top-level editable knowledge document derived from notebooks and optional reading passages. */
data class Course(
    val schemaVersion: Int = SCHEMA_VERSION,
    val id: String,
    val title: String,
    val summary: String = "",
    val updatedAt: Long = 0L,
    val lastOrganizedAt: Long = 0L,
    val chapters: List<CourseChapter> = emptyList(),
    val items: Map<String, CourseItem> = emptyMap(),
) {
    companion object {
        const val SCHEMA_VERSION = 2
        const val INBOX_ID = "inbox"
        const val INBOX_TITLE = "未归类"

        fun inbox(now: Long = 0L): Course = Course(
            id = INBOX_ID,
            title = INBOX_TITLE,
            summary = "尚未归入具体课程的散记与问题",
            updatedAt = now,
        )
    }
}

/** Source record metadata supplied to [CourseRules] for whitelist and back-side filtering. */
data class SourceMeta(val src: String, val side: String = "front", val by: RefAuthor = RefAuthor.ME)

/** Result of applying an AI patch to a [Course]. */
data class PatchResult(
    val course: Course,
    val rejectedRefs: Int = 0,
    val skippedLockedFields: Int = 0,
)

/** Snapshot entry for rollback UI. */
data class CourseSnapshot(val name: String, val savedAt: Long, val bytes: Long)
