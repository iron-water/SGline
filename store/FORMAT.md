# SGline 页面日志 SGP v1

每页原稿为 `pages/NNN.sgp`。文件按提交顺序保存完整 `Edit`，一帧对应一次编辑事务。擦除、替换、撤销和倒带后的编辑均追加新帧。按顺序应用 `Edit` 才能得到当前页面。原稿由 SGline 的单个应用进程写入，同一进程内的 `PageLog` 实例串行访问同一文件。`append()` 在同步文件后返回。

## 文件与帧

文件以 8 字节 `53 47 50 31 0D 0A 1A 0A`（`SGP1\r\n\x1a\n`）开头，其后是零帧或多帧。固定宽度数值全部为小端。

| 顺序 | 类型 | 含义 |
| --- | --- | --- |
| 1 | `u32` | 负载的字节数 `n`，范围为 1 至 67,108,864 |
| 2 | `u32` | `n XOR 0xffffffff` |
| 3 | `n` 字节 | 一条 `Edit` |
| 4 | `u32` | 仅对负载计算的 CRC-32/ISO-HDLC（Python `zlib.crc32`、Java `CRC32`） |

空文件表示空页。若首次落盘只留下文件签名的严格前缀，应用将文件恢复为空。已有签名的文件遇到短帧头、有效帧头声明的数据超出文件尾，或恰好止于文件尾且 CRC 不匹配的帧，应用会截断至该帧的起点并同步文件。未知签名、完整帧头的长度校验失败、非末帧 CRC 错误、通过 CRC 但无法解码的负载均报错，保留原文件。外部工具只读；它可以报告残尾并读取完整前缀。

## 负载类型

| 类型 | 字节规则 |
| --- | --- |
| `i32`, `i64`, `u32` | 32 或 64 位整数，带符号整数用二补数 |
| `f32` | IEEE 754 binary32 位模式 |
| `u8` | 一个无符号字节 |
| `bool` | `u8`，`0` 为假，`1` 为真 |
| `varuint` | 32 位无符号 LEB128，低 7 位先行，续位为 `0x80`，按最短表示编码 |
| `string` | `varuint` 字节长度，接标准 UTF-8 字节 |
| `vector<T>` | `varuint` 元素个数，接顺序排列的元素 |
| `optional<T>` | `bool`，为 `1` 时紧接一个 `T` |

下表各字段均按列出的顺序写入，无对齐填充。读取一条负载时应恰好用完全部字节。

| 类型 | 字段顺序 |
| --- | --- |
| `Edit` | `action:string`, `time:i64`, `put:vector<Item>`, `remove:vector<string>`, `answer:optional<QA>` |
| `Item` | `tag:u8`（`1` 正文笔迹，`2` 对象，`3` 纸缝笔迹），`id:string`, `author:u8`, `side:u8`, `qa:string`, `kept:bool`，接对应主体 |
| 正文笔迹主体（`tag=1`） | `started:i64`, `tool:u8`, `color:i32`, `width:f32`, `line:string`, `points:vector<Point>` |
| 纸缝笔迹主体（`tag=3`） | `started:i64`, `tool:u8`, `color:i32`, `width:f32`, `line:string`, `seam:f32`, `folded:bool`, `points:vector<Point>` |
| 对象主体 | `kind:string`, `left:f32`, `top:f32`, `right:f32`, `bottom:f32`, `body:string`, `seam:optional<f32>`, `folded:bool`, `source:string` |
| `Point` | `x:varuint`, `y:varuint`, `pressure:varuint`, `tilt:varuint`, `ms:varuint`，均按下文差分规则写入 |
| `QA` | `id:string`, `target:string`, `calls:string` |

- `author` 取 `0`（USER）或 `1`（AI）。`side` 取 `0`（FRONT）或 `1`（BACK）。`tool` 按 `0` PEN、`1` HIGHLIGHTER、`2` ERASER、`3` LASSO、`4` PAN、`5` PARTIAL 编码。`color` 的 32 位按 ARGB 解释。
- `time` 和 `started` 使用 Unix 毫秒，点的 `ms` 是相对本笔起点的有符号 32 位毫秒值。每笔至少有一个点。笔迹外框由点与笔宽重建。
- 一笔开始时，前一点的四个 `f32` 位模式及 `ms` 都为零。每个点的四个浮点值分别将当前 binary32 原始位模式与前值异或，结果作为 `varuint`。`ms` 先取 `delta = current - previous`（32 位二补数回绕），再 ZigZag 编码为 `((delta << 1) XOR (delta >> 31)) & 0xffffffff`，其中右移有符号。读回时逆运算，并将还原后的五个值作为下一点的前值。坐标、压力和倾斜均无量化。
- 回放时，从当前场景移除 `remove` 中及 `put` 中同编号的项，再把 `put` 按原序加入末尾。`answer` 存在时追加至问答历史。原稿含背面草稿和临时内容。对外 JSON 只导出当前场景里 `side=FRONT` 且 `kept=true` 的项，完整历史和问答保留在本地原稿。

## 纸缝坐标与兼容性

- `tag=3` 的 `seam` 是正文上的纸缝锚点，必须满足 `0 < seam < 842`。其 4 个字节后直接写 1 字节 `folded`。锚点必填，不带 `optional` 存在位。`tag=1` 仍按原字段解码，等价于 `seam=null`、`folded=false`。`tag=2` 的 `seam` 仍采用可选格式。
- 同一页同一面上，纸缝笔迹与对象共用锚点。存储的纵坐标等于锚点加上缝内纵坐标，可以超过 842 pt。其他纸缝的展开高度、当前纸缝的滚动量及缩放均不写入原稿。`folded=true` 只表示收起，公开导出仍按 `side` 和 `kept` 筛选。Python JSON 保留旧正文笔迹字段集合，纸缝笔迹额外包含 `seam` 和 `folded`。
- SGP1 与 SGS1 的文件签名、帧结构、原 `tag=1/2` 字节布局保持不变。新版可直接打开旧页并追加编辑，无需改写已有帧。旧客户端仅识别 `tag=1/2`，读取包含完整有效 `tag=3` 的编辑历史会报错。遇到通过 CRC 的未知项必须保留原文件并停止解码，禁止当作残尾截断、跳过或继续追加。含新标签的页请使用支持纸缝笔迹的版本打开。即使后续撤销或删除了该笔，原始历史帧仍保留新标签。

## 快照

应用可在原稿旁发布本地快照 `NNN.sgp.snapshot`，用于加载当前场景。文件签名为 `53 47 53 31 0D 0A 1A 0A`（`SGS1\r\n\x1a\n`），后接恰好一帧，沿用 SGP 帧结构。负载依次为 `logEnd:i64`, `logDigest:32` 字节, `items:vector<Item>`, `answers:vector<QA>`。`logEnd` 是写快照时原稿最后一个完整帧之后的字节偏移，`logDigest` 是原稿 `[0, logEnd)` 字节范围的 SHA-256 原始摘要，含文件签名。只有摘要匹配且偏移落在帧边界才采用快照，再从该偏移按序应用后续帧。快照缺失、损坏或不匹配时由原稿重建。应用先同步同目录临时文件，再原子替换快照。

`PageLog.read()` 返回可供撤销和倒带的完整编辑序列。只需当前场景时可用 `PageLog.readPage()`。页面预览图由调用方生成和保存。
