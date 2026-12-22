package sgline.app.operations

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Edit
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Page
import sgline.scene.Pt
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.Targets

class OperationsTest {
    private val ink = listOf(
        Stroke("S1", listOf(Pt(40f, 100f), Pt(66f, 120f)), line = "L17"),
        Stroke("S2", listOf(Pt(115f, 100f), Pt(145f, 120f)), line = "L17"),
    )
    private val index = Targets.index(ink)

    @Test fun blueprintCallsProduceOneTemporaryAnswerAtTheNumberedTargets() {
        val effects = listOf(
            effect("c0", "mark", """{"target":"L17.2","style":"circle"}"""),
            effect("c1", "write", """{"near":"L17","text":"這裡交換極限需要一致收斂。"}"""),
        )

        val edit = plan(effects)
        val mark = edit.put[0] as Stroke
        val reply = edit.put[1] as Obj
        val group = index.getValue("L17.2")
        val page = Page(ink).apply(edit)

        assertEquals("answer", edit.action)
        assertTrue(edit.remove.isEmpty())
        assertEquals("Q7:c0,c1", edit.answer?.id)
        assertEquals("L17.2", edit.answer?.target)
        assertEquals(JSONArray(effects).toString(), edit.answer?.calls)
        assertEquals(edit.answer?.id, plan(effects).answer?.id)
        assertTrue(edit.put.all { it.author == Author.AI && it.side == Side.FRONT && !it.kept && it.qa == "Q7" })
        assertEquals(edit.time, mark.started)
        assertEquals(0xff00725a.toInt(), mark.brush.color)
        assertEquals(mark.points.first(), mark.points.last().copy(ms = 0))
        assertTrue(mark.box.contains(group.left, group.top) && mark.box.contains(group.right, group.bottom))
        assertFalse(mark.box.intersects(index.getValue("L17.1")))
        assertEquals("這裡交換極限需要一致收斂。", reply.body)
        assertNull(reply.seam)
        assertTrue((ink + mark).none { it.box.intersects(reply.box) })
        assertEquals(ink, page.exportable())
        assertEquals(listOf(edit.answer), page.answers)
    }

    @Test fun formulaPartsCanBeMarkedAndWritesKeepBothTextAndBareLatex() {
        val formula = Obj("F4", "formula", Box(100f, 200f, 212f, 260f), "\\frac{x}{y}")
        val denominator = Box(133f, 233f, 149f, 253f)
        val effects = listOf(
            effect("c0", "mark", """{"target":"F4.den","style":"underline"}"""),
            effect("c1", "write", """{"near":"F4","text":"分母非零","latex":"\\(y\\ne0\\)"}"""),
        )
        val items = listOf(formula)
        val edit = plan(effects, items, Targets.index(items) + ("F4.den" to denominator))
        val underline = edit.put.first() as Stroke
        val (text, latex) = edit.put.filterIsInstance<Obj>()

        assertEquals("F4.den", edit.answer?.target)
        assertTrue(underline.box.left > formula.box.left && underline.box.right < formula.box.right)
        assertTrue(underline.points.all { it.y > denominator.bottom })
        assertEquals("text", text.kind)
        assertEquals("分母非零", text.body)
        assertEquals("formula", latex.kind)
        assertEquals("y\\ne0", latex.body)
        assertNull(latex.seam)
        assertFalse(latex.box.intersects(text.box))
        assertFalse(latex.box.intersects(formula.box))
    }

