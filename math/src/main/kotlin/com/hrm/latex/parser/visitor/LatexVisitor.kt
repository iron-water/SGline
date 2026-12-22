/*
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


package com.hrm.latex.parser.visitor

import com.hrm.latex.parser.model.LatexNode

/**
 * LaTeX AST 访问者接口
 * 用于遍历和处理 LaTeX 语法树
 */
interface LatexVisitor<T> {
    fun visitDocument(node: LatexNode.Document): T
    fun visitHtml(node: LatexNode.Html): T = visitGroup(LatexNode.Group(node.content, node.sourceRange))
    fun visitInlineImage(node: LatexNode.InlineImage): T = visitText(LatexNode.Text(node.alt, node.sourceRange))
    fun visitText(node: LatexNode.Text): T
    fun visitCommand(node: LatexNode.Command): T
    fun visitEnvironment(node: LatexNode.Environment): T
    fun visitProofTree(node: LatexNode.ProofTree): T = visitGroup(LatexNode.Group(node.children(), node.sourceRange))
    fun visitGroup(node: LatexNode.Group): T
    fun visitSuperscript(node: LatexNode.Superscript): T
    fun visitSubscript(node: LatexNode.Subscript): T
    fun visitFraction(node: LatexNode.Fraction): T
    fun visitRoot(node: LatexNode.Root): T
    fun visitMatrix(node: LatexNode.Matrix): T
    fun visitArray(node: LatexNode.Array): T
    fun visitSpace(node: LatexNode.Space): T
    fun visitHSpace(node: LatexNode.HSpace): T
    fun visitNewLine(node: LatexNode.NewLine): T
    fun visitSymbol(node: LatexNode.Symbol): T
    fun visitOperator(node: LatexNode.Operator): T
    fun visitDelimited(node: LatexNode.Delimited): T
    fun visitManualSizedDelimiter(node: LatexNode.ManualSizedDelimiter): T
    fun visitAccent(node: LatexNode.Accent): T
    fun visitTextAccent(node: LatexNode.TextAccent): T
    fun visitExtensibleArrow(node: LatexNode.ExtensibleArrow): T
    fun visitStack(node: LatexNode.Stack): T
    fun visitStyle(node: LatexNode.Style): T
    fun visitMathClass(node: LatexNode.MathClass): T
    fun visitColor(node: LatexNode.Color): T
    fun visitMathChoice(node: LatexNode.MathChoice): T
    fun visitMathStyle(node: LatexNode.MathStyle): T
    fun visitFontSize(node: LatexNode.FontSize): T
    fun visitBigOperator(node: LatexNode.BigOperator): T
    fun visitAligned(node: LatexNode.Aligned): T
    fun visitCases(node: LatexNode.Cases): T
    fun visitSplit(node: LatexNode.Split): T
    fun visitMultline(node: LatexNode.Multline): T
    fun visitEqnarray(node: LatexNode.Eqnarray): T
    fun visitSubequations(node: LatexNode.Subequations): T
    fun visitBinomial(node: LatexNode.Binomial): T
    fun visitTextMode(node: LatexNode.TextMode): T
    fun visitBoxed(node: LatexNode.Boxed): T
    fun visitEnclose(node: LatexNode.Enclose): T
    fun visitPhantom(node: LatexNode.Phantom): T
    fun visitNewCommand(node: LatexNode.NewCommand): T
    fun visitNegation(node: LatexNode.Negation): T
    fun visitTag(node: LatexNode.Tag): T
    fun visitSubstack(node: LatexNode.Substack): T
    fun visitSmash(node: LatexNode.Smash): T
    fun visitVPhantom(node: LatexNode.VPhantom): T
    fun visitHPhantom(node: LatexNode.HPhantom): T
    fun visitLabel(node: LatexNode.Label): T
    fun visitRef(node: LatexNode.Ref): T
    fun visitEqRef(node: LatexNode.EqRef): T
    fun visitSideSet(node: LatexNode.SideSet): T
    fun visitTensor(node: LatexNode.Tensor): T
    fun visitTabular(node: LatexNode.Tabular): T
    fun visitHLine(node: LatexNode.HLine): T
    fun visitCLine(node: LatexNode.CLine): T
    fun visitMulticolumn(node: LatexNode.Multicolumn): T
    fun visitOperatorName(node: LatexNode.OperatorName): T
    fun visitModOperator(node: LatexNode.ModOperator): T
    fun visitInlineMath(node: LatexNode.InlineMath): T
    fun visitDisplayMath(node: LatexNode.DisplayMath): T
    fun visitError(node: LatexNode.Error): T
    fun visitHyperlink(node: LatexNode.Hyperlink): T
    fun visitColorBox(node: LatexNode.ColorBox): T
    fun visitPrescript(node: LatexNode.Prescript): T
    fun visitMathLap(node: LatexNode.MathLap): T
    fun visitLayout(node: LatexNode.Layout): T
    fun visitNewEnvironment(node: LatexNode.NewEnvironment): T
    fun visitSectionHeading(node: LatexNode.SectionHeading): T
    fun visitTextDirection(node: LatexNode.TextDirection): T
}

/** Optional CD dispatch without adding methods to the original visitor interface. */
interface CommutativeDiagramVisitor<T> : LatexVisitor<T> {
    fun visitCommutativeDiagram(node: LatexNode.CommutativeDiagram): T
    fun visitDiagramConnector(node: LatexNode.DiagramConnector): T
}
