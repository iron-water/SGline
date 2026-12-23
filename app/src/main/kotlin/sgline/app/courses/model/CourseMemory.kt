package sgline.app.courses.model

/**
 * Single-source memory projection for live writing dialogue (replaces `memory-<device>.jsonl`).
 * Produces compact append-only context text without modifying prompt prefixes.
 */
object CourseMemory {
    fun forDialogue(courses: List<Course>, query: String, limit: Int = 5): String {
        if (courses.isEmpty() || limit <= 0) return ""
        val needle = query.trim().lowercase()
        val scored = mutableListOf<Pair<Int, String>>()
        for (course in courses) {
            for (item in course.items.values) {
                val hayTitle = item.title.lowercase()
                val hayWiki = item.wiki.lowercase()
                val hit = needle.isNotEmpty() && (hayTitle.contains(needle) || hayWiki.contains(needle))
                val weak = item.status == CourseStatus.WEAK
                if (!hit && !weak) continue
                val score = (if (hit && hayTitle.contains(needle)) 100 else if (hit) 60 else 0) +
                    (if (weak) 30 else 0) +
                    item.refs.count { it.tag == RefTag.WRONG }
                val line = buildString {
                    append("- [").append(course.title).append(" / ").append(item.title)
                    append(" | ").append(item.status.label).append("] ")
                    if (item.statusNote.isNotBlank()) append(item.statusNote).append("。")
                    val wrong = item.refs.lastOrNull { it.tag == RefTag.WRONG && it.by != RefAuthor.AI && it.quote.isNotBlank() }
                    if (wrong != null) append(" 曾错：").append(wrong.quote)
                    else if (item.wiki.isNotBlank()) append(" 摘要：").append(item.wiki.lineSequence().first().take(120))
                }
                scored += score to line
            }
        }
        return scored.sortedByDescending { it.first }
            .take(limit)
            .joinToString("\n") { it.second }
    }
}
