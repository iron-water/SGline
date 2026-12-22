package sgline.math

internal class FormulaLineCache<T : Any>(
    private val prepare: (String) -> T,
    private val sizeOf: (T) -> Int,
    private val maxBytes: Int,
) {
    private var previous = emptyMap<String, T>()

    fun <R> update(
        lines: List<String>,
        allowIncompleteLastLine: Boolean,
        assemble: (List<T>, Boolean) -> R,
    ): R {
        val next = HashMap<String, T>()
        val ordered = ArrayList<T>(lines.size)
        var bytes = 0
        var pendingTail = false
        for ((index, line) in lines.withIndex()) {
            val layout = try {
                next[line] ?: previous[line] ?: prepare(line)
            } catch (error: IllegalArgumentException) {
                if (!allowIncompleteLastLine || index != lines.lastIndex) throw error
                pendingTail = true
                break
            }
            val size = sizeOf(layout)
            require(size <= maxBytes - bytes) { "Formula exceeds the drawing size limit" }
            bytes += size
            next[line] = layout
            ordered.add(layout)
        }
        return assemble(ordered, pendingTail).also { previous = next }
    }
}
