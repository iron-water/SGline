package sgline.ai.network

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.concurrent.CancellationException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Only non-secret settings belong in preferences. A base URL may already include /chat/completions. */
data class ChatConfig(
    val baseUrl: String = "https://api.deepseek.com",
    val model: String = "deepseek-flash",
    val stream: Boolean = true,
) {
    /** Validate before persisting preferences. No network or credential access. */
    fun validate() { endpoint() }

    /** The exact destination used by both the transport and the vault's authenticated data. */
    fun endpoint(): URL {
        val name = model.trim()
        if (name.isEmpty() || name.any { it.isISOControl() || it.isWhitespace() }) throw ChatException("請檢查模型名稱")
        val uri = try { URI(baseUrl.trim().trimEnd('/')) } catch (_: Exception) { null }
        if (uri == null || !uri.scheme.equals("https", true) || uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
            uri.rawAuthority.endsWith(':') || (uri.port != -1 && uri.port !in 1..65535)
        ) throw ChatException("請使用不含帳密、查詢參數或片段的 HTTPS 服務網址")
        val host = uri.host.lowercase()
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        val path = when {
            uri.rawPath.endsWith("/chat/completions") -> uri.rawPath
            uri.rawPath.isEmpty() && host == "api.openai.com" -> "/v1/chat/completions"
            else -> uri.rawPath + "/chat/completions"
        }
        return URI("https://$host$port$path").toURL()
    }
}

class ChatResult internal constructor(
    val text: String,
    val tokens: Int,
    val cachedTokens: Int,
    val promptTokens: Int,
    val completionTokens: Int,
)

/** Safe to show or record. Never attach the URL, HTTP body, headers or a provider exception. */
class ChatException internal constructor(message: String, val statusCode: Int? = null) : IOException(message)

/**
 * One blocking request on a worker thread. Call [cancel] from another thread to interrupt I/O.
 * Callbacks run in wire order on the worker. Add req to each call before passing it to Session.
 * The arguments field retains the original JSON string, including invalid model arguments.
 */
