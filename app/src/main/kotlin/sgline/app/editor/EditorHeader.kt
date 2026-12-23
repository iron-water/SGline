package sgline.app.editor

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import sgline.app.chrome.Header
import sgline.app.chrome.headerHeight
import sgline.app.design.LocalSGlineColors
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineMotion
import sgline.app.design.SGlineSpacing
import sgline.app.route.EditorPanel
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.Side

private sealed interface HeaderMode {
    data object Navigation : HeaderMode
    data object Streaming : HeaderMode
    data object ModelSetup : HeaderMode
    data class Notice(val text: String, val error: Boolean) : HeaderMode
    data object Correct : HeaderMode
    data class Selection(val items: List<Item>) : HeaderMode
    data class Answer(val items: List<Item>) : HeaderMode
}

/** Context commands share the first toolbar row. The second row stays available for recoloring. */
@Composable
internal fun EditorHeader(
    nav: EditorNavigation,
    state: EditorState,
    expanded: Boolean,
    togglePin: () -> Unit,
    clearSelection: () -> Unit,
) {
    val mode = when {
        state.savingError -> HeaderMode.Notice("存檔失敗，請釋放空間後重試", true)
        state.needsKey && state.side == Side.FRONT -> HeaderMode.ModelSetup
        state.panel == EditorPanel.Correct -> HeaderMode.Correct
        state.aiBusy && state.side == Side.FRONT -> HeaderMode.Streaming
        state.notice.isNotBlank() -> HeaderMode.Notice(state.notice, false)
        state.selection.isNotEmpty() -> HeaderMode.Selection(state.selection)
        state.answer.isNotEmpty() && state.side == Side.FRONT -> HeaderMode.Answer(state.answer)
        else -> HeaderMode.Navigation
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(headerHeight)) {
        val showDisk = state.diskEnabled && maxWidth >= 540.dp
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            if (mode != HeaderMode.Navigation) {
                IconButton(onClick = { nav.command("menu") }) { Icon(SGlineIcons.Menu, "側欄") }
            }
            AnimatedContent(
                targetState = mode,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentKey = { it::class },
                transitionSpec = {
                    val direction = if (targetState == HeaderMode.Navigation) -1 else 1
                    (fadeIn(SGlineMotion.enter()) + slideInVertically(SGlineMotion.enter()) { direction * it / 4 }) togetherWith
                        (fadeOut(SGlineMotion.tween(SGlineMotion.Exit)) +
                            slideOutVertically(SGlineMotion.tween(SGlineMotion.Exit)) { -direction * it / 4 })
                },
                label = "選取操作",
            ) { row ->
                when (row) {
                    HeaderMode.Navigation -> {
                        val title = buildList {
                            if (state.side == Side.BACK) add("背面草稿 · 不送出、不匯出、不沉澱")
                            else {
                                if (state.mine) add("只看我寫的")
                                state.autoEvery?.let { add("主動 · 每 $it 筆") }
                            }
                            add(nav.book.title.ifBlank { "未命名" })
                        }.joinToString("  ·  ")
                        Header(title, nav.number, nav.book.pages, nav.command)
                    }
                    HeaderMode.ModelSetup -> ContextRow("关闭", { nav.command("dismissNotice") }) {
                        TextButton(onClick = { nav.command("settings") }) {
                            Text("去设置配置 AI", color = LocalSGlineColors.current.ai)
                        }
                    }
                    is HeaderMode.Notice -> Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.text, Modifier.weight(1f).padding(horizontal = SGlineSpacing.sm),
                            color = if (row.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!row.error) Command("关闭", "dismissNotice", nav)
                    }
                    HeaderMode.Streaming -> Row(Modifier.fillMaxSize().padding(horizontal = SGlineSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { nav.command("cancelAI") }) { Text("停止回答") }
                        Text(state.aiPreview().ifBlank { if (state.recorded) "本機回放中…" else "正在回答…" }, Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium, color = LocalSGlineColors.current.ai,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    HeaderMode.Correct -> ContextRow("取消", { nav.panel(EditorPanel.None) }) {
                        Text("輕點正確的行或子式", style = MaterialTheme.typography.bodyMedium)
                    }
                    is HeaderMode.Selection -> ContextRow("取消選取", clearSelection) {
                        val front = state.side == Side.FRONT
                        val obj = row.items.filterIsInstance<Obj>().singleOrNull()
                        if (front) Command("問", "ask", nav)
                        if (obj != null) {
                            if (obj.kind != "image") Command("編輯", "editObject", nav)
                            if (obj.source.contains('#')) Command("回原頁", "source", nav)
                            if (front && obj.kind == "component") Command("存到元件庫", "saveComponent", nav)
                        }
                        Command("轉公式", "convert", nav)
                        Command("移動", "move", nav)
                        Command("複製", "copy", nav)
                        if (front) {
                            Command("釘住", "pin", nav)
                            Command("課程", "courses", nav)
                        }
                        Command("刪除", "delete", nav)
                    }
                    is HeaderMode.Answer -> ContextRow("完成", { nav.chooseAnswer("") }) {
                        TextButton(onClick = { nav.panel(EditorPanel.Qa) }) { Text(if (state.recorded) "本機回放" else "問答") }
                        val seams = row.items.filter { it.seam != null }
                        if (seams.isNotEmpty()) Command(if (seams.any { it.folded }) "展開說明" else "收起說明", "fold", nav)
                        if (row.items.any { !it.kept }) Command("留下", "keep", nav)
                        Command("改指向", "correct", nav)
                        Command("刪除回答", "drop", nav)
                    }
                }
            }
            if (state.pin.isNotBlank() && !expanded) {
                val label = "展開題目"
                TextButton(onClick = togglePin, modifier = Modifier.widthIn(max = 124.dp)
                    .semantics { contentDescription = label }) {
                    Text(if (state.pin.startsWith("@asset:")) label else state.pin,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (showDisk) Command("圓盤", "disk", nav)
        }
    }
}

@Composable
private fun ContextRow(closeLabel: String, close: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxSize().padding(horizontal = SGlineSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = close) {
            Icon(SGlineIcons.ChevronLeft, null, Modifier.size(18.dp))
            Text(closeLabel, maxLines = 1)
        }
        VerticalDivider(Modifier.height(22.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
private fun Command(label: String, action: String, nav: EditorNavigation) {
    TextButton(onClick = { nav.command(action) }) { Text(label, maxLines = 1) }
}
