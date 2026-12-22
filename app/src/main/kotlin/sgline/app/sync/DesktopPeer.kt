package sgline.app.sync

import org.json.JSONArray
import org.json.JSONObject
import sgline.app.shelf.Book

internal val pairingCode = Regex("[0-9]{6}")
private val noteId = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
private val pairingToken = Regex("[a-f0-9]{64}")
private const val VERSION = 1
private const val DEVICE = "pad"

/** One explicit attempt, with at most one re-pair after an expired token. */
internal class DesktopPeer(
    private val http: DesktopHttp,
    private val code: String,
    cachedToken: String? = null,
    private val remember: (String?) -> Unit = {},
) {
    private var token = cachedToken
    private var renewed = false

    fun checkAvailable() {
        val ping = http.get("ping")
        if (ping.opt("app") != "sgline-obsidian" || ping.opt("v") != VERSION) {
            throw SyncFailure("電腦的同步協議版本不相容")
        }
        if (ping.opt("pair") != true) throw SyncFailure("請先在 Obsidian 開啟接收平板")
    }

    fun sync(book: Book?, archive: SyncArchive?, onContinuation: (String) -> Unit) {
        val note = book?.let { manifest(it, archive) }
        var payload = envelope(note)
        val metadata = if (payload.size > MAX_SYNC_JSON && note?.has("noteMd") == true) {
            val separate = JSONObject().put("title", note.getString("title"))
                .put("pages", note.getInt("pages")).put("updated", note.getLong("updated"))
                .put("noteMd", note.remove("noteMd"))
            payload = envelope(note)
            boundedJson(separate.toString().encodeToByteArray())
        } else null
        boundedJson(payload)

        val reply = authorized { http.post("sync", payload, it) }
        if (reply.opt("v") != VERSION) throw invalidReply()
        val continuation = if (reply.isNull("continue")) "" else {
            reply.optJSONObject("continue")?.opt("text") as? String ?: throw invalidReply()
        }
        onContinuation(continuation)
        val uploads = requestedPages(reply, book, archive)
        if (book == null) return
        if (metadata != null) {
            val ack = authorized { http.putMeta("note/${book.id}/meta", metadata, it) }
            if (ack.opt("ok") != true || ack.opt("id") != book.id) throw invalidReply()
        }
        for (upload in uploads) {
            val endpoint = "note/${book.id}/page/${upload.number}/${upload.kind}"
            val ack = authorized { http.putPage(endpoint, upload.file, it) }
            if (ack.opt("ok") != true || ack.opt("id") != book.id || ack.opt("number") != upload.number ||
                ack.opt("kind") != upload.kind || ack.opt("sha256") != upload.file.sha256) {
                throw invalidReply()
            }
        }
    }

    private fun authorized(call: (String) -> JSONObject): JSONObject {
        try {
            return call(authorize())
        } catch (failure: SyncHttpFailure) {
            if (failure.status != 401) throw failure
            invalidate()
            if (renewed) throw failure
            renewed = true
        }
        return try {
            call(authorize())
        } catch (failure: SyncHttpFailure) {
            if (failure.status == 401) invalidate()
            throw failure
        }
    }

    private fun invalidate() {
        token = null
        remember(null)
    }

    private fun authorize(): String {
        token?.let { return it }
        val body = JSONObject().put("code", code).put("device", DEVICE).toString().encodeToByteArray()
        val paired = http.post("pair", body)
        val key = paired.opt("token") as? String ?: throw invalidReply()
        if (paired.opt("v") != VERSION || !pairingToken.matches(key)) throw invalidReply()
        token = key
        remember(key)
        return key
    }
}

private fun envelope(note: JSONObject?): ByteArray = JSONObject()
    .put("v", VERSION).put("device", DEVICE)
    .put("notes", JSONArray().apply { if (note != null) put(note) })
    .toString().encodeToByteArray()

private fun boundedJson(payload: ByteArray): ByteArray {
    if (payload.size > MAX_SYNC_JSON) throw SyncFailure("同步清單超過 1 MiB")
    return payload
}

private fun manifest(book: Book, archive: SyncArchive?): JSONObject {
    if (!noteId.matches(book.id)) throw SyncFailure("筆記編號不符合同步協議")
    val note = JSONObject().put("id", book.id).put("trash", book.trashed)
    if (book.trashed) return note
    val public = checkNotNull(archive)
    val count = maxOf(book.pages, public.pages.keys.maxOrNull() ?: 1)
    if (count > MAX_SYNC_PAGES) throw SyncFailure("每本筆記最多可同步 999 頁")
    val pages = JSONArray()
    for ((number, files) in public.pages) {
        pages.put(JSONObject().put("number", number).put("sgp", files.sgp.sha256).put("png", files.png.sha256))
    }
    return note.put("title", book.title).put("pages", count).put("updated", public.updated)
        .put("manifest", pages).put("noteMd", public.noteMd)
}

private data class PageUpload(val number: Int, val kind: String, val file: SyncFile)

private fun requestedPages(reply: JSONObject, book: Book?, archive: SyncArchive?): List<PageUpload> {
    val wants = reply.optJSONArray("want") ?: throw invalidReply()
    if (wants.length() == 0) return emptyList()
    if (wants.length() != 1 || book == null || book.trashed || archive == null) throw invalidReply()
    val note = wants.optJSONObject(0) ?: throw invalidReply()
    if (note.opt("id") != book.id) throw invalidReply()
    val pages = note.optJSONArray("pages") ?: throw invalidReply()
    if (pages.length() > archive.pages.size) throw invalidReply()
    val seen = mutableSetOf<Int>()
    return buildList {
        for (index in 0 until pages.length()) {
            val request = pages.optJSONObject(index) ?: throw invalidReply()
            val number = request.opt("number") as? Int ?: throw invalidReply()
            val page = archive.pages[number] ?: throw invalidReply()
            if (!seen.add(number)) throw invalidReply()
            val need = request.optJSONArray("need") ?: throw invalidReply()
            if (need.length() !in 1..2) throw invalidReply()
            val kinds = mutableSetOf<String>()
            for (kindIndex in 0 until need.length()) {
                val kind = need.opt(kindIndex) as? String ?: throw invalidReply()
                if (!kinds.add(kind)) throw invalidReply()
                val file = when (kind) {
                    "sgp" -> page.sgp
                    "png" -> page.png
                    else -> throw invalidReply()
                }
                add(PageUpload(number, kind, file))
            }
        }
    }.sortedBy { it.number }
}

private fun invalidReply() = SyncFailure("電腦的同步回應格式不正確")
