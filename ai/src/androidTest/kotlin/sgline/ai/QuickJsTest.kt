package sgline.ai

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickJsTest {
    @Test
    fun encodesCompletionValueAndSpecialNumbers() {
        val result = QuickJs.eval("const x = 3; ({ x, samples: [NaN, Infinity, -Infinity, 2n ** 100n] })")
        assertEquals(
            """{"x":3,"samples":[{"${'$'}num":"NaN"},{"${'$'}num":"Infinity"},{"${'$'}num":"-Infinity"},{"${'$'}int":"1267650600228229401496703205376"}]}""",
            result,
        )
        assertEquals("""{"${'$'}int":"-42"}""", QuickJs.eval("-42n"))
        assertEquals("null", QuickJs.eval("null"))
        assertEquals("\"群 🦊\"", QuickJs.eval("'群 🦊'"))
        assertTrue(scriptFailure { QuickJs.eval("void 0") }.message.orEmpty().contains("no JSON value"))
    }

    @Test
    fun repeatsRandomSequenceAndDoesNotShareGlobalsOrPrototypes() {
        val program = "[Math.random(), Math.random(), Math.random()]"
        val sequence = QuickJs.eval(program)
        assertEquals(sequence, QuickJs.eval(program))
        assertTrue(sequence.removeSurrounding("[", "]").split(',').map(String::toDouble).toSet().size > 1)

        QuickJs.eval("globalThis.intruder = 1; Array.prototype.map = () => []; 1")
        assertEquals("[\"undefined\",[2]]", QuickJs.eval("[typeof intruder, [1].map(x => x + 1)]"))
    }

    @Test
    fun exposesNoHostClockIoOrJobLoop() {
        val unavailable = QuickJs.eval(
            """
            ['Date', 'performance', 'Temporal', 'setTimeout', 'setInterval', 'queueMicrotask',
             'fetch', 'XMLHttpRequest', 'require', 'process', 'std', 'os', 'Worker', 'console',
             'Promise', 'Proxy', 'WeakRef', 'SharedArrayBuffer', 'Atomics']
              .filter(name => typeof globalThis[name] !== 'undefined');
            """.trimIndent(),
        )
        assertEquals("[]", unavailable)
    }

    @Test
    fun reportsOriginalSyntaxAndRuntimeLinesWithUnicode() {
        val badSyntaxLine = "const broken = = 2;"
        val syntax = scriptFailure { QuickJs.eval("const ok = 1;\n$badSyntaxLine") }
        assertTrue(syntax.message.orEmpty(), syntax.message.orEmpty().contains("Line 2:"))
        assertTrue(syntax.message.orEmpty(), syntax.message.orEmpty().endsWith(badSyntaxLine))

        val failingLine = "  throw new Error('群 🦊');"
        val runtime = scriptFailure { QuickJs.eval("function f() {\r\n$failingLine\r\n}\r\nf();") }
        assertEquals("Line 2: 群 🦊\n$failingLine", runtime.message)

        val thrownLine = "throw '無值 🦊\\0';"
        val thrown = scriptFailure { QuickJs.eval("const ok = 1;\n$thrownLine") }
        assertEquals("Line 2: 無值 🦊\u0000\n$thrownLine", thrown.message)
    }

    @Test(timeout = 5000)
    fun enforcesExecutionAndSerializationDeadlinesAndRecovers() {
        val loop = scriptFailure { QuickJs.eval("while (true) {}", timeoutMs = 15) }
        assertTrue(loop.message.orEmpty().contains("timed out"))
        val getter = scriptFailure {
            QuickJs.eval("({ get value() { while (true) {} } })", timeoutMs = 15)
        }
        assertTrue(getter.message.orEmpty().contains("timed out"))
        assertEquals("42", QuickJs.eval("6 * 7"))
    }

    @Test(timeout = 5000)
    fun enforcesHeapAndStackLimitsAndRecovers() {
        val heap = scriptFailure { QuickJs.eval("new Uint8Array(17 * 1024 * 1024).length", timeoutMs = 200) }
        assertTrue(heap.message.orEmpty(), heap.message.orEmpty().contains("out of memory"))
        val stack = scriptFailure { QuickJs.eval("function f() { return 1 + f() }; f()", timeoutMs = 200) }
        assertTrue(stack.message.orEmpty(), stack.message.orEmpty().contains("Maximum call stack size exceeded"))
        assertEquals("42", QuickJs.eval("6 * 7"))
    }

    @Test
    fun copiesFloatViewsAndNarrowsPrototypeSamples() {
        val points = QuickJs.curve(
            "Float32Array.of(99, 1.25, -2.5, 88).subarray(1, 3)",
        )
        assertArrayEquals(floatArrayOf(1.25f, -2.5f), points, 0f)
        val samples = QuickJs.curve("Float64Array.of(99, 0.125, NaN, Infinity).subarray(1)")
        assertArrayEquals(floatArrayOf(0.125f, Float.NaN, Float.POSITIVE_INFINITY), samples, 0f)
        assertArrayEquals(floatArrayOf(), QuickJs.curve("new Float32Array(0)"), 0f)
    }

    @Test
    fun usesTheActualTypedArrayViewLengthAfterResize() {
        val points = QuickJs.curve(
            """
            const buffer = new ArrayBuffer(8, { maxByteLength: 32 });
            const view = new Float32Array(buffer, 4);
            buffer.resize(16);
            view.set([1, 2, 3]);
            Object.defineProperty(view, 'length', { get() { throw new Error('shadow length'); } });
            view;
            """.trimIndent(),
        )
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), points, 0f)
        scriptFailure { QuickJs.curve("[1, 2]") }
        scriptFailure { QuickJs.curve("const v = new Float32Array(1); v.buffer.transfer(); v") }
    }

    private fun scriptFailure(run: () -> Unit): IllegalArgumentException {
        try {
            run()
        } catch (failure: IllegalArgumentException) {
            return failure
        }
        throw AssertionError("Expected IllegalArgumentException")
    }
}
