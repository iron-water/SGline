package sgline.ai.network

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URI
import java.security.cert.Certificate
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatClientTest {
    private val secret = "test-credential"
    private val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "筆記"))
    private val plain = """{"choices":[{"message":{"role":"assistant","content":"OK"},"finish_reason":"stop"}]}"""

    private class Connection(
        reply: String,
        private val mime: String = "application/json",
        private val status: Int = 200,
    ) : HttpsURLConnection(URI("https://example.invalid").toURL()) {
        val output = ByteArrayOutputStream()
        val request get() = JSONObject(output.toString("UTF-8"))
        val closed = CountDownLatch(1)
        var input: InputStream = reply.byteInputStream()
        override fun connect() = Unit
        override fun disconnect() { closed.countDown() }
        override fun usingProxy() = false
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getCipherSuite() = "unused"
        override fun getOutputStream() = output
        override fun getInputStream() = input
        override fun getContentType() = mime
        override fun getResponseCode() = status
        override fun getErrorStream(): InputStream = throw AssertionError("Provider errors must stay private")
    }

    private fun client(connection: Connection, config: ChatConfig = ChatConfig(), timeout: Long = 180_000) =
        ChatClient(config, secret, { connection }, timeout)

    @Test fun httpsRequestPreservesSessionHistoryImagesAndToolsWithoutCopyingPrivateEffectFields() {
        val picture = "data:image/jpeg;base64,QUJD"
        val multimodal = JSONArray().put(JSONObject().put("type", "text").put("text", "中文"))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", picture)))
        val history = JSONArray().put(JSONObject().put("role", "user").put("content", multimodal))
            .put(JSONObject("""{"role":"assistant","content":null,"tool_calls":[{"id":"a","type":"function","function":{"name":"look","arguments":"{}"}}]}"""))
            .put(JSONObject("""{"role":"tool","tool_call_id":"a","content":"{}"}"""))
        val tools = JSONArray("""[{"type":"function","function":{"name":"write"}}]""")
        val connection = Connection(plain)
        val result = ChatClient(ChatConfig(), secret, { url ->
            assertEquals("https://api.deepseek.com/chat/completions", url.toString())
            connection
        }).execute(history, tools)
        assertEquals("OK", result.text)
        assertFalse(connection.instanceFollowRedirects)
        assertFalse(connection.useCaches)
        assertEquals("POST", connection.requestMethod)
        assertEquals("Bearer $secret", connection.getRequestProperty("Authorization"))
        assertEquals("text/event-stream", connection.getRequestProperty("Accept"))
        assertTrue(connection.readTimeout > 0 && connection.connectTimeout > 0)
        val body = connection.request
        assertEquals("deepseek-flash", body.getString("model"))
        assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        assertTrue(body.getBoolean("stream"))
        assertTrue(body.getJSONObject("stream_options").getBoolean("include_usage"))
        assertEquals(history.toString(), body.getJSONArray("messages").toString())
        assertEquals(tools.toString(), body.getJSONArray("tools").toString())
        assertFalse(body.toString().contains(secret))
        assertEquals(0L, connection.closed.count)
    }

    @Test fun toolImagesFollowAllSiblingReceiptsOnceWithoutEditingTheJournal() {
        val first = "data:image/jpeg;base64,QUJD"
        val second = "data:image/png;base64,REVG"
        fun assistant(vararg ids: String): JSONObject {
            val calls = JSONArray()
            for (id in ids) {
                val function = JSONObject().put("name", "look").put("arguments", "{}")
                calls.put(JSONObject().put("id", id).put("type", "function").put("function", function))
            }
            return JSONObject().put("role", "assistant").put("tool_calls", calls)
        }
        fun reply(id: String, image: String?): JSONObject {
            val value = JSONObject().put("image", image).put("target", "L7").put("box", JSONArray("[3,4,5,6]"))
            val receipt = JSONObject().put("ok", true).put("value", value)
            return JSONObject().put("role", "tool").put("tool_call_id", id).put("content", receipt.toString())
        }
        val history = JSONArray().put(assistant("a", "b", "c", "d")).put(reply("a", first)).put(reply("b", null))
            .put(reply("c", second)).put(reply("d", null)).put(messages.getJSONObject(0))
            .put(assistant("e")).put(reply("e", first))
        val original = history.toString()
        for (stream in listOf(true, false)) {
            val connection = Connection(plain)
            client(connection, ChatConfig(stream = stream)).execute(history)
            val sent = connection.request.getJSONArray("messages")
            assertEquals(original, history.toString())
            assertEquals(listOf("assistant", "tool", "tool", "tool", "tool", "user", "user", "assistant", "tool", "user"),
                List(sent.length()) { sent.getJSONObject(it).getString("role") })
            assertEquals(history.getJSONObject(5).toString(), sent.getJSONObject(6).toString())
            for ((index, id) in mapOf(1 to "a", 2 to "b", 3 to "c", 4 to "d", 8 to "e")) {
                val message = sent.getJSONObject(index)
                assertEquals(id, message.getString("tool_call_id"))
                val receipt = JSONObject(message.getString("content"))
                assertTrue(receipt.getBoolean("ok"))
                val value = receipt.getJSONObject("value")
                assertEquals("L7", value.getString("target"))
                assertEquals("[3,4,5,6]", value.getJSONArray("box").toString())
                assertFalse(value.has("image"))
            }
            fun checkImages(index: Int, vararg pairs: Pair<String, String>) {
                val parts = sent.getJSONObject(index).getJSONArray("content")
                assertEquals(pairs.size * 2, parts.length())
                for ((position, pair) in pairs.withIndex()) {
                    val label = parts.getJSONObject(2 * position)
                    val picture = parts.getJSONObject(2 * position + 1)
                    assertEquals("text", label.getString("type"))
                    assertEquals(pair.first, JSONObject(label.getString("text")).getString("tool_call_id"))
                    assertEquals("image_url", picture.getString("type"))
                    assertEquals(pair.second, picture.getJSONObject("image_url").getString("url"))
                }
            }
            checkImages(5, "a" to first, "c" to second)
            checkImages(9, "e" to first)
        }
    }

    @Test fun unrelatedToolContentAndRemoteUrlsRemainText() {
        val history = JSONArray()
        for (raw in listOf("not JSON with data:image/jpeg;base64,QUJD", "{\"value\":{\"image\":\"https://example.invalid/file\"}}",
            "{\"value\":{\"text\":\"data:image/png;base64,QUJD\"}}", "{\"value\":{\"image\":\"data:image/png;base64,\"}}")) {
            history.put(JSONObject().put("role", "tool").put("tool_call_id", "a").put("content", raw))
        }
        val connection = Connection(plain)
        client(connection).execute(history)
        assertEquals(history.toString(), connection.request.getJSONArray("messages").toString())
    }

    @Test fun testRequestContainsOnlyAShortProbeAndHonorsCompatibleEndpointAndStreamSetting() {
        for (base in listOf("https://example.invalid/v1/", "https://example.invalid/v1/chat/completions/")) {
            val connection = Connection(plain)
            val client = ChatClient(ChatConfig(base, "custom-model", false), secret, { url ->
                assertEquals("https://example.invalid/v1/chat/completions", url.toString())
                connection
            })
            assertEquals("OK", client.test().text)
            val body = connection.request
            assertEquals("application/json", connection.getRequestProperty("Accept"))
            assertEquals(1, body.getJSONArray("messages").length())
            assertEquals("Reply only OK.", body.getJSONArray("messages").getJSONObject(0).getString("content"))
            assertFalse(body.getBoolean("stream"))
            assertFalse(body.has("tools") || body.has("thinking") || body.has("stream_options"))
            assertThrows(ChatException::class.java) { client.test() }
        }
        assertEquals("https://api.openai.com/v1/chat/completions", ChatConfig("https://api.openai.com").endpoint().toString())
    }

    @Test fun settingsValidationAndRequestUseTheSameDestinationAndModelRules() {
        ChatConfig().validate()
        assertEquals("https://gateway.invalid:7443/team/v1/chat/completions",
            ChatConfig("https://GATEWAY.invalid:7443/team/v1/").endpoint().toExternalForm())
        for (model in listOf("", "  ", "one two", "one\ntwo")) {
            val config = ChatConfig(model = model)
            assertThrows(ChatException::class.java) { config.validate() }
            assertThrows(ChatException::class.java) { ChatClient(config, secret, { throw AssertionError() }).test() }
        }
    }

    @Test fun invalidEndpointOrHeadersNeverOpenAConnection() {
        val rejected = listOf("http://example.invalid", "https://$secret@example.invalid", "https://example.invalid/?key=$secret",
            "https://example.invalid#fragment", "file:///foo", "https://", "https://example.invalid:99999")
        for (url in rejected) {
            assertThrows(ChatException::class.java) { ChatConfig(url).validate() }
            val client = ChatClient(ChatConfig(url), secret, { throw AssertionError("must not connect") })
            val ex = assertThrows(ChatException::class.java) { client.test() }
            assertFalse(ex.message.orEmpty().contains(secret))
            assertNull(ex.cause)
        }
        for (key in listOf("", "  ", "first\r\nother-header: bad", "x".repeat(4097))) {
            val client = ChatClient(ChatConfig(), key, { throw AssertionError("must not connect") })
            assertThrows(ChatException::class.java) { client.test() }
        }
    }

    @Test fun nonStreamingCallsTextAndOpenAiUsageAreReadTogether() {
        val connection = Connection("""{
            "choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":"完成",
              "reasoning_content":"hidden","tool_calls":[
                {"id":"a","function":{"name":"mark","arguments":"{\"target\":\"L1\"}"}},
                {"id":"b","function":{"name":"write","arguments":{"text":"ok"}}}]}}],
            "usage":{"prompt_tokens":17,"completion_tokens":6,"prompt_tokens_details":{"cached_tokens":4}}
        }""")
        val calls = mutableListOf<JSONObject>()
        val chunks = mutableListOf<String>()
        val result = client(connection, ChatConfig(stream = false)).execute(messages, onText = { chunks += it }, onCall = { calls += it })
        assertEquals(listOf("完成"), chunks)
        assertEquals("完成", result.text)
        assertEquals(listOf("a", "b"), calls.map { it.getString("id") })
        assertEquals("L1", JSONObject(calls.first().getString("arguments")).getString("target"))
        assertEquals("ok", JSONObject(calls.last().getString("arguments")).getString("text"))
        assertEquals(listOf(17, 6, 23, 4), listOf(result.promptTokens, result.completionTokens, result.tokens, result.cachedTokens))
    }

    private fun delta(json: String) = "data: {\"choices\":[{\"index\":0,\"delta\":$json}]}\r\n\r\n"
    private fun tool(index: Int, id: String?, name: String?, piece: String): String {
        val function = JSONObject().put("name", name).put("arguments", piece)
        val call = JSONObject().put("index", index).put("id", id).put("function", function)
        return delta(JSONObject().put("tool_calls", JSONArray().put(call)).toString())
    }

    @Test fun interleavedCallsDispatchOnceAsSoonAsCompleteWithEscapesAcrossUtf8Chunks() {
        val arguments = JSONObject().put("text", "引號\"與 } [ 😀").put("nested", JSONArray().put(JSONObject())).toString()
        val split = arguments.indexOf('\\') + 1
        val initial = "\uFEFF: keep-alive\r\nid: 1\r\nevent: message\r\n\r\n" +
            "data: {\"choices\":[\r\ndata: {\"delta\":{\"content\":\"你\"}}]}\r\n\r\n" +
            tool(0, "a", "wr", arguments.take(split)) + tool(1, "b", "mark", "{}")
        val finish = delta("""{"content":"好","reasoning_content":"ignore"}""") + tool(0, null, "ite", arguments.drop(split)) +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n" +
            "data: {\"choices\":[],\"usage\":{\"total_tokens\":79,\"prompt_cache_hit_tokens\":64}}\n\ndata: [DONE]\n\n"
        // Model a socket with no extra bytes ready. A normal ByteArrayInputStream advertises
        // the entire future response and lets InputStreamReader read it all ahead of the first callback.
        val input = object : ByteArrayInputStream((initial + finish).toByteArray()) {
            override fun available() = 0
            fun remaining() = super.available()
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(1, len))
        }
        val connection = Connection("", "text/event-stream; charset=utf-8").apply { this.input = input }
        val events = mutableListOf<String>()
        val result = client(connection).execute(messages, onText = { events += it }) { call ->
            events += call.getString("name")
            if (call.getString("id") == "b") assertTrue(input.remaining() >= finish.toByteArray().size)
            else assertEquals(arguments, call.getString("arguments"))
        }
        assertEquals(listOf("你", "mark", "好", "write"), events)
        assertEquals("你好", result.text)
        assertEquals(79, result.tokens)
        assertEquals(64, result.cachedTokens)
    }

    @Test fun prematureEofKeepsCompletedCallsAndNeverDispatchesThePartialCall() {
        val stream = tool(0, "a", "mark", "{}") + tool(1, "b", "write", "{")
        val ids = mutableListOf<String>()
        val connection = Connection(stream, "text/event-stream")
        assertThrows(ChatException::class.java) { client(connection).execute(messages) { ids += it.getString("id") } }
        assertEquals(listOf("a"), ids)
        assertEquals(0L, connection.closed.count)
    }

    @Test fun malformedModelArgumentsAreIsolatedBySessionAndDoNotDiscardSiblings() {
        val stream = tool(0, "bad", "mark", "not-json") + tool(1, "good", "write", "{}") + "data: [DONE]\n\n"
        val received = mutableMapOf<String, String>()
        client(Connection(stream, "text/event-stream")).execute(messages) { received[it.getString("id")] = it.getString("arguments") }
        assertEquals(mapOf("bad" to "not-json", "good" to "{}"), received)
    }

    @Test fun completeFinishWithoutDoneAndLegacyCallsRemainCompatible() {
        val stream = delta("""{"function_call":{"name":"mark","arguments":"{}"}}""") +
            "data: {\"choices\":[{\"finish_reason\":\"function_call\"}]}\n\n"
        val calls = mutableListOf<JSONObject>()
        val result = client(Connection(stream, "text/event-stream")).execute(messages) { calls += it }
        assertEquals("mark", calls.single().getString("name"))
        assertEquals("call_0", calls.single().getString("id"))
        assertEquals(0, result.cachedTokens)
        assertEquals(0, result.tokens)
        assertThrows(ChatException::class.java) { client(Connection(stream, "text/event-stream")).test() }
    }

    @Test fun finalErrorOverridesPartialTextAndUsageWithoutDispatchingIncompleteTools() {
        val prefix = delta("""{"content":"partial"}""") + tool(0, "done", "mark", "{}") + tool(1, "partial", "write", "{")
        val end = "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n"
        for (tail in listOf(end + "data: {\"error\":{\"message\":\"$secret\"},\"choices\":[],\"usage\":{\"total_tokens\":1}}\n\n",
            delta("""{"error":{"message":"$secret"}}"""), "data: {\"choices\":[{\"finish_reason\":\"error\"}]}\n\n")) {
            val connection = Connection(prefix + tail + "data: [DONE]\n\n", "text/event-stream")
            val ids = mutableListOf<String>()
            val failure = assertThrows(ChatException::class.java) {
                client(connection).execute(messages) { ids += it.getString("id") }
            }
            assertEquals(listOf("done"), ids)
            assertFalse(failure.toString().contains(secret))
            assertNull(failure.cause)
        }
    }

    @Test fun failureDuringCallbackOrClosingDoesNotRetainSensitiveData() {
        val connection = Connection(plain)
        connection.input = object : ByteArrayInputStream(plain.toByteArray()) {
            override fun close() { throw IOException(secret) }
        }
        val failure = assertThrows(ChatException::class.java) {
            client(connection).execute(messages, onText = { throw IllegalStateException(secret) })
        }
        assertNull(failure.cause)
        assertFalse(failure.toString().contains(secret))
        assertTrue(failure.suppressed.isEmpty())
        assertEquals(0L, connection.closed.count)
    }

    @Test fun streamErrorsTruncationAndMalformedJsonNeverExposeProviderDetails() {
        val text = delta("""{"content":"partial"}""")
        val bad = listOf("data: [DONE]\n\n", "event: error\ndata: $secret\n\n", "data: {\"error\":{\"message\":\"$secret\"}}\n\n",
            "data: {$secret}\n\n", text, text + "data: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\n",
            text + "data: {\"choices\":[{\"finish_reason\":\"content_filter\"}]}\n\n",
            tool(0, "x", "mark", "{}") + tool(1, "x", "write", "{}") + "data: [DONE]\n\n",
            "data: " + "[".repeat(1000) + "\n\n")
        for (stream in bad) {
            val connection = Connection(stream, "text/event-stream")
            val failure = assertThrows(ChatException::class.java) { client(connection).test() }
            assertNull(failure.cause)
            assertFalse(failure.message.orEmpty().contains(secret))
            assertEquals(0L, connection.closed.count)
        }
    }

    @Test fun redirectsAuthRateLimitsServiceAndIoErrorsDoNotEchoHeadersOrBody() {
        for (status in listOf(302, 401, 402, 403, 429, 500)) {
            val connection = Connection(secret, status = status)
            val failure = assertThrows(ChatException::class.java) { client(connection).test() }
            assertEquals(status, failure.statusCode)
            assertFalse(failure.toString().contains(secret))
            assertNull(failure.cause)
            assertEquals(0L, connection.closed.count)
        }
        for (source in listOf(SocketTimeoutException(secret), SSLHandshakeException(secret), IOException(secret))) {
            val failure = assertThrows(ChatException::class.java) { ChatClient(ChatConfig(), secret, { throw source }).test() }
            assertFalse(failure.toString().contains(secret))
            assertNull(failure.cause)
        }
    }

    @Test fun cancellationBeforeStartAndDuringCallbackSuppressesFurtherEvents() {
        val before = ChatClient(ChatConfig(), secret, { throw AssertionError("must not connect") })
        before.cancel()
        assertThrows(CancellationException::class.java) { before.test() }
        val stream = delta("""{"content":"a"}""") + delta("""{"content":"b"}""") + "data: [DONE]\n\n"
        val connection = Connection(stream, "text/event-stream")
        val active = client(connection)
        val chunks = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            active.execute(messages, onText = { chunks += it; active.cancel(); active.cancel() })
        }
        assertEquals(listOf("a"), chunks)
        assertEquals(0L, connection.closed.count)
    }

    @Test fun cancellingOrTimingOutDisconnectsABlockedRead() {
        for (cancel in listOf(true, false)) {
            val reading = CountDownLatch(1)
            val connection = Connection("")
            connection.input = object : InputStream() {
                override fun read(): Int {
                    reading.countDown()
                    check(connection.closed.await(2, TimeUnit.SECONDS))
                    throw IOException("closed")
                }
            }
            val active = client(connection, timeout = if (cancel) 5_000 else 250)
            val task = FutureTask { runCatching { active.test() }.exceptionOrNull() }
            Thread(task).start()
            assertTrue(reading.await(1, TimeUnit.SECONDS))
            if (cancel) active.cancel()
            val failure = task.get(2, TimeUnit.SECONDS)
            if (cancel) assertTrue(failure is CancellationException)
            else assertTrue(failure is ChatException && failure.message.orEmpty().contains("逾時"))
            assertEquals(0L, connection.closed.count)
        }
    }
}