    @Test fun shortLimitUsesCodePointsAndLongReplayExampleGoesIntoTheSeam() {
        val short = "📐".repeat(48)
        val overLimit = "📐".repeat(49)
        val replay = "對 fₙ(x) = xⁿ（0 ≤ x ≤ 1），|fₙ| ≤ 1，且逐點極限 f 在 x < 1 時為 0、在 x = 1 時為 1。" +
            "由控制收斂定理，lim ∫₀¹ xⁿ dx = ∫₀¹ f dx = 0；一致收斂只是充分條件，不是必要條件。"
        val edit = plan(listOf(write("short", short), write("boundary", overLimit), write("replay", replay)))
        val (inline, boundary, long) = edit.put.filterIsInstance<Obj>()
        val seam = requireNotNull(long.seam)

        assertNull(inline.seam)
        assertEquals(short, inline.body)
        assertEquals(seam, boundary.seam)
        assertEquals(replay, long.body)
        assertEquals(seam + 12f, boundary.box.top)
        assertEquals(boundary.box.bottom + 12f, long.box.top)
        assertEquals(24f, long.box.left)
        assertEquals(547f, long.box.width)
    }

    @Test fun stripsAvoidCrossingInkAndStackAcrossTransactions() {
        val shelf = Obj("F4", "formula", Box(30f, 80f, 80f, 110f), "x^2")
        val crossing = Stroke("S9", listOf(Pt(200f, 114f), Pt(200f, 141f)), line = "L19")
        val seam = crossing.box.bottom + 2f
        val older = Obj("C9", "text", Box(24f, seam + 12f, 571f, seam + 82f), "前文", seam = seam)
        val otherStrip = Obj("C10", "text", Box(24f, 70f, 571f, 500f), "別處", seam = 58f)
        val items = listOf(shelf, crossing, older, otherStrip)
        val plot = effect("@script/0", "plot", """{"near":"F4","expr":"x^20","x":[0,1]}""")
        val choice = effect("@script/1", "choice", """{"question":"哪個定理？","options":["控制收斂","介值"]}""")

        val edit = plan(listOf(plot, choice), items)
        val (graph, question) = edit.put.filterIsInstance<Obj>()
        val next = plan(listOf(write("later", "下一步", "C9")), Page(items).apply(edit).items).put.single() as Obj

        assertEquals("Q7:@script/0,@script/1", edit.answer?.id)
        assertEquals(seam, graph.seam)
        assertEquals(seam, question.seam)
        assertEquals(seam, next.seam)
        assertEquals(older.box.bottom + 12f, graph.box.top)
        assertEquals(graph.box.bottom + 12f, question.box.top)
        assertEquals(question.box.bottom + 12f, next.box.top)
        assertEquals(plot.getJSONObject("arguments").toString(), graph.body)
        assertEquals(choice.getJSONObject("arguments").toString(), question.body)
    }

    @Test fun shortWritesUseASeamWhenThePaperIsFullAndFooterStripsCanOpen() {
        val upper = Obj("F1", "formula", Box(0f, 0f, PAGE_W, 418f), "x")
        val lower = Obj("F2", "formula", Box(0f, 418f, PAGE_W, PAGE_H), "y")
        val edit = plan(listOf(write("near-bottom", "短答", "F2")), listOf(upper, lower))
        val response = edit.put.single() as Obj

        assertEquals(418f, response.seam)
        assertEquals(430f, response.box.top)
        assertEquals(547f, response.box.width)
    }

    @Test fun acceptedComponentSchemasPreserveTheirArguments() {
        val examples = listOf(
            "plot" to """{"series":[[[0,0],[1,1]]]}""",
            "figure" to """{"points":[{"x":0,"y":1}],"edges":[]}""",
            "mindmap" to """{"nodes":[{"label":"極限"}],"edges":[]}""",
            "choice" to """{"question":"幾？","options":["0","1"]}""",
            "fill" to """{"question":"令 x = ___","blanks":["x"]}""",
            "steps" to """{"steps":["先求極限"]}""",
            "component" to """{"id":"slider","state":{"x":1}}""",
        )
        val effects = examples.mapIndexed { n, (name, args) -> effect("c$n", name, args) }
        val objects = plan(effects, emptyList()).put.filterIsInstance<Obj>()

        assertEquals(examples.map { it.first }, objects.map { it.kind })
        assertEquals(effects.map { it.getJSONObject("arguments").toString() }, objects.map { it.body })
        assertTrue(objects.all { it.seam != null && it.seam!! in 0f..<PAGE_H })
        assertEquals(1, objects.map { it.seam }.toSet().size)
    }

