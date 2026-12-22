package sgline.math

import com.hrm.latex.renderer.font.GlyphMetrics
import com.hrm.latex.renderer.layout.Ink
import org.junit.Assert.*
import org.junit.Test

class TypesetterTest {
    private val engine = FormulaEngine()
    private val typesetter = Typesetter { GlyphMetrics(1f, .8f, .2f) }
    private fun String.fragment(range: SourceRange) = substring(range.start, range.endExclusive)

    @Test fun nestedPartsUseOriginalUtf16OffsetsAndDisplayPositions() {
        val source = """  $$ \text{𠮷}+\frac{x^{2}}{\sqrt[3]{z}} $$  """
        val f = engine.layout(source, 20f)
        val text = f.sourceRanges.mapValues { source.fragment(it.value) }
        assertEquals("{x^{2}}", text["num"])
        assertEquals("""{\sqrt[3]{z}}""", text["den"])
        assertEquals("{2}", text["sup"])
        assertEquals("{z}", text["radicand"])
        assertEquals("[3]", text["index"])
        assertTrue("$text", "𠮷" in text.values)
        val den = f.parts.getValue("den")
        val body = f.parts.getValue("radicand")
        assertTrue(f.parts.getValue("num").bottom < den.top)
        assertTrue(den.left < body.left && body.right <= den.right + .001f)
        assertTrue(den.bottom <= f.height + .001f)
        assertTrue(f.parts.getValue("index").cx < body.cx)
    }

    @Test fun markersPreserveSpacingAndScriptAttachment() {
        val source = """a\htmlId{middle}{+b=}\htmlId{end}{c}^2"""
        val marked = typesetter.layout(source)
        val plain = typesetter.layout("a+b=c^2")
        assertEquals(plain.width, marked.width, .00001f)
        assertEquals(plain.height, marked.height, .00001f)
        assertEquals(plain.ink.size, marked.ink.size)
        plain.ink.zip(marked.ink).forEach { (a, b) ->
            val g = a.mark as Ink.Glyph
            val h = b.mark as Ink.Glyph
            assertEquals(g.font, h.font)
            assertEquals(g.codePoint, h.codePoint)
            assertEquals(g.em, h.em, .00001f)
            assertEquals(a.x + g.x, b.x + h.x, .00001f)
            assertEquals(a.y + g.baseline, b.y + h.baseline, .00001f)
        }
        val parts = marked.sourceRanges.mapValues { source.fragment(it.value) }
        assertEquals("{+b=}", parts["middle"])
        assertEquals("{c}", parts["end"])
        assertEquals("2", parts["sup"])
        assertTrue(marked.parts.getValue("middle").right <= marked.parts.getValue("end").left)
    }

    @Test fun explicitAndRepeatedKeysAreStable() {
        val source = """\htmlId{den}{b}+\frac{a}{x}+\frac{c}{d}+\htmlId{v}{q}+\htmlId{v}{r}"""
        val f = engine.layout(source, 24f)
        val text = f.sourceRanges.mapValues { source.fragment(it.value) }
        assertEquals("{b}", text["den"])
        assertEquals("{x}", text["den2"])
        assertEquals("{d}", text["den3"])
        assertEquals("{q}", text["v"])
        assertEquals("{r}", text["v2"])
        assertEquals(f.parts, FormulaEngine().layout(source, 24f).parts)
    }

    @Test fun limitsAndCellsFollowTheirGlyphs() {
        val source = """\int_{0}^{1}\frac{a}{b}+\frac{c}{d}\begin{pmatrix}p&q\\r&s\end{pmatrix}"""
        val f = engine.layout(source, 16f)
        val text = f.sourceRanges.mapValues { source.fragment(it.value) }
        assertEquals("{1}", text["upper"])
        assertEquals("{0}", text["lower"])
        assertEquals("{b}", text["den"])
        assertEquals("{d}", text["den2"])
        assertEquals("q", text["r1c2"])
        assertEquals("r", text["r2c1"])
        assertTrue(f.parts.getValue("r1c2").left > f.parts.getValue("r1c1").right)
        assertTrue(f.parts.getValue("r2c1").top > f.parts.getValue("r1c1").bottom)
        for (op in listOf("\\sum", "∑", "\\prod", "\\lim", "\\int", "∫", "\\int\\limits")) {
            val formula = engine.layout("${op}_{i=1}^n x", 18f)
            val boxes = formula.parts
            assertEquals(op, boxes.getValue("upper"), boxes.getValue("sup"))
            assertEquals(op, boxes.getValue("lower"), boxes.getValue("sub"))
            assertTrue(op, boxes.getValue("upper").bottom < boxes.getValue("lower").top)
        }
    }

