package sgline.math

import android.content.res.AssetManager
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.LruCache

internal const val GLYPH_SAMPLE_SIZE = 128f

internal class FormulaFonts(private val assets: AssetManager) {
    // IDs match math/native/src/wire.rs. Higher IDs are Android system fallbacks.
    private val bundled = arrayOf(
        "AMS-Regular", "Caligraphic-Regular", "Fraktur-Bold", "Fraktur-Regular",
        "Main-Bold", "Main-BoldItalic", "Main-Italic", "Main-Regular", "Math-BoldItalic",
        "Math-Italic", "SansSerif-Bold", "SansSerif-Italic", "SansSerif-Regular",
        "Script-Regular", "Size1-Regular", "Size2-Regular", "Size3-Regular",
        "Size4-Regular", "Typewriter-Regular",
    )
    private val faces = arrayOfNulls<Typeface>(bundled.size)
    private val glyphs = LruCache<Int, Glyph>(1024)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = GLYPH_SAMPLE_SIZE
    }

    fun glyph(font: Int, codePoint: Int): Glyph {
        require(font in 0 until bundled.size + 3 && Character.isValidCodePoint(codePoint)) {
            "Invalid RaTeX glyph"
        }
        val key = (font shl 21) or codePoint
        return glyphs[key] ?: load(font, codePoint).also { glyphs.put(key, it) }
    }

    private fun load(font: Int, codePoint: Int): Glyph {
        val text = String(Character.toChars(codePoint))
        if (font >= bundled.size) return Glyph(text, Typeface.DEFAULT, null)
        val face = faces[font] ?: Typeface.createFromAsset(assets, "sgmath/fonts/KaTeX_${bundled[font]}.ttf")
            .also { faces[font] = it }
        paint.typeface = face
        val path = Path()
        paint.getTextPath(text, 0, text.length, 0f, 0f, path)
        return Glyph(text, face, path.takeUnless { it.isEmpty })
    }

    data class Glyph(val text: String, val face: Typeface, val outline: Path?)
}
