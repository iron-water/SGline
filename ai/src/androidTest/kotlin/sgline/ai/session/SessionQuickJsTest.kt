package sgline.ai.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionQuickJsTest {
    @Test fun realQuickJsRecoversAnUnacknowledgedDrawingAndKeepsThePrefix() = withSessionDir { dir ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val session = Session(context, dir)
        assertTrue(session.event("ink", obj("strokes" to 45, "lines" to JSONArray().put("L17"))).isEmpty())
        val first = session.event("ask", obj("target" to "L17")).single()
        val req = first.getLong("id")
        val apply = session.event("call", obj("req" to req, "id" to "a", "name" to "mark", "arguments" to obj("target" to "L17"))).single()
        val reopened = Session(context, dir)
        assertEquals(apply.toString(), reopened.event("restart").single().toString())
        val next = reopened.event("result", obj("req" to req, "id" to "a", "ok" to true)).single()
        assertEquals(req + 1, next.getLong("id"))
        val prefix = first.getJSONArray("messages")
        val messages = next.getJSONArray("messages")
        for (index in 0 until prefix.length()) assertEquals(prefix.getJSONObject(index).toString(), messages.getJSONObject(index).toString())
        val tool = messages.getJSONObject(messages.length() - 1)
        assertEquals("a", tool.getString("tool_call_id"))
        assertTrue(JSONObject(tool.getString("content")).getBoolean("ok"))
    }

    @Test fun scriptFailureCannotDispatchOperations() = withSessionDir { dir ->
        val session = Session(InstrumentationRegistry.getInstrumentation().targetContext, dir)
        val req = session.event("ask").single().getLong("id")
        val script = session.event("call", obj("req" to req, "id" to "s", "name" to "run", "arguments" to obj(
            "code" to "sg.mark('L17');\nthrow new Error('failed');",
        ))).single()
        val page = obj("lines" to JSONArray().put(obj("id" to "L17")))
        val result = session.runScript(script, page)
        assertFalse(result.getBoolean("ok"))
        assertTrue(result.getString("error").contains("failed"))
        assertFalse(result.has("ops"))
        assertTrue(session.event("result", result).isEmpty())
        assertEquals("model", session.event("end", obj("req" to req)).single().getString("type"))
    }

    private fun withSessionDir(run: (File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "session-test-${UUID.randomUUID()}")
        try {
            run(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun obj(vararg pairs: Pair<String, Any>): JSONObject = JSONObject().apply {
        for ((key, value) in pairs) put(key, value)
    }
}
