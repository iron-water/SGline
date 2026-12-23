package sgline.app.courses.model

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Atomic JSON file store for editable [Course] documents with rolling snapshot history.
 * Zero Android dependency; caller runs I/O off the main thread.
 */
class CourseStore(
    private val root: File,
    private val maxSnapshots: Int = 20,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val historyRoot = File(root, ".history")
    private val seq = AtomicInteger(0)

    fun list(): List<Course> {
        if (!root.isDirectory) return emptyList()
        return root.listFiles().orEmpty()
            .filter { it.isFile && it.extension == "json" }
            .mapNotNull { file -> runCatching { CourseCodec.decode(file.readText()) }.getOrNull() }
            .sortedWith(compareBy<Course> { it.id == Course.INBOX_ID }.thenByDescending { it.updatedAt })
    }

    fun load(id: String): Course? {
        val file = courseFile(id)
        if (!file.isFile) return null
        val loaded = CourseCodec.decode(file.readText())
        require(loaded.id == id) { "课程文件内容 ID 与文件名不符" }
        return loaded
    }

    fun save(course: Course, snapshotBefore: Boolean = true): Course {
        val safe = CourseRules.sanitize(course)
        val file = courseFile(safe.id)
        Files.createDirectories(root.toPath())
        if (snapshotBefore && file.isFile) {
            writeSnapshot(safe.id, file.readBytes())
        }
        atomicWrite(file, CourseCodec.encode(safe))
        return safe
    }

    fun delete(id: String) {
        val file = courseFile(id)
        if (!file.isFile) return
        writeSnapshot(id, file.readBytes())
        Files.deleteIfExists(file.toPath())
    }

    fun snapshots(id: String): List<CourseSnapshot> {
        val dir = historyDir(id)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles().orEmpty()
            .filter { it.isFile && it.extension == "json" }
            .sortedByDescending { it.name }
            .map { file ->
                val ts = file.nameWithoutExtension.substringBefore('-').toLongOrNull() ?: file.lastModified()
                CourseSnapshot(file.name, ts, file.length())
            }
    }

    fun rollback(id: String, snapshotName: String): Course {
        val safeName = File(snapshotName).name
        require(safeName == snapshotName && safeName.endsWith(".json")) { "快照名称无效" }
        val snapFile = File(historyDir(id), safeName)
        require(snapFile.isFile) { "找不到指定快照" }
        val decoded = CourseCodec.decode(snapFile.readText())
        require(decoded.id == id) { "快照课程 ID 与目标不符" }
        val restored = decoded.copy(updatedAt = clock())
        return save(restored, snapshotBefore = true)
    }

    private fun writeSnapshot(id: String, bytes: ByteArray) {
        val dir = historyDir(id)
        Files.createDirectories(dir.toPath())
        val unique = UUID.randomUUID().toString().replace("-", "").take(8)
        val name = "${clock().toString().padStart(14, '0')}-${seq.incrementAndGet().toString().padStart(4, '0')}-$unique.json"
        atomicWriteBytes(File(dir, name), bytes)
        val all = dir.listFiles().orEmpty().filter { it.isFile && it.extension == "json" }.sortedByDescending { it.name }
        for (old in all.drop(maxSnapshots.coerceAtLeast(1))) {
            Files.deleteIfExists(old.toPath())
        }
    }

    private fun courseFile(id: String): File {
        require(ID_PATTERN.matches(id)) { "课程 ID 无效" }
        return File(root, "$id.json")
    }

    private fun historyDir(id: String): File {
        require(ID_PATTERN.matches(id)) { "课程 ID 无效" }
        return File(historyRoot, id)
    }

    private fun atomicWrite(file: File, text: String) = atomicWriteBytes(file, text.encodeToByteArray())

    private fun atomicWriteBytes(file: File, bytes: ByteArray) {
        val dir = file.parentFile ?: root
        Files.createDirectories(dir.toPath())
        val temp = Files.createTempFile(dir.toPath(), ".course-", ".tmp")
        try {
            FileOutputStream(temp.toFile()).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            try {
                Files.move(temp, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, file.toPath(), REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private companion object {
        val ID_PATTERN = Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}")
    }
}
