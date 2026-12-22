package sgline.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FormulaLineCacheTest {
    private data class Layout(val input: String)

    private val calls = mutableListOf<String>()
    private val cache = FormulaLineCache(
        prepare = { line ->
            calls += line
            require(line != "partial") { "unfinished formula" }
            Layout(line)
        },
        sizeOf = { it.input.length },
        maxBytes = 24,
    )

    @Test
    fun reusesRowsAfterAnEditAndReordering() {
        val (first) = cache.update(listOf("a", "b", "b"), false, ::Pair)
        assertEquals(listOf("a", "b"), calls)
        assertSame(first[1], first[2])
        val (second, pending) = cache.update(listOf("b", "c", "a"), false, ::Pair)
        assertFalse(pending)
        assertEquals(listOf("a", "b", "c"), calls)
        assertSame(first[1], second[0])
        assertSame(first[0], second[2])
    }

    @Test
    fun acceptsAnIncompleteTailAndPreservesEarlierRows() {
        val (first) = cache.update(listOf("a"), false, ::Pair)
        val (preview, pending) = cache.update(listOf("a", "partial"), true, ::Pair)
        assertTrue(pending)
        assertEquals(1, preview.size)
        assertSame(first.single(), preview.single())
        val (completed, stillPending) = cache.update(listOf("a", "b"), false, ::Pair)
        assertFalse(stillPending)
        assertSame(first.single(), completed[0])
        assertEquals(listOf("a", "partial", "b"), calls)
    }

    @Test
    fun failedFramesLeaveThePreviousCacheAvailable() {
        val (first) = cache.update(listOf("a"), false, ::Pair)
        assertThrows(IllegalArgumentException::class.java) {
            cache.update(listOf("c", "partial", "b"), true, ::Pair)
        }
        assertThrows(IllegalArgumentException::class.java) {
            cache.update(listOf("a", "partial"), false, ::Pair)
        }
        val wide = "x".repeat(13)
        assertThrows(IllegalArgumentException::class.java) {
            cache.update(listOf(wide, wide), true, ::Pair)
        }
        val (next) = cache.update(listOf("a", "c"), false, ::Pair)
        assertSame(first[0], next[0])
        assertEquals(listOf("a", "c", "partial", "partial", wide, "c"), calls)
    }
}
