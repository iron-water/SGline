/*
 * MIT License
 *
 * Copyright (c) 2026 huarangmeng
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package com.hrm.latex.renderer.layout

import com.hrm.latex.parser.SymbolMap
import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.parser.model.LatexNode.Style.StyleType
import com.hrm.latex.renderer.font.GlyphMetrics
import com.hrm.latex.renderer.font.MathFonts

// Adapted from huarangmeng/latex TextContentMeasurer, FontResolver and RenderStyle.
private const val MAIN = "Main-Regular"
private const val MATH = "Math-Italic"
private const val AMS = "AMS-Regular"
private const val SMALL_CAPS = "SmallCaps" // Resolved to scaled Main glyphs before drawing.

internal fun styleFont(style: LatexNode.Style.StyleType): String? = when (style) {
    StyleType.MATH_NORMAL -> null
    StyleType.BOLD, StyleType.LEGACY_BOLD, StyleType.TEXT_BOLD -> "Main-Bold"
    StyleType.BOLD_SYMBOL -> "Math-BoldItalic"
    StyleType.ITALIC, StyleType.LEGACY_ITALIC, StyleType.LEGACY_SLANTED,
    StyleType.TEXT_ITALIC, StyleType.TEXT_SLANTED, StyleType.TEXT_EMPHASIS -> "Main-Italic"
    StyleType.SANS_SERIF, StyleType.LEGACY_SANS_SERIF, StyleType.TEXT_SANS_SERIF -> "SansSerif-Regular"
    StyleType.MONOSPACE, StyleType.LEGACY_MONOSPACE, StyleType.TEXT_MONOSPACE -> "Typewriter-Regular"
    StyleType.BLACKBOARD_BOLD -> AMS
    StyleType.FRAKTUR -> "Fraktur-Regular"
    StyleType.SCRIPT -> "Script-Regular"
    StyleType.CALLIGRAPHIC -> "Caligraphic-Regular"
    StyleType.SMALL_CAPS, StyleType.LEGACY_SMALL_CAPS -> SMALL_CAPS
    StyleType.ROMAN, StyleType.LEGACY_ROMAN, StyleType.TEXT_ROMAN, StyleType.TEXT_MEDIUM,
    StyleType.TEXT_UPRIGHT, StyleType.TEXT_UPPER_LOWER_CASE, StyleType.TEXT_NORMAL_SHAPE,
    StyleType.TEXT_NORMAL, StyleType.TEXT_STRAIGHTEN, StyleType.TEXT_INHERIT_SLOPE -> MAIN
}

// Resolve command-specific glyphs before discarding the name. For example, \Gamma and
// \varGamma share a Unicode value, and \Alpha and the ordinary variable A do too.
internal fun LatexMeasurer.symbol(node: LatexNode.Symbol, ctx: RenderContext): NodeLayout {
    val name = node.symbol
    val value = symbolSlot(name) ?: node.unicode.ifEmpty { SymbolMap.getSymbol(name) ?: name }
    val face = when (name) {
        "Alpha", "Beta", "Gamma", "Delta", "Epsilon", "Zeta", "Eta", "Theta", "Iota", "Kappa",
        "Lambda", "Mu", "Nu", "Xi", "Omicron", "Pi", "Rho", "Sigma", "Tau", "Upsilon", "Phi", "Chi",
        "Psi", "Omega", "smallint" -> MAIN
        "varGamma", "varDelta", "varTheta", "varLambda", "varXi", "varPi", "varSigma", "varUpsilon",
        "varPhi", "varPsi", "varOmega", "imath", "jmath" -> MATH
        "varnothing", "smallsetminus", "varpropto", "centerdot", "shortmid", "shortparallel",
        "smallsmile", "smallfrown", "vartriangle", "triangledown", "vDash", "hslash", "Bbbk",
        "digamma", "varkappa" -> AMS
        else -> null
    }
    // Bold commands retain the symbol's slope. AMS and extension glyphs have no bold face.
    if (face != AMS && (ctx.font == "Main-Bold" || ctx.font == "Math-BoldItalic")) {
        val cp = value.singleOrNull()?.code
        if (cp != null) {
            val bold = when (face ?: mathFace(cp, ctx.display)) {
                MATH -> "Math-BoldItalic"
                MAIN -> "Main-Bold"
                else -> null
            }
            if (bold != null && MathFonts.metrics(bold, fontSlot(bold, cp)) != null) {
                return text(value, ctx, bold)
            }
        }
    }
    return text(value, ctx, face)
}

// KaTeX's cmap sometimes uses a different slot from the parser's semantic Unicode.
// The AMS private glyphs include variants otherwise encoded as two-code-point sequences.
private fun symbolSlot(name: String): String? = when (name) {
    "vert", "lvert", "rvert" -> "∣"
    "Vert", "lVert", "rVert", "|" -> "∥"
    "backslash" -> "\\"
    "minus" -> "−"
    "cdot", "cdotp", "centerdot" -> "⋅"
    "bullet" -> "∙"
    "bigcirc" -> "◯"
    "diamond" -> "⋄"
    "amalg" -> "⨿"
    "preceq" -> "⪯"
    "succeq" -> "⪰"
    "models" -> "⊨"
    "triangleleft" -> "◃"
    "triangleright" -> "▹"
    "barwedge" -> "⊼"
    "veebar" -> "⊻"
    "ncong" -> "≆"
    "ulcorner" -> "┌"
    "urcorner" -> "┐"
    "llcorner" -> "└"
    "lrcorner" -> "┘"
    "nshortmid" -> "\uE006"
    "nshortparallel" -> "\uE007"
    "lvertneqq" -> "\uE00C"
    "gvertneqq" -> "\uE00D"
    "ngeqq" -> "\uE00E"
    "ngeqslant" -> "\uE00F"
    "nleqslant" -> "\uE010"
    "nleqq" -> "\uE011"
    "nsubseteqq" -> "\uE016"
    "varsubsetneqq" -> "\uE017"
    "nsupseteqq" -> "\uE018"
    "varsupsetneqq" -> "\uE019"
    "varsubsetneq" -> "\uE01A"
    "varsupsetneq" -> "\uE01B"
    else -> null
}

private fun mathFace(cp: Int, display: Boolean): String = when (cp) {
    in 'A'.code..'Z'.code, in 'a'.code..'z'.code, 'ı'.code, 'ȷ'.code,
    in 'α'.code..'ω'.code, 'ϑ'.code, 'ϕ'.code, 'ϖ'.code, 'ϱ'.code, 'ϵ'.code -> MATH
    '∏'.code, '∐'.code, '∑'.code, in '∫'.code..'∮'.code, in '⋀'.code..'⋃'.code,
    '⨀'.code, '⨁'.code, '⨂'.code, '⨄'.code, '⨆'.code -> if (display) "Size2-Regular" else "Size1-Regular"
    '‖'.code, '⏐'.code -> "Size1-Regular"
    else -> MAIN
}

// The bundled faces use private slots for dotless math variables and Latin slots for blackboard letters.
private fun fontSlot(face: String, cp: Int): Int = when (face) {
    MATH, "Math-BoldItalic" -> when (cp) {
        'ı'.code -> 0xE131
        'ȷ'.code -> 0xE237
        else -> cp
    }
    AMS -> when (cp) {
        'ℂ'.code -> 'C'.code
        'ℍ'.code -> 'H'.code
        'ℕ'.code -> 'N'.code
        'ℙ'.code -> 'P'.code
        'ℚ'.code -> 'Q'.code
        'ℝ'.code -> 'R'.code
        'ℤ'.code -> 'Z'.code
        else -> cp
    }
    else -> cp
}

private class TextGlyph(val face: String, val codePoint: Int, val metrics: GlyphMetrics, val em: Float)

// Mathematical Alphanumeric Symbols encode style in the code point. KaTeX stores their
// outlines at Latin letter/digit slots. Use the same slot for metrics and drawing.
private fun wideGlyph(cp: Int, font: String?, em: Float): TextGlyph? {
    val face = when (cp) {
        in 0x1D400..0x1D433, in 0x1D7CE..0x1D7D7 -> "Main-Bold"
        in 0x1D434..0x1D467 -> MATH
        in 0x1D468..0x1D49B -> "Math-BoldItalic"
        in 0x1D49C..0x1D4B5 -> "Script-Regular"
        in 0x1D504..0x1D537 -> "Fraktur-Regular"
        in 0x1D538..0x1D551, 0x1D55C -> AMS // double-struck capitals and \Bbbk
        in 0x1D56C..0x1D59F -> "Fraktur-Bold"
        in 0x1D5A0..0x1D5D3, in 0x1D7E2..0x1D7EB -> "SansSerif-Regular"
        in 0x1D5D4..0x1D607, in 0x1D7EC..0x1D7F5 -> "SansSerif-Bold"
        in 0x1D608..0x1D63B -> "SansSerif-Italic"
        in 0x1D670..0x1D6A3, in 0x1D7F6..0x1D7FF -> "Typewriter-Regular"
        else -> return null
    }
    if (!Character.isDefined(cp) || (font != null && font != MAIN && font != face)) return null
    val slot = if (cp >= 0x1D7CE) {
        '0'.code + (cp - 0x1D7CE) % 10
    } else {
        val offset = (cp - 0x1D400) % 52
        if (offset < 26) 'A'.code + offset else 'a'.code + offset - 26
    }
    return MathFonts.metrics(face, slot)?.let { TextGlyph(face, slot, it, em) }
}

private fun LatexMeasurer.textGlyph(cp: Int, font: String?, em: Float, display: Boolean): TextGlyph {
    if (cp in 0x1D400..0x1D7FF) wideGlyph(cp, font, em)?.let { return it }
    val face = font ?: mathFace(cp, display)
    val slot = fontSlot(face, cp)
    MathFonts.metrics(face, slot)?.let { return TextGlyph(face, slot, it, em) }
    // Main and AMS share some symbols. Keep Main's glyph wherever both are available.
    if (font == null && face == MAIN) {
        val amsSlot = fontSlot(AMS, cp)
        MathFonts.metrics(AMS, amsSlot)?.let { return TextGlyph(AMS, amsSlot, it, em) }
    }
    return TextGlyph("System", cp, fallback(cp), em)
}

internal fun LatexMeasurer.text(value: String, ctx: RenderContext, font: String? = ctx.font): NodeLayout {
    if (value.isEmpty()) return NodeLayout.EMPTY
    val smallCaps = font == SMALL_CAPS
    val face = if (smallCaps) MAIN else font?.ifEmpty { null }
    // Most math atoms contain a single code point, including supplementary-plane symbols.
    val first = value.codePointAt(0)
    if (!smallCaps && Character.charCount(first) == value.length) {
        val glyph = textGlyph(first, face, ctx.em, ctx.display)
        val metrics = glyph.metrics
        val baseline = metrics.height * ctx.em
        val italic = metrics.italic * ctx.em
        val mark = Ink.Glyph(glyph.face, glyph.codePoint, 0f, baseline, ctx.em, ctx.color)
        return NodeLayout(metrics.width * ctx.em + italic, baseline + metrics.depth * ctx.em,
            baseline, italic, ink = listOf(mark))
    }

    val glyphs = ArrayList<TextGlyph>(value.length)
    var index = 0
    while (index < value.length) {
        val cp = value.codePointAt(index)
        index += Character.charCount(cp)
        if (smallCaps && Character.isLowerCase(cp)) {
            val upper = String(Character.toChars(cp)).uppercase()
            var offset = 0
            while (offset < upper.length) {
                val letter = upper.codePointAt(offset)
                glyphs += textGlyph(letter, MAIN, ctx.em * 0.8f, ctx.display)
                offset += Character.charCount(letter)
            }
        } else {
            glyphs += textGlyph(cp, face, ctx.em, ctx.display)
        }
    }

    // Preserve signed depths for raised symbols. Every glyph shares the same local baseline.
    val baseline = glyphs.maxOf { it.metrics.height * it.em }
    val depth = glyphs.maxOf { it.metrics.depth * it.em }
    var x = 0f
    var italic = 0f
    var previousFace: String? = null
    val ink = glyphs.map { glyph ->
        // Apply the final correction once per font run. Scripts can recover the last advance.
        if (previousFace != glyph.face) x += italic
        val mark = Ink.Glyph(glyph.face, glyph.codePoint, x, baseline, glyph.em, ctx.color)
        x += glyph.metrics.width * glyph.em
        italic = glyph.metrics.italic * glyph.em
        previousFace = glyph.face
        mark
    }
    return NodeLayout(x + italic, baseline + depth, baseline, italic, ink = ink)
}