class ChatClient internal constructor(
    private val config: ChatConfig,
    private val apiKey: String,
    private val open: (URL) -> HttpsURLConnection,
    private val timeoutMillis: Long = 180_000,
) {
    constructor(config: ChatConfig, apiKey: String) : this(config, apiKey, { it.openConnection() as HttpsURLConnection })

    private enum class Stop { CANCELLED, TIMEOUT }
    private val started = AtomicBoolean()
    private val stopped = AtomicReference<Stop?>()
    private val connection = AtomicReference<HttpsURLConnection?>()

    fun cancel() = stop(Stop.CANCELLED)

    private fun stop(reason: Stop) {
        if (stopped.compareAndSet(null, reason)) disconnect()
    }

    private fun disconnect() {
        try { connection.getAndSet(null)?.disconnect() } catch (_: Exception) { /* best effort */ }
    }

    private fun checkActive() {
        when (stopped.get()) {
            Stop.CANCELLED -> throw CancellationException("已取消 AI 請求")
            Stop.TIMEOUT -> throw ChatException(TIMEOUT_MESSAGE)
            null -> Unit
        }
    }

    /** Exercises the configured model and streaming mode without sending notebook data. */
    fun test(): ChatResult {
        val probe = JSONObject().put("role", "user").put("content", "Reply only OK.")
        val result = execute(JSONArray().put(probe))
        if (result.text.isBlank()) throw ChatException("AI 服務未回覆測試訊息")
        return result
    }

    fun execute(
        messages: JSONArray,
        tools: JSONArray = JSONArray(),
        onText: (String) -> Unit = {},
        onCall: (JSONObject) -> Unit = {},
    ): ChatResult {
        checkActive()
        if (!started.compareAndSet(false, true)) throw ChatException("這個 AI 請求已使用")
        val deadline = deadlines.schedule({ stop(Stop.TIMEOUT) }, timeoutMillis, TimeUnit.MILLISECONDS)
        try {
            val endpoint = config.endpoint()
            val key = apiKey.trim()
            if (key.length !in 1..4096 || key.any { it !in '!'..'~' }) throw ChatException("請檢查 API Key")
            val body = request(endpoint, messages, tools)
            checkActive()
            val https = open(endpoint)
            connection.set(https)
            checkActive()
            https.apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 15_000
                readTimeout = 60_000
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Authorization", "Bearer $key")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", if (config.stream) "text/event-stream" else "application/json")
                setFixedLengthStreamingMode(body.sumOf { it.size.toLong() })
            }
            checkActive()
            https.outputStream.buffered().use { output ->
                for (part in body) {
                    checkActive()
                    output.write(part)
                }
            }
            checkActive()
            val status = https.responseCode
            if (status !in 200..299) throw httpError(status)
            val stream = when (https.contentType?.substringBefore(';')?.trim()?.lowercase()) {
                "application/json" -> false
                "text/event-stream" -> true
                else -> config.stream
            }
            val response = ChatResponse(::checkActive, onText, onCall)
            return https.inputStream.use { response.read(it, stream) }.also { checkActive() }
        } catch (failure: Exception) {
            checkActive()
            throw when (failure) {
                is CancellationException -> CancellationException("已取消 AI 請求")
                is ChatException -> ChatException(failure.message ?: "AI 請求失敗", failure.statusCode)
                is SocketTimeoutException -> ChatException(TIMEOUT_MESSAGE)
                is SSLException -> ChatException("無法建立安全連線，請檢查服務網址與憑證")
                is IOException -> ChatException("AI 連線中斷，請檢查網路後重試")
                else -> ChatException("AI 回應格式錯誤或處理失敗")
            }
        } finally {
            deadline.cancel(false)
            disconnect()
        }
    }

    private fun request(endpoint: URL, messages: JSONArray, tools: JSONArray): List<ByteArray> {
        val model = config.model.trim()
        if (messages.length() == 0) throw ChatException("沒有可傳送的訊息")
        val json = JSONObject().put("model", model).put("stream", config.stream)
        if (tools.length() != 0) json.put("tools", tools)
        if (config.stream) json.put("stream_options", JSONObject().put("include_usage", true))
        if (endpoint.host.equals("api.deepseek.com", true) || model.substringAfterLast('/').startsWith("deepseek-", true)) {
            json.put("thinking", JSONObject().put("type", "disabled"))
        }
        // Encode one multimodal message at a time. Avoid a second UTF-16 copy of the whole
        // image history while still supplying Content-Length to gateways that require it.
        return buildList {
            add((json.toString().dropLast(1) + ",\"messages\":[").toByteArray())
            val comma = byteArrayOf(','.code.toByte())
            var images = JSONArray()
            for (index in 0 until messages.length()) {
                checkActive()
                if (index != 0) add(comma)
                val message = messages.getJSONObject(index)
                val wire = if (message.opt("role") == "tool") extractImage(message, images) else message
                add(wire.toString().toByteArray())
                // An assistant's tool_calls must receive all their tool replies before the next user turn.
                if (images.length() > 0 && messages.optJSONObject(index + 1)?.opt("role") != "tool") {
                    add(comma)
                    add(JSONObject().put("role", "user").put("content", images).toString().toByteArray())
                    images = JSONArray()
                }
            }
            add("]}".toByteArray())
        }
    }

    /** Project local look results into multimodal wire messages without editing Session's transcript. */
    private fun extractImage(message: JSONObject, images: JSONArray): JSONObject {
        val raw = message.opt("content") as? String ?: return message
        if (!raw.contains("data:image", ignoreCase = true)) return message
        val receipt = try {
            val parser = JSONTokener(raw)
            val parsed = parser.nextValue() as? JSONObject ?: return message
            if (parser.nextClean() != '\u0000') return message
            parsed
        } catch (_: JSONException) {
            return message
        }
        val value = receipt.optJSONObject("value") ?: return message
        val image = value.opt("image") as? String ?: return message
        val comma = image.indexOf(',')
        if (!image.startsWith("data:image/", true) || comma !in 12 until image.lastIndex) return message
        val reference = JSONObject().put("event", "tool_image").put("tool_call_id", message.getString("tool_call_id"))
        images.put(JSONObject().put("type", "text").put("text", reference.toString()))
        images.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", image)))
        value.remove("image")
        val projected = JSONObject()
        for (field in message.keys()) projected.put(field, if (field == "content") receipt.toString() else message.get(field))
        return projected
    }

    private fun httpError(status: Int) = ChatException(when (status) {
        in 300..399 -> "服務要求重新導向，請填寫最終 HTTPS 網址"
        401, 403 -> "AI 認證失敗，請檢查 API Key 與模型權限"
        402 -> "AI 服務餘額不足"
        404 -> "找不到 AI 服務，請檢查網址與模型名稱"
        408, 504 -> TIMEOUT_MESSAGE
        413 -> "訊息或圖片超過服務限制"
        429 -> "AI 服務已達使用上限，請稍後再試"
        in 500..599 -> "AI 服務暫時無法使用（HTTP $status）"
        else -> "AI 請求未獲接受（HTTP $status），請檢查模型與圖片、工具支援"
    }, status)

    private companion object {
        const val TIMEOUT_MESSAGE = "AI 請求逾時，請稍後重試"
        // An absolute deadline also bounds a stalled upload or an endless stream of heartbeats.
        val deadlines = ScheduledThreadPoolExecutor(1) { work ->
            Thread(work, "sgline-chat-timeout").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
