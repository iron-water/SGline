package sgline.app.sync

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import sgline.app.export.pageNumber
import sgline.app.export.stagePublicNote
import sgline.app.i18n.UiLanguage
import sgline.scene.Page
import sgline.scene.Stroke
import sgline.store.PageLog

internal const val MAX_SYNC_PAGES = 999
internal const val MAX_SYNC_JSON = 1024 * 1024
private const val MAX_PAGE_FILE = 8L * 1024 * 1024

internal data class SyncFile(val file: File, val sha256: String, val size: Long)
internal data class SyncPage(val sgp: SyncFile, val png: SyncFile)
internal data class SyncArchive(val noteMd: String, val pages: Map<Int, SyncPage>, val updated: Long)

/** Builds a stable public archive from the selected book in a private cache directory. */
internal fun stageArchive(
    note: File,
    staging: File,
    renderPreview: (Page, File) -> Unit,
    ui: UiLanguage = UiLanguage.Chinese,
): SyncArchive {
    val public = stagePublicNote(note, staging, ui)
    if (public.assets.isNotEmpty()) Files.createDirectory(File(staging, "assets").toPath())
    for (source in public.assets) {
        val copy = File(staging, "assets/${source.name}")
        Files.copy(source.toPath(), copy.toPath(), NOFOLLOW_LINKS)
        if (!Files.isRegularFile(copy.toPath(), NOFOLLOW_LINKS)) throw SyncFailure("圖片原檔無法讀取")
    }
    var updated = 0L
    val pages = buildMap {
        for (log in public.pages) {
            val number = checkNotNull(pageNumber(log.name))
            if (number > MAX_SYNC_PAGES) throw SyncFailure("每本筆記最多可同步 999 頁")
            val sgp = syncFile(log)
            val page = PageLog(log).readPage()
            val preview = File(log.parentFile, "${log.nameWithoutExtension}.png")
            renderPreview(page, preview)
            put(number, SyncPage(sgp, syncFile(preview)))
            for (stroke in page.items.filterIsInstance<Stroke>()) updated = maxOf(updated, stroke.started)
        }
    }
    val markdown = public.documents.single { it.name == "note.md" }
    if (markdown.length() > MAX_SYNC_JSON) throw SyncFailure("筆記的 Markdown 超過 1 MiB")
    val noteMd = buildString {
        append(markdown.readText())
        if (pages.isNotEmpty()) {
            appendLine()
            appendLine("## ${ui.sourcePreview}")
            for ((number, page) in pages) {
                appendLine()
                appendLine("![${ui.page(number)}](pages/${page.png.file.name})")
            }
        }
    }
    if (noteMd.toByteArray().size > MAX_SYNC_JSON) throw SyncFailure("筆記的 Markdown 超過 1 MiB")
    return SyncArchive(noteMd, pages, updated)
}

private fun syncFile(file: File): SyncFile {
    val size = file.length()
    if (size > MAX_PAGE_FILE) throw SyncFailure("單個頁面檔案超過 8 MiB")
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return SyncFile(file, digest.digest().toHexString(), size)
}
