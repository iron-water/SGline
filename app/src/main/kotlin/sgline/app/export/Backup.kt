package sgline.app.export

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import sgline.app.i18n.UiLanguage

object Backup {
    /** Blocking I/O. The selected tree must allow creating, renaming and deleting files. */
    @Synchronized
    fun sync(context: Context, tree: Uri, note: File, ui: UiLanguage = UiLanguage.Chinese) {
        val root = DocumentFile.fromTreeUri(context, tree) ?: throw IOException("Invalid backup directory")
        if (!root.isDirectory || !root.canWrite()) throw IOException("Backup directory is not writable")
        val staging = Files.createTempDirectory(context.cacheDir.toPath(), "sgline-backup-").toFile()
        try {
            val public = stagePublicNote(note, staging, ui)
            val destination = SafFolder(context.contentResolver, root.uri).directory(public.id)
            val assets = destination.directory("assets")
            val pages = destination.directory("pages")
            // Put referenced assets in place before publishing the pages that use them.
            publishFiles(assets, public.assets)
            publishFiles(pages, public.pages)
            publishFiles(destination, public.documents)
            pruneFiles(pages, public.pages) { pageNumber(it) != null }
            pruneFiles(assets, public.assets, ::isPngAssetName)
        } finally {
            staging.deleteRecursively()
        }
    }
}

private class SafFolder(private val resolver: ContentResolver, private val uri: Uri) : BackupFolder {
    private data class Entry(val uri: Uri, val directory: Boolean)

    private val entries = mutableMapOf<String, Entry>()

    init {
        refresh()
    }

    override fun refresh() {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
        val loaded = resolver.query(children, columns, null, null, null)?.use { cursor ->
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) throw IOException("Backup directory is loading")
            buildMap<String, Entry> {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)
                    val child = DocumentsContract.buildDocumentUriUsingTree(uri, cursor.getString(1))
                    val entry = Entry(child, cursor.getString(2) == Document.MIME_TYPE_DIR)
                    if (put(name, entry) != null) throw IOException("Backup directory has duplicate names")
                }
            }
        } ?: throw IOException("Cannot list backup directory")
        entries.clear()
        entries.putAll(loaded)
    }

    fun directory(name: String): SafFolder {
        val entry = entries[name] ?: create(name, Document.MIME_TYPE_DIR)
        if (!entry.directory) throw IOException("Expected a backup directory: $name")
        return SafFolder(resolver, entry.uri)
    }

    override fun names(): Set<String> = entries.filterValues { !it.directory }.keys

    override fun contains(name: String): Boolean = entries[name]?.directory == false

    override fun input(name: String): InputStream = resolver.openInputStream(file(name).uri)
        ?: throw IOException("Cannot read backup file: $name")

    override fun output(name: String): OutputStream {
        val entry = create(name, "application/octet-stream")
        return resolver.openOutputStream(entry.uri, "wt") ?: throw IOException("Cannot write backup file: $name")
    }

    override fun move(from: String, to: String) {
        ensureVacant(to)
        val entry = file(from)
        val moved = DocumentsContract.renameDocument(resolver, entry.uri, to)
            ?: throw IOException("Cannot rename backup file: $from")
        try {
            checkName(moved, to)
        } catch (failure: Exception) {
            try {
                val restored = DocumentsContract.renameDocument(resolver, moved, from)
                    ?: throw IOException("Cannot restore backup file name: $from")
                checkName(restored, from)
                entries[from] = entry.copy(uri = restored)
            } catch (rollback: Exception) {
                failure.addSuppressed(rollback)
            }
            throw failure
        }
        entries.remove(from)
        entries[to] = entry.copy(uri = moved)
    }

    override fun delete(name: String) {
        if (!DocumentsContract.deleteDocument(resolver, file(name).uri)) {
            throw IOException("Cannot remove backup file: $name")
        }
        entries.remove(name)
    }

    private fun file(name: String): Entry = entries[name]?.takeUnless { it.directory }
        ?: throw IOException("Backup file not found: $name")

    private fun create(name: String, mime: String): Entry {
        ensureVacant(name)
        val created = DocumentsContract.createDocument(resolver, uri, mime, name)
            ?: throw IOException("Cannot create backup entry: $name")
        try {
            checkName(created, name)
        } catch (failure: Exception) {
            try {
                if (!DocumentsContract.deleteDocument(resolver, created)) throw IOException("Cannot remove unused backup entry")
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
        return Entry(created, mime == Document.MIME_TYPE_DIR).also { entries[name] = it }
    }

    private fun ensureVacant(name: String) {
        if (entries.keys.any { it.equals(name, ignoreCase = true) }) throw IOException("Backup name already exists: $name")
    }

    private fun checkName(document: Uri, name: String) {
        val actual = resolver.query(document, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        if (actual != name) throw IOException("Backup provider did not preserve file name: $name")
    }

    private companion object {
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
    }
}
