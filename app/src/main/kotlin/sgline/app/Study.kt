package sgline.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import sgline.app.knowledge.Knowledge
import sgline.app.learn.Learn
import sgline.app.notes.Notes
import sgline.app.notes.Search
import sgline.scene.*
import sgline.store.PageLog

internal fun Notebook.jump(book: String, number: Int, id: String) {
    pendingJump = id
    open(book,number)
}

internal fun Notebook.organize() {
    val d = doc ?: return notice("請先開啟筆記")
    if (side == Side.BACK) return notice("草稿不參與整理")
    panel = ""
    task {
        val pages = withContext(storage) {
            d.flush(); check(!d.failed)
            allPages(d).mapIndexed { i,p -> i+1 to Page(p.exportable()) }.toMap()
        }
        val draft = withContext(Dispatchers.Default) { Notes.organize(pages,d::fresh) }
        check(draft.put.isNotEmpty()) { "沒有可整理的正面內容" }
        if (doc !== d) return@task
        val n = withContext(storage) {
            val number = library.open(d.book.id).pages + 1
            library.ensurePage(d.book.id,number)
            PageLog(library.page(d.book.id,number)).append(draft)
            number
        }
        open(d.book.id,n); notice("整理稿已另存，長按內容可回原頁")
    }
}

@Composable internal fun Study(vm: Notebook) {
    val panel = vm.panel
    val back: () -> Unit = { vm.panel = "" }
    Surface(Modifier.fillMaxSize()) {
        if (panel == "search") {
            Search(vm.library,vm::jump,back)
        } else {
            var state by remember { mutableStateOf<JSONObject?>(null) }
            var memories by remember { mutableStateOf(JSONArray()) }
            var error by remember { mutableStateOf("") }
            var refresh by remember { mutableIntStateOf(0) }
            val knowledge = remember { Knowledge(vm.app,File(vm.app.filesDir,"starry")) }
            LaunchedEffect(refresh) {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val snapshot = knowledge.state()
                        val titles = vm.library.list().associate { it.id to it.title }
                        val sources = snapshot.optJSONObject("sources")
                        if (sources != null) for (key in sources.keys()) {
                            val raw = sources.optJSONObject(key) ?: continue
                            titles[raw.optString("book")]?.let { raw.put("bookTitle", it) }
                        }
                        snapshot to knowledge.remember()
                    }
                    memories = result.second; state = result.first; error = ""
                } catch (e: Exception) { error = e.message ?: "讀取失敗" }
            }
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                val snapshot = state
                if (snapshot == null && error.isEmpty()) CircularProgressIndicator(Modifier.align(Alignment.Center))
                if (snapshot != null) Learn(panel,snapshot,memories,
                    onEdit = { id,action,value -> vm.task {
                        try { withContext(Dispatchers.IO) { knowledge.update(id,action,value) }; refresh++ }
                        catch (e: Exception) { error = e.message ?: "未能更新" }
                    } },onJump=vm::jump,onRecord={ topic, nature ->
                        val doc = vm.doc
                        val items = vm.selected.ifEmpty { vm.page.exportable() }
                        if (doc == null || vm.side != Side.FRONT) error = "請先開啟筆記正面"
                        else vm.task {
                            try {
                                withContext(storage) { doc.flush(); check(!doc.failed) }
                                withContext(Dispatchers.IO) { knowledge.record(doc.book.id,doc.number,items,topic,nature) }
                                refresh++
                            } catch (e: Exception) { error = e.message ?: "沒有可記錄的筆跡" }
                        }
                    },onOrganize=vm::organize,onBack=back,onNew={vm.open()},onSearch={vm.panel="search"})
                if (error.isNotBlank()) AlertDialog(onDismissRequest={error=""},text={Text(error)},confirmButton={ TextButton(onClick={error=""; if(state == null) back()}){ Text("知道了") } })
            }
        }
    }
}
