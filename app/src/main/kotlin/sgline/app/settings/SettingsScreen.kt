package sgline.app.settings

import sgline.app.i18n.LocalUiLanguage
import sgline.app.i18n.UiLanguage
import sgline.app.i18n.problem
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
    val ui = LocalUiLanguage.current
    val context = LocalContext.current.applicationContext
    val ai = remember(context) { AiService(context) }
    var ready by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { ready = ai.configured() }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = SGlineSpacing.lg, vertical = SGlineSpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(SGlineSpacing.md)) {
        Row(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(ui.settings, Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
            TextButton(onClick = onBack) { Text(if (hasBook) ui.backToNote else ui.back) }
        }
        Surface(Modifier.widthIn(max = 760.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large,
            color = colors.surfaceContainerLow) {
            FlowRow(Modifier.padding(horizontal = SGlineSpacing.lg, vertical = SGlineSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.md), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(ui.chooseLanguage, style = MaterialTheme.typography.titleMedium)
                Options(UiLanguage.entries.map { it to it.displayName }, prefs.language) { change(prefs.copy(language = it)) }
            }
        }
        Group(ui.modelGroup, if (ready) ui.keySaved else ui.noKeySaved, expandedInitially = true) {
            ModelForm(ai, ready) { refresh++; onModelChanged() }
            HorizontalDivider()
            Toggle(ui.proactive, prefs.auto, ui.proactiveHint) {
                change(prefs.copy(auto = it))
            }
            AnimatedVisibility(prefs.auto) {
                Column {
                    var every by remember(prefs.every) { mutableFloatStateOf(prefs.every.toFloat()) }
                    Text(ui.pauseCount(every.toInt()))
                    Slider(every, { every = it }, valueRange = 20f..200f, steps = 17,
                        onValueChangeFinished = { change(prefs.copy(every = every.toInt())) })
                    Options(listOf("quiet" to ui.quiet, "normal" to ui.normal, "always" to ui.always), prefs.talk) { change(prefs.copy(talk = it)) }
                }
            }
        }
        Group(ui.appearance, if (prefs.dark) ui.dark else ui.light) {
            Text(ui.fontName, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Toggle(ui.darkMode, prefs.dark) { change(prefs.copy(dark = it)) }
            Text(ui.paper, style = MaterialTheme.typography.titleSmall)
            Options(listOf(Paper.DOTS to ui.dots, Paper.LINES to ui.ruled, Paper.GRID to ui.grid, Paper.PLAIN to ui.plain), prefs.paper) {
                change(prefs.copy(paper = it))
            }
            Toggle(ui.leftHand, prefs.left) { change(prefs.copy(left = it)) }
            Toggle(ui.radialMenu, prefs.disk, ui.radialHint) { change(prefs.copy(disk = it)) }
        }
        Group(ui.courseReview, if (prefs.idle || prefs.charging) ui.manualAndAuto else ui.manualOnly) {
            Text(ui.reviewHelp, style = MaterialTheme.typography.bodyMedium)
            Toggle(ui.reviewIdle, prefs.idle) { change(prefs.copy(idle = it)) }
            Toggle(ui.reviewCharging, prefs.charging, ui.reviewWhen) { change(prefs.copy(charging = it)) }
            OutlinedButton(onClick = onHistory) { Text(ui.restoreHistory) }
        }
        Group(ui.transferGroup, if (transferOpen) ui.transferActive else ui.transferOff) {
            Text(if (hasBook) ui.trustedNetwork else ui.openFromFront)
            OutlinedButton(onClick = onTransfer, enabled = hasBook) { Text(ui.startTransfer) }
            Text(if (backup) ui.backupOn else ui.backupOff)
            OutlinedButton(onClick = onBackup) { Text(if (backup) ui.changeFolder else ui.selectFolder) }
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
    val ui = LocalUiLanguage.current
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(service.config()) }
    var key by remember { mutableStateOf("") }
    var status by remember(ui) { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<Job?>(null) }
    val enabled = active == null
    fun runAction(work: suspend () -> String) {
        if (!enabled) return
        status = ""; failed = false
        val job = scope.launch {
            try { status = work() }
            catch (e: CancellationException) { status = ui.cancelled; throw e }
            catch (_: MissingKey) { failed = true; status = ui.keyRequired }
            catch (e: Exception) { failed = true; status = ui.problem(e, ui.failed) }
            finally { active = null }
        }
        if (job.isActive) active = job
    }
    Text(ui.modelHelp, style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(config.baseUrl, { config = config.copy(baseUrl = it.take(500)) }, Modifier.fillMaxWidth(),
        label = { Text(ui.endpoint) }, enabled = enabled, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    OutlinedTextField(config.model, { config = config.copy(model = it.take(128)) }, Modifier.fillMaxWidth(),
        label = { Text(ui.model) }, enabled = enabled, singleLine = true)
    OutlinedTextField(key, { key = it.take(4096) }, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(if (ready && config.baseUrl == service.config().baseUrl) ui.keepKey else ui.apiKey) },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    Toggle(ui.stream, config.stream, enabled = enabled) { config = config.copy(stream = it) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.sm)) {
        Button(enabled = enabled, onClick = { runAction {
            config = config.copy(baseUrl = config.baseUrl.trim().trimEnd('/'), model = config.model.trim())
            service.save(config, key); key = ""; onChanged(); ui.saved
        } }) { Text(ui.saveSettings) }
        OutlinedButton(onClick = { if (!enabled) active?.cancel() else runAction {
            service.test(config, key); ui.connected
        } }) { Text(if (enabled) ui.testConnection else ui.cancel) }
    }
    if (ready) TextButton(enabled = enabled, onClick = { runAction {
        service.clear(); key = ""; onChanged(); ui.keyRemoved
    } }) { Text(ui.removeKey, color = MaterialTheme.colorScheme.error) }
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
