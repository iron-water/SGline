package sgline.app.transfer

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.util.Locale

internal data class TransferRequest(
    val method: String,
    val target: String,
    val headers: Map<String, String>,
    val length: Long?,
)

internal class TransferError(
    val status: Int,
    val key: String,
    val headers: Map<String, String> = emptyMap(),
) : Exception()

internal fun transferError(
    status: Int,
    key: String,
    headers: Map<String, String> = emptyMap(),
): Nothing = throw TransferError(status, key, headers)

internal data class TransferResponse(
    val status: Int,
    val body: ByteArray = byteArrayOf(),
    val type: String = "application/json; charset=utf-8",
    val headers: Map<String, String> = emptyMap(),
)

internal class TransferHttp(socket: Socket) {
    private val input = BufferedInputStream(socket.getInputStream())
    private val output = socket.getOutputStream()
    private var headerBytesLeft = 8 * 1024

    fun request(): TransferRequest? {
        val requestLine = headerLine() ?: return null
        val fields = requestLine.split(' ')
        if (fields.size != 3 || fields[2] != "HTTP/1.1" || !TOKEN.matches(fields[0])) {
            transferError(400, "bad_request")
        }
        val target = fields[1]
        if (!target.startsWith('/') || target.any { it.code !in 33..126 || it == '#' }) {
            transferError(400, "bad_target")
        }
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = headerLine() ?: transferError(400, "incomplete_headers")
            if (line.isEmpty()) break
            val name = line.substringBefore(':', "")
            if (!TOKEN.matches(name)) transferError(400, "bad_header")
            val value = line.substring(name.length + 1).trim(' ', '\t')
            if (headers.put(name.lowercase(Locale.ROOT), value) != null) {
                transferError(400, "duplicate_header")
            }
        }
        if ("transfer-encoding" in headers) transferError(400, "fixed_length_required")
        val length = headers["content-length"]?.let { value ->
            if (value.isEmpty() || value.any { it !in '0'..'9' }) transferError(400, "bad_length")
            value.toLongOrNull() ?: Long.MAX_VALUE
        }
        return TransferRequest(fields[0], target, headers, length)
    }

    fun body(request: TransferRequest, limit: Int): ByteArray {
        val length = request.length ?: transferError(411, "length_required")
        if (length == 0L) transferError(400, "empty_body")
        if (length > limit) transferError(413, "body_too_large")
        request.headers["expect"]?.let {
            if (!it.equals("100-continue", ignoreCase = true)) transferError(417, "bad_expectation")
            output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
            output.flush()
        }
        val data = ByteArray(length.toInt())
        var cursor = 0
        while (cursor < data.size) {
            val count = input.read(data, cursor, data.size - cursor)
            if (count < 0) transferError(400, "incomplete_body")
            cursor += count
        }
        return data
    }

    fun reply(response: TransferResponse) {
        val headers = buildString {
            append("HTTP/1.1 ${response.status} ${reason(response.status)}\r\n")
            append("Connection: close\r\nCache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n")
            append("Referrer-Policy: same-origin\r\nCross-Origin-Resource-Policy: same-origin\r\n")
            append("Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; ")
            append("connect-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'\r\n")
            if (response.status != 204) {
                append("Content-Type: ${response.type}\r\nContent-Length: ${response.body.size}\r\n")
            }
            response.headers.forEach { (name, value) -> append("$name: $value\r\n") }
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(response.body)
        output.flush()
    }

    private fun headerLine(): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            val byte = headerByte()
            if (byte == -1) {
                if (line.size() == 0) return null
                transferError(400, "incomplete_headers")
            }
            if (byte == 13) {
                if (headerByte() != 10) transferError(400, "bad_line_end")
                return line.toByteArray().toString(Charsets.ISO_8859_1)
            }
            if ((byte < 32 && byte != 9) || byte == 127) transferError(400, "bad_header_byte")
            line.write(byte)
        }
    }

    private fun headerByte(): Int {
        if (--headerBytesLeft < 0) transferError(431, "headers_too_large")
        return input.read()
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        408 -> "Request Timeout"
        409 -> "Conflict"
        411 -> "Length Required"
        413 -> "Content Too Large"
        415 -> "Unsupported Media Type"
        417 -> "Expectation Failed"
        422 -> "Unprocessable Content"
        429 -> "Too Many Requests"
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        else -> error("Unknown transfer response status")
    }

    private companion object {
        val TOKEN = Regex("[!#\$%&'*+.^_`|~0-9A-Za-z-]+")
    }
}
