package sgline.app.courses

import sgline.app.courses.model.Course
import sgline.app.courses.model.CourseChapter
import sgline.app.courses.model.CourseStatus
import sgline.app.courses.model.RefAuthor
import sgline.app.courses.model.RefTag
import sgline.app.i18n.UiLanguage

// Only built-in labels are localized. Never rewrite user titles, imported quotes or wire values.
internal fun Course.displayTitle(ui: UiLanguage) = if (id == Course.INBOX_ID) ui.inbox else title

internal fun Course.displaySummary(ui: UiLanguage) =
    if (id == Course.INBOX_ID && summary == Course.inbox().summary) ui.inboxIntro else summary

internal fun CourseChapter.displayTitle(ui: UiLanguage) =
    if (id == "ch-general" && title == "未分章") ui.unassigned else title

internal fun CourseStatus.label(ui: UiLanguage) = when (this) {
    CourseStatus.TODO -> ui.notStarted
    CourseStatus.LEARNING -> ui.learning
    CourseStatus.WEAK -> ui.weak
    CourseStatus.DONE -> ui.mastered
}

internal fun RefTag.label(ui: UiLanguage) = when (this) {
    RefTag.DEF -> ui.definition
    RefTag.EXAMPLE -> ui.example
    RefTag.WRONG -> ui.mistakes
    RefTag.QA -> ui.answers
    RefTag.NOTE -> ui.note
}

internal fun RefAuthor.label(ui: UiLanguage) = when (this) {
    RefAuthor.ME -> ui.me
    RefAuthor.ARTICLE -> ui.original
    RefAuthor.AI -> "AI"
}

internal fun CourseSource.description(ui: UiLanguage) = quote.ifBlank {
    if (items.firstOrNull() is sgline.scene.Stroke) "${ui.ink} · ${ui.strokes(items.size)}"
    else ui.paperObject(address.target)
}

/** The chapter's manual assessment takes priority over an automatic summary. */
internal fun CourseChapter.displayStatus(course: Course): CourseStatus {
    if (statusLocked || status != CourseStatus.TODO || items.isEmpty()) return status
    val states = items.mapNotNull { course.items[it]?.status }
    return when {
        CourseStatus.WEAK in states -> CourseStatus.WEAK
        states.isNotEmpty() && states.all { it == CourseStatus.DONE } -> CourseStatus.DONE
        states.any { it != CourseStatus.TODO } -> CourseStatus.LEARNING
        else -> status
    }
}
