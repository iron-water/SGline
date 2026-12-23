package sgline.app.export

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import org.json.JSONException
import org.json.JSONObject
import sgline.app.i18n.UiLanguage
import sgline.scene.Edit
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Stroke
import sgline.store.PageLog

internal data class PublicNote(
    val id: String,
    val pages: List<File>,
    val assets: List<File>,
    val documents: List<File>,
)

private val noteId = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
private const val PAGE_BATCH_BYTES = 8L * 1024 * 1024

internal fun stagePublicNote(note: File, staging: File, ui: UiLanguage = UiLanguage.Chinese): PublicNote {
    val id = note.name
    require(noteId.matches(id)) { "Invalid backup note id" }
    val source = directory(note)
    val inputMetadata = regularFile(source, "note.json").let { file ->
        try {
            JSONObject(file.readText())
        } catch (invalid: JSONException) {
            throw IOException("Invalid note metadata", invalid)
        }
    }
    require(inputMetadata.optInt("v", 1) == 1) { "Unsupported note version" }
    require(inputMetadata.isNull("id") || inputMetadata.optString("id") == id) { "Backup note id mismatch" }
    val title = if (inputMetadata.isNull("title")) "" else inputMetadata.optString("title")
    val sourcePages = directory(child(source, "pages"))
    val pageFiles = sourcePages.listFiles()?.mapNotNull { file ->
        pageNumber(file.name)?.let { it to file.name }
    }?.sortedBy { it.first } ?: throw IOException("Cannot list note pages")
    val pageCount = maxOf(1, inputMetadata.optInt("pages", 1), pageFiles.lastOrNull()?.first ?: 0)
    val stagingPages = Files.createDirectory(File(staging, "pages").toPath()).toFile()
    val pages = mutableListOf<Pair<Int, Page>>()
    val logs = mutableListOf<File>()
    val assetNames = linkedSetOf<String>()
    var highestNumber = 0L
    for ((number, filename) in pageFiles) {
        val sourceLog = regularFile(sourcePages, filename)
        child(sourcePages, "$filename.snapshot")  // PageLog may open this sibling.
        val items = PageLog(sourceLog).readPage().exportable().map { item ->
            highestNumber = maxOf(highestNumber, idNumber(item.id))
            when (item) {
                is Stroke -> {
                    highestNumber = maxOf(highestNumber, idNumber(item.line))
                    item.copy(qa = "")
                }
                is Obj -> {
                    val body = if (item.kind != "image") {
                        item.body
                    } else if (isPngAssetName(item.body)) {
                        assetNames.add(item.body)
                        item.body
                    } else {
                        ""
                    }
                    item.copy(body = body, qa = "", source = "")
                }
            }
        }
        pages.add(number to Page(items))
        val log = File(stagingPages, filename)
        writePage(log, items)
        logs.add(log)
    }
    val assets = if (assetNames.isEmpty()) emptyList() else {
        val sourceAssets = directory(child(source, "assets"))
        assetNames.map { regularFile(sourceAssets, it) }
    }

    val metadata = File(staging, "note.json").apply {
        writeText(JSONObject().put("v", 1).put("id", id).put("title", title).put("pages", pageCount).toString())
    }
    val markdown = File(staging, "note.md").apply { writeText(numberedNoteMarkdown(pages, title, ui)) }
    // Document allocates its next id above the restored counter.
    val numbers = File(staging, "numbers").apply { writeText(highestNumber.toString()) }
    return PublicNote(id, logs, assets, listOf(numbers, markdown, metadata))
}

internal fun pageNumber(name: String): Int? {
    if (!name.endsWith(".sgp")) return null
    val digits = name.removeSuffix(".sgp")
    val number = digits.toIntOrNull() ?: return null
    return number.takeIf { it > 0 && digits == it.toString().padStart(3, '0') }
}

private fun idNumber(id: String): Long = id.takeLastWhile { it in '0'..'9' }.toLongOrNull() ?: 0L

private fun writePage(file: File, items: List<Item>) {
    if (items.isEmpty()) {
        Files.createFile(file.toPath())
        return
    }
    val log = PageLog(file)
    var start = 0
    var bytes = 0L
    for ((index, item) in items.withIndex()) {
        // Upper bounds for UTF-8 text and the five varuint fields in each point.
        val itemBytes = 64 + item.id.length * 3L + when (item) {
            is Stroke -> item.line.length * 3L + item.points.size * 25L
            is Obj -> (item.kind.length.toLong() + item.body.length) * 3L
        }
        if (index > start && bytes + itemBytes > PAGE_BATCH_BYTES) {
            log.append(Edit(put = items.subList(start, index), time = 0))
            start = index
            bytes = 0L
        }
        bytes += itemBytes
    }
    log.append(Edit(put = items.subList(start, items.size), time = 0))
}

private fun directory(file: File): File {
    if (!Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) throw IOException("Invalid backup source directory")
    return file.canonicalFile
}

private fun child(parent: File, name: String): File {
    val file = File(parent, name)
    if (Files.isSymbolicLink(file.toPath()) || file.canonicalFile.parentFile != parent) {
        throw IOException("Backup source path is outside its directory")
    }
    return file
}

private fun regularFile(parent: File, name: String): File {
    val file = child(parent, name)
    if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) throw IOException("Missing backup source file: $name")
    return file
}
