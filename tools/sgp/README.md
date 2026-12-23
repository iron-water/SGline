# tools/sgp

A-tools 的 Python 工具：按 `store/FORMAT.md`（SGP v1）生成**合成手写笔迹样本**（`.sgp`）、
导出 JSON，以及只读校验/残尾报告，并附自动测试。只写本目录，不提交生成物（`out/` 已忽略）。

- 规范来源：`store/FORMAT.md`；与 `store/src/main/kotlin/sgline/store/PageCodec.kt`、
  `PageLog.kt` 的字节编码、字段顺序、回放语义和残尾判定一致。
- 对已有 `.sgp` **只读**（`export` / `verify`）；只有 `generate` 在输出目录创建新文件。
- 纯标准库，Python 3.10+。

## 运行

```powershell
# 生成全部样本到 tools/sgp/out/（.sgp + 公开 JSON + manifest.json）
python tools/sgp/run.py generate
python tools/sgp/run.py generate --out tools/sgp/out --seed 20261222 --preset derivation --preset draft

# 导出 JSON（默认公开导出；--local 才带历史/背面/临时/问答，仅本地调试）
python tools/sgp/run.py export tools/sgp/out/derivation.sgp
python tools/sgp/run.py export page.sgp --out page.json
python tools/sgp/run.py export page.sgp --local

# 只读校验 + 残尾报告（JSON）
python tools/sgp/run.py verify tools/sgp/out/derivation.sgp
```

也可在 `tools/sgp` 目录下用 `python -m sgp ...`（`run.py` 只是把本目录加入 `sys.path`）。

自动测试：

```powershell
python -m unittest discover -s tools/sgp/tests -t tools/sgp
```

## 目录

| 路径 | 内容 |
| --- | --- |
| `sgp/scene.py` | `Scene.kt` 的 Python 镜像（`Pt/Box/Brush/Stroke/Obj/QA/Edit/Page/replay`，Float 归一为 binary32）及 JSON 编解码 |
| `sgp/format.py` | SGP v1 帧与 `Edit` 负载编解码（LEB128、点差分、ZigZag ms、CRC-32）与只读扫描/残尾分类 |
| `sgp/synth.py` | 合成手写（单线矢量大/小写、数字、数学符号）、圆/箭头/下划线/勾/叉/涂写/荧光笔与 4 个预设页 |
| `sgp/export.py` | 公开/本地 JSON 导出、`verify` 报告与统计 |
| `sgp/cli.py` | `generate` / `export` / `verify` 命令行 |
| `run.py`，`sgp/__main__.py` | 启动入口 |
| `tests/` | 场景模型、SGP 编解码、合成器、导出、CLI 单测（含真实 Kotlin `PageLog` 写出的正文和纸缝笔迹字节回归） |
| `out/` | `generate` 输出（被 `.gitignore` 忽略，不提交） |

## 合成样本

`generate` 每个 preset 输出 `<name>.sgp`、公开导出 `<name>.json`，并在 `manifest.json` 记录
seed、字节数、SHA-256、帧数、场景计数。同一 seed 逐字节确定；`dense` 约 328 笔 / 4.7k 点。

| preset | 内容 |
| --- | --- |
| `derivation` | 正面手写 `x + 2 = 5`、`x = 5 - 2`、`x = 3`；下划线；用户圈题；AI 深绿圈 + 绿色短答 `5 - 2 = 3`；纸缝长答 `Obj(text, seam=420)`；1 条 QA（`mark`/`write` 操作串） |
| `draft` | 正面 `Notes`、公式对象 `a^2 + b^2 = c^2`、手写 `3^2 + 4^2 = c^2`、`c = 5`、蓝色对勾；一次 `undo` 事务；背面（`side=BACK`）`rough`、`9 + 16 = 25`、`c = 6` + 涂写 + `erase`；正面 AI 临时回答（浅绿 `kept=false`，圈/短答/纸缝对象）；1 条 QA |
| `notes` | `text`/`formula`/`image` 对象、荧光笔、手写 `n1=1.0`/`n2=1.5`、指向公式的箭头；红色错步 `n1=1.5` + 红叉 + 擦除 + 改正；圈题 + AI 保留回答（深绿短答 + 纸缝长答）；第二问临时回答后「留下」：`keep` 事务用同 id 替换为深绿 `kept=true`；2 条 QA |
| `dense` | 两栏 28 行手写 + 2 条荧光笔 + 2 处涂写，约 328 笔，用于加载/重绘压力测试 |

约定：

- 页面坐标 595×842 pt；所有点落在页内；压力 `[0.05, 1.0]`、倾斜 `[-1, 1]`；
  一笔内 `ms` 首点为 0 且严格递增；`Edit.time` 随事务不减。
- 笔迹只保存 `PEN` / `HIGHLIGHTER`（橡皮、套索是 `Edit` 的 `remove`，不存成墨迹）。
- 墨色：黑 `#ff232323`、蓝 `#ff1d4ed8`、红 `#ffc62828`、荧光黄 `#66ffc83d`、
  AI 深绿 `#ff2e7d32`、AI 临时浅绿 `#ff66bb6a`；绿色只属于 AI。
