# 用 KaTeX 对照 SGline 公式

从仓库根目录运行。使用本地 Node.js（需支持 `fetch` 和 `WebSocket`）、Chrome 或 Edge，以及官方 `katex@0.16.44` 包。脚本使用本地浏览器临时目录和回环端口。它从 `tools/layout_compare/node_modules/katex`、仓库根的 `node_modules/katex` 或已有的包缓存读取文件。已有安装也可以通过 `--katex <包目录>` 指定，浏览器可用 `--chrome <可执行文件>` 指定。`--probe` 检查依赖。

```powershell
. ./scripts/android-env.ps1
./gradlew.bat --offline --no-daemon :math:testDebugUnitTest
node tools/layout_compare/run.mjs --geometry math/build/reports/formula/geometry.tsv --em 44 --out out/latex-verify/katex
```

`math/src/test/resources/formulas.tsv` 每行第一列为公式，其他列为 JVM 验证的子项原文。`FormulaBenchmarkTest` 按相同行序导出无表头的 `widthEm<TAB>heightEm`。脚本在浏览器字体就绪后测量显示样式下 `.base` 的联合宽度，并从 `.strut` 算出基线上、下的距离。仅为语料中的安全 `\htmlId` 开启 KaTeX 对该命令的信任。默认读取 `math/build/reports/formula/geometry.tsv`。缺少几何数据或行数不匹配会报错。`--geometry none` 可以单独生成参照图。`--limit 12` 只跑前十二条。`--no-preview` 只写数值。

`compare.tsv` 和 `summary.json` 保留每一行的结果与偏差。`report.md` 汇总异常行。`preview/`、`sheet.png` 和 `index.html` 提供 KaTeX 参照图。默认容差为宽高各 0.05 em，差值为 SGline 减 KaTeX。请同时检查行数、未支持项、缺失项与偏差项。退出码 0 表示已产生报告，有偏差的行仍会写入报告。退出码 2 表示运行条件或输入有误。

Android 侧的 `FormulaCanvasTest` 使用相同的 190 条数学样板检查实际墨迹，并以 44 px 绘制前 12 条。`scripts/emulator.ps1 -Mode formula` 会保存 `formula-sheet.png`、应用离线回放的 `formula-circle.png` 和 `formula-timing.tsv`。`-Mode all` 同时运行其他设备验收。对照图用于目检，宽高指标不评价每个符号的形状或手写识别能力。
