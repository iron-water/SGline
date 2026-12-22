package sgline.store

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import sgline.scene.Edit
import sgline.scene.Page

/** Blocking storage API for one page. Call it on an I/O thread. */
class PageLog(file: File) {
    private val file = file.canonicalFile
    private val parent = requireNotNull(this.file.parentFile) { "A page log needs a parent directory" }
    private val snapshotFile = File(parent, "${this.file.name}.snapshot")
    private val lock = pageLocks[(this.file.hashCode() and Int.MAX_VALUE) % pageLocks.size]
    private var verified: FileStamp? = null

    /** Returns the full edit history in its original order, repairing an interrupted tail. */
    fun read(): List<Edit> = synchronized(lock) {
        withExistingLog(emptyList()) { log ->
            verified = null
            val headerEnd = checkHeader(log)
            val edits = buildList { scanEdits(log, headerEnd) { add(it) } }
            verified = stamp(log.length())
            edits
        }
    }

    /** Returns the current page, using a valid snapshot as the starting page when available. */
    fun readPage(): Page = synchronized(lock) {
        withExistingLog(Page()) { log ->
            verified = null
            val page = replay(log, checkHeader(log))
            verified = stamp(log.length())
            page
        }
    }

    /** Commits one atomic edit. A successful return means the log has been synced. */
    fun append(edit: Edit) {
        val payload = PageCodec.encode(edit)
        synchronized(lock) {
            if (!parent.isDirectory) Files.createDirectories(parent.toPath())
            RandomAccessFile(file, "rw").use { log ->
                val checkpoint = verified
                verified = null
                val headerEnd = checkHeader(log)
                // Reuse validation only while this file is unchanged since the last successful operation.
                if (headerEnd != 0L && (checkpoint == null || checkpoint != stamp(log.length()))) {
                    scanEdits(log, headerEnd) {}
                }
                val start = log.length()
                log.seek(start)
                try {
                    if (start == 0L) log.write(LOG_MAGIC)
                    writeFrame(log, payload)
                    log.fd.sync()
                } catch (failure: IOException) {
                    try {
                        truncate(log, start)
                    } catch (rollback: IOException) {
                        failure.addSuppressed(rollback)
                    }
                    throw failure
                }
                verified = stamp(log.filePointer)
            }
        }
    }

    /** Atomically publishes a derived scene for the current end of the log. */
    fun snapshot(): Unit = synchronized(lock) {
        withExistingLog(Unit) { log ->
            verified = null
            val headerEnd = checkHeader(log)
            if (headerEnd != 0L) {
                val page = replay(log, headerEnd)
                val end = log.length()
                verified = stamp(end)
                publishSnapshot(SavedPage(end, prefixDigest(log, end), page))
            }
        }
    }

    private fun <T> withExistingLog(missing: T, useLog: (RandomAccessFile) -> T): T {
        if (Files.notExists(file.toPath())) {
            verified = null
            return missing
        }
        return RandomAccessFile(file, "rw").use(useLog)
    }

    private fun stamp(expectedSize: Long): FileStamp? = try {
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        if (attributes.size() == expectedSize) {
            FileStamp(expectedSize, attributes.lastModifiedTime(), attributes.fileKey())
        } else {
            null
        }
    } catch (_: IOException) {
        null
    }

    private fun replay(log: RandomAccessFile, headerEnd: Long): Page {
        if (headerEnd == 0L) return Page()
        val cached = readSnapshot()?.takeIf { it.logEnd in headerEnd..log.length() && matchesPrefix(it) }
        var page = cached?.page ?: Page()
        scanEdits(log, cached?.logEnd ?: headerEnd) { page = page.apply(it) }
        return page
    }

