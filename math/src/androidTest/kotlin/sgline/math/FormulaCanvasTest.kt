package sgline.math

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FormulaCanvasTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val lines = listOf(
        """I_n=\int_0^1 x^n\,dx""",
        """I_n=\left[\frac{x^{n+1}}{n+1}\right]_0^1=\frac{1}{n+1}""",
        """\lim_{n\to\infty} I_n=0""",
    )

    @Test fun sampleSheetUsesProductionCanvas() {
        val engine = FormulaEngine(context)
        val sources = InstrumentationRegistry.getInstrumentation().context.assets.open("formulas.tsv")
            .bufferedReader().useLines { rows -> rows.filter { it.isNotBlank() }.map { it.substringBefore('\t') }.toList() }
        val sheet = Bitmap.createBitmap(1024, 12 * 200, Bitmap.Config.ARGB_8888)
        val scratch = Bitmap.createBitmap(1536, 360, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(scratch)
        val dest = Canvas(sheet)
        dest.drawColor(Color.WHITE)
        try {
            for ((index, source) in sources.withIndex()) {
                val f = engine.layout(source, 44f)
                val scale = minOf(1f, 1504f / f.width, 328f / f.height)
                scratch.eraseColor(Color.TRANSPARENT)
                val save = canvas.save()
                canvas.scale(scale, scale)
                f.draw(canvas, 8f, 8f, Color.BLACK)
                canvas.restoreToCount(save)
                val pixels = IntArray(scratch.width)
                assertTrue("No ink on row ${index + 1}", (0 until scratch.height).any { y ->
                    scratch.getPixels(pixels, 0, pixels.size, 0, y, pixels.size, 1)
                    pixels.any { Color.alpha(it) > 40 }
                })
                if (index < 12) {
                    assertTrue(f.width < 992 && f.height < 196)
                    f.draw(dest, 16f, 200 * index + (200f - f.height) / 2f, Color.BLACK)
                }
            }
            File(context.filesDir, "formula-sheet.png").outputStream().use {
                check(sheet.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            sheet.recycle()
            scratch.recycle()
        }
    }

    @Test fun threeLineTimingsWithAndWithoutCanvas() {
        val bitmap = Bitmap.createBitmap(600, 260, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val fonts = FormulaFonts(context.assets)
        val typesetter = Typesetter(fonts::fallback)
        val engine = FormulaEngine(context)
        val report = File(context.filesDir, "formula-timing.tsv")
        report.bufferedWriter().use { output ->
            fun measure(label: String, run: () -> Int) {
                val checksum = run()
                repeat(49) { check(run() == checksum) }
                val times = LongArray(1000) {
                    val start = System.nanoTime()
                    val result = run()
                    val elapsed = System.nanoTime() - start
                    check(checksum == result)
                    elapsed
                }
                val sorted = times.sortedArray()
                output.appendLine("$label\t${sorted[499]}\t${sorted[949]}\t${times.joinToString(",")}")
            }
            try {
                measure("layout") { lines.sumOf { typesetter.layout(it).ink.size } }
                measure("layout-and-draw") {
                    var y = 6f
                    for (source in lines) {
                        val formula = Formula(listOf(FormulaLayout(typesetter.layout(source), fonts)), 24f)
                        formula.draw(canvas, 6f, y, Color.BLACK)
                        y += formula.height + 4.8f
                    }
                    y.toBits()
                }
                measure("cached-and-draw") {
                    var y = 6f
                    for (source in lines) {
                        val formula = engine.layout(source, 24f)
                        formula.draw(canvas, 6f, y, Color.BLACK)
                        y += formula.height + 4.8f
                    }
                    y.toBits()
                }
            } finally { bitmap.recycle() }
        }
    }
}
