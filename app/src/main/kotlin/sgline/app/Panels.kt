package sgline.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sgline.scene.*

@Composable internal fun Panel(vm: Notebook, command: (String)->Unit, close: ()->Unit) {
    val d = vm.doc
    val key = vm.panel
    val labels = mapOf("menu" to "筆記", "insert" to "插入", "askOptions" to "問與回放", "more" to "紙張與工具",
        "formula" to "插入公式", "convert" to "輸入選取內容的 LaTeX", "text" to "插入文字", "title" to "筆記名稱", "pin" to "釘住題目",
        "fillAnswer" to "填入答案", "editObject" to "編輯內容", "customLibrary" to "元件庫", "width" to "筆畫粗細", "rewind" to "倒帶", "transfer" to "傳到電腦")
    val editable = key in listOf("formula","convert","text","title","pin","editObject","fillAnswer")
    var amount by remember(key) { mutableFloatStateOf(if (key == "width") (vm.brush.width*25.4f/72f).coerceIn(.2f,1.6f) else 0f) }
    AlertDialog(onDismissRequest=close, title={ Text(labels[key] ?: "筆記",fontWeight = FontWeight.Bold) },
        text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                @Composable fun choice(label: String, action: String) {
                    Text(label, Modifier.fillMaxWidth().clickable { command(action) }.padding(vertical=12.dp), fontSize=16.sp)
                }
                when {
                    editable -> {
                        OutlinedTextField(vm.input, { vm.input = it.take(4096) },Modifier.fillMaxWidth(), minLines = if (key == "title") 1 else 3,
                            label = { Text(if (key == "formula" || key == "convert") "LaTeX" else "內容") })
                        if (key == "pin") choice("從圖片釘住題目","pinImage")
                    }
                    key == "menu" && d != null -> {
                        choice("回到書架", "shelf")
                        choice("搜尋", "search"); choice("課程與主題", "courses"); choice("AI 記得的", "memory")
                        choice("整理成一頁", "organize")
                        choice("新增一頁", "newPage")
                        Text("頁面", fontWeight = FontWeight.Bold)
                        for (i in 1..d.book.pages) Text("第 $i 頁",Modifier.fillMaxWidth().clickable { vm.open(d.book.id,i) }.padding(vertical=10.dp))
                        if (vm.side == Side.FRONT) for (qa in vm.page.items.map { it.qa }.filter(String::isNotEmpty).distinct()) {
                            Text("問答 · $qa",Modifier.fillMaxWidth().clickable { vm.answer = qa; vm.mine = false; close() }.padding(vertical=10.dp))
                        }
                    }
                    key == "more" -> {
                        choice("圓盤全部功能", "diskMenu"); choice("倒帶", "rewind"); choice("局部橡皮", "partial"); choice("平移與縮放", "pan")
                        choice("釘住題目", "pin"); choice("切換紙張 · ${vm.paper}", "paper")
                        choice(if(vm.dark) "淺色模式" else "深色模式", "dark"); choice(if(vm.left) "改用右手" else "改用左手", "left")
                        choice("匯出 PDF", "pdf"); choice("匯出 Markdown", "md"); choice("指定自動備份資料夾", "backup")
                    }
                    key == "insert" -> {
                        choice("公式 · LaTeX", "formula"); choice("文字", "text"); choice("圖片或 PDF", "image"); choice("釘住題目", "pin")
                        for ((kind,name) in componentNames) choice(name,kind)
                        choice("元件庫", "customLibrary")
                        choice("新增一頁", "newPage")
                    }
                    key == "customLibrary" -> {
                        val names by produceState<List<String>>(emptyList(), vm.objects) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.objects.custom.list() }
                        }
                        if (names.isEmpty()) Text("長按自製元件，可存到這裡重用。")
                        for (name in names) Text(name,Modifier.fillMaxWidth().clickable {
                            close(); vm.task {
                                val body = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.objects.custom.load(name) }
                                vm.insert("component",body)
                            }
                        }.padding(12.dp))
                    }
                    key == "askOptions" -> {
                        Text(if (vm.recorded) "使用本機錄製的工具回應" else "離線示例回放 · 不連網，不辨識筆跡。示例為函數列 xⁿ。")
                        choice("載入回放檔", "record"); if (vm.recorded) choice("恢復內建示例", "sample")
                        choice(if (vm.mine) "顯示 AI 回答" else "只看我寫的", "mine")
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text("主動模式",Modifier.weight(1f)); Switch(vm.auto, { vm.auto = it; vm.configure() })
                        }
                        Text("每 ${vm.every} 筆觸發")
                        Slider(vm.every.toFloat(),{ vm.every = it.toInt() },valueRange=20f..200f,onValueChangeFinished=vm::configure)
                        Row { for ((kind, name) in listOf("quiet" to "安靜","normal" to "普通","always" to "每次")) {
                            Text((if(vm.talk == kind) "✓ " else "") + name, Modifier.clickable { vm.talk=kind; vm.configure() }.padding(8.dp))
                        } }
                        choice("提示","hint"); choice("檢查","check"); choice("講解","explain"); choice("畫圖","draw")
                    }
                    key == "width" -> {
                        Text("%.2f mm".format(amount)); Slider(amount,{amount=it},valueRange=.2f..1.6f)
                    }
                    key == "rewind" -> {
                        Text("回到 ${amount.toInt()} 步前"); Slider(amount,{amount=it},valueRange=0f..(d?.history?.depth ?: 0).coerceAtLeast(1).toFloat())
                    }
                }
            }
        },
        confirmButton = {
            if (editable || key == "width" || key == "rewind") TextButton(onClick={
                close()
                when(key) {
                    "title" -> vm.manage("rename", vm.renameId, vm.input)
                    "pin" -> vm.pin(vm.input)
                    "fillAnswer", "editObject" -> vm.editing?.let { obj ->
                        val data = vm.input
                        vm.updateObject(obj) {
                            if (key == "fillAnswer" && obj.kind == "component") vm.objects.custom.fill(obj, vm.fillPart, data)
                            else if (key == "fillAnswer") sgline.app.quiz.Quiz.fill(obj,data) else {
                                if (obj.kind in componentNames) org.json.JSONObject(data)
                                obj.copy(body = data)
                            }
                        }
                    }
                    "formula", "convert", "text" -> if (vm.input.isNotBlank()) vm.insert(if (key == "convert") "formula" else key,vm.input)
                    "width" -> vm.action("width",amount)
                    "rewind" -> vm.rewind(amount.toInt())
                }
            }) { Text("確定") }
        }, dismissButton = { TextButton(onClick=close) { Text("關閉") } })
}
