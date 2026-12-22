/*
MIT License

Copyright (c) 2026 huarangmeng

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
*/

package com.hrm.latex.parser.component.handler

import com.hrm.latex.parser.ParseDiagnostic
import com.hrm.latex.parser.component.LatexParserContext
import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.parser.model.SourceRange
import com.hrm.latex.parser.tokenizer.LatexToken

private val htmlId = Regex("[A-Za-z_][A-Za-z0-9_-]{0,254}")
private val dataKey = Regex("[A-Za-z0-9_-]+")
private val simpleColor = Regex("[A-Za-z]+|#[0-9a-fA-F]{3}|#[0-9a-fA-F]{6}")

internal fun CommandRegistry.installMediaHandlers() {
    register("htmlClass", "htmlId", "htmlData", "htmlStyle") { command, ctx, stream ->
        val range = stream.peek(-1)?.range ?: SourceRange.EMPTY
        val tokens = stream.readArgumentTokens()
        // Prevent unsupported control sequences or row separators from silently vanishing
        // during text conversion and joining two fragments into a different valid ID.
        val value = if (command == "htmlId") {
            if (tokens.all { it is LatexToken.Text && !it.literal || it is LatexToken.Subscript }) tokens.rawText() else ""
        } else tokens.rawText().trim()
        val body = ctx.parseArgument()
            ?: return@register invalidMetadata(ctx, range, "Missing \\$command content")
        val content = (body as? LatexNode.Group)?.children ?: listOf(body)
        var color: String? = null
        val attributes = when (command) {
            "htmlClass" -> mapOf("class" to value)
            "htmlId" -> value.takeIf(htmlId::matches)?.let { mapOf("id" to it) }
            "htmlData" -> parsePairs(value)?.mapKeys { (key, _) -> "data-$key" }
            else -> {
                // 只接受单个颜色声明。
                val declaration = value.trimEnd(';').split(':', limit = 2)
                color = declaration.getOrNull(1)?.trim()?.takeIf {
                    declaration.first().trim().equals("color", ignoreCase = true) && simpleColor.matches(it)
                }
                color?.let { mapOf("style" to "color: $it;") }
            }
        } ?: return@register invalidMetadata(ctx, range, "Invalid \\$command attributes", content)
        LatexNode.Html(content, attributes, color, contentRange = body.sourceRange)
    }

    register("includegraphics") { _, ctx, stream ->
        val range = stream.peek(-1)?.range ?: SourceRange.EMPTY
        val raw = stream.readOptionalTokens()?.rawText().orEmpty().trim()
        val options = if (raw.isEmpty()) emptyMap() else parsePairs(raw)
        val source = ctx.expandTokens(stream.readArgumentTokens()).rawText().trim()
        if (options == null || options.keys.any { it !in setOf("alt", "width", "height", "totalheight") } ||
            options.any { (key, value) -> key != "alt" && (!ParseUtils.isDimension(value) || value.startsWith('-')) } ||
            !isImageSource(source)) {
            return@register invalidMetadata(ctx, range, "Invalid \\includegraphics source or dimensions")
        }
        val file = source.substringBefore('?').substringBefore('#').substringAfterLast('/')
        LatexNode.InlineImage(source, options["alt"] ?: file.substringBeforeLast('.'), options["height"] ?: "0.9em",
            options["width"], options["totalheight"])
    }
}

internal fun isImageSource(source: String): Boolean {
    if (source.isBlank() || source.any { it.isISOControl() }) return false
    val firstPart = source.substringBefore('/').substringBefore('?').substringBefore('#')
    return ':' !in firstPart || source.startsWith("https://", true) || source.startsWith("http://", true)
}

/** 只有最外层逗号分隔键值，花括号内的替代文本允许包含逗号。 */
private fun parsePairs(input: String): Map<String, String>? {
    val result = mutableMapOf<String, String>()
    var from = 0
    var depth = 0
    for (i in 0..input.length) {
        when (input.getOrNull(i)) {
            '{' -> depth++
            '}' -> if (--depth < 0) return null
        }
        if (i == input.length || (input[i] == ',' && depth == 0)) {
            val pair = input.substring(from, i).split('=', limit = 2)
            val key = pair.first().trim()
            if (pair.size != 2 || !dataKey.matches(key) || depth != 0) return null
            result[key] = pair.last().trim().removeSurrounding("{", "}")
            from = i + 1
        }
    }
    return result
}

private fun List<LatexToken>.rawText(): String = joinToString("") { token ->
    when (token) {
        is LatexToken.Ampersand -> "&"
        is LatexToken.Subscript -> "_"
        is LatexToken.Superscript -> "^"
        is LatexToken.Prime -> "'"
        is LatexToken.MathShift -> "$".repeat(token.count)
        else -> listOf(token).text()
    }
}

private fun invalidMetadata(
    ctx: LatexParserContext, range: SourceRange, message: String, content: List<LatexNode> = emptyList(),
): LatexNode.Error {
    ctx.diagnostics.add(ParseDiagnostic(range, message, ParseDiagnostic.Severity.ERROR, ParseDiagnostic.Category.INVALID_ARGUMENT))
    return LatexNode.Error(message, content, range)
}
