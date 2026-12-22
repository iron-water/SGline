package sgline.app.graphs

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.app.operations.Operations
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Edit
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Pt

class GraphsTest {
    @Test fun convertsMathPrecedenceAndBuildsABinarySampler() {
        assertEquals("(x**20.0)", plotExpression("x^20", emptyMap()))
        assertEquals("(-(x**(2.0**3.0)))", plotExpression("-x^2^3", emptyMap()))
        assertEquals("(x**(-2.0))", plotExpression("x**−2", emptyMap()))
        assertEquals("(((1.5)*x)+Math.sin(Math.PI))", plotExpression("f(x) = a × x + sin(π)", mapOf("a" to 1.5)))
        val program = curveProgram(listOf("(x**20.0)"), Span(0.0, 1.0))
        assertTrue(program.contains("new Float64Array($CURVE_SAMPLES)"))
        assertTrue(program.contains("i === ${CURVE_SAMPLES - 1} ? 1.0"))
        assertThrows(IllegalArgumentException::class.java) { plotExpression("x; y", emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) { plotExpression("unknown(x)", emptyMap()) }
    }

    @Test fun preparesComponentArgumentsFromOperationsAndMovesSubtargetsWithTheirObject() {
        val input = listOf(
            "plot" to """{"series":[[[0,0],[1,1]]]}""",
            "figure" to """{"points":[{"x":0,"y":1}],"edges":[]}""",
            "mindmap" to """{"nodes":[{"label":"極限"}],"edges":[]}""",
        )
        val effects = input.mapIndexed { i, (kind, body) ->
            JSONObject().put("type", "apply").put("name", kind).put("req", 5).put("id", "graph-$i")
                .put("arguments", JSONObject(body))
        }
        var id = 0
        val edit = Operations.plan(effects, emptyList(), emptyMap()) { "$it${++id}" }
        val parts = listOf("curve1", "point1", "node1")
        for ((i, o) in edit.put.filterIsInstance<Obj>().withIndex()) {
            Graphs.prepare(o)
            val key = "${o.id}.${parts[i]}"
            val part = Graphs.parts(o).getValue(key)
            assertTrue(o.box.contains(part.cx, part.cy))
            val moved = o.copy(box = o.box.translate(7f, 11f))
            assertEquals(part.translate(7f, 11f), Graphs.parts(moved).getValue(key))
        }
    }

    @Test fun sliderUsesHandleHitTestingAndRestoresSteppedStateFromBody() {
        val o = graph("plot", """{"series":[{"points":[[0,0],[1,1]],"sliders":[{"id":"a","min":0,"max":10,"value":4,"step":2}]}]}""")
        Graphs.prepare(o)
        val from = Graphs.parts(o).getValue("P1.slider.a").center()
        assertTrue(Graphs.canDrag(o, from))
        assertFalse(Graphs.canDrag(o, Pt(o.box.left + 55f, from.y)))
        assertNull(Graphs.drag(o, from, from.copy(y = from.y - 30f)))
        val changed = requireNotNull(Graphs.drag(o, from, from.copy(x = from.x + 100f)))
        assertEquals(6.0, JSONObject(changed.body).getJSONObject("values").getDouble("a"), 0.0)
        assertEquals(o, changed.copy(body = o.body))
        val reopened = Page(listOf(o)).apply(Edit(listOf(changed))).items.single() as Obj
        Graphs.prepare(reopened)
        val restored = Graphs.parts(reopened).getValue("P1.slider.a").center()
        assertTrue(restored.x > from.x)
        val clamped = requireNotNull(Graphs.drag(reopened, restored, restored.copy(x = o.box.right + 100f)))
        assertEquals(10.0, JSONObject(clamped.body).getJSONObject("values").getDouble("a"), 0.0)
        assertEquals(4.0, JSONObject(o.body).getJSONArray("series").getJSONObject(0)
            .getJSONArray("sliders").getJSONObject(0).getDouble("value"), 0.0)
    }

    @Test fun constrainedPointStaysOnItsSegmentAndHonorsLockedAnchors() {
        val o = graph("figure", Graphs.sample("figure"))
        Graphs.prepare(o)
        val index = Graphs.parts(o)
        val a = index.getValue("P1.A").center()
        val d = index.getValue("P1.D").center()
        assertFalse(Graphs.canDrag(o, a))
        assertNull(Graphs.drag(o, a, a.copy(x = a.x + 120f)))
        assertNull(Graphs.drag(o, d, d.copy(y = d.y - 100f)))
        val changed = requireNotNull(Graphs.drag(o, d, Pt(d.x + 10_000f, d.y - 100f)))
        val saved = JSONObject(changed.body).getJSONArray("points").getJSONObject(3)
        assertEquals(6.0, saved.getDouble("x"), 0.0)
        assertEquals(0.0, saved.getDouble("y"), 0.0)
        assertEquals(1.0, saved.getJSONObject("constraint").getDouble("t"), 0.0)
        assertEquals(o, changed.copy(body = o.body))
        Graphs.prepare(changed)
        assertEquals(index.getValue("P1.B").center(), Graphs.parts(changed).getValue("P1.D").center())
    }

    @Test fun movingAnEndpointPreservesTheDependentPointFractionAfterReload() {
        val o = graph("figure", """{"points":[{"id":"A","x":0,"y":0},{"id":"B","x":4,"y":0,"fixed":true},{"id":"D","x":1,"y":0,"constraint":{"type":"segment","from":"A","to":"B"}}],"edges":[{"from":"A","to":"B"}]}""")
        Graphs.prepare(o)
        val a = Graphs.parts(o).getValue("P1.A").center()
        val changed = requireNotNull(Graphs.drag(o, a, a.copy(y = a.y - 40f)))
        val points = JSONObject(changed.body).getJSONArray("points")
        val first = points.getJSONObject(0)
        val d = points.getJSONObject(2)
        assertTrue(first.getDouble("y") > 0.0)
        assertEquals(.25, d.getJSONObject("constraint").getDouble("t"), 1e-9)
        assertEquals(first.getDouble("y") * .75, d.getDouble("y"), 1e-8)
        Graphs.prepare(changed)
        assertEquals("A", d.getJSONObject("constraint").getString("from"))
        assertTrue(Graphs.canDrag(changed, Graphs.parts(changed).getValue("P1.D").center()))
    }

    @Test fun mindmapPlacesArbitraryCyclesAndDisconnectedNodesInDistinctBoxes() {
        val o = graph("mindmap", """{"nodes":[{"id":"root","label":"根"},{"id":"a","label":"前提","parent":"root"},{"id":"b","label":"推論"},{"id":"c","label":"應用"},{"label":"孤立"}],"edges":[["a","b"],["b","c"],["c","a"],["missing","root"]]}""")
        Graphs.prepare(o)
        val parts = Graphs.parts(o)
        val nodes = parts.filterKeys { !it.startsWith("P1.edge.") }
        assertEquals(setOf("P1.root", "P1.a", "P1.b", "P1.c", "P1.node5"), nodes.keys)
        for ((i, box) in nodes.values.withIndex()) {
            assertTrue(o.box.contains(box.left, box.top) && o.box.contains(box.right, box.bottom))
            assertTrue(nodes.values.drop(i + 1).none(box::intersects))
        }
        assertEquals(4, parts.size - nodes.size)
        assertNull(Graphs.drag(o, nodes.getValue("P1.a").center(), Pt(0f, 0f)))
    }

    @Test fun invalidAndExcessivelyNestedBodiesHaveNoControls() {
        val bodies = listOf("not JSON", """{"points":[null,{"x":"NaN","y":0}]}""",
            """{"points":[[0,0]],"extra":${"[".repeat(512)}0${"]".repeat(512)}}""",
            """{"points":[[0,0]],"extra":"${"a".repeat(65_536)}"}""")
        for (body in bodies) {
            val o = graph("figure", body)
            Graphs.prepare(o)
            assertTrue(Graphs.parts(o).isEmpty())
            assertNull(Graphs.drag(o, o.box.center(), o.box.center()))
        }
        val cyclic = graph("figure", """{"points":[{"id":"A","x":0,"y":0,"constraint":{"type":"segment","from":"B","to":"C"}},{"id":"B","x":1,"y":0,"constraint":{"type":"segment","from":"A","to":"C"}},{"id":"C","x":2,"y":0}]}""")
        Graphs.prepare(cyclic)
        assertFalse(Graphs.canDrag(cyclic, Graphs.parts(cyclic).getValue("P1.A").center()))
        assertFalse(Graphs.canDrag(cyclic, Graphs.parts(cyclic).getValue("P1.B").center()))
    }

    private fun graph(kind: String, body: String) = Obj("P1", kind, Box(33f, 70f, 493f, 268f), body,
        author = Author.AI, qa = "Q5", kept = false, seam = 58f)
    private fun Box.center() = Pt(cx, cy)
}
