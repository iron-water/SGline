package sgline.app.courses.model

import org.json.JSONArray
import org.json.JSONObject

/** JSON codec for [Course] v2 documents. Pure Kotlin + org.json, zero Android dependency. */
object CourseCodec {
    fun encode(course: Course): String = toJson(course).toString(2)

    fun decode(text: String): Course = fromJson(JSONObject(text))

    fun toJson(course: Course): JSONObject = JSONObject().apply {
        put("schemaVersion", Course.SCHEMA_VERSION)
        put("id", course.id)
        put("title", course.title)
        put("summary", course.summary)
        put("updatedAt", course.updatedAt)
        put("lastOrganizedAt", course.lastOrganizedAt)
        put("chapters", JSONArray().apply {
            course.chapters.sortedBy { it.order }.forEach { ch ->
                put(JSONObject().apply {
                    put("id", ch.id)
                    put("title", ch.title)
                    put("order", ch.order)
                    put("prereqs", JSONArray(ch.prereqs))
                    put("status", ch.status.wire)
                    put("statusNote", ch.statusNote)
                    put("statusLocked", ch.statusLocked)
                    put("items", JSONArray(ch.items))
                })
            }
        })
        put("items", JSONObject().apply {
            course.items.entries.sortedBy { it.key }.forEach { (key, item) ->
                put(key, JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("prereqs", JSONArray().apply {
                        item.prereqs.forEach { edge ->
                            put(JSONObject().put("id", edge.id).apply {
                                if (edge.why.isNotEmpty()) put("why", edge.why)
                            })
                        }
                    })
                    put("status", item.status.wire)
                    put("statusNote", item.statusNote)
                    put("statusLocked", item.statusLocked)
                    put("wiki", item.wiki)
                    put("wikiLocked", item.wikiLocked)
                    put("refs", JSONArray().apply {
                        item.refs.forEach { ref ->
                            put(JSONObject().apply {
                                put("id", ref.id)
                                put("src", ref.src)
                                put("tag", ref.tag.wire)
                                put("by", ref.by.wire)
                                put("quote", ref.quote)
                                put("crop", ref.crop)
                                put("at", ref.at)
                            })
                        }
                    })
                })
            }
        })
    }

    fun fromJson(json: JSONObject): Course {
        val chapters = mutableListOf<CourseChapter>()
        json.optJSONArray("chapters")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isEmpty()) continue
                chapters += CourseChapter(
                    id = id,
                    title = o.optString("title").trim().ifEmpty { id },
                    order = o.optInt("order", i),
                    prereqs = o.optJSONArray("prereqs").toStringList(),
                    status = CourseStatus.fromWire(o.optString("status")),
                    statusNote = o.optString("statusNote"),
                    statusLocked = o.optBoolean("statusLocked", false),
                    items = o.optJSONArray("items").toStringList(),
                )
            }
        }
        val items = linkedMapOf<String, CourseItem>()
        json.optJSONObject("items")?.let { map ->
            for (key in map.keys().asSequence().toList().sorted()) {
                val o = map.optJSONObject(key) ?: continue
                val id = o.optString("id").trim().ifEmpty { key }
                val prereqs = mutableListOf<ItemPrereq>()
                o.optJSONArray("prereqs")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        when (val entry = arr.opt(i)) {
                            is String -> entry.trim().takeIf { it.isNotEmpty() }?.let { prereqs += ItemPrereq(it) }
                            is JSONObject -> entry.optString("id").trim().takeIf { it.isNotEmpty() }?.let {
                                prereqs += ItemPrereq(it, entry.optString("why"))
                            }
                        }
                    }
                }
                val refs = mutableListOf<CourseRef>()
                o.optJSONArray("refs")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val r = arr.optJSONObject(i) ?: continue
                        val src = r.optString("src").trim()
                        if (src.isEmpty()) continue
                        refs += CourseRef(
                            id = r.optString("id").ifEmpty { "r-$i" },
                            src = src,
                            tag = RefTag.fromWire(r.optString("tag")),
                            by = RefAuthor.fromWire(r.optString("by")),
                            quote = r.optString("quote"),
                            crop = r.optString("crop"),
                            at = r.optLong("at", 0L),
                        )
                    }
                }
                items[id] = CourseItem(
                    id = id,
                    title = o.optString("title").trim().ifEmpty { id },
                    prereqs = prereqs,
                    status = CourseStatus.fromWire(o.optString("status")),
                    statusNote = o.optString("statusNote"),
                    statusLocked = o.optBoolean("statusLocked", false),
                    wiki = o.optString("wiki"),
                    wikiLocked = o.optBoolean("wikiLocked", false),
                    refs = refs,
                )
            }
        }
        val id = json.optString("id").trim().ifEmpty { Course.INBOX_ID }
        return Course(
            schemaVersion = Course.SCHEMA_VERSION,
            id = id,
            title = json.optString("title").trim().ifEmpty { id },
            summary = json.optString("summary"),
            updatedAt = json.optLong("updatedAt", 0L),
            lastOrganizedAt = json.optLong("lastOrganizedAt", 0L),
            chapters = chapters.sortedBy { it.order },
            items = items,
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return buildList {
            for (i in 0 until length()) {
                val value = optString(i).trim()
                if (value.isNotEmpty()) add(value)
            }
        }
    }
}
