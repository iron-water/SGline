package sgline.app.courses.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

private fun fixture(name: String) = JSONObject(checkNotNull(CourseReplayTest::class.java
    .getResourceAsStream("/replay/$name.json")).bufferedReader().use { it.readText() })

/** Synthetic data only. These tests run the shipping codec and merge rules, not the fixture generator. */
@RunWith(Parameterized::class)
class CourseReplayTest(private val name: String, private val input: JSONObject) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> {
            val cases = fixture("adversarial-cases").getJSONArray("cases")
            return List(cases.length()) { index ->
                val row = cases.getJSONObject(index)
                arrayOf(row.getString("id"), row)
            }
        }
    }

    @Test fun checkEveryExpectedField() {
        val before = CourseCodec.fromJson(input.getJSONObject("current"))
        val outcome = when (input.getString("operation")) {
            "sanitize" -> PatchResult(CourseRules.sanitize(before))
            "applyAiUpdate" -> {
                val allowed = input.getJSONObject("allowedSources")
                val sources = allowed.keys().asSequence().associateWith { src ->
                    val meta = allowed.getJSONObject(src)
                    SourceMeta(src, meta.getString("side"), RefAuthor.fromWire(meta.getString("by")))
                }
                CourseRules.applyAiUpdate(before, CourseCodec.fromJson(input.getJSONObject("proposed")),
                    sources, input.getLong("now"))
            }
            else -> error(name)
        }
        val course = outcome.course
        assertEquals(course, CourseRules.sanitize(course))
        val chapters = course.chapters.associateBy { it.id }
        val items = course.items
        val refs = items.values.flatMap { it.refs }.groupBy { it.src }
        fun asValue(value: Any): Any = if (value is JSONArray) List(value.length(), value::getString) else value
        val expectations = input.getJSONObject("expect")
        for (field in expectations.keys()) {
            val expected = asValue(expectations.get(field))
            fun checkEntries(value: (String) -> Any) {
                val fields = expected as JSONObject
                for (id in fields.keys()) assertEquals("$field $id", asValue(fields.get(id)), value(id))
            }
            when (field) {
                "rejectedRefs" -> assertEquals(expected, outcome.rejectedRefs)
                "skippedLockedFields" -> assertEquals(expected, outcome.skippedLockedFields)
                "keptItemIds" -> assertEquals((expected as List<*>).toSet(), items.keys)
                "droppedItemIds" -> assertTrue((expected as List<*>).none { it.toString() in items })
                "forbiddenRefSrcs" -> assertTrue((expected as List<*>).none { it.toString() in refs })
                "chapterOrderIds" -> assertEquals(expected, course.chapters.map { it.id })
                "chapterTitle" -> checkEntries { chapters.getValue(it).title }
                "chapterStatus" -> checkEntries { chapters.getValue(it).status.wire }
                "chapterStatusNote" -> checkEntries { chapters.getValue(it).statusNote }
                "chapterStatusLocked" -> checkEntries { chapters.getValue(it).statusLocked }
                "chapterPrereqs" -> checkEntries { chapters.getValue(it).prereqs }
                "chapterItems" -> checkEntries { chapters.getValue(it).items }
                "itemTitle" -> checkEntries { items.getValue(it).title }
                "itemStatus" -> checkEntries { items.getValue(it).status.wire }
                "itemStatusNote" -> checkEntries { items.getValue(it).statusNote }
                "itemStatusLocked" -> checkEntries { items.getValue(it).statusLocked }
                "itemWiki" -> checkEntries { items.getValue(it).wiki }
                "itemWikiLocked" -> checkEntries { items.getValue(it).wikiLocked }
                "itemPrereqs" -> checkEntries { items.getValue(it).prereqs.map(ItemPrereq::id) }
                "itemRefCount" -> checkEntries { items.getValue(it).refs.size }
                "itemRefSrcs" -> checkEntries { items.getValue(it).refs.map(CourseRef::src) }
                "refAuthorBySrc" -> checkEntries { refs.getValue(it).map { ref -> ref.by.wire }.distinct().single() }
                "refCropBySrc" -> checkEntries { refs.getValue(it).map(CourseRef::crop).distinct().single() }
                else -> error("Missing assertion for $field")
            }
        }
    }
}

class CourseDocumentTest {
    @Test fun linearAlgebra() = roundTrip("linear-algebra")
    @Test fun analysis() = roundTrip("math-analysis")

    @Test fun exactTitleHitsFromEitherCourseOutrankUnrelatedWeakItems() {
        val courses = listOf("math-analysis", "linear-algebra").map { CourseCodec.fromJson(fixture(it)) }
        for (course in courses) {
            val title = course.items.values.first().title
            val line = CourseMemory.forDialogue(courses, title, limit = 1)
            assertTrue(line, line.startsWith("- [${course.title} / $title |"))
            assertEquals(line, CourseMemory.forDialogue(courses.reversed(), title, limit = 1))
        }
    }

    private fun roundTrip(name: String) {
        val course = CourseCodec.fromJson(fixture(name))
        assertEquals(4, course.chapters.size)
        assertEquals(10, course.items.size)
        assertEquals(course, CourseCodec.decode(CourseCodec.encode(course)))
        assertEquals(course, CourseRules.sanitize(course))
        val first = course.items.values.first()
        assertTrue(CourseMemory.forDialogue(listOf(course), first.title, 1).contains(first.title))
        assertTrue(CourseMemory.forDialogue(listOf(course), "").contains(CourseStatus.WEAK.label))
    }
}
