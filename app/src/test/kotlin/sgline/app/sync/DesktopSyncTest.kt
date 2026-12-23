package sgline.app.sync

import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sgline.app.library.Library
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Edit
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.QA
import sgline.scene.Side
import sgline.store.PageLog

class DesktopSyncTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun acceptsOnlyCanonicalPrivateIpv4Origins() {
        assertEquals("http://192.168.12.30:47823/", desktopAddress("http://192.168.12.30").toString())
        for (host in listOf("10.0.2.2", "172.16.1.1", "172.31.0.1")) {
            assertEquals(host, desktopAddress("http://$host:48000/").host)
        }
        for (origin in listOf(
            "http://sgline.local", "http://8.8.8.8", "http://172.32.0.1", "http://127.0.0.1", "http://127.0.0.2",
            "http://[::1]", "http://2130706433", "http://192.168.01.1", "http://192.168.1.2:047823",
            "http://192.168.1.2:65536", "http://192.168.1.2:", "http://s@192.168.1.2",
            "http://192.168.1.2/prefix", "http://192.168.1.2?q", "http://192.168.1.2#fragment",
            "https://192.168.1.2", "file:///notes",
        )) assertThrows(origin, IllegalArgumentException::class.java) { desktopAddress(origin) }
    }

    @Test fun sendsOnlySelectedPublicPagesAndOnlyUploadsChangedFilesOnRetry() {
        val library = Library(temp.newFolder())
        val selected = library.create().id
        library.rename(selected, "已選筆記")
        val other = library.create().id
        library.rename(other, "other-book-secret")
        for (number in 1..10) {
            library.ensurePage(selected, number)
            PageLog(library.page(selected, number)).append(Edit(put = listOf(text("T$number", "公開筆記 $number"))))
        }
        val page = PageLog(library.page(selected, 7))
        page.append(Edit(put = listOf(text("T20", "deleted-draft"))))
        page.append(Edit(
            put = listOf(
                text("T21", "back-secret").copy(side = Side.BACK),
                text("T22", "temporary-secret").copy(author = Author.AI, kept = false),
                text("T23", "留下的回答").copy(author = Author.AI, qa = "private-qa", source = "private-source"),
            ),
            remove = listOf("T20"),
            answer = QA("Q1", "L1", "private-calls"),
        ))
        File(library.directory(selected), "note.md").writeText("stale-markdown")
        library.preview(selected, 7).writeText("stale-preview")
        val rawLog = library.page(selected, 7).readBytes()
        val book = library.open(selected)
        val first = stage(library, selected)
        assertArrayEquals(rawLog, library.page(selected, 7).readBytes())
        assertEquals((1..10).toList(), first.pages.keys.toList())
        assertTrue(first.noteMd.contains("![第 10 页](pages/010.png)"))
        val en = stageArchive(library.directory(selected), temp.newFolder(), ::preview, sgline.app.i18n.UiLanguage.English)
        assertTrue(en.noteMd.contains("![Page 10](pages/010.png)"))
        assertTrue(en.noteMd.contains("## Page 7"))
        assertTrue(en.noteMd.contains("公開筆記 7"))
        assertFalse(en.noteMd.contains("back-secret"))
        val shippedPage = PageLog(first.pages.getValue(7).sgp.file).readPage()
        assertEquals(listOf("公開筆記 7", "留下的回答"), shippedPage.items.map { (it as Obj).body })
        assertTrue(shippedPage.answers.isEmpty())
        assertTrue(shippedPage.items.all { it.qa.isEmpty() && (it as Obj).source.isEmpty() })

        val desktopFiles = mutableMapOf<Pair<Int, String>, String>()
        LocalDesktop { request ->
            when (request.path) {
                "/ping" -> ping()
                "/pair" -> pair()
                "/sync" -> {
                    val manifest = request.json().getJSONArray("notes").getJSONObject(0).getJSONArray("manifest")
                    val want = JSONArray()
                    for (i in 0 until manifest.length()) {
                        val row = manifest.getJSONObject(i)
                        val number = row.getInt("number")
                        val missing = listOf("sgp", "png").filter { desktopFiles[number to it] != row.getString(it) }
                        if (missing.isNotEmpty()) want.put(JSONObject().put("number", number).put("need", JSONArray(missing)))
                    }
                    syncReply(selected, want)
                }
                else -> {
                    val (_, _, _, number, kind) = request.path.removePrefix("/").split('/')
                    desktopFiles[number.toInt() to kind] = requireNotNull(request.sha256)
                    uploadAck(request)
                }
            }
        }.use { server ->
            val peer = DesktopPeer(server.http, "234567")
            peer.checkAvailable()
            peer.sync(book, first) { assertEquals("", it) }
            val uploads = server.requests.filter { it.method == "PUT" }
            assertEquals((1..10).flatMap { listOf("/note/$selected/page/$it/sgp", "/note/$selected/page/$it/png") },
                uploads.map { it.path })
            val firstManifest = server.requests.single { it.path == "/sync" }.json().getJSONArray("notes")
            assertEquals(1, firstManifest.length())
            assertEquals(selected, firstManifest.getJSONObject(0).getString("id"))
            for (secret in listOf("back-secret", "temporary-secret", "deleted-draft", "private-calls",
                "stale-preview", "stale-markdown", "other-book-secret", other)) {
                assertFalse(server.requests.any { secret in it.body.decodeToString() })
            }
            assertTrue(uploads.all { it.token == TOKEN && it.sha256 != null })
            assertEquals("234567", server.requests.single { it.path == "/pair" }.json().getString("code"))

            page.append(Edit(put = listOf(text("T24", "new-back-draft").copy(side = Side.BACK))))
            peer.sync(library.open(selected), stage(library, selected)) { }
            assertEquals(20, server.requests.count { it.method == "PUT" })

            page.append(Edit(put = listOf(text("T25", "新增公開內容"))))
            peer.sync(library.open(selected), stage(library, selected)) { }
            assertEquals(listOf("/note/$selected/page/7/sgp", "/note/$selected/page/7/png"),
                server.requests.filter { it.method == "PUT" }.drop(20).map { it.path })
            assertEquals(1, server.requests.count { it.path == "/pair" })
        }
    }

    @Test fun continuationWithoutBookSendsAnEmptyNotesList() {
        LocalDesktop { request ->
            when (request.path) {
                "/ping" -> ping()
                "/pair" -> pair()
                "/sync" -> syncReply("", JSONArray(), "待續")
                else -> error("Unexpected upload")
            }
        }.use { server ->
            val peer = DesktopPeer(server.http, "234567")
            peer.checkAvailable()
            var continuation = ""
            peer.sync(null, null) { continuation = it }
            assertEquals("待續", continuation)
            assertEquals(0, server.requests.single { it.path == "/sync" }.json().getJSONArray("notes").length())
            assertEquals(listOf("/ping", "/pair", "/sync"), server.requests.map { it.path })
        }
    }

    @Test fun retainsContinuationAndRetriesOnlyTheExpiredUpload() {
        val library = Library(temp.newFolder())
        val book = library.create()
        val archive = stage(library, book.id)
        val writes = AtomicInteger()
        LocalDesktop { request ->
            when (request.path) {
                "/pair" -> pair()
                "/sync" -> syncReply(book.id, wantPage(1), "請繼續證明")
                else -> if (writes.getAndIncrement() == 0) Reply(401) else Reply(503)
            }
        }.use { server ->
            val peer = DesktopPeer(server.http, "234567", "a".repeat(64))
            var continuation = ""
            val error = assertThrows(SyncHttpFailure::class.java) {
                peer.sync(book, archive) { continuation = it }
            }
            assertEquals(503, error.status)
            assertEquals("請繼續證明", continuation)
            assertEquals(1, server.requests.count { it.path == "/sync" })
            assertEquals(1, server.requests.count { it.path == "/pair" })
            assertEquals(listOf("a".repeat(64), TOKEN), server.requests.filter { it.method == "PUT" }.map { it.token })
        }
    }

    @Test fun validatesEveryRequestedPageBeforeUploadingAndDoesNotFollowRedirects() {
        val library = Library(temp.newFolder())
        val book = library.create()
        LocalDesktop { request ->
            when (request.path) {
                "/ping" -> Reply(302, location = "/sgline/v1/pair")
                "/pair" -> pair()
                "/sync" -> syncReply(book.id, wantPage(1).put(wantPage(2).getJSONObject(0)))
                else -> error("Unexpected upload")
            }
        }.use { server ->
            val peer = DesktopPeer(server.http, "234567")
            val redirect = assertThrows(SyncHttpFailure::class.java) { peer.checkAvailable() }
            assertEquals(302, redirect.status)
            assertEquals(listOf("/ping"), server.requests.map { it.path })
            val archive = stage(library, book.id)
            assertThrows(SyncFailure::class.java) { peer.sync(book, archive) { } }
            assertTrue(server.requests.none { it.method == "PUT" })
        }
    }

    private fun stage(library: Library, id: String) = stageArchive(library.directory(id), temp.newFolder(), ::preview)

    private fun preview(page: Page, output: File) {
        // Exercise the public renderer input without requiring Android graphics on the local JVM.
        output.writeText(page.items.joinToString("\n") { (it as Obj).body })
    }

    private fun text(id: String, body: String) = Obj(id, "text", Box(5f, 5f, 100f, 40f), body)
}