    @Test fun questionsAreGreenInkAndMarksStayInsidePaperEdges() {
        val edge = Obj("F4", "formula", Box(551f, 3f, PAGE_W, 29f), "x+y")
        val items = listOf(edge)
        val edit = plan(listOf(
            effect("c0", "mark", """{"target":"F4"}"""),
            effect("c1", "mark", """{"target":"F4","style":"?"}"""),
        ), items)

        assertEquals(3, edit.put.size)
        assertTrue(edit.put.all { it is Stroke && it.brush.color == 0xff00725a.toInt() })
        assertTrue(edit.put.all { it.box.left >= 0f && it.box.top >= 0f && it.box.right <= PAGE_W && it.box.bottom <= PAGE_H })
    }

    @Test fun backingItemsDoNotParticipateInPlacementOrResolveFromAnIndex() {
        val back = Obj("F9", "formula", Box(0f, 0f, PAGE_W, PAGE_H), "草稿", side = Side.BACK)
        val fullIndex = index + (back.id to back.box) + ("F9.den" to Box(40f, 20f, 50f, 30f))
        val effects = listOf(write("valid", "答案"))
        val withBack = plan(effects, ink + back, fullIndex)

        assertEquals(plan(effects).put.single().box, withBack.put.single().box)
        assertEquals(back, Page(ink + back).apply(withBack).visible(Side.BACK).single())
        for (id in listOf("F9", "F9.den")) {
            assertThrows(IllegalArgumentException::class.java) { plan(listOf(write("hidden", "答案", id)), ink + back, fullIndex) }
        }
    }

    @Test fun malformedAndStaleOperationsRejectTheWholeBatchBeforeAllocatingIds() {
        val mark = effect("valid", "mark", """{"target":"L17","style":"circle"}""")
        val invalid = listOf(
            write("c1", "有效內容").put("type", "query"),
            write("c1", "有效內容").put("req", 8),
            write("c1", "有效內容").put("req", "7"),
            write("c1", "有效內容").put("req", 7.25),
            write("valid", "重複編號"),
            write("c,1", "含分隔符"),
            write("c1", "目標已消失", "L17.3"),
            write("c1", "座標").apply { getJSONObject("arguments").put("x", 47) },
            effect("c1", "mark", """{"target":{"x":0,"y":0}}"""),
            effect("c1", "mark", """{"target":"L17","style":"undefined"}"""),
            effect("c1", "write", """{"near":"L17"}"""),
            effect("c1", "write", """{"near":"L17","text":42}"""),
            effect("c1", "write", """{"near":"L17","latex":"\\[ \\]"}"""),
            effect("c1", "plot", """{"x":[0,1]}"""),
            effect("c1", "figure", """{"points":{}}"""),
            effect("c1", "search_notes", """{"query":"草稿"}"""),
            effect("c1", "write", "{}").put("arguments", JSONArray()),
        )
        var allocations = 0
        val fresh = { prefix: String -> "$prefix${++allocations}" }
        for (bad in invalid) {
            val error = assertThrows(bad.toString(), IllegalArgumentException::class.java) {
                Operations.plan(listOf(mark, bad), ink, index, fresh)
            }
            assertNotNull(error.message)
        }
        assertThrows(IllegalArgumentException::class.java) { Operations.plan(emptyList(), ink, index, fresh) }
        assertEquals(0, allocations)
    }

    private fun plan(effects: List<JSONObject>, items: List<Item> = ink, targets: Map<String, Box> = Targets.index(items)): Edit {
        var serial = 100
        return Operations.plan(effects, items, targets) { "$it${++serial}" }
    }

    private fun write(id: String, text: String, near: String = "L17") = effect(id, "write", "{}").put(
        "arguments", JSONObject().put("near", near).put("text", text),
    )

    private fun effect(id: String, name: String, args: String) = JSONObject()
        .put("type", "apply").put("id", id).put("req", 7).put("page", 1)
        .put("name", name).put("arguments", JSONObject(args))
}
