# SGline formula engine

SGline forks [huarangmeng/latex](https://github.com/huarangmeng/latex) at `release-1.9.1` (`d13302c37551d374fbc559cd20149c5ad876fab1`, MIT). The base, parser and renderer live in `src/main/kotlin/com/hrm/latex/`. The SGline adapter in `src/main/kotlin/sgline/math/` connects the Kotlin layout tree to Android Canvas. The JVM runs the same parser, font metrics and layout code. Android provides system glyphs for missing characters. The fork omits upstream UI, preview, editor, OpenType and other platform modules.

## API

### `sgline.math.FormulaEngine`

- `FormulaEngine(context)` on Android. Host tests construct `FormulaEngine()` without an Android context.
- `layout(latex: String, size: Float): Formula` parses and lays out one display-style formula in a single pass.
- `stream(size: Float, lineGapEm: Float = .2f): FormulaStream` returns a stream for independent rows.

### `Formula`

- `width` and `height` are in page units (pt).
- `parts: Map<String, sgline.scene.Box>` gives boxes relative to the formula's top left.
- `sourceRanges: Map<String, SourceRange>` uses the same keys and gives half-open UTF-16 ranges into the original LaTeX (`start`, `endExclusive`). Group arguments include their braces. An explicit `\htmlId{key}{...}` range points at the content.
- `draw(canvas, x, y, color)` places the formula at that origin. Ordinary ink follows the passed color. Explicit TeX colors keep their assigned values.

Subexpressions receive automatic keys `n1`, `n2`, … in placement order, plus role names `num`, `den`, `radicand`, `index`, `sup`, `sub`, `upper` and `lower` for big operators, and `r1c1`-style cells for matrices and commutative diagrams. Repeated roles get numeric suffixes such as `den2` or `r1c1_2`. An explicit ID starts with an ASCII letter or underscore and continues with up to 254 ASCII letters, digits, underscores or hyphens. Explicit keys win a collision. Drawing, hit testing and AI marks use the same placements.

## Streaming rows

`engine.stream(size, lineGapEm)` returns a `FormulaStream`. Call `update(lines, allowIncompleteLastLine = false)` with the current ordered list of independent LaTeX expressions to get a `FormulaFrame(formula, pendingTail)`.

- Rows with unchanged source keep their prepared layout across edits and reordering.
- The frame wraps a `Formula` with left-aligned rows and row-scoped keys such as `line2.den`.
- Its `sourceRanges` index `lines.joinToString("\n")`.
- Blank rows reserve one em.
- Pass `allowIncompleteLastLine = true` while receiving the last row. A failed final row leaves the rendered prefix available and sets `pendingTail`. The default strict call throws `IllegalArgumentException` for an unfinished row.
- The input limit is 65,536 UTF-16 code units per expression or stream update. Invalid input throws `IllegalArgumentException`.

Use `layout` for a single TeX expression whose environment, macro scope or alignment spans multiple input lines.

## Layout model

`LatexMeasurer` records positions in em relative to the top left. The baseline increases downwards. `Typesetter` traverses the final placements once to collect both geometry and ink. `FormulaEngine` indexes normalized display layouts by source with a 4 MiB estimated cost limit. Resizing reuses the normalized layout and prepared glyphs. The last scaled `Formula` for a source can be reused directly. Color is applied at draw time. The app prepares formulas away from pen input and uses the same page transform for drawing, hit testing, highlighting and AI circles.

## Assets and fonts

- `src/main/assets/sgmath/fonts/` contains the 19 KaTeX TrueType faces used by the renderer. They match the official KaTeX 0.16.44 `dist/fonts` byte-for-byte. The generator verifies every file.
- The font table in [FontData.kt](src/main/kotlin/com/hrm/latex/renderer/font/FontData.kt) is built from the official KaTeX 0.16.44 package (`src/fontMetricsData.js`) and the bundled faces. Version and digests are pinned in the generator.
- Run `python tools/math-fonts/generate.py <katex-package>` to rebuild the table or append `--check` to [verify it without writing](../tools/math-fonts/README.md).
- The `src/main/assets/sgmath/licenses/` directory includes [huarangmeng-latex-MIT.txt](src/main/assets/sgmath/licenses/huarangmeng-latex-MIT.txt) (upstream MIT), [KaTeX-fonts-NOTICE.txt](src/main/assets/sgmath/licenses/KaTeX-fonts-NOTICE.txt), [SIL-OFL-1.1.txt](src/main/assets/sgmath/licenses/SIL-OFL-1.1.txt) and the additional KaTeX MIT notice at [KaTeX-MIT.txt](src/main/assets/sgmath/licenses/KaTeX-MIT.txt) (also kept at `tools/math-fonts/KaTeX-MIT.txt`).
- Unsupported characters use measured Android system fallback glyphs.

## Layout comparison

See [the comparison guide](../tools/layout_compare/README.md) for local KaTeX reference measurements. The [190 samples](src/test/resources/formulas.tsv) are a curated regression set. Geometry checks cover outer width and height in em. They do not establish pixel equivalence or recognition accuracy.

## Tests

- JVM tests in `src/test` check geometry, part stability and UTF-16 source ranges for every row. Line-cache tests cover row reuse, reordering, pending tails and failure recovery.
- Android instrumentation in `src/androidTest` checks drawing, caller ink, explicit colors, system glyphs, part scaling, line stacking and incomplete tails.

Run `./gradlew.bat --offline --no-daemon :math:testDebugUnitTest :math:assembleDebugAndroidTest` from the repository root. The test runner writes `geometry.tsv`, `benchmark.txt` and raw nanosecond samples under `math/build/reports/formula/`. The host benchmark measures the uncached three-line parser, layout and region collection separately from cached lookups. Both use 50 warmups and 1,000 samples. The Android benchmark additionally measures layout with Canvas drawing and cached drawing. The runner records the 500th and 950th sorted observations. Debug instrumentation timings depend on emulator scheduling and ART compilation.

## License

The forked source keeps the upstream MIT license, Copyright (c) 2026 huarangmeng. The full text is kept at [LICENSE-latex.txt](LICENSE-latex.txt) in this module and at [src/main/assets/sgmath/licenses/huarangmeng-latex-MIT.txt](src/main/assets/sgmath/licenses/huarangmeng-latex-MIT.txt) for the packaged app.

```text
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
```
