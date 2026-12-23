package sgline.app.courses

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sgline.app.courses.model.Course
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineMotion
import sgline.app.design.SGlineSpacing as Space
import sgline.app.design.sgClickable
import sgline.app.library.Library
import sgline.app.settings.MissingKey

private enum class Form {
    Create, Edit, Delete, Chapter, DeleteChapter, Item, DeleteItem, Link, Move, Organize, History, Books,
}

@Composable
internal fun CoursesScreen(
    library: Library,
    onJump: (String, Int, String) -> Unit,
    onBack: () -> Unit,
    onOrganizePage: () -> Unit,
    current: CoursePage? = null,
    initialCourseId: String? = null,
    showHistory: Boolean = false,
    onSettings: () -> Unit,
    onOrganizeRef: (String, Int, String) -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val repository = remember(app) { app.courseRepository() }
    val access = remember(app) { LocalCourseAccess(app) }
    val scope = rememberCoroutineScope()
    val revision by courseRevisions.collectAsState()
    var list by remember { mutableStateOf<List<Course>>(emptyList()) }
    var id by rememberSaveable(initialCourseId) { mutableStateOf(initialCourseId) }
    var entryId by rememberSaveable { mutableStateOf<String?>(null) }
    var chapterId by remember { mutableStateOf<String?>(null) }
    var graph by rememberSaveable(id) { mutableStateOf(false) }
    var form by remember(showHistory) { mutableStateOf(if (showHistory) Form.History else null) }
    var busy by remember { mutableStateOf(false) }
    var aiJob by remember { mutableStateOf<Job?>(null) }
    var failure by remember { mutableStateOf("") }
    var missingKey by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    val course = list.firstOrNull { it.id == id } ?: list.firstOrNull()
    val entry = entryId?.let { course?.items?.get(it) }
    // Freeze an open editor's base document. The repository rejects stale saves after a worker update.
    val canRefresh = form == null || list.isEmpty()
    LaunchedEffect(revision, retry, canRefresh) {
        if (!canRefresh) return@LaunchedEffect
        try {
            list = withContext(Dispatchers.IO) { repository.list() }
            if (list.none { it.id == id }) id = list.firstOrNull()?.id
            failure = ""
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failure = "无法读取课程" }
    }
    val back: () -> Unit = {
        when {
            form != null -> form = null
            entryId != null -> entryId = null
            else -> onBack()
        }
    }
    BackHandler(onBack = back)
    fun notice(text: String) { scope.launch { snackbar.showSnackbar(text) } }
    fun perform(organizing: Boolean = false, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        val job = scope.launch {
            try {
                work()
                form = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: MissingKey) { missingKey = true; form = null }
            catch (error: Exception) {
                failure = error.message?.take(120) ?: "操作未完成，原课程已保留"
            } finally { busy = false; aiJob = null }
        }
        if (organizing && job.isActive) aiJob = job
    }
    fun save(before: Course, result: Course, openId: String? = entryId) = perform {
        withContext(Dispatchers.IO) { repository.save(before, result) }
        entryId = openId
    }
    fun resolve(src: String, action: (String, Int, String) -> Unit) = perform {
        val at = withContext(Dispatchers.IO) { library.resolveSource(src).address }
        action(at.bookId, at.number, at.target)
    }
    Box(Modifier.fillMaxSize()) {
        if (course == null && failure.isEmpty()) CircularProgressIndicator(Modifier.align(Alignment.Center))
        if (course != null) Column(Modifier.fillMaxSize()) {
            CourseHeader(course, list, back, { selected ->
                id = selected.id
                entryId = null
            }, { if (!busy) form = it }, onOrganizePage.takeIf { current != null }, onSettings)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (aiJob != null) Row(Modifier.fillMaxWidth().padding(horizontal = Space.lg),
                verticalAlignment = Alignment.CenterVertically) {
                Text("正在整理课程…", Modifier.weight(1f))
                TextButton(onClick = { aiJob?.cancel() }) { Text("取消整理") }
            }
            Crossfade(entry, Modifier.weight(1f), SGlineMotion.tween(), label = "条目详情") { detail ->
                if (detail == null) CourseOverview(course, graph, { graph = it },
                    editChapter = { chapter -> if (!busy) { chapterId = chapter?.id; form = Form.Chapter } },
                    newItem = { chapter -> if (!busy) { chapterId = chapter; form = Form.Item } },
                    openItem = { entryId = it })
                else CourseDetail(course, detail, library,
                    edit = { if (!busy) {
                        chapterId = course.chapters.firstOrNull { detail.id in it.items }?.id
                        form = Form.Item
                    } },
                    move = if (list.size > 1) ({ if (!busy) form = Form.Move }) else null,
                    link = { if (!busy) form = Form.Link }, open = { entryId = it },
                    jump = { resolve(it, onJump) }, organize = { resolve(it, onOrganizeRef) })
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    if (course != null) {
        val chapter = course.chapters.firstOrNull { it.id == chapterId }
        val dismiss: () -> Unit = { if (!busy) form = null }
        when (form) {
            null -> Unit
            Form.Create -> CourseEditor(null, dismiss) { title, summary -> perform {
                id = withContext(Dispatchers.IO) { repository.create(title, summary).id }
                entryId = null
            } }
            Form.Edit -> CourseEditor(course, dismiss) { title, summary ->
                save(course, course.copy(title = title, summary = summary))
            }
            Form.Chapter -> ChapterEditor(course, chapter, dismiss, { save(course, it) }, { form = Form.DeleteChapter })
            Form.Item -> ItemEditor(course, entry, chapterId, dismiss,
                { changed, open -> save(course, changed, open) }, { form = Form.DeleteItem })
            Form.Link -> if (entry != null) CourseSourcesForm(library, current, false, dismiss) { sources, tag ->
                val refs = sources.map { it.reference(tag, System.currentTimeMillis()) }
                val changed = entry.copy(refs = entry.refs + refs)
                save(course, course.copy(items = course.items + (entry.id to changed)))
            }
            Form.Move -> if (entry != null) MoveItemForm(list.filterNot { it.id == course.id }, dismiss) { target, dest ->
                perform { id = withContext(Dispatchers.IO) { repository.move(course, entry.id, target, dest).id } }
            }
            Form.Delete -> CourseForm("删除课程？", dismiss, { perform {
                withContext(Dispatchers.IO) {
                    access.setBooks(course.id, emptySet())
                    repository.delete(course)
                }
                entryId = null
                id = null
            } }, action = "删除") { Text("删除《${course.title}》前会保留快照，可在历史快照中恢复。") }
            Form.DeleteChapter -> if (chapter != null) CourseForm("删除章节？", dismiss,
                { save(course, course.copy(chapters = course.chapters - chapter)) }, action = "删除") {
                Text("移除「${chapter.title}」及其先修关系。条目将移至首章或未分章。")
            }
            Form.DeleteItem -> if (entry != null) CourseForm("删除条目？", dismiss,
                { save(course, course.copy(items = course.items - entry.id), null) }, action = "删除") {
                Text("移除「${entry.title}」及其先修关系。原笔记不会受影响。")
            }
            Form.Books -> BookAccessForm(course, library, access, dismiss) { ids -> perform {
                withContext(Dispatchers.IO) { access.setBooks(course.id, ids) }
                notice(if (ids.isEmpty()) "已取消此课程的笔记本授权" else "已关联 ${ids.size} 本笔记，自动整理条件可在设置中调整")
            } }
            Form.Organize -> CourseSourcesForm(library, current, true, dismiss) { sources, _ ->
                form = null
                perform(organizing = true) {
                    val result = withContext(Dispatchers.IO) { app.courseOrganizer(repository).organize(course, sources) }
                    notice("整理完成 · 忽略 ${result.rejectedRefs} 条无效引用 · 保护 ${result.skippedLockedFields} 个锁定字段")
                }
            }
            Form.History -> HistoryForm(repository, course, list, dismiss) { selected, name, deleted -> perform {
                id = withContext(Dispatchers.IO) { repository.rollback(selected, name, deleted).id }
                entryId = null
                notice("已恢复快照")
            } }
        }
    }
    if (missingKey) AlertDialog(onDismissRequest = { missingKey = false },
        text = { Text("请先在设置中配置 AI 模型和密钥。") },
        confirmButton = { Button(onClick = { missingKey = false; onSettings() }) { Text("去设置") } },
        dismissButton = { TextButton(onClick = { missingKey = false }) { Text("取消") } })
    if (failure.isNotEmpty()) AlertDialog(onDismissRequest = { failure = "" },
        text = { Text(failure) }, confirmButton = { TextButton(onClick = {
            failure = ""; form = null; retry++
        }) { Text("刷新课程") } }, dismissButton = { TextButton(onClick = {
            failure = ""; if (list.isEmpty()) onBack()
        }) { Text(if (list.isEmpty()) "返回" else "关闭") } })
}

@Composable
private fun CourseHeader(course: Course, courses: List<Course>, back: () -> Unit, select: (Course) -> Unit,
    show: (Form) -> Unit, organizePage: (() -> Unit)?, settings: () -> Unit) {
    var selecting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.xs, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) { Icon(SGlineIcons.ChevronLeft, "返回") }
        Box(Modifier.weight(1f)) {
            Row(Modifier.heightIn(min = Space.touch).sgClickable { selecting = true },
                verticalAlignment = Alignment.CenterVertically) {
                Text(course.title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(SGlineIcons.ChevronDown, "切换课程")
            }
            DropdownMenu(selecting, { selecting = false }) {
                courses.forEach { option ->
                    DropdownMenuItem(text = { Text(option.title) }, onClick = { selecting = false; select(option) })
                }
                HorizontalDivider()
                DropdownMenuItem(text = { Text("新建课程") }, leadingIcon = { Icon(SGlineIcons.Plus, null) },
                    onClick = { selecting = false; show(Form.Create) })
            }
        }
        Button(onClick = { show(Form.Organize) }) { Text("AI 整理") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(SGlineIcons.More, "课程操作") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("新建课程") }, onClick = { menu = false; show(Form.Create) })
                DropdownMenuItem(text = { Text("编辑课程") }, onClick = { menu = false; show(Form.Edit) })
                if (organizePage != null) DropdownMenuItem(text = { Text("整理一页") },
                    onClick = { menu = false; organizePage() })
                DropdownMenuItem(text = { Text("历史快照") }, onClick = { menu = false; show(Form.History) })
                DropdownMenuItem(text = { Text("关联笔记本") }, onClick = { menu = false; show(Form.Books) })
                DropdownMenuItem(text = { Text("整理设置") }, onClick = { menu = false; settings() })
                if (course.id != Course.INBOX_ID) DropdownMenuItem(text = {
                    Text("删除课程", color = MaterialTheme.colorScheme.error)
                }, onClick = { menu = false; show(Form.Delete) })
            }
        }
    }
}
