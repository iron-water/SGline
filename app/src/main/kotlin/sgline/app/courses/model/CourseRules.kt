package sgline.app.courses.model

/**
 * Deterministic safety rules for editing and AI-organizing a [Course]:
 * 1. Front-side only: any source marked `side == "back"` is always rejected.
 * 2. Reference whitelist: AI can only cite sources present in [allowedSources] or existing course refs.
 * 3. Lock respect: user-locked `status`/`statusNote`/`wiki` are never overwritten by AI.
 * 4. Structural integrity: strips self-loops, dangling prereqs, duplicate item memberships,
 *    and never lets AI silently drop an item that holds user references.
 */
object CourseRules {
    fun sanitize(course: Course): Course {
        val validItemIds = course.items.keys
        val cleanedItems = linkedMapOf<String, CourseItem>()
        for ((id, item) in course.items) {
            val prereqs = item.prereqs
                .filter { it.id != id && it.id in validItemIds }
                .distinctBy { it.id }
            val refs = item.refs.distinctBy { "${it.src}|${it.tag.wire}|${it.quote}" }
            cleanedItems[id] = item.copy(id = id, prereqs = prereqs, refs = refs)
        }

        val uniqueChapters = course.chapters.distinctBy { it.id }
        val validChapterIds = uniqueChapters.map { it.id }.toSet()
        val assigned = mutableSetOf<String>()
        val cleanedChapters = uniqueChapters.sortedBy { it.order }.mapIndexed { idx, ch ->
            val items = ch.items.filter { it in validItemIds && assigned.add(it) }
            val prereqs = ch.prereqs.filter { it != ch.id && it in validChapterIds }.distinct()
            ch.copy(order = idx, prereqs = prereqs, items = items)
        }.toMutableList()

        val orphans = cleanedItems.keys.filter { it !in assigned }
        if (orphans.isNotEmpty()) {
            if (cleanedChapters.isEmpty()) {
                cleanedChapters += CourseChapter(
                    id = "ch-general",
                    title = "未分章",
                    order = 0,
                    items = orphans,
                )
            } else {
                val first = cleanedChapters.first()
                cleanedChapters[0] = first.copy(items = first.items + orphans)
            }
        }
        return course.copy(chapters = cleanedChapters, items = cleanedItems)
    }

