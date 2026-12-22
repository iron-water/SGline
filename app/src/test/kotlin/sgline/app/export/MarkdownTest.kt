package sgline.app.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Pt
import sgline.scene.QA
import sgline.scene.Side
import sgline.scene.Stroke

class MarkdownTest {
    @Test fun pagesAndSeamsDegradeToReadableMarkdown() {
        val page = Page(listOf(
            obj("choice", """{"question":"Which one?","options":["Alpha",{"label":"Beta"}],"selected":1}""", y = 5f, seam = 20f),
            obj("formula", "x^2 + y^2 = r^2", y = 30f),
            obj("image", "asset-abc.png", y = 20f),
            obj("text", "**Introduction**", y = 10f),
            obj("fill", """{"text":"The value is","value":"42"}""", y = 6f, seam = 20f),
            obj("steps", """{"steps":["Set up","Solve"]}""", y = 8f, seam = 20f),
            obj("mindmap", """{"nodes":[{"name":"Algebra"},{"name":"Geometry"}]}""", y = 10f, seam = 20f),
            obj("plot", """{"near":"L17","expr":"x^20","x":[0,1]}""", y = 12f, seam = 20f),
        ))
        val markdown = Export.markdown(listOf(page, Page(listOf(obj("text", "Next page")))), "Group theory")

        assertTrue(markdown.startsWith("# Group theory\n\n## 第 1 页"))
        assertTrue(markdown.indexOf("Introduction") < markdown.indexOf("![图片](assets/asset-abc.png)"))
        assertTrue(markdown.contains("\$\$\nx^2 + y^2 = r^2\n\$\$"))
        assertTrue(markdown.indexOf("x^2") < markdown.indexOf("### 纸缝附页"))
        assertTrue(markdown.contains("Which one?\n\n- [ ] Alpha\n- [x] Beta"))
        assertTrue(markdown.contains("The value is\n\n42"))
        assertTrue(markdown.contains("1. Set up\n2. Solve"))
        assertTrue(markdown.contains("- Algebra\n- Geometry"))
        assertTrue(markdown.contains("**函数图**\n\nx^20"))
        assertTrue(markdown.contains("## 第 2 页\n\nNext page"))
    }

    @Test fun backTemporaryAndAnswerHistoryStayOutOfMarkdown() {
        val page = Page(listOf(
            obj("text", "back sentinel").copy(side = Side.BACK),
            obj("text", "temporary sentinel").copy(author = Author.AI, kept = false),
            obj("text", "kept answer").copy(author = Author.AI, source = "provenance sentinel"),
            obj("image", "../session.jsonl"),
            Stroke("back-stroke", listOf(Pt(1f, 2f)), side = Side.BACK),
            Stroke("temp-stroke", listOf(Pt(1f, 2f)), author = Author.AI, kept = false),
        ), listOf(QA("Q1", "L1", "session sentinel")))
        val markdown = Export.markdown(listOf(page), "Notebook")

        assertTrue(markdown.contains("kept answer"))
        assertTrue(markdown.contains("[图片不可用]"))
        assertFalse(markdown.contains("sentinel"))
        assertFalse(markdown.contains("session.jsonl"))
        assertFalse(markdown.contains("手写笔迹"))
    }

    private fun obj(kind: String, body: String, y: Float = 0f, seam: Float? = null) =
        Obj(kind, kind, Box(5f, y, 35f, y + 16f), body, seam = seam)
}