private const val PREFIX = "/sgline/v1"
private val TOKEN = "b".repeat(64)

private data class Request(val method: String, val path: String, val token: String?, val sha256: String?, val body: ByteArray) {
    fun json() = JSONObject(body.decodeToString())
}

private data class Reply(val status: Int = 200, val json: JSONObject = JSONObject(), val location: String? = null)

private class LocalDesktop(private val serve: (Request) -> Reply) : Closeable {
    val requests = CopyOnWriteArrayList<Request>()
    private val listener = ServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    val http = DesktopHttp(URI("http://127.0.0.1:${listener.localPort}/"))
    private var workerFailure: Exception? = null
    private val worker = thread(isDaemon = true, name = "sgline-test-desktop") {
        try {
            while (!listener.isClosed) listener.accept().use(::exchange)
        } catch (failure: Exception) {
            if (!listener.isClosed) workerFailure = failure
        } finally {
            listener.close()
        }
    }

    private fun exchange(socket: Socket) {
        socket.soTimeout = 2_000
        val input = DataInputStream(socket.getInputStream().buffered())
        val (method, target) = input.readHttpLine().split(' ', limit = 3)
        check(target.startsWith("$PREFIX/")) { "Unexpected desktop test URL: $target" }
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = input.readHttpLine()
            if (line.isEmpty()) break
            val (name, value) = line.split(':', limit = 2)
            headers[name.lowercase()] = value.trim()
        }
        // DesktopHttp sends fixed-length bodies. Keep the header reader on the same byte stream.
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { input.readFully(it) }
        val request = Request(method, target.removePrefix(PREFIX), headers["x-sgline-token"],
            headers["x-sgline-sha256"], body)
        requests.add(request)
        val reply = serve(request)
        val bytes = reply.json.toString().encodeToByteArray()
        val responseHead = buildString {
            append("HTTP/1.1 ${reply.status} Test Response\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n")
            reply.location?.let { append("Location: $it\r\n") }
            append("\r\n")
        }
        val output = socket.getOutputStream().buffered()
        output.write(responseHead.encodeToByteArray())
        output.write(bytes)
        output.flush()
    }

    override fun close() {
        listener.close()
        worker.join(3_000)
        check(!worker.isAlive) { "Desktop test server did not stop" }
        workerFailure?.let { throw AssertionError("Desktop test server failed", it) }
    }
}

