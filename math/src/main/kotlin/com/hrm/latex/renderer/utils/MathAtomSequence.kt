// Adapted from huarangmeng/latex, Copyright (c) 2026 huarangmeng. See math/LICENSE-latex.txt.
package com.hrm.latex.renderer.utils

import com.hrm.latex.parser.model.LatexNode

/** A formula row is never rewrapped. Resolve TeX binary cancellation once, skipping non-atoms. */
internal class MathAtomSequence(nodes: List<LatexNode>) {
    private val types = arrayOfNulls<AtomType>(nodes.size)
    init {
        var last = -1
        for (i in nodes.indices) {
            val node = nodes[i]
            if (MathSpacing.isNonAtom(node)) continue
            val raw = MathSpacing.classifyNode(node)
            val previous = if (last < 0) null else types[last]
            if (previous == AtomType.BIN && (raw == AtomType.REL || raw == AtomType.CLOSE || raw == AtomType.PUNCT)) {
                types[last] = AtomType.ORD
            }
            types[i] = if (raw == AtomType.BIN && when (previous) {
                null, AtomType.BIN, AtomType.OP, AtomType.REL, AtomType.OPEN, AtomType.PUNCT -> true
                else -> false
            }) AtomType.ORD else raw
            last = i
        }
        if (last >= 0 && types[last] == AtomType.BIN) types[last] = AtomType.ORD
    }

    operator fun get(index: Int): AtomType? = types[index]
}
