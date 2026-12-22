package sgline.app.transfer

import java.io.Closeable
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal data class WebAsset(val file: String, val mime: String)

internal val TRANSFER_ASSETS = mapOf(
    "/" to WebAsset("index.html", "text/html; charset=utf-8"),
    "/exchange.css" to WebAsset("exchange.css", "text/css; charset=utf-8"),
    "/exchange.js" to WebAsset("exchange.js", "text/javascript; charset=utf-8"),
)

internal class LanAddress(val address: Inet4Address, prefixLength: Int) {
    init {
        require(address.isSiteLocalAddress && prefixLength in 1..32)
    }

    private val mask = -1 shl (32 - prefixLength)
    private val subnet = address.asInt() and mask

    fun admits(peer: InetAddress): Boolean =
        peer is Inet4Address && peer.isSiteLocalAddress && (peer.asInt() and mask) == subnet

    private fun Inet4Address.asInt() = address.fold(0) { value, octet ->
        (value shl 8) or (octet.toInt() and 255)
    }
}

internal class TransferServer(
    private val lan: LanAddress?,
    private val assets: Map<String, ByteArray>,
    private val receive: (ByteArray, String, Boolean) -> Unit,
    private val send: (String) -> ByteArray,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) : Closeable {
    private val gate = Any()
    private val clients = mutableSetOf<Socket>()
    private val pairCode = RANDOM.nextInt(1_000_000).toString().padStart(6, '0')
    private val expiresAt = now() + LIFETIME_MS
    private val pairQuota = Quota(5)
    private val transferQuota = Quota(30)
    private var paired = false
    private var token: Token? = null
    private var transferring: Socket? = null
    private var closed = false

    private val workers = ThreadPoolExecutor(4, 4, 0L, TimeUnit.SECONDS, SynchronousQueue()) {
        Thread(it, "SGline transfer IO").apply { isDaemon = true }
    }
    private val timer = ScheduledThreadPoolExecutor(1) {
        Thread(it, "SGline transfer timer").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private val listeners = listeners(lan)
    private val port = listeners.first().localPort

    val url = "http://${(lan?.address ?: LOOPBACK).hostAddress}:$port/"
    val code: String get() = synchronized(gate) {
        if (!closed && now() < expiresAt && (!paired || token != null)) pairCode else ""
    }

    init {
        timer.schedule({ close() }, LIFETIME_MS, TimeUnit.MILLISECONDS)
        for (listener in listeners) {
            Thread({ accept(listener) }, "SGline transfer listener").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun accept(listener: ServerSocket) {
        try {
            while (!listener.isClosed) {
                val socket = listener.accept()
                val allowed = if (listener.inetAddress == LOOPBACK) {
                    socket.inetAddress.isLoopbackAddress
                } else {
                    lan?.admits(socket.inetAddress) == true
                }
                val accepted = allowed && synchronized(gate) { !closed && clients.add(socket) }
                if (!accepted) {
                    socket.quietClose()
                    continue
                }
                try {
                    workers.execute { serve(socket) }
                } catch (_: RejectedExecutionException) {
                    retire(socket)
                }
            }
        } catch (_: IOException) {
            close()
        }
    }

    private fun serve(socket: Socket) {
        var deadline: ScheduledFuture<*>? = null
        try {
            deadline = timer.schedule({ socket.quietClose() }, 30, TimeUnit.SECONDS)
            socket.soTimeout = 5_000
            val http = TransferHttp(socket)
            val response = try {
                val request = http.request() ?: return
                route(socket, http, request)
            } catch (error: TransferError) {
                failure(error.status, error.key, error.headers)
            } catch (_: SocketTimeoutException) {
                failure(408, "request_timeout")
            } catch (_: IOException) {
                return
            } catch (_: Exception) {
                failure(500, "transfer_failed")
            }
            http.reply(response)
        } catch (_: IOException) {
            // The peer can disconnect while a response is being sent.
        } catch (_: RejectedExecutionException) {
            // The session closed before this socket started its deadline.
        } finally {
            deadline?.cancel(false)
            retire(socket)
        }
    }

    private fun route(socket: Socket, http: TransferHttp, request: TransferRequest): TransferResponse {
        checkAuthority(socket, request)
        checkOpen()
        if (request.method != "POST" && ((request.length ?: 0) != 0L || "expect" in request.headers)) {
            transferError(400, "unexpected_body")
        }
        if ("content-encoding" in request.headers) transferError(415, "unsupported_encoding")
        return when (request.target) {
            "/api/pair" -> when (request.method) {
                "POST" -> pair(socket, http, request)
                "DELETE" -> revoke(socket, request)
                else -> wrongMethod("POST, DELETE")
            }
            "/api/upload" -> {
                if (request.method != "POST") wrongMethod("POST")
                beginTransfer(socket, request)
                upload(socket, http, request)
            }
            "/favicon.ico" -> {
                if (request.method != "GET") wrongMethod("GET")
                TransferResponse(204)
            }
            else -> {
                if (request.target.substringBefore('?') == "/api/download") {
                    if (request.method != "GET") wrongMethod("GET")
                    beginTransfer(socket, request)
                    return download(socket, request)
                }
                val asset = TRANSFER_ASSETS[request.target] ?: transferError(404, "not_found")
                if (request.method != "GET") wrongMethod("GET")
                val content = assets[request.target] ?: transferError(404, "not_found")
                TransferResponse(200, content, asset.mime)
            }
        }
    }

    private fun checkAuthority(socket: Socket, request: TransferRequest) {
        val host = request.headers["host"]?.lowercase(Locale.ROOT) ?: transferError(400, "host_required")
        val name = host.substringBefore(':')
        val forwarded = socket.localAddress == LOOPBACK
        if (name != socket.localAddress.hostAddress && !(forwarded && name == "localhost")) {
            transferError(403, "host_forbidden")
        }
        val hostPort = host.substringAfter(':', "80").toIntOrNull()
        if (hostPort == null || hostPort !in 1..65535 || (!forwarded && hostPort != port)) {
            transferError(403, "host_forbidden")
        }
        if (!request.target.startsWith("/api/")) return
        val origin = request.headers["origin"]
        if (origin != null && !origin.equals("http://$host", ignoreCase = true)) {
            transferError(403, "origin_forbidden")
        }
        val site = request.headers["sec-fetch-site"]
        if (site != null && site != "same-origin" && site != "none") {
            transferError(403, "origin_forbidden")
        }
    }

    private fun pair(socket: Socket, http: TransferHttp, request: TransferRequest): TransferResponse {
        if (mime(request) != "application/json") transferError(415, "json_required")
        val text = utf8(http.body(request, 512)) ?: transferError(400, "bad_pair_body")
        val offered = try {
            val reader = JSONTokener(text)
            val json = reader.nextValue() as? JSONObject
            if (reader.nextClean() == '\u0000' && json?.length() == 1) json.opt("code") as? String else null
        } catch (_: JSONException) {
            null
        }
        if (offered == null || offered.length != 6 || offered.any { it !in '0'..'9' }) {
            transferError(400, "bad_pair_body")
        }
        return synchronized(gate) {
            checkOpenLocked()
            if (paired) transferError(409, "pair_used")
            pairQuota.take(now())
            if (!equal(offered, pairCode)) transferError(401, "bad_code")
            val bytes = ByteArray(32).also(RANDOM::nextBytes)
            val issued = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            token = Token(issued, socket.inetAddress)
            paired = true
            val expiresIn = ((expiresAt - now() + 999) / 1000).coerceAtLeast(0)
            val reply = "{\"token\":\"$issued\",\"expiresIn\":$expiresIn}"
            TransferResponse(200, reply.toByteArray(Charsets.UTF_8))
        }
    }

    private fun revoke(socket: Socket, request: TransferRequest): TransferResponse {
        val sockets = synchronized(gate) {
            authorizeLocked(socket, request)
            token = null
            clients.filter { it != socket }
        }
        sockets.forEach { it.quietClose() }
        return TransferResponse(204)
    }

    private fun beginTransfer(socket: Socket, request: TransferRequest) = synchronized(gate) {
        authorizeLocked(socket, request)
        if (transferring != null) transferError(503, "busy", mapOf("Retry-After" to "1"))
        transferQuota.take(now())
        transferring = socket
    }

    private fun upload(socket: Socket, http: TransferHttp, request: TransferRequest): TransferResponse {
        val mime = mime(request)
        if (mime !in UPLOAD_TYPES) transferError(415, "unsupported_media_type")
        val pin = when (request.headers["x-sgline-pin"]) {
            null, "false" -> false
            "true" -> true
            else -> transferError(400, "bad_pin")
        }
        val bytes = http.body(request, if (mime == "text/plain") TEXT_LIMIT else FILE_LIMIT)
        if (!matchesMime(mime, bytes)) transferError(422, "invalid_content")
        synchronized(gate) { authorizeLocked(socket, request) }
        try {
            receive(bytes, mime, pin)
        } catch (_: IllegalArgumentException) {
            transferError(422, "invalid_content")
        }
        return TransferResponse(204)
    }

    private fun download(socket: Socket, request: TransferRequest): TransferResponse {
        val type = request.target.removePrefix("/api/download?type=")
        val mime = EXPORT_TYPES[type] ?: transferError(400, "bad_export_type")
        val data = send(type)
        synchronized(gate) { authorizeLocked(socket, request) }
        if (data.isEmpty()) transferError(404, "nothing_to_export")
        if (data.size > EXPORT_LIMIT) transferError(413, "export_too_large")
        val attachment = mapOf("Content-Disposition" to "attachment; filename=\"sgline.$type\"")
        return TransferResponse(200, data, mime, attachment)
    }

    private fun authorizeLocked(socket: Socket, request: TransferRequest) {
        checkOpenLocked()
        val credential = request.headers["authorization"].orEmpty()
        val current = token
        if (current == null || socket.inetAddress != current.peer || credential.length != 50 ||
            !credential.startsWith("Bearer ", ignoreCase = true) || !equal(credential.substring(7), current.value)
        ) {
            transferError(401, "pair_required", mapOf("WWW-Authenticate" to "Bearer realm=\"SGline transfer\""))
        }
    }

    private fun checkOpen() = synchronized(gate) { checkOpenLocked() }

    private fun checkOpenLocked() {
        if (closed || now() >= expiresAt) transferError(401, "session_expired")
    }

    private fun retire(socket: Socket) {
        synchronized(gate) {
            clients.remove(socket)
            if (transferring == socket) transferring = null
        }
        socket.quietClose()
    }

    override fun close() {
        val sockets = synchronized(gate) {
            if (closed) return
            closed = true
            token = null
            clients.toList().also { clients.clear() }
        }
        listeners.forEach { it.quietClose() }
        sockets.forEach { it.quietClose() }
        workers.shutdown()
        timer.shutdownNow()
    }

    private data class Token(val value: String, val peer: InetAddress)

    private class Quota(private val maximum: Int) {
        private var resetsAt = Long.MIN_VALUE
        private var used = 0

        fun take(now: Long) {
            if (now >= resetsAt) {
                resetsAt = now + 60_000
                used = 0
            }
            if (used >= maximum) {
                val remaining = (resetsAt - now + 999) / 1000
                transferError(429, "rate_limited", mapOf("Retry-After" to remaining.toString()))
            }
            used++
        }
    }

    private companion object {
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val RANDOM = SecureRandom()
        const val LIFETIME_MS = 10 * 60 * 1000L

        fun listeners(lan: LanAddress?): List<ServerSocket> {
            val loopback = listen(LOOPBACK, 0)
            try {
                val local = lan?.let { listen(it.address, loopback.localPort) }
                return listOfNotNull(loopback, local)
            } catch (error: IOException) {
                loopback.quietClose()
                throw error
            }
        }

        fun listen(address: InetAddress, port: Int): ServerSocket {
            val socket = ServerSocket()
            try {
                socket.bind(InetSocketAddress(address, port), 8)
                return socket
            } catch (error: IOException) {
                socket.quietClose()
                throw error
            }
        }
    }
}

internal const val TEXT_LIMIT = 256 * 1024
internal const val FILE_LIMIT = 16 * 1024 * 1024
private const val EXPORT_LIMIT = 32 * 1024 * 1024
private val UTF8 = Regex("charset\\s*=\\s*(utf-8|\"utf-8\")", RegexOption.IGNORE_CASE)
private val PNG = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)
private val JPEG = byteArrayOf(255.toByte(), 216.toByte(), 255.toByte())
private val UPLOAD_TYPES = setOf("text/plain", "image/png", "image/jpeg", "image/webp", "image/gif", "application/pdf")
private val EXPORT_TYPES = mapOf(
    "png" to "image/png",
    "pdf" to "application/pdf",
    "md" to "text/markdown; charset=utf-8",
    "tex" to "application/x-tex; charset=utf-8",
)

private fun mime(request: TransferRequest): String {
    val params = request.headers["content-type"].orEmpty().split(';', limit = 3)
    val type = params[0].trim().lowercase(Locale.ROOT)
    if (params.size > 1 && (type !in setOf("text/plain", "application/json") ||
            params.size != 2 || !UTF8.matches(params[1].trim()))
    ) transferError(415, "unsupported_media_type")
    return type
}

private fun matchesMime(mime: String, data: ByteArray): Boolean = when (mime) {
    "text/plain" -> utf8(data) != null
    "image/png" -> data.startsWith(PNG)
    "image/jpeg" -> data.startsWith(JPEG)
    "image/gif" -> data.startsWith("GIF87a") || data.startsWith("GIF89a")
    "image/webp" -> data.startsWith("RIFF") && data.startsWith("WEBP", offset = 8)
    "application/pdf" -> data.startsWith("%PDF-")
    else -> false
}

private fun ByteArray.startsWith(value: String, offset: Int = 0) =
    startsWith(value.toByteArray(Charsets.US_ASCII), offset)

private fun ByteArray.startsWith(value: ByteArray, offset: Int = 0): Boolean =
    size >= value.size + offset && value.indices.all { this[it + offset] == value[it] }

private fun utf8(data: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString()
} catch (_: CharacterCodingException) {
    null
}

private fun equal(first: String, second: String): Boolean =
    MessageDigest.isEqual(first.toByteArray(Charsets.UTF_8), second.toByteArray(Charsets.UTF_8))

private fun wrongMethod(allow: String): Nothing = transferError(405, "method_not_allowed", mapOf("Allow" to allow))

private fun failure(status: Int, key: String, headers: Map<String, String> = emptyMap()) =
    TransferResponse(status, "{\"error\":\"$key\"}".toByteArray(Charsets.UTF_8), headers = headers)

private fun Closeable.quietClose() = runCatching { close() }
