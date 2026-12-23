package sgline.app.shelf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewTest {
    @Test
    fun sampleCapsWidthAndHeightAndDoesNotOverflow() {
        assertEquals(1, previewSample(512, 725, 512))
        assertEquals(2, previewSample(513, 725, 512))
        assertEquals(4, previewSample(1500, 2121, 512))
        assertEquals(8, previewSample(64, 5000, 512))
        assertNull(previewSample(0, 400, 1200))
        assertNull(previewSample(600, -1, 1200))
        assertNull(previewSample(600, 800, 0))
        assertNull(previewSample(Int.MAX_VALUE, 1, 1))
        assertEquals(1, previewSample(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun darkPreviewMapsPaperAndInkAndPreservesChannelOrderAndAlpha() {
        val matrix = previewMatrix(paper = 41f, ink = 238f)
        fun apply(r: Int, g: Int, b: Int, alpha: Int) = List(4) { channel ->
            val i = channel * 5
            (matrix[i] * r + matrix[i + 1] * g + matrix[i + 2] * b + matrix[i + 3] * alpha + matrix[i + 4])
                .coerceIn(0f, 255f)
        }
        for (i in 0..2) {
            assertEquals(41f, apply(252, 252, 252, 255)[i], 0.01f)
            assertEquals(238f, apply(35, 35, 35, 255)[i], 0.01f)
        }
        val blue = apply(31, 79, 216, 200)
        val red = apply(207, 38, 48, 120)
        assertTrue(blue[2] > blue[1] && blue[1] > blue[0])
        assertTrue(red[0] > red[1] && red[0] > red[2])
        assertEquals(200f, blue[3], 0f)
        assertEquals(120f, red[3], 0f)
    }
}
