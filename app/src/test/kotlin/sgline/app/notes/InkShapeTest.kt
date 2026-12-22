package sgline.app.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Pt
import sgline.scene.Stroke

class InkShapeTest {

    private fun path(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 10): List<Pt> =
        (0..steps).map { i -> Pt(x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps) }

    private fun stroke(points: List<Pt>, id: String = "s") = Stroke(id, points)

    @Test fun identicalShapeScoresOne() {
        val line = listOf(stroke(path(10f, 50f, 60f, 50f)))
        assertEquals(1f, InkShape.similarity(line, line), 1e-4f)
    }

    @Test fun scaleAndTranslationDoNotChangeTheScore() {
        val small = listOf(stroke(path(10f, 50f, 60f, 50f)))
        val large = listOf(stroke(path(300f, 700f, 1000f, 700f)))
        assertTrue(InkShape.similarity(small, large) > 0.99f)
    }

    @Test fun horizontalAndVerticalLinesAreNotSimilar() {
        val horizontal = listOf(stroke(path(10f, 50f, 60f, 50f)))
        val vertical = listOf(stroke(path(30f, 10f, 30f, 60f)))
        val score = InkShape.similarity(horizontal, vertical)
        assertTrue("score=$score", score < InkShape.THRESHOLD)
        assertTrue("score=$score", score < 0.3f)
    }

    @Test fun xAndPlusAreNotSimilar() {
        val x = listOf(stroke(path(0f, 0f, 10f, 10f), "a"), stroke(path(10f, 0f, 0f, 10f), "b"))
        val plus = listOf(stroke(path(0f, 5f, 10f, 5f), "a"), stroke(path(5f, 0f, 5f, 10f), "b"))
        val score = InkShape.similarity(x, plus)
        assertTrue("score=$score", score < InkShape.THRESHOLD)
    }

    @Test fun strokeOrderDoesNotMatter() {
        val first = stroke(path(0f, 0f, 10f, 10f), "a")
        val second = stroke(path(10f, 0f, 0f, 10f), "b")
        val forward = InkShape.similarity(listOf(first, second), listOf(first, second))
        val reversed = InkShape.similarity(listOf(first, second), listOf(second, first))
        assertEquals(forward, reversed, 1e-5f)
        assertTrue(forward > 0.99f)
    }

    @Test fun shiftedAndTiltedCopyIsStillSimilar() {
        val original = listOf(stroke(path(0f, 0f, 10f, 10f), "a"), stroke(path(10f, 0f, 0f, 10f), "b"))
        val jittered = listOf(
            stroke(path(100f, 100f, 110f, 110.5f), "a"),
            stroke(path(110f, 100.5f, 100f, 110f), "b"),
        )
        val score = InkShape.similarity(original, jittered)
        assertTrue("score=$score", score >= InkShape.THRESHOLD)
    }

    @Test fun singleDotMatchesItselfButNotALine() {
        val dot = listOf(stroke(listOf(Pt(5f, 5f), Pt(5f, 5f))))
        assertEquals(1f, InkShape.similarity(dot, dot), 1e-4f)
        val line = listOf(stroke(path(0f, 0f, 40f, 0f)))
        assertTrue(InkShape.similarity(dot, line) < InkShape.THRESHOLD)
    }

    @Test fun mergeCombinesSampledStrokesAndEmptyInputIsNull() {
        val a = InkShape.shape(listOf(stroke(path(0f, 0f, 10f, 0f), "a")))
        val b = InkShape.shape(listOf(stroke(path(0f, 10f, 10f, 10f), "b")))
        val merged = InkShape.merge(listOf(a!!, b!!))!!
        val both = listOf(stroke(path(0f, 0f, 10f, 0f), "a"), stroke(path(0f, 10f, 10f, 10f), "b"))
        assertEquals(InkShape.similarity(both, both), InkShape.similarity(merged, merged), 1e-5f)
        assertEquals(null, InkShape.shape(emptyList()))
        assertEquals(null, InkShape.merge(emptyList()))
    }
}
