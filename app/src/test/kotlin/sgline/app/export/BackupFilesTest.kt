package sgline.app.export

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun skipsEqualBytesAndRemovesObsoleteManagedFilesAfterPublishing() {
        val source = temp.newFile("kept.png").apply { writeText("same") }
        val destination = MemoryFolder("kept.png" to "same", "old.png" to "old", "extra.md" to "user file")
        publishFiles(destination, listOf(source))
        pruneFiles(destination, listOf(source), ::isPngAssetName)

        assertEquals(0, destination.writes)
        assertEquals(setOf("kept.png", "extra.md"), destination.names())
        assertEquals("user file", destination.text("extra.md"))
    }

    @Test fun failedRenameRestoresThePreviousFileAndAllowsRetry() {
        val source = temp.newFile("001.sgp").apply { writeText("new") }
        val destination = MemoryFolder("001.sgp" to "previous").apply { failMoveTo = "001.sgp" }

        assertThrows(IOException::class.java) { publishFiles(destination, listOf(source)) }
        assertEquals(setOf("001.sgp"), destination.names())
        assertEquals("previous", destination.text("001.sgp"))
        publishFiles(destination, listOf(source))
        assertEquals(setOf("001.sgp"), destination.names())
        assertEquals("new", destination.text("001.sgp"))
    }

    @Test fun interruptedWriteRecoversTheLastCompleteFileWithoutUploadingItAgain() {
        val source = temp.newFile("001.sgp").apply { writeText("previous") }
        val destination = MemoryFolder(
            ".sgline-old-001.sgp" to "previous",
            ".sgline-new-001.sgp.bin" to "truncated",
        )
        publishFiles(destination, listOf(source))

        assertEquals(0, destination.writes)
        assertEquals(setOf("001.sgp"), destination.names())
        assertEquals("previous", destination.text("001.sgp"))
    }

    @Test fun verifiesTheUploadedBytesBeforeMovingThePreviousFile() {
        val source = temp.newFile("001.sgp").apply { writeText("complete replacement") }
        val destination = MemoryFolder("001.sgp" to "previous").apply { truncateOutput = true }

        assertThrows(IOException::class.java) { publishFiles(destination, listOf(source)) }
        assertEquals(setOf("001.sgp"), destination.names())
        assertEquals("previous", destination.text("001.sgp"))
    }

    private class MemoryFolder(vararg files: Pair<String, String>) : BackupFolder {
        private val data = files.associate { it.first to it.second.toByteArray() }.toMutableMap()
        var writes = 0
        var failMoveTo: String? = null
        var truncateOutput = false

        override fun refresh() = Unit
        override fun names(): Set<String> = data.keys.toSet()
        override fun contains(name: String): Boolean = name in data
        override fun input(name: String): InputStream = data.getValue(name).inputStream()
        override fun output(name: String): OutputStream {
            check(name !in data)
            writes++
            return object : ByteArrayOutputStream() {
                override fun close() {
                    val bytes = toByteArray()
                    data[name] = if (truncateOutput) bytes.copyOf(bytes.size / 2) else bytes
                }
            }
        }

        override fun move(from: String, to: String) {
            if (to == failMoveTo) {
                failMoveTo = null
                throw IOException("Injected rename failure")
            }
            check(to !in data)
            data[to] = checkNotNull(data.remove(from))
        }

        override fun delete(name: String) {
            checkNotNull(data.remove(name))
        }

        fun text(name: String): String = data.getValue(name).decodeToString()
    }
}
