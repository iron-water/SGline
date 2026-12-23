package sgline.app.courses

import org.json.JSONArray
import org.json.JSONObject
import sgline.app.courses.model.Course
import sgline.app.courses.model.CourseStatus

/** Live projection for the dialogue tool. There is no separate graph or cache to keep in sync. */
internal fun courseWays(courses: List<Course>, goal: String, known: List<String>): JSONObject {
    val query = goal.trim()
    if (query.isEmpty()) return JSONObject()
    val mastered = known.map { it.trim().lowercase() }.toSet()
    val matches = mutableListOf<JSONObject>()
    for (course in courses) {
        fun <T> routes(nodes: Collection<T>, id: (T) -> String, title: (T) -> String,
            done: (T) -> Boolean, edges: (T) -> List<String>) {
            val byId = nodes.associateBy(id)
            for (node in nodes) {
                if (matches.size >= 8) return
                if (id(node) != query && !title(node).equals(query, ignoreCase = true)) continue
                val visited = mutableSetOf<String>()
                val visiting = mutableSetOf<String>()
                val needed = linkedSetOf<String>()
                val path = linkedSetOf<String>()
                var cycle = false
                val stack = ArrayDeque<Pair<String, Boolean>>()
                stack.addLast(id(node) to false)
                while (stack.isNotEmpty() && needed.size + path.size < 32) {
                    val (key, returning) = stack.removeLast()
                    val next = byId[key] ?: continue
                    if (returning) {
                        visiting.remove(key)
                        path.add(title(next).take(100))
                        continue
                    }
                    if (key in visiting) {
                        cycle = true
                        continue
                    }
                    if (!visited.add(key) || done(next) || key.lowercase() in mastered ||
                        title(next).lowercase() in mastered) continue
                    val deps = edges(next)
                    if (deps.isEmpty() && key != id(node)) needed.add(title(next).take(100))
                    else {
                        visiting.add(key)
                        stack.addLast(key to true)
                        for (dep in deps.asReversed()) stack.addLast(dep to false)
                    }
                }
                matches += JSONObject().put("course", course.title.take(100)).put("id", id(node))
                    .put("need", JSONArray(needed)).put("via", JSONArray(path)).apply {
                        if (cycle) put("cycle", true)
                        if (stack.isNotEmpty()) put("truncated", true)
                    }
            }
        }
        routes(course.items.values, { it.id }, { it.title }, { it.status == CourseStatus.DONE },
            { it.prereqs.map { edge -> edge.id } })
        routes(course.chapters, { it.id }, { it.title }, { it.status == CourseStatus.DONE }, { it.prereqs })
        if (matches.size >= 8) break
    }
    // Keep each matching course's prerequisites separate. Prefer the stable id over a title match.
    val first = matches.firstOrNull { it.getString("id") == query } ?: matches.firstOrNull() ?: return JSONObject()
    if (matches.size > 1) first.put("alternatives", JSONArray(matches.filterNot { it === first }))
    return first
}