private fun DataInputStream.readHttpLine(): String = buildString {
    while (true) {
        val byte = read()
        if (byte == -1) throw EOFException("Incomplete desktop test request")
        if (byte == '\n'.code) break
        if (byte != '\r'.code) append(byte.toChar())
    }
}

private fun ping() = Reply(json = JSONObject().put("app", "sgline-obsidian").put("v", 1).put("pair", true))
private fun pair() = Reply(json = JSONObject().put("v", 1).put("token", TOKEN))
private fun wantPage(number: Int) = JSONArray().put(JSONObject().put("number", number).put("need", listOf("sgp")))

private fun syncReply(id: String, pages: JSONArray, continuation: String? = null): Reply {
    val want = JSONArray().apply { if (pages.length() > 0) put(JSONObject().put("id", id).put("pages", pages)) }
    return Reply(json = JSONObject().put("v", 1).put("want", want)
        .put("continue", continuation?.let { JSONObject().put("text", it) } ?: JSONObject.NULL))
}

private fun uploadAck(request: Request): Reply {
    val (_, id, _, number, kind) = request.path.removePrefix("/").split('/')
    return Reply(json = JSONObject().put("ok", true).put("id", id).put("number", number.toInt())
        .put("kind", kind).put("sha256", request.sha256))
}
