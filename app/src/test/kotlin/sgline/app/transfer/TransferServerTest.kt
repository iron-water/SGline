package sgline.app.transfer

import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import sgline.app.i18n.UiLanguage
import org.junit.Assert.*
import org.junit.Test

class TransferServerTest {
    @Test
    fun servesPackagedPageAndOnlyKnownAssets() = withServer(assets = webAssets()) { server ->
        val page = request(server, "GET", "/", mapOf("Sec-Fetch-Site" to "cross-site"))
        assertEquals(200, page.status)
        assertEquals("text/html; charset=utf-8", page.headers["content-type"])
        assertTrue(page.text.contains("电脑互传"))
        assertTrue(page.text.contains("lang=\"zh-Hans\""))
        assertTrue(page.text.contains("/exchange.js"))
        assertEquals("no-store", page.headers["cache-control"])
        assertEquals("same-origin", page.headers["referrer-policy"])
        assertTrue(page.headers.getValue("content-security-policy").contains("connect-src 'self'"))
        assertEquals(200, request(server, "GET", "/exchange.css").status)
        assertEquals(200, request(server, "GET", "/exchange.js").status)
        assertEquals(404, request(server, "GET", "/transfer/index.html").status)
        assertEquals(404, request(server, "GET", "/api/notes").status)
    }

    @Test
    fun pairedClientCanSendContentAndTakeAllFourFormats() {
        val received = mutableListOf<Received>()
        val exports = mapOf("png" to PNG, "pdf" to PDF, "md" to "# 合成筆記".encodeToByteArray(),
            "tex" to "x^2".encodeToByteArray())
        withServer(receive = { bytes, mime, pin -> received.add(Received(bytes, mime, pin)) },
            send = { exports.getValue(it) }) { server ->
            val token = pair(server)
            val auth = authorization(token)
            val text = "合成文字\n附上一個公式：x²".encodeToByteArray()
            assertEquals(204, upload(server, token, "text/plain; charset=UTF-8", text).status)
            assertEquals(204, upload(server, token, "image/png", PNG, pinned = true).status)
            assertEquals(204, upload(server, token, "application/pdf", PDF).status)
            assertEquals(listOf("text/plain", "image/png", "application/pdf"), received.map { it.mime })
            assertEquals(listOf(false, true, false), received.map { it.pin })
            listOf(text, PNG, PDF).zip(received).forEach { (bytes, sent) -> assertArrayEquals(bytes, sent.bytes) }

            val mimeTypes = mapOf("png" to "image/png", "pdf" to "application/pdf",
                "md" to "text/markdown; charset=utf-8", "tex" to "application/x-tex; charset=utf-8")
            for ((type, contents) in exports) {
                val actual = request(server, "GET", "/api/download?type=$type", auth)
                assertEquals(200, actual.status)
                assertEquals(mimeTypes[type], actual.headers["content-type"])
                assertEquals("attachment; filename=\"sgline.$type\"", actual.headers["content-disposition"])
                assertArrayEquals(contents, actual.body)
            }
        }
    }

    @Test
    fun requiresPairingAndSameOriginWhenProvided() = withServer { server ->
        val target = "/api/download?type=md"
        assertEquals(401, request(server, "GET", target).status)
        assertEquals(401, upload(server, "invalid", "text/plain", byteArrayOf(65)).status)
        assertEquals(401, request(server, "DELETE", "/api/pair").status)
        assertEquals(403, request(server, "GET", "/", mapOf("Host" to "outside.invalid")).status)
        val origin = server.url.removeSuffix("/")
        assertEquals(403, pairRequest(server, server.code, mapOf("Origin" to "http://outside.invalid")).status)
        assertEquals(403, pairRequest(server, server.code, mapOf("Sec-Fetch-Site" to "cross-site")).status)
        assertEquals(403, pairRequest(server, server.code, mapOf("Origin" to "null")).status)
        val browser = mapOf("Origin" to origin, "Sec-Fetch-Site" to "same-origin")
        val token = pair(server, browser)
        assertEquals(404, request(server, "GET", target, authorization(token) + browser).status)
        assertEquals(403, request(server, "GET", target, authorization(token) + ("Origin" to "null")).status)
        assertEquals(409, pairRequest(server, server.code).status)
    }

