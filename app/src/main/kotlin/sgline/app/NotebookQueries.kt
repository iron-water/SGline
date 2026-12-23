package sgline.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import sgline.app.courses.courseWays
import sgline.app.export.Export
import sgline.app.notes.Notes
import sgline.scene.Page
import sgline.store.PageLog

/** Each query is scoped to the document that issued it, even if the active book changes. */
internal suspend fun Notebook.query(d: Document, effect: JSONObject, look: (String) -> JSONObject?): JSONObject {
    val reply = json("req" to effect.getInt("req"), "id" to effect.getString("id"))
    val args = effect.getJSONObject("arguments")
    return try {
        val value: Any? = when (effect.optString("name")) {
            "look" -> look(args.getString("target"))
            "read_page" -> withContext(Dispatchers.IO) {
                val n = args.optInt("page")
                require(n in 1..d.book.pages)
                val page = PageLog(library.page(d.book.id, n)).readPage()
                Export.markdown(listOf(Page(page.exportable())), "第 $n 頁").take(16_384)
            }
            "search_notes" -> withContext(Dispatchers.IO) {
                val term = args.getString("query").trim()
                require(term.length in 1..120)
                JSONArray(Notes.search(library, term, emptyList()).take(8).map {
                    json("book" to it.book, "page" to it.number, "id" to it.id, "snippet" to it.snippet)
                })
            }
            "ways" -> {
                val goal = args.optJSONObject("goal")?.let { it.optString("id").ifBlank { it.optString("title") } }
                    ?: args.optString("goal")
                require(goal.isNotBlank())
                val known = args.optJSONArray("known") ?: JSONArray()
                courseWays(app, goal, List(known.length().coerceAtMost(128)) { known.optString(it) })
            }
            else -> null
        }
        reply.put("ok", value != null).put("value", value)
    } catch (cancel: CancellationException) { throw cancel }
    catch (_: Exception) { reply.put("ok", false).put("error", "目標不存在或無法讀取") }
}
