package sgline.app.library

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject
import sgline.app.shelf.Book

/**
 * Blocking, thread-safe storage for the bookshelf.
 *
 * Layout per book under [root]:
 *
 * ```
 * <root>/<id>/note.json        metadata, replaced atomically
 * <root>/<id>/pages/001.sgp    written by PageLog; 001.sgp is created empty by [create]
 * <root>/<id>/pages/001.png    caller-written preview for that page
 * <root>/<id>/assets/<name>    imported images and other assets
 * ```
 *
 * Page numbers start at 1. Other pages are created on demand with [ensurePage].
 * A trashed book keeps its files and gains a `trashedAt` marker in note.json;
 * [list], [open] and [restore] reclaim books trashed 30 days ago or earlier.
 *
 * [Book.preview] points at the last page's preview (`pages/NNN.png`) when that
 * file exists; the bookshelf draws its placeholder otherwise. [Book.updated] is
 * the latest of the metadata timestamp and the modification times of files
 * under `pages/` and `assets/`, so stroke appends made through PageLog are
 * reflected without an extra notification call.
 *
 * A new book has an empty title (the bookshelf shows its unnamed fallback);
 * `rename` accepts an empty title too because a note may have no title. `pin`
 * stores text verbatim; the image form `@asset:<name>` must carry a valid
 * asset name (see [asset]).
 */
class Library(val root: File, private val clock: () -> Long = System::currentTimeMillis) {