    @Test fun diagramCellsRetainSourceAndPosition() {
        val source = """\begin{CD}A @>f>> B\\@VgVV @VVhV\\C @>>k> D\end{CD}"""
        val f = engine.layout(source, 18f)
        val cells = f.sourceRanges.mapValues { source.fragment(it.value) }
        assertEquals("A", cells["r1c1"])
        assertEquals("B", cells["r1c3"])
        assertEquals("C", cells["r3c1"])
        assertTrue(f.parts.getValue("r3c1").top > f.parts.getValue("r1c1").bottom)
    }

    @Test fun macroLiteralsPointToCallAndArgumentsKeepOriginalRanges() {
        val source = """\def\ratio#1{\frac{1}{#1}}\ratio{abc}"""
        val text = engine.layout(source, 18f).sourceRanges.mapValues { source.fragment(it.value) }
        assertEquals("""\ratio{abc}""", text["num"])
        assertEquals("{abc}", text["den"])
        assertTrue("$text", "a" in text.values)
        val reversed = """\newcommand{\f}[2]{\frac{#2}{#1}}\f{a}{b}"""
        val parts = engine.layout(reversed, 18f).sourceRanges.mapValues { reversed.fragment(it.value) }
        assertEquals("{b}", parts["num"])
        assertEquals("{a}", parts["den"])
    }

    @Test fun bundledAndSystemGlyphsUseDifferentMetrics() {
        val seen = mutableListOf<Int>()
        val line = Typesetter { seen.add(it); GlyphMetrics(.95f, .8f, .2f) }.layout("𝐀+\\text{中}")
        val glyph = line.ink.first().mark as Ink.Glyph
        assertEquals("Main-Bold", glyph.font)
        assertEquals('A'.code, glyph.codePoint)
        assertEquals(listOf('中'.code), seen)
        assertEquals("System", (line.ink.last().mark as Ink.Glyph).font)
    }

    @Test fun repeatedAndRescaledFormulasShareOneNormalizedLayout() {
        val source = """\sqrt{\frac{a}{b}}"""
        val first = engine.layout(source, 18f)
        assertSame(first, engine.layout(source, 18f))
        val large = engine.layout(source, 36f)
        assertSame(first.sourceRanges, large.sourceRanges)
        assertEquals(first.width * 2, large.width, .0001f)
        assertEquals(first.parts.getValue("den").cy * 2, large.parts.getValue("den").cy, .0001f)
        assertSame(large.parts, large.parts)
    }

    @Test fun incrementalTailCommitsOnlyCompletedLines() {
        val stream = engine.stream(20f, .25f)
        val first = "𝐀+1"
        val partial = listOf(first, "", "\\frac{a}")
        val preview = stream.update(partial, true)
        assertTrue(preview.pendingTail)
        assertEquals(engine.layout(first, 20f).height + 25f, preview.formula.height, .001f)
        assertFalse("line3.den" in preview.formula.parts)
        assertThrows(IllegalArgumentException::class.java) { stream.update(partial) }
        assertThrows(IllegalArgumentException::class.java) { stream.update(partial + "x", true) }
        val lines = listOf(first, "\\frac{c}{d}", "\\frac{a}{b}")
        val completed = stream.update(lines, true)
        assertFalse(completed.pendingTail)
        assertEquals("{d}", lines.joinToString("\n").fragment(completed.formula.sourceRanges.getValue("line2.den")))
        assertTrue(completed.formula.parts.getValue("line2.den").bottom < completed.formula.parts.getValue("line3.num").top)
    }

    @Test fun invalidOrOversizeInputDoesNotPoisonCache() {
        for (source in listOf("\\frac{x}{", "\\frac{a}", "x_", "\\lim_", "\\sqrt[3]", "}", "\\ce{H2O}",
            "\\htmlId{bad/key}{x}", "\\htmlId{a\\\\b}{x}", "\\unknownCommand{a}", "x".repeat(65_537))) {
            assertThrows(source.take(25), IllegalArgumentException::class.java) { engine.layout(source, 20f) }
        }
        assertTrue(engine.layout("x", 20f).width > 0)
    }
}
