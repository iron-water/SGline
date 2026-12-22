package sgline.ai.session

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class SessionImage(
    val state: JSONObject = JSONObject(),
    val metadata: JSONObject = JSONObject(),
    val messages: List<String> = emptyList(),
)

internal data class SessionTransaction<T>(
    val state: JSONObject,
    val metadata: JSONObject,
    val messages: List<String>,
    val resetMessages: Boolean,
    val checkpoint: Boolean,
    val result: T,
)

/** The log is authoritative. An atomic checkpoint points to a specific committed record. */
internal class SessionJournal(directory: File) {
    private val directory = directory.canonicalFile
    private val log = File(this.directory, "session.jsonl")
    private val snapshot = File(this.directory, "session.snapshot.json")
    private val gate = gates[(log.path.hashCode() and Int.MAX_VALUE) % gates.size]
    private var current = SessionImage()
    private var offset = -1L
    private var sequence = 0L

    fun <T> commit(event: JSONObject, change: (SessionImage) -> SessionTransaction<T>): T = synchronized(gate) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("cannot create session directory")
        }
        RandomAccessFile(log, "rw").use { file ->
            file.channel.lock().use {
                synchronize(file)
                val transaction = change(current)
                val next = sequence + 1
                val stamp = UUID.randomUUID().toString()
                val record = JSONObject().put("seq", next).put("stamp", stamp).put("event", event)
                patch(current.state, transaction.state)?.let { record.put("state", it) }
                patch(current.metadata, transaction.metadata)?.let { record.put("metadata", it) }
                if (transaction.resetMessages) record.put("reset", true)
                if (transaction.messages.isNotEmpty()) record.put("messages", JSONArray(transaction.messages))

                val start = offset
                val bytes = (record.toString() + "\n").toByteArray(Charsets.UTF_8)
                file.seek(start)
                file.write(bytes)
                file.fd.sync()
                accept(record)
                offset = start + bytes.size
                if (transaction.checkpoint || next % 200L == 0L) checkpoint(start, stamp)
                transaction.result
            }
        }
    }

    private fun synchronize(file: RandomAccessFile) {
        if (offset < 0L || offset > file.length()) {
            current = SessionImage()
            offset = 0L
            sequence = 0L
            restoreCheckpoint(file)
        }
        if (offset == file.length()) return
        file.seek(offset)
        val input = BufferedInputStream(Channels.newInputStream(file.channel))
        val line = ByteArrayOutputStream()
        val length = file.length()
        var consumed = offset
        while (true) {
            val byte = input.read()
            if (byte == -1) break
            consumed++
            if (byte != '\n'.code) {
                line.write(byte)
                continue
            }
            try {
                accept(JSONObject(line.toString(Charsets.UTF_8.name())))
            } catch (error: JSONException) {
                if (consumed < length) throw IOException("invalid session record after event $sequence", error)
                break
            }
            offset = consumed
            line.reset()
        }
        if (offset < length) {
            file.setLength(offset)
            file.fd.sync()
        }
    }

    private fun accept(record: JSONObject) {
        val next = record.getLong("seq")
        if (next != sequence + 1 || record.getString("stamp").isEmpty()) {
            throw JSONException("invalid session sequence")
        }
        val additions = stringList(record.optJSONArray("messages"))
        val previous = if (record.optBoolean("reset")) emptyList() else current.messages
        current = SessionImage(
            applyPatch(current.state, record.optJSONObject("state")),
            applyPatch(current.metadata, record.optJSONObject("metadata")),
            if (additions.isEmpty()) previous else previous + additions,
        )
        sequence = next
    }

    private fun restoreCheckpoint(file: RandomAccessFile) {
        if (!snapshot.isFile) return
        try {
            val saved = JSONObject(snapshot.readText())
            val start = saved.getLong("start")
            val end = saved.getLong("offset")
            val size = end - start
            if (start < 0 || size !in 1..Int.MAX_VALUE.toLong() || end > file.length()) return
            val anchor = ByteArray(size.toInt())
            file.seek(start)
            file.readFully(anchor)
            if (anchor.last() != '\n'.code.toByte()) return
            val record = JSONObject(anchor.toString(Charsets.UTF_8))
            val seq = saved.getLong("seq")
            if (record.getLong("seq") != seq || record.getString("stamp") != saved.getString("stamp")) return
            current = SessionImage(
                saved.getJSONObject("state"), saved.getJSONObject("metadata"), stringList(saved.getJSONArray("messages")),
            )
            sequence = seq
            offset = end
        } catch (_: IOException) {
            // A missing or unreadable checkpoint leaves the log available for replay.
        } catch (_: JSONException) {
            // The checkpoint is a cache and can be rebuilt from the log.
        }
    }

    private fun checkpoint(start: Long, stamp: String) {
        val saved = JSONObject().put("start", start).put("offset", offset)
            .put("seq", sequence).put("stamp", stamp).put("state", current.state)
            .put("metadata", current.metadata).put("messages", JSONArray(current.messages))
        val temporary = File(directory, "session.snapshot.tmp")
        try {
            FileOutputStream(temporary).use { stream ->
                stream.write(saved.toString().toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            Files.move(temporary.toPath(), snapshot.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // The durable event can still be replayed from the previous checkpoint.
            temporary.delete()
        }
    }

    companion object {
        private val gates = Array(32) { Any() }

        private fun stringList(array: JSONArray?): List<String> =
            if (array == null) emptyList() else List(array.length(), array::getString)

        private fun patch(previous: JSONObject, next: JSONObject): JSONObject? {
            val set = JSONObject()
            for (key in next.keys()) {
                val value = next.get(key)
                if (!previous.has(key) || value.toString() != previous.get(key).toString() || value.javaClass != previous.get(key).javaClass) {
                    set.put(key, value)
                }
            }
            val drop = JSONArray(previous.keys().asSequence().filterNot(next::has).toList())
            if (set.length() == 0 && drop.length() == 0) return null
            return JSONObject().put("set", set).put("drop", drop)
        }

        private fun applyPatch(previous: JSONObject, patch: JSONObject?): JSONObject {
            if (patch == null) return previous
            val changed = patch.getJSONObject("set")
            val dropped = stringList(patch.getJSONArray("drop")).toSet()
            val result = JSONObject()
            for (key in previous.keys()) {
                if (key !in dropped && !changed.has(key)) result.put(key, previous.get(key))
            }
            for (key in changed.keys()) result.put(key, changed.get(key))
            return result
        }
    }
}