    /**
     * Returns every book, active and trashed, newest first. Directories that
     * are not valid books, unreadable note.json files and unsafe ids are
     * skipped instead of breaking the shelf. Expired trash is reclaimed first.
     */
    fun list(): List<Book> = synchronized(lock) {
        sweepExpiredLocked()
        val dirs = root.listFiles() ?: return@synchronized emptyList()
        val books = ArrayList<Book>()
        for (dir in dirs) {
            if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath()) || !isSafeId(dir.name)) continue
            val meta = try {
                parseMeta(dir, dir.name)
            } catch (_: IOException) {
                continue
            } catch (_: NoSuchElementException) {
                continue
            }
            books.add(bookOf(dir, meta))
        }
        books.sortWith(compareByDescending<Book> { it.updated }.thenBy { it.id })
        books
    }

    /** Creates a book with one empty page (0-byte `pages/001.sgp`) and returns it. */
    fun create(): Book = synchronized(lock) {
        sweepExpiredLocked()
        ensureDir(root)
        var id: String
        var dir: File
        do {
            id = UUID.randomUUID().toString().replace("-", "")
            dir = File(root, id)
        } while (dir.exists())
        if (!dir.mkdirs()) throw IOException("Cannot create book directory: ${dir.path}")
        try {
            val pagesDir = File(dir, PAGES_DIR)
            ensureDir(pagesDir)
            ensureDir(File(dir, ASSETS_DIR))
            val firstPage = File(pagesDir, pageName(1, SGP_EXT))
            if (!firstPage.createNewFile() && !firstPage.isFile) {
                throw IOException("Cannot create page: ${firstPage.path}")
            }
            val meta = Meta(
                id = id,
                title = DEFAULT_TITLE,
                pages = 1,
                updated = clock(),
                current = 1,
                pinned = "",
                trashedAt = null,
            )
            writeMeta(dir, meta)
            bookOf(dir, meta)
        } catch (failure: Throwable) {
            try {
                deleteTree(dir)
            } catch (_: IOException) {
                // Keep the original failure.
            }
            throw failure
        }
    }

    /** Reads the metadata of one book. Throws [NoSuchElementException] when it does not exist. */
    fun open(id: String): Book = synchronized(lock) {
        requireId(id)
        sweepExpiredLocked()
        val dir = File(root, id)
        val meta = parseMeta(dir, id)
        bookOf(dir, meta)
    }

    /** Marks a book as trashed without deleting its files. Trashing twice keeps the first marker. */
    fun trash(id: String): Unit = synchronized(lock) {
        requireId(id)
        val dir = requireBook(id)
        val meta = parseMeta(dir, id)
        if (meta.trashedAt == null) writeMeta(dir, meta.copy(trashedAt = clock()))
    }

    /** Clears the trash marker. Expired trash is reclaimed first and cannot be restored. */
    fun restore(id: String): Unit = synchronized(lock) {
        requireId(id)
        sweepExpiredLocked()
        val dir = File(root, id)
        val meta = parseMeta(dir, id)
        if (meta.trashedAt != null) writeMeta(dir, meta.copy(trashedAt = null))
    }

    /** Renames a book. Surrounding whitespace is trimmed; an empty title is allowed. */
    fun rename(id: String, title: String): Unit = synchronized(lock) {
        requireId(id)
        val dir = requireBook(id)
        val meta = parseMeta(dir, id)
        val clean = title.trim()
        if (clean != meta.title) {
            writeMeta(dir, meta.copy(title = clean, updated = bumped(dir, meta)))
        }
    }

    /** Returns the existing directory of a book. */
    fun directory(id: String): File = synchronized(lock) {
        requireId(id)
        requireBook(id)
    }

    /**
     * Ensures `pages/NNN.sgp` exists, creating it empty when missing, and bumps
     * the book's page count when [number] is beyond the current count.
     */
    fun ensurePage(id: String, number: Int): Unit = synchronized(lock) {
        requireId(id)
        requireNumber(number)
        val dir = requireBook(id)
        val meta = parseMeta(dir, id)
        val pagesDir = File(dir, PAGES_DIR)
        ensureDir(pagesDir)
        val page = File(pagesDir, pageName(number, SGP_EXT))
        var changed = false
        if (!page.isFile) {
            if (!page.createNewFile() && !page.isFile) {
                throw IOException("Cannot create page: ${page.path}")
            }
            changed = true
        }
        if (number > meta.pages) changed = true
        if (changed) {
            writeMeta(
                dir,
                meta.copy(pages = maxOf(meta.pages, number), updated = bumped(dir, meta)),
            )
        }
    }

    /** Returns `pages/NNN.sgp` for [number] (1-based). Does not create the file. */
    fun page(id: String, number: Int): File = synchronized(lock) {
        requireId(id)
        requireNumber(number)
        val dir = requireBook(id)
        File(File(dir, PAGES_DIR), pageName(number, SGP_EXT))
    }

    /** Returns `pages/NNN.png` for [number] (1-based); callers write the preview there. */
    fun preview(id: String, number: Int): File = synchronized(lock) {
        requireId(id)
        requireNumber(number)
        val dir = requireBook(id)
        val pagesDir = File(dir, PAGES_DIR)
        ensureDir(pagesDir)
        File(pagesDir, pageName(number, PNG_EXT))
    }

    /**
     * Returns `assets/<name>`, creating `assets/` when needed. [name] is a
     * single safe file name (no separators, no leading dot), so results can
     * also be stored as an image pin: `@asset:<name>`.
     */
    fun asset(id: String, name: String): File = synchronized(lock) {
        requireId(id)
        requireAssetName(name)
        val dir = requireBook(id)
        val assetsDir = File(dir, ASSETS_DIR)
        ensureDir(assetsDir)
        File(assetsDir, name)
    }

    /** Last remembered page for [id], 1-based; defaults to 1. */
    fun current(id: String): Int = synchronized(lock) {
        requireId(id)
        parseMeta(requireBook(id), id).current
    }

    /** Remembers the last page for [id]. Does not change `updated`. */
    fun remember(id: String, number: Int): Unit = synchronized(lock) {
        requireId(id)
        requireNumber(number)
        val dir = requireBook(id)
        val meta = parseMeta(dir, id)
        if (meta.current != number) writeMeta(dir, meta.copy(current = number))
    }

    /** The pinned prompt for [id]: plain text, or `@asset:<name>` for an image. */
    fun pinned(id: String): String = synchronized(lock) {
        requireId(id)
        parseMeta(requireBook(id), id).pinned
    }

    /** Stores the pinned prompt for [id]. Empty clears it. */
    fun pin(id: String, value: String): Unit = synchronized(lock) {
        requireId(id)
        if (value.startsWith(ASSET_PIN_PREFIX)) {
            val name = value.substring(ASSET_PIN_PREFIX.length)
            require(isSafeAssetName(name)) { "Invalid image pin asset name: $value" }
        }
        val dir = requireBook(id)
        val meta = parseMeta(dir, id)
        if (meta.pinned != value) {
            writeMeta(dir, meta.copy(pinned = value, updated = bumped(dir, meta)))
        }
    }

    // ---- metadata ----

    private data class Meta(
        val id: String,
        val title: String,
        val pages: Int,
        val updated: Long,
        val current: Int,
        val pinned: String,
        val trashedAt: Long?,
    )

    private data class DiskStats(val newest: Long, val maxPage: Int)

    private fun parseMeta(dir: File, expectedId: String): Meta {
        val file = File(dir, NOTE_FILE)
        if (!file.isFile) throw NoSuchElementException("Unknown book: $expectedId")
        val json = try {
            JSONObject(file.readText(Charsets.UTF_8))
        } catch (e: JSONException) {
            throw IOException("Invalid note.json for book $expectedId", e)
        }
        val version = json.optInt("v", 1)
        if (version != 1) throw IOException("Unsupported note.json version $version for book $expectedId")
        val storedId = if (json.has("id") && !json.isNull("id")) json.optString("id", "") else expectedId
        if (storedId != expectedId) {
            throw IOException("note.json id '$storedId' does not match directory '$expectedId'")
        }
        val title = if (json.has("title") && !json.isNull("title")) json.optString("title", "") else ""
        val pages = json.optInt("pages", 1).coerceAtLeast(1)
        val updated = json.optLong("updated", 0L).let { if (it > 0L) it else file.lastModified() }
        val current = json.optInt("current", 1).coerceAtLeast(1)
        val pinned = if (json.has("pinned") && !json.isNull("pinned")) json.optString("pinned", "") else ""
        val trashedAt = if (json.has("trashedAt") && !json.isNull("trashedAt")) {
            json.optLong("trashedAt", 0L)
        } else {
            null
        }
        return Meta(expectedId, title, pages, updated, current, pinned, trashedAt)
    }

    private fun Meta.toJson(): JSONObject = JSONObject().apply {
        put("v", 1)
        put("id", id)
        put("title", title)
        put("pages", pages)
        put("updated", updated)
        put("current", current)
        put("pinned", pinned)
        if (trashedAt != null) put("trashedAt", trashedAt)
    }

    private fun writeMeta(dir: File, meta: Meta) {
        ensureDir(dir)
        val target = File(dir, NOTE_FILE)
        val tmp = File(dir, ".$NOTE_FILE.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(meta.toJson().toString().toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun bookOf(dir: File, meta: Meta): Book {
        val stats = scanDisk(dir)
        val pages = maxOf(meta.pages, stats.maxPage)
        val preview = File(File(dir, PAGES_DIR), pageName(pages, PNG_EXT)).takeIf { it.isFile }
        return Book(
            meta.id,
            meta.title,
            pages,
            maxOf(meta.updated, stats.newest),
            preview,
            meta.trashedAt != null,
        )
    }

    private fun scanDisk(dir: File): DiskStats {
        var newest = 0L
        var maxPage = 0
        File(dir, PAGES_DIR).listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val modified = file.lastModified()
            if (modified > newest) newest = modified
            val name = file.name
            if (name.endsWith(SGP_EXT) && name.length > SGP_EXT.length) {
                val digits = name.substring(0, name.length - SGP_EXT.length)
                if (digits.length >= 3 && digits.all { it in '0'..'9' }) {
                    val number = digits.toIntOrNull()
                    if (number != null && number > maxPage) maxPage = number
                }
            }
        }
        File(dir, ASSETS_DIR).listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val modified = file.lastModified()
            if (modified > newest) newest = modified
        }
        return DiskStats(newest, maxPage)
    }

    /** Timestamp for a metadata edit: never equal to the previous [Book.updated]. */
    private fun bumped(dir: File, meta: Meta): Long {
        val stats = scanDisk(dir)
        val previous = maxOf(meta.updated, stats.newest)
        return maxOf(clock(), previous + 1L)
    }

    // ---- trash reclamation ----

    private fun sweepExpiredLocked() {
        val now = clock()
        val dirs = root.listFiles() ?: return
        for (dir in dirs) {
            if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath()) || !isSafeId(dir.name)) continue
            val meta = try {
                parseMeta(dir, dir.name)
            } catch (_: IOException) {
                continue
            } catch (_: NoSuchElementException) {
                continue
            }
            val trashedAt = meta.trashedAt ?: continue
            if (now - trashedAt >= TRASH_RETENTION_MS) {
                try {
                    deleteTree(dir)
                } catch (_: IOException) {
                    // A failed reclaim keeps the book; the next sweep retries.
                }
            }
        }
    }

    private fun deleteTree(dir: File) {
        val path = dir.toPath()
        if (!Files.exists(path)) return
        if (Files.isSymbolicLink(path)) {
            Files.deleteIfExists(path)
            return
        }
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val target = file.toFile()
                if (!target.canWrite()) target.setWritable(true)
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(d: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                val target = d.toFile()
                if (!target.canWrite()) target.setWritable(true)
                Files.deleteIfExists(d)
                return FileVisitResult.CONTINUE
            }
        })
    }

    // ---- validation & tiny helpers ----

    private fun requireId(id: String) {
        require(isSafeId(id)) { "Invalid book id" }
    }

    private fun requireBook(id: String): File {
        val dir = File(root, id)
        if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath()) || !File(dir, NOTE_FILE).isFile) {
            throw NoSuchElementException("Unknown book: $id")
        }
        return dir
    }

    private fun requireNumber(number: Int) {
        require(number >= 1) { "Page numbers start at 1: $number" }
    }

    private fun requireAssetName(name: String) {
        require(isSafeAssetName(name)) { "Invalid asset name" }
    }

    private fun ensureDir(dir: File) {
        if (dir.isDirectory) return
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw IOException("Cannot create directory: ${dir.path}")
        }
    }

    private fun pageName(number: Int, extension: String): String =
        String.format(Locale.ROOT, "%03d%s", number, extension)

    private companion object {
        const val NOTE_FILE = "note.json"
        const val PAGES_DIR = "pages"
        const val ASSETS_DIR = "assets"
        const val SGP_EXT = ".sgp"
        const val PNG_EXT = ".png"
        const val DEFAULT_TITLE = ""
        const val ASSET_PIN_PREFIX = "@asset:"
        const val TRASH_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

        val ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
        val INVALID_ASSET_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

        val rootLocks = Array(64) { Any() }

        fun isSafeId(id: String): Boolean = ID_PATTERN.matches(id)

        fun isSafeAssetName(name: String): Boolean {
            if (name.isEmpty() || name.length > 200) return false
            if (name == "." || name == "..") return false
            if (name.startsWith('.') || name.endsWith('.') || name.endsWith(' ')) return false
            if (name.first().isWhitespace()) return false
            return name.none { it in INVALID_ASSET_CHARS || it.code < 0x20 || it.code == 0x7f }
        }

        fun lockFor(root: File): Any {
            val key = root.absoluteFile.normalize().path.hashCode() and Int.MAX_VALUE
            return rootLocks[key % rootLocks.size]
        }
    }

    private val lock: Any = lockFor(root)
}
