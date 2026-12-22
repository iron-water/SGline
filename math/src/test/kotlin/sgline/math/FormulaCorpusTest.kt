package sgline.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import sgline.scene.Box

private const val CORPUS_SIZE = 20f
// 20 pt 下约 5e-5 em，仅覆盖 em 转 f32 再乘字号的舍入误差。
private const val GEOMETRY_EPSILON = 0.001f

private val corpusEngine: FormulaEngine by lazy { FormulaEngine() }

private fun loadFormulaCorpus(): List<Pair<String, List<Pair<String, String>>>> {
    val loader = FormulaCorpusTest::class.java.classLoader
    val stream = loader?.getResourceAsStream("formulas.tsv")
        ?: FormulaCorpusTest::class.java.getResourceAsStream("/formulas.tsv")
        ?: throw AssertionError("Missing test resource formulas.tsv")
    val rows = stream.use { input -> input.bufferedReader(Charsets.UTF_8).readLines() }
    return rows.mapIndexedNotNull { index, raw ->
        val line = raw.trimEnd('\r')
        if (line.isEmpty()) return@mapIndexedNotNull null
        val fields = line.split('\t')
        require(fields.size >= 2) { "formulas.tsv:${index + 1} has no expectations: $line" }
        val latex = fields[0]
        require(latex.isNotEmpty()) { "formulas.tsv:${index + 1} has empty LaTeX" }
        val expectations = fields.drop(1).map { field ->
            val separator = field.indexOf('=')
            require(separator > 0) { "formulas.tsv:${index + 1} has a bad expectation '$field'" }
            val key = field.substring(0, separator)
            val fragment = field.substring(separator + 1)
            require(fragment.isNotEmpty()) { "formulas.tsv:${index + 1} has an empty fragment for '$key'" }
            key to fragment
        }
        require(expectations.map { it.first }.toSet().size == expectations.size) {
            "formulas.tsv:${index + 1} repeats an expectation key: $line"
        }
        latex to expectations
    }
}

private fun corpusRange(formula: Formula, key: String, latex: String): SourceRange =
    formula.sourceRanges[key] ?: throw AssertionError("Missing source range '$key' in: $latex")

private fun corpusBox(formula: Formula, key: String, latex: String): Box =
    formula.parts[key] ?: throw AssertionError("Missing part '$key' in: $latex")

@RunWith(Parameterized::class)
class FormulaCorpusTest(
    private val latex: String,
    private val expectations: List<Pair<String, String>>,
) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{index}")
        fun samples(): List<Array<Any>> =
            loadFormulaCorpus().map { (latex, expectations) -> arrayOf<Any>(latex, expectations) }
    }

    @Test
    fun layoutKeepsStablePartsWithUtf16SourceRangesAndGeometry() {
        val first = corpusEngine.layout(latex, CORPUS_SIZE)
        val second = corpusEngine.layout(latex, CORPUS_SIZE)

        assertTrue("width must be finite and positive in $latex", first.width.isFinite() && first.width > 0f)
        assertTrue("height must be finite and positive in $latex", first.height.isFinite() && first.height > 0f)
        assertTrue("parts must not be empty in $latex", first.parts.isNotEmpty())
        assertTrue("sourceRanges must not be empty in $latex", first.sourceRanges.isNotEmpty())
        assertEquals(
            "parts and sourceRanges must use the same keys in $latex",
            first.parts.keys.toSet(),
            first.sourceRanges.keys.toSet(),
        )
        assertTrue("width must be stable in $latex", first.width == second.width)
        assertTrue("height must be stable in $latex", first.height == second.height)
        assertEquals("parts must be stable in $latex", first.parts, second.parts)
        assertEquals("sourceRanges must be stable in $latex", first.sourceRanges, second.sourceRanges)

        for ((key, range) in first.sourceRanges) {
            assertTrue("$key start out of bounds in $latex", range.start >= 0)
            assertTrue("$key end out of bounds in $latex", range.endExclusive <= latex.length)
            assertTrue("$key range must be non-empty in $latex", range.start < range.endExclusive)
        }
        for ((key, box) in first.parts) {
            assertTrue("$key left is not finite in $latex", box.left.isFinite())
            assertTrue("$key top is not finite in $latex", box.top.isFinite())
            assertTrue("$key right is not finite in $latex", box.right.isFinite())
            assertTrue("$key bottom is not finite in $latex", box.bottom.isFinite())
            assertTrue("$key width must be non-negative in $latex", box.right >= box.left)
            assertTrue("$key height must be non-negative in $latex", box.bottom >= box.top)
        }

        for ((key, expected) in expectations) {
            val range = corpusRange(first, key, latex)
            val actual = latex.substring(range.start, range.endExclusive)
            assertEquals("source text for $key in $latex", expected, actual)

            val box = corpusBox(first, key, latex)
            assertTrue("$key width must be positive in $latex", box.right > box.left)
            assertTrue("$key height must be positive in $latex", box.bottom > box.top)
            assertTrue("$key left is outside the formula in $latex: $box", box.left >= -GEOMETRY_EPSILON)
            assertTrue("$key top is outside the formula in $latex: $box", box.top >= -GEOMETRY_EPSILON)
            assertTrue("$key right is outside the formula in $latex: $box", box.right <= first.width + GEOMETRY_EPSILON)
            assertTrue("$key bottom is outside the formula in $latex: $box", box.bottom <= first.height + GEOMETRY_EPSILON)
        }

    }
}

class FormulaCorpusCoverageTest {
    @Test
    fun corpusHasEnoughDistinctSamplesAndRoleCoverage() {
        val corpus = loadFormulaCorpus()
        assertTrue("corpus must contain at least 100 samples", corpus.size >= 100)
        assertTrue(
            "LaTeX samples must be distinct",
            corpus.size == corpus.map { it.first }.toSet().size,
        )
        val keys = corpus.flatMap { it.second }.map { it.first }.toSet()
        val required = listOf(
            "num", "den", "num2", "den2", "num3", "den3",
            "sup", "sup2", "sub", "sub2",
            "radicand", "radicand2", "radicand3", "index",
            "upper", "lower",
            "r1c1", "r1c2", "r2c1", "r2c2",
            "r1c1_2", "r1c2_2", "r2c1_2", "r2c2_2",
            "top", "answer",
        )
        for (key in required) assertTrue("corpus must cover role $key", key in keys)
        val firstTwelve = corpus.take(12)
        assertTrue("first twelve rows must be present", firstTwelve.size == 12)
        for ((latex, _) in firstTwelve) {
            assertFalse(
                "first twelve rows must stay standard KaTeX renderable: $latex",
                latex.contains("\\htmlId"),
            )
        }
    }
}
