package sgline.app.graphs

internal const val CURVE_SAMPLES = 257

/** Turns a bounded mathematical expression into JavaScript arithmetic for QuickJS. */
internal fun plotExpression(expression: String, coefficients: Map<String, Double>): String {
    require(expression.length <= 256) { "函數式太長" }
    return Expression(expression.replace('−', '-').replace('×', '*').replace('÷', '/')
        .replaceFirst(equation, ""), coefficients).parse()
}

internal fun curveProgram(expressions: List<String>, domain: Span): String = buildString {
    appendLine("(() => {")
    appendLine("  const result = new Float64Array(${expressions.size * CURVE_SAMPLES});")
    appendLine("  for (let i = 0; i < $CURVE_SAMPLES; i++) {")
    appendLine("    const x = i === ${CURVE_SAMPLES - 1} ? ${domain.high} : (${domain.low}) + (${domain.length}) * (i / ${CURVE_SAMPLES - 1});")
    expressions.forEachIndexed { index, expression -> appendLine("    result[${index * CURVE_SAMPLES} + i] = $expression;") }
    appendLine("  }")
    appendLine("  return result;")
    append("})()")
}

private val equation = Regex("^\\s*(?:y\\s*=|f\\s*\\(\\s*x\\s*\\)\\s*=)")
private val numericLiteral = Regex("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
private val identifier = Regex("[A-Za-z_π][A-Za-z_π0-9]*")
private val functions = setOf("abs", "acos", "acosh", "asin", "asinh", "atan", "atan2", "atanh", "cbrt",
    "ceil", "cos", "cosh", "exp", "floor", "log", "log2", "log10", "max", "min", "pow", "round", "sign",
    "sin", "sinh", "sqrt", "tan", "tanh", "trunc")

private class Expression(private val source: String, private val coefficients: Map<String, Double>) {
    private var pos = 0

    fun parse(): String {
        val result = sum()
        checkEnd()
        return result
    }

    private fun checkEnd() {
        whitespace()
        require(pos == source.length) { "無法讀取函數式" }
    }

    private fun sum(): String {
        var left = product()
        while (true) {
            left = when {
                take("+") -> "($left+${product()})"
                take("-") -> "($left-${product()})"
                else -> return left
            }
        }
    }

    private fun product(): String {
        var left = signed()
        while (true) {
            left = when {
                take("*") -> "($left*${signed()})"
                take("/") -> "($left/${signed()})"
                take("%") -> "($left%${signed()})"
                else -> return left
            }
        }
    }

    private fun signed(): String = when {
        take("+") -> signed()
        take("-") -> "(-${signed()})"
        else -> power()
    }

    private fun power(): String {
        val base = atom()
        return if (take("^") || take("**")) "($base**${signed()})" else base
    }

    private fun atom(): String {
        if (take("(")) {
            val inside = sum()
            require(take(")")) { "函數式缺少右括號" }
            return "($inside)"
        }
        read(numericLiteral)?.let {
            val number = it.toDoubleOrNull()
            require(number != null && number.isFinite()) { "函數式的數值無效" }
            return number.toString()
        }
        val first = requireNotNull(read(identifier)) { "無法讀取函數式" }
        val qualified = first == "Math" && take(".")
        val name = if (qualified) requireNotNull(read(identifier)) else first
        if (take("(")) {
            val function = if (name == "ln" && !qualified) "log" else name
            require(function in functions) { "不支援的數學函數" }
            val arguments = mutableListOf(sum())
            while (take(",")) arguments += sum()
            require(take(")")) { "函數式缺少右括號" }
            return "Math.$function(${arguments.joinToString(",")})"
        }
        return when (name) {
            "PI" -> "Math.PI"
            "E" -> "Math.E"
            else -> {
                require(!qualified) { "不支援的數學常數" }
                when (name) {
                    "x" -> "x"
                    "pi", "π" -> "Math.PI"
                    else -> "(${coefficients[name] ?: if (name == "e") Math.E else throw IllegalArgumentException("未知的係數")})"
                }
            }
        }
    }

    private fun take(token: String): Boolean {
        whitespace()
        if (!source.startsWith(token, pos)) return false
        pos += token.length
        return true
    }

    private fun read(pattern: Regex): String? {
        whitespace()
        return pattern.matchAt(source, pos)?.let { pos += it.value.length; it.value }
    }

    private fun whitespace() {
        while (pos < source.length && source[pos].isWhitespace()) pos++
    }
}
