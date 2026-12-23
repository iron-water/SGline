package sgline.app.settings

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import sgline.app.design.*
import sgline.scene.Paper

@Composable
internal fun SettingsScreen(
    prefs: Preferences, change: (Preferences) -> Unit, hasBook: Boolean, backup: Boolean, transferOpen: Boolean,
    onTransfer: () -> Unit, onBackup: () -> Unit, onHistory: () -> Unit, onModelChanged: () -> Unit, onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val ai = remember(context) { AiService(context) }
    var ready by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { ready = ai.configured() }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = SGlineSpacing.lg, vertical = SGlineSpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(SGlineSpacing.md)) {
        Row(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("设置", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
            TextButton(onClick = onBack) { Text(if (hasBook) "返回笔记" else "返回") }
        }
        Group("AI 模型", if (ready) "密钥已加密保存" else "去设置配置 AI", expandedInitially = true) {
            ModelForm(ai, ready) { refresh++; onModelChanged() }
            HorizontalDivider()
            Toggle("主动模式", prefs.auto, "关闭时仅在你提问后发送笔记正面。开启后也会按停笔和笔数触发。") {
                change(prefs.copy(auto = it))
            }
            AnimatedVisibility(prefs.auto) {
                Column {
                    var every by remember(prefs.every) { mutableFloatStateOf(prefs.every.toFloat()) }
                    Text("每 ${every.toInt()} 笔停笔后检查")
                    Slider(every, { every = it }, valueRange = 20f..200f, steps = 17,
                        onValueChangeFinished = { change(prefs.copy(every = every.toInt())) })
                    Options(listOf("quiet" to "安静", "normal" to "普通", "always" to "每次"), prefs.talk) { change(prefs.copy(talk = it)) }
                }
            }
        }
        Group("外观与书写", if (prefs.dark) "深色" else "浅色") {
            Text("思源黑体 · Noto Sans SC", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Toggle("深色模式", prefs.dark) { change(prefs.copy(dark = it)) }
            Text("纸型", style = MaterialTheme.typography.titleSmall)
            Options(listOf(Paper.DOTS to "点阵", Paper.LINES to "横线", Paper.GRID to "方格", Paper.PLAIN to "空白"), prefs.paper) {
                change(prefs.copy(paper = it))
            }
            Toggle("左手书写", prefs.left) { change(prefs.copy(left = it)) }
            Toggle("书写圆盘", prefs.disk, "在纸面呼出常用笔具与操作，左右手布局跟随上方设置。") { change(prefs.copy(disk = it)) }
        }
        Group("课程整理", if (prefs.idle || prefs.charging) "自动与手动" else "仅手动") {
            Text("在课程内点 AI 整理可手动运行。自动整理需先在课程的更多菜单关联笔记本，仅发送已授权的正面内容，可能产生模型费用。", style = MaterialTheme.typography.bodyMedium)
            Toggle("空闲 30 分钟后整理", prefs.idle) { change(prefs.copy(idle = it)) }
            Toggle("充电时整理", prefs.charging, "任一已开启条件满足后，由系统在联网时安排。") { change(prefs.copy(charging = it)) }
            OutlinedButton(onClick = onHistory) { Text("查看与回退历史快照") }
        }
        Group("局域网互传与备份", if (transferOpen) "互传中" else "互传已关闭") {
            Text(if (hasBook) "仅在互传窗口打开时提供配对，限可信局域网。" else "从笔记正面进入设置即可开启互传。")
            OutlinedButton(onClick = onTransfer, enabled = hasBook) { Text("开启局域网互传") }
            Text(if (backup) "已选择备份目录，离开笔记时同步。" else "还未设置备份目录。")
            OutlinedButton(onClick = onBackup) { Text(if (backup) "更换备份目录" else "选择备份目录") }
        }
        Spacer(Modifier.height(SGlineSpacing.lg))
    }
}

@Composable
private fun Group(title: String, detail: String, expandedInitially: Boolean = false, body: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(expandedInitially) }
    Surface(Modifier.widthIn(max = 760.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            Row(Modifier.fillMaxWidth().sgClickable { expanded = !expanded }.padding(SGlineSpacing.lg),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.sm)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if (expanded) "−" else "+", style = MaterialTheme.typography.titleLarge)
            }
            AnimatedVisibility(expanded, enter = expandVertically(SGlineMotion.tween()) + fadeIn(SGlineMotion.tween()),
                exit = shrinkVertically(SGlineMotion.tween()) + fadeOut(SGlineMotion.tween())) {
                Column(Modifier.fillMaxWidth().padding(horizontal = SGlineSpacing.lg).padding(bottom = SGlineSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(SGlineSpacing.sm), content = body)
            }
        }
    }
}

@Composable
private fun ModelForm(service: AiService, ready: Boolean, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(service.config()) }
    var key by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<Job?>(null) }
    val enabled = active == null
    fun runAction(work: suspend () -> String) {
        if (!enabled) return
        status = ""; failed = false
        val job = scope.launch {
            try { status = work() }
            catch (e: CancellationException) { status = "已取消"; throw e }
            catch (e: Exception) { failed = true; status = e.message ?: "操作失败" }
            finally { active = null }
        }
        if (job.isActive) active = job
    }
    Text("DeepSeek Flash 默认关闭思考，也可填写兼容 OpenAI 的 HTTPS 网关。", style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(config.baseUrl, { config = config.copy(baseUrl = it.take(500)) }, Modifier.fillMaxWidth(),
        label = { Text("服务地址") }, enabled = enabled, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    OutlinedTextField(config.model, { config = config.copy(model = it.take(128)) }, Modifier.fillMaxWidth(),
        label = { Text("模型") }, enabled = enabled, singleLine = true)
    OutlinedTextField(key, { key = it.take(4096) }, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(if (ready && config.baseUrl == service.config().baseUrl) "API Key · 留空保留原密钥" else "API Key") },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    Toggle("流式回答", config.stream, enabled = enabled) { config = config.copy(stream = it) }
    Row(horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.sm)) {
        Button(enabled = enabled, onClick = { runAction {
            config = config.copy(baseUrl = config.baseUrl.trim().trimEnd('/'), model = config.model.trim())
            service.save(config, key); key = ""; onChanged(); "已保存"
        } }) { Text("保存设置") }
        OutlinedButton(onClick = { if (!enabled) active?.cancel() else runAction {
            service.test(config, key); "连接成功，未发送笔记内容"
        } }) { Text(if (enabled) "测试连接" else "取消") }
    }
    if (ready) TextButton(enabled = enabled, onClick = { runAction {
        service.clear(); key = ""; onChanged(); "已移除密钥"
    } }) { Text("移除密钥", color = MaterialTheme.colorScheme.error) }
    if (active != null) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status.isNotEmpty()) Text(status, color = if (failed) MaterialTheme.colorScheme.error else LocalSGlineColors.current.ai)
}

@Composable
private fun Toggle(title: String, checked: Boolean, hint: String = "", enabled: Boolean = true, update: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = SGlineSpacing.touch).sgClickable(enabled) { update(!checked) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.md)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun <T> Options(values: List<Pair<T, String>>, selected: T, update: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.sm)) {
        values.forEach { (value, label) -> FilterChip(selected == value, { update(value) }, label = { Text(label) }) }
    }
}
