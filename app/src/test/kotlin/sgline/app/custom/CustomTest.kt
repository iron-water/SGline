package sgline.app.custom

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Pt
import sgline.scene.Side

class CustomTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun viewParsesTheSixBlockTypesAndOnlyExposesVisibleAbsoluteBoxes() {
        val blocks = JSONArray(
            """[
                {"id":"ink","type":"ink","box":[2,3,14,10],"points":[[4,5],[9,11]]},
                {"id":"text","type":"text","box":[5,8,10,10],"latex":"x^2"},
                {"id":"axis","type":"shape","kind":"axes","box":[22,3,10,10]},
                {"id":"wire","type":"link","box":[35,3,10,10],"points":[[36,4],[43,11]]},
                {"id":"photo","type":"image","box":[48,3,10,10],"asset":"prepared.png","label":"插圖"},
                {"id":"option","type":"control","kind":"choice","box":[88,90,20,20],"label":"選項","value":true},
                {"id":"outside","type":"shape","box":[-20,-20,10,10]}
            ]""".trimIndent(),
        )
        val result = response(blocks)
        assertEquals(listOf("Ink", "Text", "Shape", "Link", "Image", "Control", "Shape"),
            readView(result).blocks.map { it.javaClass.simpleName })

        var evaluations = 0
        val custom = custom { args ->
            evaluations++
            assertEquals(100, args.getJSONObject("size").getInt("width"))
            assertEquals(100, args.getJSONObject("size").getInt("height"))
            result
        }
        val instance = obj()
        assertTrue(custom.parts(instance).isEmpty())
        custom.prepare(instance)
        assertEquals(6, custom.parts(instance).size)
        assertEquals(Box(102f, 203f, 116f, 213f), custom.parts(instance)["C7.ink"])
        assertEquals(Box(188f, 290f, 200f, 300f), custom.parts(instance)["C7.option"])
        assertEquals("C7.option", custom.controlAt(instance, Pt(196f, 296f)))
        assertNull(custom.controlAt(instance, Pt(203f, 296f)))
        assertNull(custom.tap(instance, Pt(106f, 210f)))
        val moved = instance.copy(id = "C8", box = instance.box.translate(15f, -10f))
        custom.prepare(moved)
        assertEquals(Box(117f, 193f, 131f, 203f), custom.parts(moved)["C8.ink"])
        assertEquals(1, evaluations)
        assertTrue(custom.markdown(instance).contains("選項 已选"))
        assertTrue(custom.markdown(instance, sgline.app.i18n.UiLanguage.English).contains("選項 Selected"))
        assertTrue(custom.markdown(instance).contains("插圖"))
        assertFalse(custom.markdown(instance).contains("prepared.png"))
        assertEquals(1, evaluations)
    }

    @Test
    fun tapDragAndFillOnlyCommitReturnedStateWithAbsoluteHitTargets() {
        val blocks = JSONArray(
            """[
                {"id":"toggle","type":"control","kind":"fold","box":[10,10,50,12]},
                {"id":"amount","type":"control","kind":"slider","box":[10,26,50,12],"min":0,"max":10,"step":2,"value":2},
                {"id":"answer","type":"control","kind":"fill","box":[10,42,50,12]}
            ]""".trimIndent(),
        )
        val events = mutableListOf<JSONObject>()
        val custom = custom { args ->
            val state = args.getJSONObject("state")
            args.optJSONObject("event")?.let {
                events.add(it)
                state.put(it.getString("id"), it.get("value"))
            }
            response(blocks, state)
        }
        val before = obj().copy(qa = "Q2", kept = false, seam = 198f)
        val afterTap = requireNotNull(custom.tap(before, Pt(115f, 215f)))
        assertEquals(before, afterTap.copy(body = before.body))
        assertTrue(state(afterTap).getBoolean("toggle"))
        assertEquals("tap", events[0].getString("type"))
        assertEquals(15.0, events[0].getDouble("x"), 0.0)
        assertEquals(15.0, events[0].getDouble("y"), 0.0)

        custom.prepare(afterTap)
        assertTrue(custom.canDrag(afterTap, Pt(115f, 230f)))
        assertFalse(custom.canDrag(afterTap, Pt(115f, 215f)))
        val afterDrag = requireNotNull(custom.drag(afterTap, Pt(115f, 230f), Pt(143f, 225f)))
        assertEquals(6, state(afterDrag).getInt("amount"))
        assertTrue(state(afterDrag).getBoolean("toggle"))
        assertEquals("drag", events[1].getString("type"))
        assertEquals(15.0, events[1].getDouble("fromX"), 0.0)
        assertNull(custom.drag(afterDrag, Pt(115f, 215f), Pt(145f, 230f)))

        val part = requireNotNull(custom.fillTarget(afterDrag, Pt(116f, 245f)))
        assertEquals("C7.answer", part)
        val filled = requireNotNull(custom.fill(afterDrag, part, "式子 🦊"))
        assertEquals("式子 🦊", state(filled).getString("answer"))
        assertEquals("fill", events.last().getString("type"))
        assertNull(custom.fill(filled, part, "式子 🦊"))
    }

    @Test
    fun libraryPreservesCodeAndStateAndMaterializesToolReferences() {
        val custom = custom { args -> response(state = args.getJSONObject("state")) }
        val original = obj(JSONObject().put("title", "自製 元件").put("code", "return []; // ${'$'} 🦊")
            .put("state", JSONObject().put("n", 7)).toString())
        val first = custom.save(original)
        val second = custom.save(original)
        assertEquals(listOf(first, second).sorted(), custom.list())
        assertFalse(first == second)
        val reopened = custom { args -> response(state = args.getJSONObject("state")) }
        assertEquals(original.body, reopened.load(first))
        val reference = JSONObject().put("id", first).put("state", JSONObject().put("n", 9)).toString()
        val materialized = JSONObject(reopened.materialize(reference))
        assertEquals(9, materialized.getJSONObject("state").getInt("n"))
        assertEquals(JSONObject(original.body).getString("code"), materialized.getString("code"))
        assertEquals(0, JSONObject(reopened.materialize("""{"id":"counter"}""")).getJSONObject("state").getInt("count"))
        assertThrows(IllegalArgumentException::class.java) { reopened.load("../$first") }
        assertThrows(IllegalArgumentException::class.java) { reopened.save(original.copy(side = Side.BACK)) }
        assertThrows(IllegalArgumentException::class.java) { reopened.save(original.copy(kept = false)) }
        assertEquals("", reopened.markdown(original.copy(side = Side.BACK)))
        assertEquals("", reopened.markdown(original.copy(kept = false)))
    }

    @Test
    fun invalidDefinitionsAndFramesDegradeWithoutRetainingPartialCoordinates() {
        val valid = """{"id":"t","type":"text","box":[1,1,40,20],"text":"內容"}"""
        val unsafeImage = """{"id":"image","type":"image","box":[1,1,5,5],"asset":"../outside.png"}"""
        val invalid = listOf(
            """{"state":[],"blocks":[$valid]}""",
            """{"state":{},"blocks":[$valid,$valid]}""",
            """{"state":{},"blocks":[$valid,$unsafeImage]}""",
            """{"state":{"nested":${"[".repeat(25)}null${"]".repeat(25)}},"blocks":[]}""",
        )
        for (failure in invalid) {
            val custom = custom { failure }
            custom.prepare(obj())
            assertTrue(custom.parts(obj()).isEmpty())
            assertNull(custom.tap(obj(), Pt(110f, 210f)))
            assertEquals("[无法显示组件]", custom.markdown(obj()))
        }
        val custom = custom { throw IllegalArgumentException("timed out") }
        custom.prepare(obj())
        assertTrue(custom.parts(obj()).isEmpty())
        assertNull(custom.tap(obj(), Pt(110f, 210f)))
        assertEquals("[无法显示组件]", custom.markdown(obj("{")))
    }

    @Test
    fun displayingAFrameDoesNotWriteState() {
        val button = JSONArray("""[{"id":"run","type":"control","kind":"button","box":[1,1,80,30]}]""")
        val custom = custom { args ->
            val state = args.getJSONObject("state")
            if (args.isNull("event")) state.put("preview", true) else assertFalse(state.has("preview"))
            response(button, state)
        }
        custom.prepare(obj())
        assertEquals("C7.run", custom.controlAt(obj(), Pt(104f, 204f)))
        assertNull(custom.tap(obj(), Pt(104f, 204f)))
    }

    @Test
    fun inputJsonAndScriptWhitespaceSurviveTheQuickJsWrapper() {
        val code = "  const s = `a\n    b`;\n  return [];  "
        val value = "\\\"\n\t 🦊 ${'\u2028'}"
        val body = JSONObject().put("code", code).put("state", JSONObject().put("value", value)).toString()
        val definition = ComponentDefinition.read(componentObject(body))
        val script = program(definition, 100f, 100f, null)
        assertTrue(script.contains("\n$code\n"))
        assertEquals(value, inputs(script).getJSONObject("state").getString("value"))
        assertTrue(inputs(script).isNull("event"))
    }

    private fun custom(respond: (JSONObject) -> String): Custom = Custom(temporary.root, null, null) { script, timeout ->
        assertEquals(200, timeout)
        respond(inputs(script))
    }

    private fun inputs(script: String): JSONObject {
        val literal = script.lineSequence().elementAt(1).removePrefix("const input = JSON.parse(").removeSuffix(");")
        return JSONObject(JSONTokener(literal).nextValue() as String)
    }

    private fun obj(body: String = """{"code":"return [];"}""") = Obj("C7", "component", Box(100f, 200f, 200f, 300f), body)
    private fun state(o: Obj): JSONObject = JSONObject(o.body).getJSONObject("state")
    private fun response(blocks: JSONArray = JSONArray(), state: JSONObject = JSONObject()): String =
        JSONObject().put("blocks", blocks).put("state", state).toString()
}
