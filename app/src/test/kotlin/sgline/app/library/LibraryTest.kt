package sgline.app.library

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val dayMs = 24L * 60 * 60 * 1000

    private fun root(): File = File(temp.root, "books")

    @Test
    fun createBuildsLayoutAndListsBook() {
        val dir = root()
        val library = Library(dir)
        assertTrue(library.list().isEmpty())
        assertFalse(dir.exists())

        val book = library.create()
        assertTrue(book.id.matches(Regex("[A-Za-z0-9_-]+")))
        assertEquals("", book.title)
        assertEquals(1, book.pages)
        assertFalse(book.trashed)
        assertNull(book.preview)
        assertTrue(book.updated > 0L)

        val bookDir = library.directory(book.id)
        assertTrue(bookDir.isDirectory)
        assertTrue(File(bookDir, "note.json").isFile)
        assertTrue(JSONObject(File(bookDir, "note.json").readText()).has("id"))
        assertTrue(File(bookDir, "pages").isDirectory)
        assertTrue(File(bookDir, "assets").isDirectory)

        val page1 = library.page(book.id, 1)
        assertEquals(File(bookDir, "pages/001.sgp"), page1)
        assertTrue(page1.isFile)
        assertEquals(0L, page1.length())

        assertEquals(listOf(book.id), library.list().map { it.id })
        val reopened = Library(dir).open(book.id)
        assertEquals(book, reopened)
    }

    @Test
    fun pageNamesAndEnsurePage() {
        val library = Library(root())
        val book = library.create()
        val bookDir = library.directory(book.id)

        assertEquals(File(bookDir, "pages/001.sgp"), library.page(book.id, 1))
        assertEquals(File(bookDir, "pages/010.sgp"), library.page(book.id, 10))
        assertEquals(File(bookDir, "pages/123.sgp"), library.page(book.id, 123))
        assertEquals(File(bookDir, "pages/1000.sgp"), library.page(book.id, 1000))

        val marker = byteArrayOf(1, 2, 3)
        library.page(book.id, 1).writeBytes(marker)
        library.ensurePage(book.id, 1)
        assertArrayEquals(marker, library.page(book.id, 1).readBytes())
        assertEquals(1, library.open(book.id).pages)

        val before = library.open(book.id).updated
        library.ensurePage(book.id, 3)
        val page3 = library.page(book.id, 3)
        assertTrue(page3.isFile)
        assertEquals(0L, page3.length())
        val after = library.open(book.id)
        assertEquals(3, after.pages)
        assertTrue(after.updated > before)
        assertArrayEquals(marker, library.page(book.id, 1).readBytes())
        assertFalse(library.page(book.id, 2).exists())

        assertEquals(3, Library(root()).open(book.id).pages)
        // Repeating ensurePage for an existing page is a no-op.
        val stable = library.open(book.id).updated
        library.ensurePage(book.id, 3)
        assertEquals(stable, library.open(book.id).updated)
    }

    @Test
    fun previewAndAssetPaths() {
        val library = Library(root())
        val book = library.create()
        val bookDir = library.directory(book.id)

        val preview1 = library.preview(book.id, 1)
        assertEquals(File(bookDir, "pages/001.png"), preview1)
        assertFalse(preview1.exists())
        assertEquals(null, library.open(book.id).preview)
        preview1.writeBytes(byteArrayOf(7, 8))
        assertEquals(preview1, library.open(book.id).preview)

        // Book.preview follows the last page, not always page 1.
        library.ensurePage(book.id, 3)
        assertEquals(null, library.open(book.id).preview)
        val preview2 = library.preview(book.id, 2)
        assertEquals(File(bookDir, "pages/002.png"), preview2)
        preview2.writeBytes(byteArrayOf(9))
        assertEquals(null, library.open(book.id).preview)
        val preview3 = library.preview(book.id, 3)
        assertEquals(File(bookDir, "pages/003.png"), preview3)
        preview3.writeBytes(byteArrayOf(9, 9))
        assertEquals(preview3, library.open(book.id).preview)
        assertTrue(preview1.isFile)

        val asset = library.asset(book.id, "題目 1.png")
        assertEquals(File(bookDir, "assets/題目 1.png"), asset)
        asset.writeBytes(byteArrayOf(4, 5))
        assertTrue(asset.isFile)
        assertEquals(asset, library.asset(book.id, "題目 1.png"))

        val badNames = listOf(
            "", ".", "..", ".hidden.png", "trailing.", "space ", " leading",
            "../escape.png", "a/b.png", "a\\b.png", "x:y.png", "x*y.png", "x|y.png",
        )
        for (bad in badNames) {
            assertThrows(IllegalArgumentException::class.java) { library.asset(book.id, bad) }
        }
        assertFalse(File(bookDir, "escape.png").exists())
    }

    @Test
    fun renamePinRememberRoundTrip() {
        var now = System.currentTimeMillis()
        val library = Library(root()) { now }
        val book = library.create()
        val created = book.updated

        now += 1_000
        library.rename(book.id, "  數學分析  ")
        val renamed = library.open(book.id)
        assertEquals("數學分析", renamed.title)
        assertTrue(renamed.updated > created)

        now += 1_000
        library.pin(book.id, "題目：一致收斂")
        assertEquals("題目：一致收斂", library.pinned(book.id))

        val asset = library.asset(book.id, "q1.png")
        asset.writeBytes(byteArrayOf(1))
        library.pin(book.id, "@asset:q1.png")
        assertEquals("@asset:q1.png", library.pinned(book.id))
        assertThrows(IllegalArgumentException::class.java) { library.pin(book.id, "@asset:") }
        assertThrows(IllegalArgumentException::class.java) { library.pin(book.id, "@asset:../q1.png") }

        now += 1_000
        val pinnedUpdated = library.open(book.id).updated
        library.remember(book.id, 7)
        assertEquals(7, library.current(book.id))
        assertEquals(pinnedUpdated, library.open(book.id).updated)
        assertThrows(IllegalArgumentException::class.java) { library.remember(book.id, 0) }

        val fresh = Library(root()) { now }
        assertEquals("數學分析", fresh.open(book.id).title)
        assertEquals(7, fresh.current(book.id))
        assertEquals("@asset:q1.png", fresh.pinned(book.id))

        library.rename(book.id, "   ")
        assertEquals("", library.open(book.id).title)

        assertThrows(NoSuchElementException::class.java) { library.open("missing") }
        assertThrows(NoSuchElementException::class.java) { library.current("missing") }
    }

    @Test
    fun listOrdersByUpdatedNewestFirst() {
        var now = System.currentTimeMillis()
        val library = Library(root()) { now }
        val first = library.create()
        now += 5_000
        val second = library.create()
        assertEquals(listOf(second.id, first.id), library.list().map { it.id })

        now += 5_000
        library.rename(first.id, "first")
        assertEquals(listOf(first.id, second.id), library.list().map { it.id })
    }

    @Test
    fun trashRestoreAndThirtyDayReclaim() {
        var now = System.currentTimeMillis()
        val library = Library(root()) { now }
        val a = library.create()
        val b = library.create()

        val trashedAt = now
        library.trash(a.id)
        assertTrue(library.open(a.id).trashed)
        assertTrue(library.list().first { it.id == a.id }.trashed)
        assertFalse(library.list().first { it.id == b.id }.trashed)
        assertTrue(library.directory(a.id).isDirectory)

        library.restore(a.id)
        assertFalse(library.open(a.id).trashed)

        library.trash(a.id)
        now += 20L * dayMs
        library.trash(a.id) // idempotent: keeps the first marker, not the later clock
        now = trashedAt + 30L * dayMs - 1L
        assertEquals(setOf(a.id, b.id), library.list().map { it.id }.toSet())

        now = trashedAt + 30L * dayMs
        assertEquals(listOf(b.id), library.list().map { it.id })
        assertFalse(File(library.root, a.id).exists())
        assertThrows(NoSuchElementException::class.java) { library.open(a.id) }
        assertThrows(NoSuchElementException::class.java) { library.directory(a.id) }

        val c = library.create()
        library.trash(c.id)
        now += 31L * dayMs
        assertThrows(NoSuchElementException::class.java) { library.restore(c.id) }
        assertFalse(File(library.root, c.id).exists())
    }

    @Test
    fun corruptAndUnknownEntriesAreIsolated() {
        val library = Library(root())
        val good = library.create()
        val bad = library.create()
        val badDir = library.directory(bad.id)

        File(library.root, "loose.txt").writeText("not a book")
        val notABook = File(library.root, "notabook").apply { mkdirs() }
        File(notABook, "readme.txt").writeText("no note.json")
        val unsafe = File(library.root, "bad.id").apply { mkdirs() }
        File(unsafe, "note.json").writeText(JSONObject().put("v", 1).put("id", "bad.id").toString())

        File(badDir, "note.json").writeText("{not json")
        assertEquals(listOf(good.id), library.list().map { it.id })
        assertThrows(IOException::class.java) { library.open(bad.id) }

        File(badDir, "note.json").writeText(
            JSONObject().put("v", 99).put("id", bad.id).put("pages", 1).toString(),
        )
        assertEquals(listOf(good.id), library.list().map { it.id })
        assertThrows(IOException::class.java) { library.open(bad.id) }

        File(badDir, "note.json").writeText(
            JSONObject().put("v", 1).put("id", "someone-else").toString(),
        )
        assertThrows(IOException::class.java) { library.open(bad.id) }

        // Atomic writes leave no temporary files behind.
        library.rename(good.id, "ok")
        library.pin(good.id, "@asset:a.png")
        library.remember(good.id, 2)
        val leftovers = library.directory(good.id).listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue(leftovers.isEmpty())
    }

    @Test
    fun opensMinimalPublicMetadataWithShelfDefaults() {
        // Public backups keep only v/id/title/pages; defaults must fill the rest.
        val root = root()
        val dir = File(root, "public01").apply { mkdirs() }
        File(dir, "pages").mkdirs()
        File(dir, "note.json").writeText(
            JSONObject().put("v", 1).put("id", "public01").put("title", "").put("pages", 2).toString(),
        )
        File(dir, "pages/001.sgp").writeBytes(ByteArray(0))
        File(dir, "pages/002.sgp").writeBytes(ByteArray(0))

        val library = Library(root)
        val book = library.open("public01")
        assertEquals("public01", book.id)
        assertEquals("", book.title)
        assertEquals(2, book.pages)
        assertFalse(book.trashed)
        assertNull(book.preview)
        assertTrue(book.updated > 0L)
        assertEquals(1, library.current("public01"))
        assertEquals("", library.pinned("public01"))
        assertEquals(listOf("public01"), library.list().map { it.id })

        library.remember("public01", 2)
        library.pin("public01", "@asset:asset-1.png")
        val restored = Library(root)
        assertEquals(2, restored.current("public01"))
        assertEquals("@asset:asset-1.png", restored.pinned("public01"))
        assertEquals(2, restored.open("public01").pages)
    }

    @Test
    fun rejectsUnsafeIdsAndPageNumbers() {
        val library = Library(root())
        val book = library.create()
        val badIds = listOf(
            "", ".", "..", "../escape", "a/b", "a\\b", "a.b", " leading", "id:", "x".repeat(129),
        )
        for (bad in badIds) {
            assertThrows(IllegalArgumentException::class.java) { library.directory(bad) }
            assertThrows(IllegalArgumentException::class.java) { library.open(bad) }
        }
        assertThrows(NoSuchElementException::class.java) { library.directory("missing") }
        assertThrows(NoSuchElementException::class.java) { library.page("missing", 1) }

        assertThrows(IllegalArgumentException::class.java) { library.page(book.id, 0) }
        assertThrows(IllegalArgumentException::class.java) { library.page(book.id, -1) }
        assertThrows(IllegalArgumentException::class.java) { library.preview(book.id, 0) }
        assertThrows(IllegalArgumentException::class.java) { library.ensurePage(book.id, 0) }
        assertThrows(IllegalArgumentException::class.java) { library.remember(book.id, -3) }
        assertFalse(File(temp.root, "escape").exists())
    }

    @Test
    fun concurrentCreatesAndUpdatesStayConsistent() {
        val library = Library(root())
        val workers = 4
        val perWorker = 3
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val start = CountDownLatch(1)
            val done = CountDownLatch(workers)
            val errors = ConcurrentLinkedQueue<Throwable>()
            val ids = ConcurrentLinkedQueue<String>()
            repeat(workers) {
                pool.execute {
                    try {
                        start.await()
                        repeat(perWorker) { ids.add(library.create().id) }
                    } catch (t: Throwable) {
                        errors.add(t)
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(30, TimeUnit.SECONDS))
            assertTrue(errors.toString(), errors.isEmpty())
            assertEquals(workers * perWorker, ids.toSet().size)
            val books = library.list()
            assertEquals(workers * perWorker, books.size)
            for (book in books) {
                val note = File(library.directory(book.id), "note.json")
                assertTrue(note.isFile)
                assertEquals(book.id, JSONObject(note.readText()).getString("id"))
            }

            val target = books.first().id
            val start2 = CountDownLatch(1)
            val done2 = CountDownLatch(workers)
            val errors2 = ConcurrentLinkedQueue<Throwable>()
            repeat(workers) { worker ->
                pool.execute {
                    try {
                        start2.await()
                        repeat(4) { step ->
                            library.remember(target, (worker + step) % 4 + 1)
                            library.pin(target, "p-$worker-$step")
                        }
                    } catch (t: Throwable) {
                        errors2.add(t)
                    } finally {
                        done2.countDown()
                    }
                }
            }
            start2.countDown()
            assertTrue(done2.await(30, TimeUnit.SECONDS))
            assertTrue(errors2.toString(), errors2.isEmpty())

            val finalBook = library.open(target)
            assertNotNull(finalBook)
            assertTrue(library.current(target) in 1..4)
            assertTrue(library.pinned(target).startsWith("p-"))
            val meta = JSONObject(File(library.directory(target), "note.json").readText())
            assertEquals(target, meta.getString("id"))
            val leftovers = library.directory(target).listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
            assertTrue(leftovers.isEmpty())
        } finally {
            pool.shutdownNow()
        }
    }
}
