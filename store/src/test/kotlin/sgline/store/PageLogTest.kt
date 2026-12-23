package sgline.store

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Brush
import sgline.scene.Edit
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Pt
import sgline.scene.QA
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.Tool
import sgline.scene.replay

class PageLogTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun binaryFormatMatchesV1() {
        val path = logPath()
        PageLog(path).append(Edit(action = "pen", time = 0x0102030405060708L))
        val payload = hex("03 70 65 6e 08 07 06 05 04 03 02 01 00 00 00")
        assertArrayEquals(logMagic + frame(payload), path.readBytes())
        assertEquals(listOf(Edit(action = "pen", time = 0x0102030405060708L)), PageLog(path).read())
    }

    @Test fun oldInkPrefixSurvivesStripInkSnapshotsFoldingAndReplay() {
        val path = logPath()
        requireNotNull(path.parentFile).mkdirs()
        // A pre-strip SGP1 frame. This must not depend on the new writer to be a compatibility test.
        val prefix = logMagic + frame(hex("00 00 00 00 00 00 00 00 00 01 01 01 53 00 00 00 01 " +
            "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 80 3f 00 01 00 00 00 00 00 00 00"))
        val old = Stroke("S", listOf(Pt(0f, 0f, pressure = 0f)), Brush(color = 0, width = 1f))
        val first = Edit(listOf(old), action = "", time = 0L)
        assertArrayEquals(prefix, logMagic + frame(PageCodec.encode(first)))
        path.writeBytes(prefix)
        val log = PageLog(path)
        assertEquals(listOf(first), log.read())
        val ink = Stroke("seam", listOf(Pt(42f, 912f), Pt(100f, 972f, ms = 38)), seam = 750.25f, line = "L9")
        val write = Edit(listOf(ink), action = "ink")
        val fold = Edit(listOf(ink.copy(folded = true)), action = "fold")
        log.append(write)
        log.snapshot()
        log.append(fold)
        val history = listOf(first, write, fold)
        assertArrayEquals(prefix, path.readBytes().copyOf(prefix.size))
        assertEquals(history, PageLog(path).read())
        assertEquals(history.replay(), PageLog(path).readPage())
        log.snapshot()
        assertEquals(history.replay(), PageLog(path).readPage())
    }

    @Test fun preservesAllFieldsAndAppendsUndoAsItsOwnEdit() {
        val path = logPath()
        val stroke = Stroke(
            id = "p1",
            points = listOf(
                Pt(-0.0f, 16.625f, .83f, -1.125f, Int.MIN_VALUE),
                Pt(1.125f, -2.75f, .83f, .45f, Int.MAX_VALUE),
                Pt(1.125f, -2.75f, .81f, .45f, -2),
            ),
            brush = Brush(Tool.HIGHLIGHTER, 0xcc1823f0.toInt(), 2.125f),
            started = 1_801_234_789_101L,
            author = Author.AI,
            side = Side.BACK,
            qa = "qa1",
            kept = false,
            line = "行一",
        )
        val problem = Obj(
            id = "题\u0000一",
            kind = "formula",
            box = Box(16.5f, 20f, 240.875f, 48f),
            body = "\\frac{一}{二} 🖊\n新行",
            author = Author.AI,
            qa = "qa1",
            kept = false,
            seam = 62.5f,
            folded = true,
            source = "p1",
        )
        val record = Edit(listOf(stroke, problem), answer = QA("qa1", "p1", "[{\"op\":\"圈\"}]"), action = "ask", time = 4)
        val erase = Edit(remove = listOf(stroke.id, problem.id), action = "erase", time = 5)
        val undo = Edit(put = listOf(stroke, problem.copy(kept = true)), action = "undo", time = 6)
        val history = listOf(record, erase, undo)
        val log = PageLog(path)
        log.append(record)
        val first = path.readBytes()
        log.append(erase)
        log.append(undo)
        assertArrayEquals(first, path.readBytes().copyOf(first.size))
        assertEquals(history, PageLog(path).read())
        assertEquals(history.replay(), PageLog(path).readPage())
        assertEquals(listOf(problem.copy(kept = true)), PageLog(path).readPage().exportable())
    }

    @Test fun missingOrInterruptedInitialHeaderIsAnEmptyPage() {
        val path = logPath()
        val log = PageLog(path)
        assertEquals(emptyList<Edit>(), log.read())
        assertEquals(Page(), log.readPage())
        log.snapshot()
        assertFalse(path.exists())
        requireNotNull(path.parentFile).mkdirs()
        for (cut in 1 until logMagic.size) {
            path.writeBytes(logMagic.copyOf(cut))
            assertEquals(emptyList<Edit>(), log.read())
            assertEquals(0L, path.length())
        }
        path.writeBytes(logMagic.copyOf(3))
        val edit = put("first", 1)
        log.append(edit)
        assertEquals(listOf(edit), log.read())
    }

    @Test fun repairsEveryTornFinalFrameAndCanAppendAgain() {
        val path = logPath()
        val log = PageLog(path)
        val first = put("first", 1)
        val second = put("second", 2)
        log.append(first)
        val prefix = path.readBytes()
        log.append(second)
        val full = path.readBytes()
        for (cut in prefix.size + 1 until full.size) {
            path.writeBytes(full.copyOf(cut))
            assertEquals("cut at $cut", listOf(first), PageLog(path).read())
            assertArrayEquals("cut at $cut", prefix, path.readBytes())
        }
        path.writeBytes(full.copyOf(full.size - 1))
        log.append(second)
        assertArrayEquals(full, path.readBytes())
    }

    @Test fun discardsBadFinalChecksumAndKeepsOlderEditBytes() {
        val path = logPath()
        val first = put("first", 1)
        val second = put("second", 2)
        val log = PageLog(path)
        log.append(first)
        val prefix = path.readBytes()
        log.append(second)
        flipByte(path, path.length() - 1)
        assertEquals(listOf(first), log.read())
        assertArrayEquals(prefix, path.readBytes())
    }

    @Test fun retainsUnknownFilesAndInteriorCorruption() {
        val path = logPath()
        val log = PageLog(path)
        val first = Edit(time = 1)
        val second = Edit(time = 2)
        log.append(first)
        val firstEnd = path.length()
        log.append(second)
        val complete = path.readBytes()
        val damagedCases = listOf(
            complete.clone().apply { this[3] = '2'.code.toByte() },
            complete.clone().apply { this[firstEnd.toInt() - 1] = (this[firstEnd.toInt() - 1].toInt() xor 1).toByte() },
            complete.clone().apply { this[firstEnd.toInt() + 4] = (this[firstEnd.toInt() + 4].toInt() xor 1).toByte() },
            complete + frame(hex("00")),
        )
        for (damaged in damagedCases) {
            path.writeBytes(damaged)
            expectIOException { PageLog(path).read() }
            expectIOException { PageLog(path).readPage() }
            expectIOException { PageLog(path).append(first) }
            assertArrayEquals(damaged, path.readBytes())
        }
    }

    @Test fun snapshotKeepsHistoryAndReplaysSubsequentEdits() {
        val path = logPath()
        val log = PageLog(path)
        val first = put("old", 1).copy(answer = QA("q1", "old", "[]"))
        val second = put("new", 2).copy(remove = listOf("old"), answer = QA("q2", "new", "[]"))
        log.append(first)
        val prefix = path.readBytes()
        log.snapshot()
        val snapshot = snapshotPath(path)
        assertArrayEquals(snapshotMagic, snapshot.readBytes().copyOf(snapshotMagic.size))
        assertArrayEquals(prefix, path.readBytes())
        log.append(second)
        val expected = listOf(first, second)
        val reopened = PageLog(path)
        assertEquals(expected.replay(), reopened.readPage())
        assertEquals(expected, reopened.read())
        val oldSnapshot = snapshot.readBytes()
        reopened.snapshot()
        assertFalse(oldSnapshot.contentEquals(snapshot.readBytes()))
        assertEquals(expected.replay(), PageLog(path).readPage())
        assertEquals(expected, PageLog(path).read())
        assertTrue(requireNotNull(path.parentFile).listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test fun rejectsDamagedStaleAndMidFrameSnapshots() {
        val path = logPath()
        val log = PageLog(path)
        val a = put("one", 1)
        val b = put("two", 2)
        log.append(a)
        log.snapshot()
        val snapshot = snapshotPath(path)
        val outdated = snapshot.readBytes()
        val firstLog = path.readBytes()
        flipByte(snapshot, snapshot.length() - 1)
        assertEquals(listOf(a).replay(), log.readPage())
        assertArrayEquals(firstLog, path.readBytes())

        assertTrue(path.delete())
        log.append(b)
        val secondLog = path.readBytes()
        assertEquals(firstLog.size, secondLog.size)
        snapshot.writeBytes(outdated)
        assertEquals(listOf(b).replay(), log.readPage())
        assertArrayEquals(secondLog, path.readBytes())

        val falseOffset = secondLog.size - 1
        val midFrame = ByteBuffer.allocate(42).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(falseOffset.toLong()).put(MessageDigest.getInstance("SHA-256").digest(secondLog.copyOf(falseOffset)))
            .put(0).put(0).array()
        snapshot.writeBytes(snapshotMagic + frame(midFrame))
        assertEquals(listOf(b).replay(), log.readPage())
        assertArrayEquals(secondLog, path.readBytes())
    }

    @Test fun usesSnapshotToRecoverTornSuffixWithoutChangingIt() {
        val path = logPath()
        val log = PageLog(path)
        val first = put("first", 1)
        val second = put("second", 2)
        log.append(first)
        log.snapshot()
        val captured = path.readBytes()
        val originalSnapshot = snapshotPath(path).readBytes()
        log.append(second)
        RandomAccessFile(path, "rw").use { it.setLength(it.length() - 2) }
        assertEquals(listOf(first).replay(), PageLog(path).readPage())
        assertArrayEquals(captured, path.readBytes())
        assertArrayEquals(originalSnapshot, snapshotPath(path).readBytes())
    }

    @Test fun separateInstancesCanAppendAndSnapshotConcurrently() {
        val path = logPath()
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            val jobs = (0..3).map { worker ->
                pool.submit {
                    start.await()
                    val log = PageLog(File(path.parentFile, "./${path.name}"))
                    for (index in 0..9) {
                        log.append(put("$worker/$index", index.toLong()))
                        if (index == 4) log.snapshot()
                    }
                }
            }
            start.countDown()
            jobs.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        val log = PageLog(path)
        val history = log.read()
        val ids = history.map { it.put.single().id }
        assertEquals(40, ids.size)
        assertEquals((0..3).flatMap { worker -> (0..9).map { "$worker/$it" } }.toSet(), ids.toSet())
        for (worker in 0..3) {
            assertEquals((0..9).map { "$worker/$it" }, ids.filter { it.startsWith("$worker/") })
        }
        assertEquals(history.replay(), log.readPage())
    }

    private fun logPath(): File = File(File(temp.root, "pages"), "001.sgp")
    private fun snapshotPath(path: File): File = File(path.parentFile, "${path.name}.snapshot")
    private fun put(id: String, time: Long): Edit = Edit(put = listOf(Stroke(id, listOf(Pt(5.25f, 8f)))), time = time)

    private fun flipByte(path: File, offset: Long) {
        RandomAccessFile(path, "rw").use { file ->
            file.seek(offset)
            val byte = file.readUnsignedByte()
            file.seek(offset)
            file.writeByte(byte xor 1)
        }
    }

    private fun expectIOException(block: () -> Unit) {
        try {
            block()
            fail("Expected IOException")
        } catch (_: IOException) {
            // The caller verifies the data on disk was preserved.
        }
    }

    private fun frame(payload: ByteArray): ByteArray = ByteBuffer.allocate(12 + payload.size)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(payload.size)
        .putInt(payload.size.inv())
        .put(payload)
        .putInt(crc(payload))
        .array()

    private fun crc(payload: ByteArray): Int = CRC32().apply { update(payload, 0, payload.size) }.value.toInt()
    private fun hex(bytes: String): ByteArray = bytes.split(' ').map { it.toInt(16).toByte() }.toByteArray()
    private val logMagic = hex("53 47 50 31 0d 0a 1a 0a")
    private val snapshotMagic = hex("53 47 53 31 0d 0a 1a 0a")
}
