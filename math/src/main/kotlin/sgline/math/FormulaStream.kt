package sgline.math

/** A drawable snapshot and whether an invalid, still-streaming final row was omitted. */
data class FormulaFrame(val formula: Formula, val pendingTail: Boolean)

/** A sequence of snapshots of independently typeset LaTeX lines. */
class FormulaStream internal constructor(
    private val size: Float,
    private val lineGapEm: Float,
    prepare: (String) -> FormulaLayout,
) {
    private val cache = FormulaLineCache(prepare, FormulaLayout::packetSize, MAX_FORMULA_PACKET_BYTES)

    /**
     * Replace the current lines, reusing layouts for equal source text.
     * Source offsets in the result address [lines] joined with `\n`.
     * If [allowIncompleteLastLine] is true, a failed final line is left pending.
     */
    @Synchronized
    fun update(lines: List<String>, allowIncompleteLastLine: Boolean = false): FormulaFrame {
        require(lines.size <= MAX_FORMULA_SOURCE_LENGTH + 1) { "Formula exceeds the input size limit" }
        val current = lines.toList()
        val starts = IntArray(current.size)
        var end = 0
        for ((index, line) in current.withIndex()) {
            val start = if (index == 0) 0 else end + 1
            require(line.length <= MAX_FORMULA_SOURCE_LENGTH - start) { "Formula exceeds the input size limit" }
            starts[index] = start
            end = start + line.length
        }
        return cache.update(current, allowIncompleteLastLine) { layouts, pendingTail ->
            FormulaFrame(Formula(layouts, size, starts, lineGapEm), pendingTail)
        }
    }
}
