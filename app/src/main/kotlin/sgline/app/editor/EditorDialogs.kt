package sgline.app.editor

import sgline.app.i18n.LocalUiLanguage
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
    val ui = LocalUiLanguage.current
    val title = when (panel) {
        EditorPanel.Formula -> ui.inputFormula
        EditorPanel.Convert -> ui.toLatex
        EditorPanel.Text -> ui.insertText
        EditorPanel.Title -> ui.notebookName
        EditorPanel.Pin -> ui.pinProblem
        EditorPanel.FillAnswer -> ui.fillAnswer
        EditorPanel.EditObject -> ui.editContent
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
                    label = { Text(if (math) "LaTeX" else ui.content) })
                if (panel == EditorPanel.Pin) DialogAction(ui.pinImage, pinImage)
            }
        },
        confirmButton = { TextButton(onClick = { save(value) }, enabled = valid) { Text(ui.confirm) } },
        dismissButton = { TextButton(onClick = close) { Text(ui.cancel) } },
    )
}

@Composable
internal fun InsertOptions(front: Boolean, components: Map<String, String>, command: (String) -> Unit, close: () -> Unit) {
    val ui = LocalUiLanguage.current
    OptionsDialog(ui.insert, close) {
        DialogAction(ui.latex) { command("formula") }
        DialogAction(ui.text) { command("text") }
        DialogAction(ui.imageOrPdf) { command("image") }
        if (front) DialogAction(ui.pinProblem) { command("pin") }
        HorizontalDivider()
        for ((kind, name) in components) DialogAction(name) { command(kind) }
        DialogAction(ui.components) { command("customLibrary") }
        HorizontalDivider()
        DialogAction(ui.addPage) { command("newPage") }
    }
}

@Composable
internal fun AskOptions(
    front: Boolean, busy: Boolean, mine: Boolean, recorded: Boolean,
    command: (String) -> Unit, close: () -> Unit,
) {
    val ui = LocalUiLanguage.current
    OptionsDialog(ui.askOptions, close) {
        if (front) {
            if (busy) DialogAction(ui.stop) { command("cancelAI") }
            DialogAction(ui.hint) { command("hint") }
            DialogAction(ui.check) { command("check") }
            DialogAction(ui.explain) { command("explain") }
            DialogAction(ui.draw) { command("draw") }
            DialogAction(if (mine) ui.showAnswers else ui.onlyMine) { command("mine") }
        } else Text(ui.privateDraft)
        HorizontalDivider()
        DialogAction(ui.modelSettings) { command("settings") }
        if (recorded) Text(ui.localRecording)
        DialogAction(ui.loadReplay) { command("record") }
        if (recorded) DialogAction(ui.endReplay) { command("sample") }
    }
}

@Composable
internal fun ComponentPicker(list: () -> List<String>, close: () -> Unit, choose: (String) -> Unit) {
    val ui = LocalUiLanguage.current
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
    OptionsDialog(ui.components, close) {
        when {
            failed -> {
                Text(ui.componentsFailed)
                DialogAction(ui.retry) { attempt++ }
            }
            names == null -> Text(ui.readingComponents)
            names.isNullOrEmpty() -> Text(ui.componentHelp)
            else -> for (name in names.orEmpty()) DialogAction(name) { choose(name) }
        }
    }
}

@Composable
private fun OptionsDialog(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val ui = LocalUiLanguage.current
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = content) },
        confirmButton = { TextButton(onClick = close) { Text(ui.close) } },
    )
}

@Composable
private fun DialogAction(label: String, click: () -> Unit) {
    Text(label, Modifier.fillMaxWidth().heightIn(min = SGlineSpacing.touch).sgClickable(onClick = click)
        .padding(vertical = SGlineSpacing.md), style = MaterialTheme.typography.bodyLarge)
}

@Composable
internal fun WidthDialog(width: Float, close: () -> Unit, apply: (Float) -> Unit) {
    val ui = LocalUiLanguage.current
    var mm by remember { mutableFloatStateOf((width * 25.4f / 72f).coerceIn(DiskModel.WIDTH_MIN_MM, DiskModel.WIDTH_MAX_MM)) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(ui.lineWidth) },
        text = {
            Column {
                Text("${DiskModel.formatMm(mm)} mm")
                Slider(mm, { mm = it }, valueRange = DiskModel.WIDTH_MIN_MM..DiskModel.WIDTH_MAX_MM,
                    steps = DiskModel.WIDTH_SLIDER_STEPS)
            }
        },
        confirmButton = { TextButton(onClick = { apply(mm) }) { Text(ui.confirm) } },
        dismissButton = { TextButton(onClick = close) { Text(ui.cancel) } },
    )
}

@Composable
internal fun RewindDialog(depth: Int, close: () -> Unit, rewind: (Int) -> Unit) {
    val ui = LocalUiLanguage.current
    var count by remember(depth) { mutableIntStateOf(0) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(ui.rewind) },
        text = {
            Column {
                Text(if (depth > 0) ui.stepsBack(count) else ui.nothingToUndo)
                if (depth > 0) Slider(count.toFloat(), { count = it.toInt() }, valueRange = 0f..depth.toFloat())
            }
        },
        confirmButton = { TextButton(onClick = { rewind(count) }, enabled = count > 0) { Text(ui.confirm) } },
        dismissButton = { TextButton(onClick = close) { Text(ui.cancel) } },
    )
}
