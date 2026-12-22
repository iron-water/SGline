# KaTeX 字形指标

`MathFonts.metrics(font, codePoint)` 按字体名和完整 Unicode 码点查询。字体名取自 `math/src/main/assets/sgmath/fonts/KaTeX_<font>.ttf`。仅返回该字体实际映射的字形，未知字体和缺字均返回 `null`。调用方自行选择替代字体。

`FontData.kt` 保存按码点排序的整数行，每行依次为码点、前进宽度、基线上方高度、基线下方深度、斜体修正。四个指标均以十万分之一 em 存储。宽度不含斜体修正，垂直距离保留符号。例如 `Main-Regular` 的等号深度为 −0.13313 em。每个字体首次使用时独立初始化，后续查表复用不可变对象。运行时只依赖 Kotlin 标准库。

## 数据和许可

- 官方 npm 包 `katex@0.16.44` 提供 `src/fontMetricsData.js`。`src/fontMetrics.ts` 的 `getCharacterMetrics` 定义了原数组顺序 `depth, height, italic, skew, width`。本接口不返回 `skew`。完整 MIT 许可保存在 [KaTeX-MIT.txt](KaTeX-MIT.txt) 和生成文件头部，分发时请随附。
- 仓库 19 个 TTF 与同版本 `dist/fonts` 逐字节一致。字体署名及完整 SIL OFL 1.1 见 [KaTeX-fonts-NOTICE.txt](../../math/src/main/assets/sgmath/licenses/KaTeX-fonts-NOTICE.txt) 和 [SIL-OFL-1.1.txt](../../math/src/main/assets/sgmath/licenses/SIL-OFL-1.1.txt)。
- 2,167 个字体与码点组合中，2,035 项有官方 TeX 指标。其余 132 项取自字体本身，包含 `Fraktur-Bold` 全部 92 项。用 `hmtx` 的前进宽度和 `glyf` 的 `yMax`、`−yMin` 除以 `head.unitsPerEm`，空轮廓高度和深度为零。这些补充项没有 TeX 斜体修正，按零处理。
- `Typewriter-Regular` 的 U+0302、U+0303、U+0308 在官方指标表中存在，但该 TTF 的 `cmap` 未映射，故查询返回 `null`。

## 离线复现

从仓库根使用 Python 3.9 以上版本和已解包的官方 npm 包。将下面的 `path/to/katex` 换成包含 `package.json` 的本机目录。第一条命令生成表和许可，第二条只读校验。日常构建直接使用已生成的 Kotlin 文件。

```sh
python tools/math-fonts/generate.py path/to/katex
python tools/math-fonts/generate.py --check path/to/katex
```

脚本只使用 Python 标准库，验证包版本、官方数据及许可的 SHA-256 和 19 份字体内容。它只解析这些字体使用的短 `loca` 和 Windows Unicode BMP `cmap` 格式 4。脚本不执行包内 JavaScript，不联网。