    @Test
    fun rejectsUnsupportedAndOversizedTransmissionsBeforeCallback() = withServer(
        receive = { _, _, _ -> fail("content reached the callback") },
    ) { server ->
        val token = pair(server)
        val auth = authorization(token)
        assertEquals(415, upload(server, token, "image/svg+xml", "<svg/>".encodeToByteArray()).status)
        assertEquals(415, upload(server, token, "text/plain; charset=us-ascii", byteArrayOf(65)).status)
        assertEquals(422, upload(server, token, "image/png", byteArrayOf(65)).status)
        assertEquals(422, upload(server, token, "text/plain", byteArrayOf(0xc3.toByte())).status)
        assertEquals(413, request(server, "POST", "/api/upload", auth + mapOf(
            "Content-Type" to "text/plain", "Content-Length" to (TEXT_LIMIT + 1).toString(),
        )).status)
        assertEquals(413, request(server, "POST", "/api/upload", auth + mapOf(
            "Content-Type" to "application/pdf", "Content-Length" to (FILE_LIMIT + 1).toString(),
        )).status)
        assertEquals(411, request(server, "POST", "/api/upload", auth + ("Content-Type" to "text/plain")).status)
        assertEquals(400, request(server, "POST", "/api/upload", auth + mapOf(
            "Content-Type" to "text/plain", "Transfer-Encoding" to "chunked",
        )).status)
        assertEquals(400, request(server, "POST", "/api/upload", auth + mapOf(
            "Content-Type" to "text/plain", "X-SGline-Pin" to "yes",
        ), byteArrayOf(65)).status)
        assertEquals(400, request(server, "GET", "/api/download?x?type=md", auth).status)
    }

    @Test
    fun rateLimitsAndExpiresTheSession() {
        val time = AtomicLong(0)
        withServer(now = time::get) { server ->
            val code = server.code
            val wrong = if (code == "000000") "111111" else "000000"
            repeat(5) { assertEquals(401, pairRequest(server, wrong).status) }
            val limited = pairRequest(server, code)
            assertEquals(429, limited.status)
            assertEquals("60", limited.headers["retry-after"])
            time.set(60_000)
            val auth = authorization(pair(server))
            repeat(30) { assertEquals(404, request(server, "GET", "/api/download?type=md", auth).status) }
            assertEquals(429, request(server, "GET", "/api/download?type=md", auth).status)
            time.set(600_000)
            assertEquals("", server.code)
            assertEquals(401, request(server, "GET", "/api/download?type=md", auth).status)
        }
    }

    @Test
    fun disconnectRevokesCredentialsAndCloseStopsListening() = withServer { server ->
        val code = server.code
        val auth = authorization(pair(server))
        assertEquals(204, request(server, "DELETE", "/api/pair", auth).status)
        assertEquals("", server.code)
        assertEquals(401, request(server, "GET", "/api/download?type=md", auth).status)
        assertEquals(409, pairRequest(server, code).status)
        server.close()
        assertThrows(IOException::class.java) { request(server, "GET", "/") }
    }

