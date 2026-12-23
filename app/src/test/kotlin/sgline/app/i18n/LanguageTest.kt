package sgline.app.i18n

import java.lang.reflect.Modifier
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import sgline.app.courses.*
import sgline.app.courses.model.*
import sgline.app.custom.counterDefinition
import sgline.app.disk.DiskModel
import sgline.app.editor.DrawerPage
import sgline.app.graphs.Graphs
import sgline.app.notes.SearchModel
import sgline.app.quiz.Quiz

class LanguageTest {
    private val zh = UiLanguage.Chinese
    private val en = UiLanguage.English
    private val han = Regex("[一-龥]")

    @Test fun languageTagsAreStableAcrossPreferenceReloads() {
        assertEquals(zh, UiLanguage.fromTag(null))
        assertEquals(zh, UiLanguage.fromTag("unknown"))
        assertEquals(zh, UiLanguage.fromTag("zh-Hans"))
        assertEquals(en, UiLanguage.fromTag("en"))
        for (language in UiLanguage.entries) assertEquals(language, UiLanguage.fromTag(language.tag))
    }

    @Test fun allStaticCaptionsArePopulatedAndEnglishDoesNotLeakChinese() {
        val labels = UiLanguage::class.java.declaredMethods.filter {
            it.name.startsWith("get") && it.returnType == String::class.java && it.parameterCount == 0 &&
                Modifier.isPublic(it.modifiers)
        }
        assertTrue(labels.size > 300)
        for (getter in labels) {
            val english = getter.invoke(en) as String
            val chinese = getter.invoke(zh) as String
            assertTrue(getter.name, english.isNotBlank() && chinese.isNotBlank())
            assertFalse("${getter.name} = $english", han.containsMatchIn(english))
        }
    }

    @Test fun navigationAndRadialActionsSurviveSwitching() {
        assertEquals(listOf("页面", "目录", "笔记本", "搜索", "问答", "更多"), DrawerPage.entries.map { it.label(zh) })
        assertEquals(listOf("Pages", "Outline", "Notebooks", "Search", "Q&A", "More"), DrawerPage.entries.map { it.label(en) })
        assertEquals("新的一页", zh.newPage)
        for ((before, after) in DiskModel.groups(zh).zip(DiskModel.groups(en))) {
            assertEquals(before.id, after.id)
            assertEquals(before.choices.map { it.action to it.slot }, after.choices.map { it.action to it.slot })
            assertTrue(after.choices.none { han.containsMatchIn(it.label) || han.containsMatchIn(it.centerName) })
        }
    }

    @Test fun interfaceChangesDoNotTranslateNotesOrChangeCourseData() {
        val title = "數學與物理 · 文獻 2"
        assertEquals("$title, page 5", SearchModel.from(title, 5, en))
        assertEquals("$title，第 5 页", SearchModel.from(title, 5, zh))
        assertEquals("Unsorted", Course.inbox().displayTitle(en))
        val course = Course(id = "custom", title = title, items = mapOf("e" to CourseItem("e", title, status = CourseStatus.DONE)))
        val original = CourseCodec.encode(course)
        val chapter = CourseChapter("one", title, items = listOf("e"))
        assertEquals(title, course.displayTitle(en))
        assertEquals("Mastered", chapter.displayStatus(course).label(en))
        assertEquals(CourseStatus.TODO, chapter.copy(statusLocked = true).displayStatus(course))
        assertEquals(original, CourseCodec.encode(course))
        for (status in CourseStatus.entries) {
            assertEquals(status.label, status.label(zh))
            assertFalse(han.containsMatchIn(status.label(en)))
            assertEquals(status, CourseStatus.fromWire(status.wire))
        }
    }

    @Test fun newExamplesUseTheUiLanguageAndKeepTheirWireFormat() {
        for (kind in listOf("choice", "steps", "fill")) {
            val enData = Quiz.sample(kind, en)
            val zhData = Quiz.sample(kind, zh)
            assertFalse(han.containsMatchIn(enData))
            assertTrue(han.containsMatchIn(zhData))
            assertEquals(JSONObject(zhData).keys().asSequence().toSet(), JSONObject(enData).keys().asSequence().toSet())
        }
        assertFalse(han.containsMatchIn(Graphs.sample("mindmap", en)))
        assertTrue(Graphs.sample("mindmap", zh).contains("函数列极限"))
        assertFalse(han.containsMatchIn(counterDefinition(en).encode()))
        assertTrue(counterDefinition(zh).encode().contains("当前计数"))
    }

    @Test fun unexpectedBackendMessagesAreNeverDisplayed() {
        for (ui in UiLanguage.entries) {
            assertEquals(ui.failed, ui.problem(IllegalStateException("private server payload"), ui.failed))
            for (notice in listOf(ui.frontFirst, ui.pageChanged, ui.exitReplayError, ui.noSource, ui.emptyReview)) {
                assertEquals(notice, ui.problem(IllegalStateException(notice), ui.failed))
            }
            assertEquals(ui.saveFailed, ui.problem(IllegalStateException("存檔失敗，請釋放空間後重試"), ui.operationFailed))
        }
    }
}
