# SGline Android math

`FormulaEngine(context).layout(latex, size)` lays out a display formula in page units. `Formula.width` and `height` describe the whole layout. `parts` gives rectangles relative to the formula’s top left. `sourceRanges` uses the same keys and gives half-open UTF-16 ranges into the original LaTeX. `Formula.draw(canvas, x, y, color)` places the formula at that origin. Ordinary ink uses `color` and explicit TeX colors keep their assigned values.

`num`, `den`, `sup`, `sub`, `radicand`, `index`, `upper`, `lower` and `r1c1` are automatic aliases. Repeated aliases get numeric suffixes such as `den2` or `r1c1_2`. Placed source regions have numbered `n1`, `n2`, … keys. `\htmlId{key}{…}` names a visible range without adding a TeX group. Keys allow ASCII letters, underscores, digits and hyphens and begin with a letter or underscore. The first placed explicit key wins a collision. The original byte offsets of substituted arguments are preserved. Literal macro expansions point to the call site. Names and their coordinates are recomputed from the LaTeX on layout.

## Streaming rows

Create a `FormulaStream` with `engine.stream(size, lineGapEm)` and call `update(lines)` with the current ordered list of independent LaTeX expressions. A row with unchanged source retains its prepared drawing even after reordering. The frame wraps a `Formula` with left-aligned rows and row-scoped keys such as `line2.den`. Its ranges index `lines.joinToString("\n")`. Blank rows reserve one em.

Pass `allowIncompleteLastLine = true` while receiving the last row. An incomplete last row leaves the rendered prefix available and sets `FormulaFrame.pendingTail`. Use the default strict call for the final result. Use `layout` for a single TeX expression whose environment, macro scope or alignment spans multiple input lines.

## Native and asset integration

- Build the `sg_math` `cdylib` from `native/Cargo.toml` for each Android ABI. Its name is `libsg_math.so`. Android Gradle packages it under `jniLibs/<abi>/`.
- `src/main/assets/sgmath/fonts/` contains the 19 KaTeX TrueType fonts indexed by the binary format. Font and source license files ship under `src/main/assets/sgmath/licenses/`. Unsupported characters use measured Android system fallback glyphs.
- JNI sends versioned `SGM1` data in a direct `ByteBuffer`. It begins with four magic bytes, `f32 width,height`, and `u32 commandCount,partCount`, all little-endian. Commands contain `u8 kind,flags` and `u32 ARGB`, followed by their payload. Parts contain `u8 keyLength`, ASCII key bytes, `u32 start,endExclusive`, and four `f32` coordinates. Geometry is in em until Android applies the requested size. The drawing plan owns its copied geometry and the direct buffer is released as soon as decoding ends.

## Upstream and regression tests

The vendored source is from RaTeX 0.1.16 at commit `e907689a9be2d2bcf49f67207bc6f21232318b04`. It includes the five parser and layout packages, their applicable tests, the original KaTeX layout comparator, and the necessary typefaces. The Android renderer uses the native display list. The chemistry extension and upstream platform renderers are omitted.

From the repository root, run the original KaTeX dimension assertions and the Rust source-geometry tests with `cargo test --manifest-path math/native/Cargo.toml --workspace --locked`. The hosted Node comparator lives in `math/native/tools/layout_compare/`. The Android instrumentation tests in `src/androidTest` exercise buffer decoding, drawing and source coordinates with the native library.

For host timings run `cargo run --manifest-path math/native/Cargo.toml --locked --release --example three_lines`. The [fixture](native/examples/three_lines.rs) measures the total time to parse, lay out and encode all three rows from scratch. It reports nearest-rank median and 95th percentile in nanoseconds over 1,000 iterations after 50 warm-ups. JNI, Android drawing and display latency are outside that measurement.