    @Test
    fun serializesTransfersAndDisconnectStopsPendingDownload() {
        val entered = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            withServer(send = {
                entered.countDown()
                check(finished.await(2, TimeUnit.SECONDS))
                "合成結果".encodeToByteArray()
            }) { server ->
                val auth = authorization(pair(server))
                val down = executor.submit<Result<Reply>> {
                    runCatching { request(server, "GET", "/api/download?type=md", auth) }
                }
                assertTrue(entered.await(2, TimeUnit.SECONDS))
                assertEquals(503, request(server, "GET", "/api/download?type=png", auth).status)
                assertEquals(204, request(server, "DELETE", "/api/pair", auth).status)
                finished.countDown()
                assertTrue(down.get(2, TimeUnit.SECONDS).isFailure)
            }
        } finally {
            finished.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun lanSocketAcceptsAddressesFromItsPrivateSubnet() {
        val lan = LanAddress(address(192, 168, 17, 29), 25)
        assertTrue(lan.admits(address(192, 168, 17, 120)))
        assertFalse(lan.admits(address(192, 168, 17, 180)))
        assertFalse(lan.admits(address(192, 168, 18, 29)))
        assertFalse(lan.admits(address(8, 8, 8, 8)))
    }

    private fun pair(server: TransferServer, headers: Map<String, String> = emptyMap()): String {
        assertTrue(server.code.matches(Regex("[0-9]{6}")))
        val reply = pairRequest(server, server.code, headers)
        assertEquals(reply.text, 200, reply.status)
        val session = JSONObject(reply.text)
        assertTrue(session.getInt("expiresIn") in 1..600)
        return session.getString("token")
    }

    private fun pairRequest(server: TransferServer, code: String, headers: Map<String, String> = emptyMap()): Reply =
        request(server, "POST", "/api/pair", headers + ("Content-Type" to "application/json"),
            "{\"code\":\"$code\"}".encodeToByteArray())

    private fun upload(server: TransferServer, token: String, mime: String, data: ByteArray, pinned: Boolean = false): Reply =
        request(server, "POST", "/api/upload", authorization(token) + mapOf(
            "Content-Type" to mime, "X-SGline-Pin" to pinned.toString(),
        ), data)

    private fun authorization(token: String) = mapOf("Authorization" to "Bearer $token")

    private fun request(
        server: TransferServer,
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
    ): Reply {
        val uri = URI(server.url)
        val allHeaders = (mapOf("Host" to uri.rawAuthority) + headers).toMutableMap()
        body?.let { allHeaders["Content-Length"] = it.size.toString() }
        val request = buildString {
            append("$method $path HTTP/1.1\r\n")
            allHeaders.forEach { (name, value) -> append("$name: $value\r\n") }
            append("\r\n")
        }
        return Socket().use { socket ->
            socket.connect(InetSocketAddress(uri.host, uri.port), 2_000)
            socket.soTimeout = 2_000
            val stream = socket.getOutputStream()
            stream.write(request.toByteArray(Charsets.US_ASCII))
            body?.let(stream::write)
            val bytes = socket.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            val split = bytes.indexOf("\r\n\r\n")
            if (split < 0) throw IOException("no HTTP response")
            val lines = bytes.substring(0, split).split("\r\n")
            val received = lines.drop(1).associate {
                it.substringBefore(':').lowercase(Locale.ROOT) to it.substringAfter(':').trim()
            }
            Reply(lines.first().split(' ')[1].toInt(), received, bytes.substring(split + 4).toByteArray(Charsets.ISO_8859_1))
        }
    }

    @Test fun englishTransferUsesTheSameRoutesAndSelectors() {
        val zh = webAssets()
        val en = webAssets(UiLanguage.English)
        assertEquals(zh.keys, en.keys)
        assertArrayEquals(zh.getValue("/exchange.js"), en.getValue("/exchange.js"))
        assertArrayEquals(zh.getValue("/exchange.css"), en.getValue("/exchange.css"))
        val ids = Regex("id=\"([a-z-]+)\"")
        fun controls(content: String) = ids.findAll(content).map { it.groupValues[1] }.toList()
        withServer(en) { server ->
            val page = request(server, "GET", "/")
            assertEquals(200, page.status)
            assertTrue(page.text.contains("lang=\"en\""))
            assertTrue(page.text.contains("Desktop transfer"))
            assertFalse(Regex("[一-龥]").containsMatchIn(page.text))
            assertEquals(controls(zh.getValue("/").decodeToString()), controls(page.text))
            assertEquals(404, request(server, "GET", "/index-en.html").status)
        }
    }

    private fun webAssets(language: UiLanguage = UiLanguage.Chinese): Map<String, ByteArray> {
        val root = listOf(File("src/main/assets/transfer"), File("app/src/main/assets/transfer"))
            .first { it.isDirectory }
        return transferAssets(language) { name -> File(root, name).readBytes() }
    }

    private fun withServer(
        assets: Map<String, ByteArray> = emptyMap(),
        receive: (ByteArray, String, Boolean) -> Unit = { _, _, _ -> fail("unexpected upload") },
        send: (String) -> ByteArray = { byteArrayOf() },
        now: () -> Long = { System.nanoTime() / 1_000_000 },
        work: (TransferServer) -> Unit,
    ) = TransferServer(null, assets, receive, send, now).use(work)

    private fun address(vararg octets: Int) =
        InetAddress.getByAddress(ByteArray(octets.size) { octets[it].toByte() }) as Inet4Address

    private data class Received(val bytes: ByteArray, val mime: String, val pin: Boolean)
    private data class Reply(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text get() = body.decodeToString()
    }

    private companion object {
        val PNG: ByteArray = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMBAAZRaAAAAABJRU5ErkJggg==",
        )
        val PDF = "%PDF-1.7\n%%EOF\n".encodeToByteArray()
    }
}