- 手写字形覆盖：拉丁大小写、数字 `0-9`、空白，以及
  `+ - = × ÷ ( ) [ ] { } . , : ; ? ! / \ | < > ≤ ≥ ≠ ≈ ± → ← ∞ √ ∫ ∑ π θ α β γ Δ ° ^ _ * ' "` 与
  常见 Unicode 别名（`− – — ’ ‘ “ ”`）；`supported_chars()` 返回可写字符。中文只出现在对象 `body` 中。
- 样本里的 `line`（稳定行 id）只在手写文本行上赋值；圈、箭头、下划线、荧光笔与 AI 笔迹为 `""`。
- `QA.calls` 是 JSON 数组字符串（`name`/`arguments`），`QA.target` 指向现存 item id。

## JSON 导出

默认 `export` 对外（`scope: "export"`），严格按 `FORMAT.md`：只含当前场景里 `side=FRONT`
且 `kept=true` 的项；背面草稿、临时回答、编辑历史和问答都留在本地原稿，不出现在对外 JSON。

```json
{
  "format": "sgp-export/1",
  "scope": "export",
  "width": 595.0,
  "height": 842.0,
  "items": [
    {
      "type": "stroke", "id": "s0001",
      "box": {"left": 66.155, "top": 156.185, "right": 73.305, "bottom": 168.135},
      "author": "USER", "side": "FRONT", "qa": "", "kept": true,
      "points": [
        {"x": 66.78, "y": 156.81, "pressure": 0.53, "tilt": 0.26, "ms": 0},
        {"x": 67.61, "y": 158.15, "pressure": 0.64, "tilt": 0.31, "ms": 13}
      ],
      "brush": {"tool": "PEN", "color": "#ff232323", "width": 1.25},
      "started": 1797930000000,
      "line": "l0001"
    },
    {
      "type": "obj", "id": "o0001", "kind": "text",
      "box": {"left": 64.0, "top": 420.0, "right": 500.0, "bottom": 476.0},
      "body": "……", "author": "AI", "side": "FRONT", "qa": "a0001", "kept": true,
      "seam": 420.0, "folded": false, "source": ""
    }
  ]
}
```

- 字段与 `Scene.kt` 同名，`type` 仅为 JSON 判别用的 `"stroke"` / `"obj"`。
- 正文笔迹（`tag=1`）保留旧 JSON 字段。纸缝笔迹（`tag=3`）额外输出 `seam` 和 `folded`。`seam` 为页面锚点，笔迹纵坐标已包含锚点，可超过 842 pt，不含其他缝的展开高度和滚动量。收起状态不影响公开导出筛选。
- `stroke.box` 由点与笔宽 `width/2` 重建（与 `Scene.kt` 相同）；`obj.box` 原样保存；
  `seam` 为 `null` 或页面 y 坐标；`Obj.body` 按 `kind` 是纯文本、LaTeX、资源文件名或组件 JSON。
- 浮点输出为能往返同一 binary32 的最短十进制；`color` 为小写 `#aarrggbb`；枚举用名字
  （`PEN/HIGHLIGHTER/ERASER/LASSO/PAN/PARTIAL`、`USER/AI`、`FRONT/BACK`）。
- `export --local`（`scope: "local"`，仅本地调试）额外包含：
  `edits: [{action, time, put, remove, answer}]`（完整历史，顺序即 `.sgp` 帧序）与
  `page: {items: [...全部项，含背面与临时...], answers: [...]}`。**该导出禁止对外流出。**

## `verify` 与残尾规则

`verify <file.sgp>` 只读，输出 `sgp-verify/1` JSON，退出码：`0` 文件可读（含残尾）、
`1` 读文件失败、`2` 格式错误（不读取、不改动原文件）。报告含 `status`
（`empty` / `signature_prefix` / `ok` / `tail`）、`bytes` / `good_bytes` / `tail_bytes`、
`frames`、`history` 与 `scene` 计数、`sha256`；有残尾时附 `tail: {offset, bytes, reason}`。

行为与 `FORMAT.md` 一致：

- 空文件 = 空页；1–7 字节且是 8 字节签名 `SGP1\r\n\x1a\n` 的严格前缀 = 按空页报告并标残尾。
- 短帧头、有效帧头声明的数据超出文件尾、恰好止于文件尾且 CRC 不匹配的末帧 → 截断式残尾：
  报告并仍返回完整前缀的全部帧。
- 未知签名、完整帧头的长度校验失败（`n XOR 0xffffffff` 不符或 `n` 超出 1..67,108,864）、
  非末帧 CRC 错误、CRC 通过但负载无法解码（含尾部多余字节、非法 varuint/枚举/bool/UTF-8、
  空点笔迹）→ 格式错误。
- 点的四个 f32 位模式与 `ms` 差分严格按 `FORMAT.md`：首位前值全零、异或后 `varuint`、
  `ms` 用 32 位二补数回绕差值再 ZigZag；读回逐点还原并作为下一点前值。
- `tests/test_kotlin_golden.py` 内嵌一份由真实 Kotlin `PageLog` 写出的默认 `Brush()` 笔迹 +
  默认 `Obj` 文件（162 字节），锁定 Python 解码、逐字节重编码与公开 JSON 字段一致。

快照 `NNN.sgp.snapshot`（`SGS1` 签名）是 app 的本地加载加速（`logEnd` + 32 字节 SHA-256 +
场景），本工具不读取、不生成快照；`.sgp` 原稿始终是唯一真相。
