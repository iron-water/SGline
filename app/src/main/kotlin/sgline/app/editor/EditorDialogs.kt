package sgline.app.editor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.design.SGlineSpacing
import sgline.app.design.sgClickable
import sgline.app.disk.DiskModel
import sgline.app.route.EditorPanel

@Composable
internal fun InputDialog(
    panel: EditorPanel,
    value: String,
    onChange: (String) -> Unit,
    pinImage: () -> Unit,
    close: () -> Unit,
    save: (String) -> Unit,
) {
    val title = when (panel) {
        EditorPanel.Formula -> "插入公式"
        EditorPanel.Convert -> "輸入選取內容的 LaTeX"
        EditorPanel.Text -> "插入文字"
        EditorPanel.Title -> "筆記名稱"
        EditorPanel.Pin -> "釘住題目"
        EditorPanel.FillAnswer -> "填入答案"
        EditorPanel.EditObject -> "編輯內容"
        else -> return
    }
    val math = panel == EditorPanel.Formula || panel == EditorPanel.Convert
    val single = panel == EditorPanel.Title
    val valid = value.isNotBlank() || (!math && panel != EditorPanel.Text)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                OutlinedTextField(value, { onChange(it.take(4096)) }, Modifier.fillMaxWidth(),
                    singleLine = single, minLines = if (single) 1 else 3,
                    label = { Text(if (math) "LaTeX" else "內容") })
                if (panel == EditorPanel.Pin) DialogAction("從圖片釘住題目", pinImage)
            }
        },
        confirmButton = { TextButton(onClick = { save(value) }, enabled = valid) { Text("確定") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun InsertOptions(front: Boolean, components: Map<String, String>, command: (String) -> Unit, close: () -> Unit) {
    OptionsDialog("插入", close) {
        DialogAction("公式 · LaTeX") { command("formula") }
        DialogAction("文字") { command("text") }
        DialogAction("圖片或 PDF") { command("image") }
        if (front) DialogAction("釘住題目") { command("pin") }
        HorizontalDivider()
        for ((kind, name) in components) DialogAction(name) { command(kind) }
        DialogAction("元件庫") { command("customLibrary") }
        HorizontalDivider()
        DialogAction("新增一頁") { command("newPage") }
    }
}

@Composable
internal fun AskOptions(
    front: Boolean, busy: Boolean, mine: Boolean, recorded: Boolean,
    command: (String) -> Unit, close: () -> Unit,
) {
    OptionsDialog("問與回放", close) {
        if (front) {
            if (busy) DialogAction("停止回答") { command("cancelAI") }
            DialogAction("提示") { command("hint") }
            DialogAction("檢查") { command("check") }
            DialogAction("講解") { command("explain") }
            DialogAction("畫圖") { command("draw") }
            DialogAction(if (mine) "顯示 AI 回答" else "只看我寫的") { command("mine") }
        } else Text("背面草稿不送出。請翻回正面提問。")
        HorizontalDivider()
        DialogAction("模型與主動模式設定") { command("settings") }
        if (recorded) Text("目前使用本機回放檔。")
        DialogAction("載入回放檔") { command("record") }
        if (recorded) DialogAction("退出本機回放") { command("sample") }
    }
}

@Composable
internal fun ComponentPicker(list: () -> List<String>, close: () -> Unit, choose: (String) -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember(attempt) { mutableStateOf(false) }
    val names by produceState<List<String>?>(null, attempt) {
        try {
            value = withContext(Dispatchers.IO) { list() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }
    OptionsDialog("元件庫", close) {
        when {
            failed -> {
                Text("無法讀取元件庫。")
                DialogAction("重試") { attempt++ }
            }
            names == null -> Text("正在讀取元件庫…")
            names.isNullOrEmpty() -> Text("長按自製元件，可存到這裡重用。")
            else -> for (name in names.orEmpty()) DialogAction(name) { choose(name) }
        }
    }
}

@Composable
private fun OptionsDialog(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = content) },
        confirmButton = { TextButton(onClick = close) { Text("關閉") } },
    )
}

@Composable
private fun DialogAction(label: String, click: () -> Unit) {
    Text(label, Modifier.fillMaxWidth().heightIn(min = SGlineSpacing.touch).sgClickable(onClick = click)
        .padding(vertical = SGlineSpacing.md), style = MaterialTheme.typography.bodyLarge)
}

@Composable
internal fun WidthDialog(width: Float, close: () -> Unit, apply: (Float) -> Unit) {
    var mm by remember { mutableFloatStateOf((width * 25.4f / 72f).coerceIn(DiskModel.WIDTH_MIN_MM, DiskModel.WIDTH_MAX_MM)) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("筆畫粗細") },
        text = {
            Column {
                Text("${DiskModel.formatMm(mm)} mm")
                Slider(mm, { mm = it }, valueRange = DiskModel.WIDTH_MIN_MM..DiskModel.WIDTH_MAX_MM,
                    steps = DiskModel.WIDTH_SLIDER_STEPS)
            }
        },
        confirmButton = { TextButton(onClick = { apply(mm) }) { Text("確定") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun RewindDialog(depth: Int, close: () -> Unit, rewind: (Int) -> Unit) {
    var count by remember(depth) { mutableIntStateOf(0) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("倒帶") },
        text = {
            Column {
                Text(if (depth > 0) "回到 $count 步前" else "目前沒有可以復原的操作。")
                if (depth > 0) Slider(count.toFloat(), { count = it.toInt() }, valueRange = 0f..depth.toFloat())
            }
        },
        confirmButton = { TextButton(onClick = { rewind(count) }, enabled = count > 0) { Text("確定") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}