    private fun matchesPrefix(snapshot: SavedPage): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHECK_BUFFER_BYTES)
        return DataInputStream(DigestInputStream(file.inputStream().buffered(), digest)).use { source ->
            source.readFully(buffer, 0, LOG_MAGIC.size)
            var remaining = snapshot.logEnd - LOG_MAGIC.size
            while (remaining > 0) {
                if (remaining < FRAME_HEADER_BYTES) return false
                val length = Integer.reverseBytes(source.readInt())
                val complement = Integer.reverseBytes(source.readInt())
                if (!validFrameLength(length, complement)) return false
                var frameBytes = length + Int.SIZE_BYTES
                if (FRAME_HEADER_BYTES + frameBytes > remaining) return false
                remaining -= FRAME_HEADER_BYTES + frameBytes
                // Hash all bytes through the claimed boundary without allocating old edit payloads.
                while (frameBytes > 0) {
                    val count = minOf(frameBytes, buffer.size)
                    source.readFully(buffer, 0, count)
                    frameBytes -= count
                }
            }
            digest.digest().contentEquals(snapshot.logDigest)
        }
    }

    private fun readSnapshot(): SavedPage? {
        if (Files.notExists(snapshotFile.toPath())) return null
        return try {
            RandomAccessFile(snapshotFile, "r").use { log ->
                val end = log.length()
                if (end < SNAPSHOT_MAGIC.size) return null
                val magic = ByteArray(SNAPSHOT_MAGIC.size).also { log.readFully(it) }
                if (!magic.contentEquals(SNAPSHOT_MAGIC)) return null
                val bytes = readFrame(log, end, frameFields()) ?: return null
                if (log.filePointer != end) return null
                PageCodec.decodeSnapshot(bytes)
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun publishSnapshot(snapshot: SavedPage) {
        val payload = PageCodec.encode(snapshot)
        val temporary = Files.createTempFile(parent.toPath(), ".sgp-snapshot-", ".tmp")
        try {
            RandomAccessFile(temporary.toFile(), "rw").use { log ->
                log.write(SNAPSHOT_MAGIC)
                writeFrame(log, payload)
                log.fd.sync()
            }
            Files.move(temporary, snapshotFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}

private data class FileStamp(val size: Long, val modified: FileTime, val key: Any?)
private val pageLocks = Array(64) { Any() }
private val LOG_MAGIC = byteArrayOf(0x53, 0x47, 0x50, 0x31, 0x0d, 0x0a, 0x1a, 0x0a)
private val SNAPSHOT_MAGIC = byteArrayOf(0x53, 0x47, 0x53, 0x31, 0x0d, 0x0a, 0x1a, 0x0a)
private const val FRAME_HEADER_BYTES = 2 * Int.SIZE_BYTES
private const val CHECK_BUFFER_BYTES = 64 * 1024

private fun checkHeader(log: RandomAccessFile): Long {
    log.seek(0)
    val bytes = ByteArray(minOf(log.length(), LOG_MAGIC.size.toLong()).toInt())
    log.readFully(bytes)
    if (bytes.indices.any { bytes[it] != LOG_MAGIC[it] }) throw IOException("Unknown SGP file signature")
    if (bytes.size == LOG_MAGIC.size) return bytes.size.toLong()
    if (bytes.isNotEmpty()) truncate(log, 0)
    return 0
}

private inline fun scanEdits(log: RandomAccessFile, start: Long, visit: (Edit) -> Unit) {
    val end = log.length()
    val fields = frameFields()
    log.seek(start)
    while (log.filePointer < end) {
        val frameStart = log.filePointer
        val bytes = readFrame(log, end, fields)
        if (bytes == null) {
            truncate(log, frameStart)
            return
        }
        val edit = try {
            PageCodec.decodeEdit(bytes)
        } catch (error: IOException) {
            throw IOException("Invalid SGP edit at byte $frameStart", error)
        }
        visit(edit)
    }
}

private fun frameFields(): ByteBuffer = ByteBuffer.allocate(FRAME_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)

private fun readFrame(log: RandomAccessFile, end: Long, fields: ByteBuffer): ByteArray? {
    val frameStart = log.filePointer
    if (end - frameStart < FRAME_HEADER_BYTES) return null
    log.readFully(fields.array())
    val length = fields.getInt(0)
    if (!validFrameLength(length, fields.getInt(Int.SIZE_BYTES))) {
        throw IOException("Invalid SGP frame length at byte $frameStart")
    }
    if (end - log.filePointer < length.toLong() + Int.SIZE_BYTES) return null
    val payload = ByteArray(length)
    log.readFully(payload)
    log.readFully(fields.array(), 0, Int.SIZE_BYTES)
    if (fields.getInt(0) != payloadCrc(payload)) {
        if (log.filePointer == end) return null
        throw IOException("Invalid SGP frame CRC at byte $frameStart")
    }
    return payload
}

private fun writeFrame(log: RandomAccessFile, payload: ByteArray) {
    val fields = frameFields()
    fields.putInt(0, payload.size)
    fields.putInt(Int.SIZE_BYTES, payload.size.inv())
    log.write(fields.array())
    log.write(payload)
    fields.putInt(0, payloadCrc(payload))
    log.write(fields.array(), 0, Int.SIZE_BYTES)
}

private fun validFrameLength(length: Int, complement: Int): Boolean =
    length in 1..MAX_PAYLOAD_BYTES && complement == length.inv()

private fun payloadCrc(bytes: ByteArray): Int = CRC32().apply { update(bytes, 0, bytes.size) }.value.toInt()

private fun prefixDigest(log: RandomAccessFile, end: Long): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(CHECK_BUFFER_BYTES)
    log.seek(0)
    var remaining = end
    while (remaining > 0) {
        val count = minOf(remaining, buffer.size.toLong()).toInt()
        log.readFully(buffer, 0, count)
        digest.update(buffer, 0, count)
        remaining -= count
    }
    return digest.digest()
}

private fun truncate(log: RandomAccessFile, end: Long) {
    log.setLength(end)
    log.fd.sync()
}
