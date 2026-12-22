package sgline.app.export

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal interface BackupFolder {
    fun refresh()
    fun names(): Set<String>
    fun contains(name: String): Boolean
    fun input(name: String): InputStream
    fun output(name: String): OutputStream
    fun move(from: String, to: String)
    fun delete(name: String)
}

private const val PENDING = ".sgline-new-"
private const val PREVIOUS = ".sgline-old-"
private const val PENDING_SUFFIX = ".bin"

internal fun publishFiles(destination: BackupFolder, sources: List<File>) {
    for (source in sources) publishFile(destination, source)
}

internal fun pruneFiles(destination: BackupFolder, sources: List<File>, isManaged: (String) -> Boolean) {
    val wanted = sources.mapTo(hashSetOf()) { it.name }
    val obsolete = destination.names().filter { name ->
        val basename = when {
            name.startsWith(PREVIOUS) -> name.removePrefix(PREVIOUS)
            name.startsWith(PENDING) && name.endsWith(PENDING_SUFFIX) ->
                name.removePrefix(PENDING).removeSuffix(PENDING_SUFFIX)
            else -> name
        }
        isManaged(basename) && basename !in wanted
    }
    for (name in obsolete) destination.delete(name)
}

private fun publishFile(destination: BackupFolder, source: File) {
    val name = source.name
    val pending = "$PENDING$name$PENDING_SUFFIX"
    val previous = "$PREVIOUS$name"

    fun recover() {
        if (destination.contains(previous)) {
            if (destination.contains(name)) destination.delete(previous) else destination.move(previous, name)
        }
        if (destination.contains(pending)) destination.delete(pending)
    }

    recover()
    if (destination.contains(name) && matches(destination, name, source)) return
    try {
        destination.output(pending).use { output -> source.inputStream().use { it.copyTo(output) } }
        if (!matches(destination, pending, source)) throw IOException("Incomplete backup write: $name")
        if (destination.contains(name)) destination.move(name, previous)
        destination.move(pending, name)
        if (destination.contains(previous)) destination.delete(previous)
    } catch (failure: Exception) {
        try {
            destination.refresh()
            recover()
        } catch (rollback: Exception) {
            failure.addSuppressed(rollback)
        }
        throw failure
    }
}

private fun matches(destination: BackupFolder, name: String, source: File): Boolean {
    source.inputStream().use { expected ->
        DataInputStream(destination.input(name)).use { actual ->
            val sourceBytes = ByteArray(DEFAULT_BUFFER_SIZE)
            val targetBytes = ByteArray(DEFAULT_BUFFER_SIZE)
            var count = expected.read(sourceBytes)
            while (count != -1) {
                try {
                    actual.readFully(targetBytes, 0, count)
                } catch (_: EOFException) {
                    return false
                }
                for (index in 0 until count) {
                    if (sourceBytes[index] != targetBytes[index]) return false
                }
                count = expected.read(sourceBytes)
            }
            return actual.read() == -1
        }
    }
}
