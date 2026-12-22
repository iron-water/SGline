package sgline.math

import com.hrm.latex.renderer.font.GlyphMetrics
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** The drawing-inclusive run lives in the Android test, with the actual Canvas renderer. */
class FormulaBenchmarkTest {
    private val output = File("build/reports/formula").apply { mkdirs() }
    private val typesetter = Typesetter { GlyphMetrics(1f, .8f, .2f) }
    private val derivation = listOf(
        """I_n=\int_0^1 x^n\,dx""",
        """I_n=\left[\frac{x^{n+1}}{n+1}\right]_0^1=\frac{1}{n+1}""",
        """\lim_{n\to\infty} I_n=0""",
    )

    @Test fun exportGeometryInCorpusOrder() {
        val sources = requireNotNull(javaClass.getResourceAsStream("/formulas.tsv")).bufferedReader().useLines { rows ->
            rows.filter { it.isNotBlank() }.map { it.substringBefore('\t') }.toList()
        }
        output.resolve("geometry.tsv").bufferedWriter().use { writer ->
            for (source in sources) {
                val line = typesetter.layout(source)
                writer.appendLine("${line.width}\t${line.height}")
            }
        }
        assertTrue(sources.size >= 100)
    }

    @Test fun threeLines() {
        val engine = FormulaEngine()
        val results = output.resolve("benchmark.txt")
        results.writeText("JVM ${System.getProperty("java.version")} ${System.getProperty("os.arch")} rows=3 warmup=50 samples=1000\n")
        fun measure(label: String, run: () -> Int) {
            val checksum = run()
            repeat(49) { check(run() == checksum) }
            val nanos = LongArray(1000) {
                val start = System.nanoTime()
                val actual = run()
                val elapsed = System.nanoTime() - start
                check(checksum == actual)
                elapsed
            }
            output.resolve("$label.ns").writeText(nanos.joinToString("\n"))
            nanos.sort()
            val summary = "$label p50_ns=${nanos[499]} p95_ns=${nanos[949]} checksum=$checksum"
            println(summary)
            results.appendText("$summary\n")
        }
        measure("layout") {
            derivation.sumOf { source ->
                val line = typesetter.layout(source)
                line.width.toBits() xor line.parts.size xor line.ink.size
            }
        }
        measure("cached") { derivation.sumOf { engine.layout(it, 24f).parts.size } }
    }
}