    /** Merge an AI-proposed [proposed] course state onto [current] while honoring locks and source whitelist. */
    fun applyAiUpdate(
        current: Course,
        proposed: Course,
        allowedSources: Map<String, SourceMeta>,
        now: Long,
    ): PatchResult {
        val backSrcs = allowedSources.filterValues { it.side == "back" }.keys
        val frontAllowed = allowedSources.filterValues { it.side != "back" }
        val existingRefsBySrc = current.items.values.flatMap { it.refs }.associateBy { it.src }
        var rejectedRefs = 0
        var skippedLocked = 0

        val mergedItems = linkedMapOf<String, CourseItem>()
        for ((id, oldItem) in current.items) {
            val newItem = proposed.items[id]
            val cleanOldRefs = oldItem.refs.filterNot { it.src in backSrcs }
            rejectedRefs += oldItem.refs.size - cleanOldRefs.size
            if (newItem == null) {
                // Keep items that carry user evidence even if AI omitted them.
                if (cleanOldRefs.any { it.by == RefAuthor.ME } || oldItem.statusLocked || oldItem.wikiLocked) {
                    mergedItems[id] = oldItem.copy(refs = cleanOldRefs)
                }
                continue
            }
            val (verifiedRefs, bad) = filterRefs(newItem.refs, frontAllowed, backSrcs, existingRefsBySrc)
            rejectedRefs += bad
            val status = if (oldItem.statusLocked) {
                if (newItem.status != oldItem.status) skippedLocked++
                oldItem.status
            } else newItem.status
            val statusNote = if (oldItem.statusLocked) {
                if (newItem.statusNote != oldItem.statusNote) skippedLocked++
                oldItem.statusNote
            } else newItem.statusNote
            val wiki = if (oldItem.wikiLocked) {
                if (newItem.wiki != oldItem.wiki) skippedLocked++
                oldItem.wiki
            } else newItem.wiki
            val combinedRefs = (cleanOldRefs + verifiedRefs)
                .distinctBy { "${it.src}|${it.tag.wire}|${it.quote}" }
            mergedItems[id] = oldItem.copy(
                title = if (oldItem.wikiLocked || oldItem.statusLocked) oldItem.title else newItem.title.ifBlank { oldItem.title },
                prereqs = newItem.prereqs,
                status = status,
                statusNote = statusNote,
                wiki = wiki,
                refs = combinedRefs,
            )
        }
        for ((id, newItem) in proposed.items) {
            if (id in mergedItems) continue
            val (verifiedRefs, bad) = filterRefs(newItem.refs, frontAllowed, backSrcs, existingRefsBySrc)
            rejectedRefs += bad
            mergedItems[id] = newItem.copy(
                statusLocked = false,
                wikiLocked = false,
                refs = verifiedRefs,
            )
        }

        val oldChapters = current.chapters.associateBy { it.id }
        val mergedChapters = mutableListOf<CourseChapter>()
        for (newCh in proposed.chapters) {
            val oldCh = oldChapters[newCh.id]
            if (oldCh == null) {
                mergedChapters += newCh.copy(statusLocked = false)
            } else {
                val status = if (oldCh.statusLocked) {
                    if (newCh.status != oldCh.status) skippedLocked++
                    oldCh.status
                } else newCh.status
                val statusNote = if (oldCh.statusLocked) {
                    if (newCh.statusNote != oldCh.statusNote) skippedLocked++
                    oldCh.statusNote
                } else newCh.statusNote
                mergedChapters += oldCh.copy(
                    title = if (oldCh.statusLocked) oldCh.title else newCh.title.ifBlank { oldCh.title },
                    order = newCh.order,
                    prereqs = newCh.prereqs,
                    status = status,
                    statusNote = statusNote,
                    items = newCh.items,
                )
            }
        }
        val proposedChIds = proposed.chapters.map { it.id }.toSet()
        for (oldCh in current.chapters) {
            if (oldCh.id !in proposedChIds && (oldCh.statusLocked || oldCh.items.any { it in mergedItems })) {
                mergedChapters += oldCh
            }
        }

        val sanitized = sanitize(
            current.copy(
                title = current.title,
                summary = proposed.summary.ifBlank { current.summary },
                updatedAt = now,
                lastOrganizedAt = now,
                chapters = mergedChapters,
                items = mergedItems,
            )
        )
        return PatchResult(sanitized, rejectedRefs = rejectedRefs, skippedLockedFields = skippedLocked)
    }

    /** User edit helpers: automatically lock edited status/wiki fields so AI won't clobber them. */
    fun setChapterStatus(course: Course, chapterId: String, status: CourseStatus, note: String, locked: Boolean = true, now: Long): Course =
        course.copy(
            updatedAt = now,
            chapters = course.chapters.map {
                if (it.id == chapterId) it.copy(status = status, statusNote = note, statusLocked = locked) else it
            },
        )

    fun setItemStatus(course: Course, itemId: String, status: CourseStatus, note: String, locked: Boolean = true, now: Long): Course {
        val item = course.items[itemId] ?: return course
        return course.copy(
            updatedAt = now,
            items = course.items + (itemId to item.copy(status = status, statusNote = note, statusLocked = locked)),
        )
    }

    fun setItemWiki(course: Course, itemId: String, wiki: String, locked: Boolean = true, now: Long): Course {
        val item = course.items[itemId] ?: return course
        return course.copy(
            updatedAt = now,
            items = course.items + (itemId to item.copy(wiki = wiki, wikiLocked = locked)),
        )
    }

    private fun filterRefs(
        refs: List<CourseRef>,
        frontAllowed: Map<String, SourceMeta>,
        backSrcs: Set<String>,
        existingRefsBySrc: Map<String, CourseRef>,
    ): Pair<List<CourseRef>, Int> {
        val kept = mutableListOf<CourseRef>()
        var rejected = 0
        for (ref in refs) {
            if (ref.src in backSrcs) {
                rejected++
                continue
            }
            val meta = frontAllowed[ref.src]
            val existing = existingRefsBySrc[ref.src]
            when {
                meta != null -> kept += ref.copy(by = meta.by)
                existing != null -> kept += ref.copy(
                    by = existing.by,
                    crop = existing.crop.ifEmpty { ref.crop },
                )
                else -> rejected++
            }
        }
        return kept to rejected
    }
}
