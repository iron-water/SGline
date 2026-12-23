package sgline.app.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.app.i18n.UiLanguage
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

    @Test fun fillExportsEveryBlankHintAndAnswer() {
        val answered = obj("fill",
            """{"question":"若 ${'$'}\\sin x=\\frac{1}{2}${'$'} 且 ${'$'}0<x<\\frac{\\pi}{2}${'$'}，則 ${'$'}x=${'$'} ___。","blanks":["弧度"],"answers":["π/6"],"active":0}""",
            y = 10f)
        val unanswered = obj("fill", """{"question":"若 ${'$'}x=${'$'} ___。","blanks":["弧度"]}""", y = 20f)
        val two = obj("fill", """{"question":"先 ___ 再 ___","blanks":["甲","乙"],"answers":["第一",""]}""", y = 30f)

        val markdown = Export.markdown(listOf(Page(listOf(answered, unanswered, two))), "Notebook")

        assertTrue(markdown.contains(
            """若 ${'$'}\sin x=\frac{1}{2}${'$'} 且 ${'$'}0<x<\frac{\pi}{2}${'$'}，則 ${'$'}x=${'$'} ___。"""
        ))
        assertTrue(markdown.contains("1. π/6（提示：弧度）"))
        assertTrue(markdown.contains("1. \\_\\_\\_\\_（弧度）"))
        assertTrue(markdown.contains("1. 第一（提示：甲）\n2. \\_\\_\\_\\_（乙）"))
    }

    @Test fun stepsExportLabelsAndBodiesForObjectAndStringForms() {
        val body = """{"steps":[
            {"label":"提示 1","body":"把 ${'$'}x^n${'$'} 看成指數函數。"},
            {"label":"提示 2"},
            {"body":"直接算"},
            "先求極限"
        ]}"""
        val markdown = Export.markdown(listOf(Page(listOf(obj("steps", body, y = 10f)))), "Notebook")

        assertTrue(markdown.contains("**分步提示**"))
        assertTrue(markdown.contains("1. **提示 1**\n   把 \$x^n\$ 看成指數函數。"))
        assertTrue(markdown.contains("2. **提示 2**"))
        assertTrue(markdown.contains("3. 直接算"))
        assertTrue(markdown.contains("4. 先求極限"))
    }

    @Test fun componentsUseRenderedBlocksAndFallBackWithoutLosingTitle() {
        val page = Page(listOf(obj("component",
            """{"title":"互動計數","code":"return [];","state":{"count":7}}""", y = 10f)))

        val rendered = numberedNoteMarkdown(listOf(1 to page), "Notebook") { "**互動計數**\n- 目前計數 7" }
        assertTrue(rendered.contains("**互動計數**\n- 目前計數 7"))
        assertFalse(rendered.contains("return [];"))

        val unavailable = numberedNoteMarkdown(listOf(1 to page), "Notebook") { null }
        assertTrue(unavailable.contains("**组件**"))
        assertTrue(unavailable.contains("互動計數"))
        assertTrue(unavailable.contains("[无法显示组件]"))

        val viaExport = Export.markdown(listOf(page), "Notebook")
        assertTrue(viaExport.contains("互動計數"))
        assertFalse(viaExport.contains("return [];"))
    }

    @Test fun choiceKeepsMathOptionsAndPickedIndex() {
        val body = """{"question":"哪一項？","options":["${'$'}x^2${'$'}",{"latex":"\\frac{1}{n}"},{"label":"文字選項"}],"picked":1}"""
        val markdown = Export.markdown(listOf(Page(listOf(obj("choice", body)))), "Notebook")

        assertTrue(markdown.contains("- [ ] \$x^2\$"))
        assertTrue(markdown.contains("- [x] \$\\frac{1}{n}\$"))
        assertTrue(markdown.contains("- [ ] 文字選項"))
    }

    @Test fun diagramsKeepPointsEdgesSeriesAndControlValues() {
        val page = Page(listOf(
            obj("figure", """{"points":[{"id":"A","x":0,"y":0},{"id":"B","x":6,"y":0},{"id":"C","x":2,"y":3}],"edges":[["A","B"],["B","C"]]}""", y = 10f),
            obj("mindmap", """{"nodes":[{"id":"limit","label":"函數列極限"},{"id":"pointwise","label":"逐點收斂"}],"edges":[["limit","pointwise"]]}""", y = 20f),
            obj("plot", """{"series":["x^2",{"label":"資料","points":[[0,0],[1,1]]}],"sliders":[{"id":"n","label":"次方","min":1,"max":9,"value":3}]}""", y = 30f),
        ))
        val markdown = Export.markdown(listOf(page), "Notebook")

        assertTrue(markdown.contains("- A (0, 0)"))
        assertTrue(markdown.contains("- C (2, 3)"))
        assertTrue(markdown.contains("- A → B"))
        assertTrue(markdown.contains("- 函數列極限 → 逐點收斂"))
        assertTrue(markdown.contains("x^2"))
        assertTrue(markdown.contains("資料（2 点）"))
        assertTrue(markdown.contains("次方：3"))
    }

    @Test fun englishExportLocalizesOnlyGeneratedLabels() {
        val page = Page(listOf(
            obj("text", "題目原文"), obj("text", "draft").copy(side = Side.BACK),
            obj("fill", """{"question":"___","blanks":["units"],"answers":["弧度"]}"""),
            obj("component", """{"title":"範例"}"""),
            obj("plot", """{"series":[[1,2],[2,3]]}""", seam = 12f),
        ))
        val result = numberedNoteMarkdown(listOf(7 to page), "標題", UiLanguage.English) { null }
        assertTrue(result.startsWith("# 標題\n\n## Page 7"))
        assertTrue(result.contains("題目原文"))
        assertTrue(result.contains("弧度 (Hint: units)"))
        assertTrue(result.contains("範例\n\n[Component unavailable]"))
        assertTrue(result.contains("### Page inserts"))
        assertTrue(result.contains("Series (2 points)"))
        assertFalse(result.contains("draft"))
    }

    private fun obj(kind: String, body: String, y: Float = 0f, seam: Float? = null) =
        Obj(kind, kind, Box(5f, y, 35f, y + 16f), body, seam = seam)
}
