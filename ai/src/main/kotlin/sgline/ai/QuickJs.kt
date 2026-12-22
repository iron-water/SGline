package sgline.ai

/** Synchronous, isolated JavaScript evaluation. Call from a background thread. */
object QuickJs {
    private const val MAX_TIMEOUT_MS = 200
    private const val MAX_SOURCE_BYTES = 1 shl 20
    private const val MAX_ERROR_LINE_CHARS = 400
    private val lineBreak = Regex("\r\n|[\r\n\u2028\u2029]")

    private val library by lazy { System.loadLibrary("sg_js") }

    /**
     * Evaluates the script and returns the JSON encoding of its completion value.
     * Non-finite numbers use `{"$num":"NaN"}` (or `Infinity` / `-Infinity`).
     * BigInts use `{"$int":"<decimal digits>"}`. Script failures, including a
     * missing JSON value, throw [IllegalArgumentException].
     */
    fun eval(source: String, timeoutMs: Int = 50): String {
        require(timeoutMs in 1..MAX_TIMEOUT_MS) { "timeoutMs must be between 1 and $MAX_TIMEOUT_MS" }
        return run(source) { bytes, line -> nativeEval(bytes, timeoutMs, line) }
    }

    /**
     * Evaluates the script to a Float32Array or Float64Array and copies its view
     * to a FloatArray. Float64Array samples are narrowed to floats. The script
     * has a 200 ms budget. Evaluation failures throw [IllegalArgumentException].
     */
    fun curve(source: String): FloatArray = run(source, ::nativeCurve)

    private inline fun <T> run(source: String, execute: (ByteArray, IntArray) -> T): T {
        val tooLong = "JavaScript source exceeds the $MAX_SOURCE_BYTES-byte limit"
        require(source.length <= MAX_SOURCE_BYTES) { tooLong }
        val bytes = source.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_SOURCE_BYTES) { tooLong }
        val errorLine = IntArray(1)
        library
        try {
            return execute(bytes, errorLine)
        } catch (failure: IllegalArgumentException) {
            val line = errorLine[0]
            if (line == 0) throw failure
            val text = lineBreak.splitToSequence(source).elementAtOrNull(line - 1)
            val detail = "Line $line: ${failure.message}"
            val message = if (text == null) detail else "$detail\n${excerpt(text)}"
            throw IllegalArgumentException(message, failure)
        }
    }

    private fun excerpt(line: String): String {
        if (line.length <= MAX_ERROR_LINE_CHARS) return line
        val prefix = line.take(MAX_ERROR_LINE_CHARS)
        return (if (prefix.last().isHighSurrogate()) prefix.dropLast(1) else prefix) + "…"
    }

    private external fun nativeEval(source: ByteArray, timeoutMs: Int, errorLine: IntArray): String
    private external fun nativeCurve(source: ByteArray, errorLine: IntArray): FloatArray
}
