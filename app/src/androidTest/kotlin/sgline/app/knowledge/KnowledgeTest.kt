package sgline.app.knowledge

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import sgline.app.learn.LearnModel
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Pt
import sgline.scene.Side
import sgline.scene.Stroke
import java.io.File

@RunWith(AndroidJUnit4::class)
class KnowledgeTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val temporary = TemporaryFolder(File(context.cacheDir, "starry-tests").apply { mkdirs() })

    @Test fun bundledStarryProvidesSourcesAndWaysWithoutSimulatedMastery() {
        val knowledge = Knowledge(context, temporary.newFolder())
        val state = knowledge.state()
        val graph = state.getJSONObject("graph")
        val sources = state.getJSONObject("sources")
        assertEquals(0, state.getInt("bad"))
        assertTrue(state.getJSONObject("chapterMembers").getJSONArray("n-ch").length() > 0)
        val catalog = LearnModel.catalog(LearnModel.parse(state))
        val course = catalog.courses.first { it.chapters.any { chapter -> chapter.id == "n-ch" } }
        assertTrue(course.cells.any { it.id == "p-int" })
        assertEquals(state.getJSONObject("chapterMembers").getJSONArray("n-ch").length(), course.total)
        assertEquals(0, course.seen)
        assertEquals(0, graph.getJSONObject("p-int").getInt("level"))
        assertTrue(sources.getJSONObject("art-int").getBoolean("sample"))
        assertFalse(sources.getJSONObject("art-int").has("book"))
        assertFalse(sources.has("pad-back"))
        assertEquals(0, knowledge.remember().length())
        val ways = knowledge.ways("可逐项积分", JSONArray(listOf("每项连续", "闭区间")))
        assertEquals("一致收敛", ways.getJSONObject(0).getJSONArray("need").getString(0))
    }

    @Test fun realEvidenceSurvivesReloadAndCanBeWithdrawn() {
        val dir = temporary.newFolder()
        val knowledge = Knowledge(context, dir)
        val front = Stroke("S1", listOf(Pt(2f, 3f)), line = "L1")
        val paper = listOf(front, front.copy(id = "S2"), front.copy(id = "S3", line = "back", side = Side.BACK),
            front.copy(id = "S4", line = "ai", author = Author.AI), front.copy(id = "S5", line = "temp", kept = false))
        knowledge.record("book-7", 3, paper, "p-int", "wrong:1")

        val reopened = Knowledge(context, dir)
        val state = reopened.state()
        val topic = state.getJSONObject("graph").getJSONObject("p-int")
        val spots = topic.getJSONArray("spots")
        assertEquals(1, spots.length())
        assertTrue(topic.getJSONArray("conds").getJSONObject(1).getBoolean("wrong"))
        val spot = spots.getJSONObject(0)
        val source = state.getJSONObject("sources").getJSONObject(spot.getString("raw"))
        assertEquals("book-7", source.getString("book"))
        assertEquals(3, source.getInt("number"))
        assertEquals("L1", source.getString("itemId"))
        assertFalse(source.has("points"))
        assertThrows(IllegalArgumentException::class.java) {
            reopened.record("book-7", 3, paper, "p-int", "wrong:99")
        }
        assertEquals(1, reopened.state().getJSONObject("graph").getJSONObject("p-int").getJSONArray("spots").length())

        reopened.update("p-int", "mastered", "1")
        val proven = reopened.state().getJSONObject("graph").getJSONObject("p-int")
        assertEquals(4, proven.getInt("level"))
        assertFalse(proven.getBoolean("wrong"))
        val proof = proven.getJSONArray("spots").getJSONObject(1)
        reopened.update(proof.getString("id"), "undo", "")
        assertTrue(reopened.state().getJSONObject("graph").getJSONObject("p-int").getBoolean("wrong"))
        reopened.update(spot.getString("id"), "undo", "")
        assertEquals(0, reopened.remember().length())
        assertTrue(reopened.state().getJSONObject("sources").has(spot.getString("raw")))
    }

    @Test fun unclassifiedTopicAndEditableMemoryKeepTheirOriginalEvidence() {
        val dir = temporary.newFolder()
        val knowledge = Knowledge(context, dir)
        val original = Obj("T2", "text", Box(1f, 2f, 22f, 12f), "原稿文字")
        val title = "怎麼用 \"x\" 和 \\n？"
        knowledge.record("b9", 1, listOf(original), title, "asked")
        val memory = knowledge.remember().getJSONObject(0)
        val node = memory.getString("node")
        val id = memory.getString("id")
        assertEquals(title, memory.getString("name"))
        knowledge.update(node, "rename", "我的問題")
        knowledge.update(id, "rename", "我的摘要\n下一行")
        knowledge.update(id, "delete", "")
        assertEquals(0, knowledge.remember().length())

        val reopened = Knowledge(context, dir)
        reopened.update(id, "undo", "")
        val edited = reopened.remember().getJSONObject(0)
        assertEquals("我的摘要\n下一行", edited.getString("text"))
        assertEquals("我的問題", edited.getString("name"))
        val source = edited.getJSONArray("evidence").getJSONObject(0).getString("raw")
        assertEquals("T2", reopened.state().getJSONObject("sources").getJSONObject(source).getString("itemId"))
    }
}
