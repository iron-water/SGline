package sgline.app.knowledge

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

internal class StarryJournal(private val root: File) {
    data class Records(val raw: List<JSONObject>, val ops: List<JSONObject>, val memory: List<JSONObject>)

    private val identity = File(root, "device")
    private val pending = File(root, ".pending")

    fun read(): Records {
        recover()
        val local = existingDevice()
        val operations = readStreams("ops")
        val sources = readStreams("raw")
        val memory = local?.let { readLines(stream("memory", it)) }.orEmpty()
        return Records(sources, operations, memory)
    }

    fun device(): String {
        existingDevice()?.let { return it }
        val device = "pad-${UUID.randomUUID()}"
        publish(identity, device)
        return device
    }

    fun append(raw: List<JSONObject> = emptyList(), ops: List<JSONObject> = emptyList(), memory: JSONObject? = null) {
        recover()
        val device = device()
        val rows = linkedMapOf(stream("raw", device) to raw, stream("ops", device) to ops)
        if (memory != null) rows[stream("memory", device)] = listOf(memory)
        val changes = rows.filterValues { it.isNotEmpty() }
        val before = JSONObject()
        for (file in changes.keys) before.put(file.name, trimIncompleteLine(file))

        // Publish the saved offsets before touching either stream. An interrupted
        // append is rolled back as one unit before any later read or write.
        publish(pending, before.toString())
        try {
            for ((file, records) in changes) {
                FileOutputStream(file, true).use { output ->
                    for (entry in records) output.write((entry.toString() + "\n").encodeToByteArray())
                    output.fd.sync()
                }
            }
            Files.delete(pending.toPath())
        } catch (failure: Exception) {
            try {
                recover()
            } catch (recoveryFailure: Exception) {
                failure.addSuppressed(recoveryFailure)
            }
            throw failure
        }
    }

    private fun recover() {
        if (!pending.isFile) return
        val device = checkNotNull(existingDevice()) { "無法識別沉澱記錄的裝置" }
        val before = JSONObject(pending.readText())
        val files = listOf("raw", "ops", "memory").map { stream(it, device) }.associateBy(File::getName)
        for (name in before.keys()) {
            val file = checkNotNull(files[name]) { "無法辨識沉澱記錄的恢復位置" }
            val offset = before.getLong(name)
            check(offset in 0..file.length()) { "沉澱記錄不完整" }
            if (!file.exists()) continue
            RandomAccessFile(file, "rw").use { output ->
                output.setLength(offset)
                output.fd.sync()
            }
        }
        Files.delete(pending.toPath())
    }

    private fun publish(file: File, text: String) {
        Files.createDirectories(root.toPath())
        val temporary = Files.createTempFile(root.toPath(), ".starry-", ".tmp")
        try {
            FileOutputStream(temporary.toFile()).use { out ->
                out.write(text.encodeToByteArray())
                out.fd.sync()
            }
            Files.move(temporary, file.toPath(), ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun existingDevice(): String? = if (identity.exists()) {
        identity.readText().trim().also { check(DEVICE.matches(it)) { "無法識別沉澱記錄的裝置" } }
    } else null

    private fun stream(kind: String, device: String) = File(root, "$kind-$device.jsonl")

    private fun readStreams(kind: String): List<JSONObject> = root.listFiles().orEmpty()
        .filter { it.isFile && it.name.startsWith("$kind-") && it.extension == "jsonl" }
        .sortedBy(File::getName)
        .flatMap(::readLines)

    private fun readLines(file: File): List<JSONObject> {
        if (!file.isFile) return emptyList()
        val text = file.readText()
        val end = text.lastIndexOf('\n')
        if (end < 0) return emptyList()
        return text.substring(0, end).lineSequence().filter(String::isNotBlank).map(::JSONObject).toList()
    }

    private fun trimIncompleteLine(file: File): Long {
        if (!file.exists()) return 0
        RandomAccessFile(file, "rw").use { output ->
            val size = output.length()
            var end = size
            while (end > 0) {
                output.seek(end - 1)
                if (output.read() == '\n'.code) break
                end--
            }
            if (end != size) {
                output.setLength(end)
                output.fd.sync()
            }
            return end
        }
    }

    private companion object {
        val DEVICE = Regex("pad-[0-9a-f-]{36}")
    }
}
