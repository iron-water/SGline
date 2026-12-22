package sgline.app.sync

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import org.json.JSONObject

internal class SyncFailure(message: String) : IOException(message)
internal class SyncHttpFailure(val status: Int) : IOException()

/** All endpoint paths are constructed by DesktopPeer from protocol constants and checked IDs. */
internal class DesktopHttp(private val origin: URI) {
    fun get(endpoint: String): JSONObject = request("GET", endpoint)

    fun post(endpoint: String, body: ByteArray, token: String? = null): JSONObject =
        request("POST", endpoint, token, json = body)

    fun putMeta(endpoint: String, body: ByteArray, token: String): JSONObject =
        request("PUT", endpoint, token, json = body)

    fun putPage(endpoint: String, file: SyncFile, token: String): JSONObject =
        request("PUT", endpoint, token, file = file)

    private fun request(
        method: String,
        endpoint: String,
        token: String? = null,
        json: ByteArray? = null,
        file: SyncFile? = null,
    ): JSONObject {
        val url = origin.resolve("/sgline/v1/$endpoint").toURL()
        val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 2_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", "application/json")
            token?.let { connection.setRequestProperty("X-SGline-Token", it) }
            if (json != null || file != null) {
                connection.doOutput = true
                if (file != null) {
                    connection.setRequestProperty("Content-Type", "application/octet-stream")
                    connection.setRequestProperty("X-SGline-Sha256", file.sha256)
                    connection.setFixedLengthStreamingMode(file.size)
                    file.file.inputStream().use { source -> connection.outputStream.use { source.copyTo(it) } }
                } else {
                    val data = requireNotNull(json)
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setFixedLengthStreamingMode(data.size)
                    connection.outputStream.use { it.write(data) }
                }
            }
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw SyncHttpFailure(status)
            if (connection.contentLengthLong > MAX_SYNC_JSON) throw SyncFailure("電腦的回應超過 1 MiB")
            val result = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (result.size() + count > MAX_SYNC_JSON) throw SyncFailure("電腦的回應超過 1 MiB")
                    result.write(buffer, 0, count)
                }
            }
            return JSONObject(result.toByteArray().decodeToString(throwOnInvalidSequence = true))
        } finally {
            connection.disconnect()
        }
    }
}
