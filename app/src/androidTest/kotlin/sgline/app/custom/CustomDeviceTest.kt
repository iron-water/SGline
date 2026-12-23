package sgline.app.custom

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Pt

class CustomDeviceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun realQuickJsRecomputesTheCounterAndReopensSavedState() {
        val custom = Custom(temporary.root)
        val original = instance(custom.sample())
        custom.prepare(original)
        assertTrue(custom.parts(original).containsKey("C1.plus"))
        assertFalse(custom.parts(original).containsKey("C1.hint"))
        val clicked = requireNotNull(custom.tap(original, Pt(144f, 132f)))
        assertEquals(1, state(clicked).getInt("count"))

        custom.prepare(clicked)
        val dragged = requireNotNull(custom.drag(clicked, Pt(60f, 168f), Pt(400f, 168f)))
        assertEquals(12, state(dragged).getInt("count"))
        val opened = requireNotNull(custom.tap(dragged, Pt(60f, 210f)))
        custom.prepare(opened)
        assertTrue(state(opened).getBoolean("open"))
        assertTrue(custom.parts(opened).containsKey("C1.hint"))
        assertNull(custom.tap(opened, Pt(144f, 132f)))

        val name = custom.save(opened)
        val reopened = Custom(temporary.root)
        val loaded = instance(reopened.load(name))
        reopened.prepare(loaded)
        assertTrue(reopened.markdown(loaded).contains("当前计数 12"))
        assertTrue(reopened.parts(loaded).containsKey("C1.hint"))
    }

    @Test
    fun realQuickJsReceivesOnlyDataAndDrawUsesPreparedImage() {
        val code = """
            if ([typeof Date, typeof fetch, typeof require].some(v => v !== 'undefined')) throw 'host access';
            return [
                { type:'text', id:'readout', box:[10,10,200,20], text:state.word },
                { type:'image', id:'photo', box:[120,40,40,30], asset:'paper.png' }
            ];
        """.trimIndent()
        val image = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888)
        val result = Bitmap.createBitmap(460, 198, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.MAGENTA)
            var imageReads = 0
            val custom = Custom(temporary.root, image = { name ->
                assertEquals("paper.png", name)
                imageReads++
                image
            })
            val o = instance(JSONObject().put("code", code).put("state", JSONObject().put("word", "測試")).toString())
            custom.prepare(o)
            assertEquals(Box(160f, 120f, 200f, 150f), custom.parts(o)["C1.photo"])
            custom.draw(Canvas(result), o, false)
            custom.draw(Canvas(result), o, true)
            assertEquals(Color.MAGENTA, result.getPixel(140, 55))
            assertEquals(1, imageReads)
        } finally {
            result.recycle()
            image.recycle()
        }
    }

    private fun instance(body: String) = Obj("C1", "component", Box(40f, 80f, 500f, 278f), body)
    private fun state(o: Obj): JSONObject = JSONObject(o.body).getJSONObject("state")
}
