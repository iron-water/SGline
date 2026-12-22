# tools/checks

**独立的 SGP v1 验证器与回归用例**（Python，纯标准库，3.10+）。
按 `store/FORMAT.md` 从零解码，读 `tools/sgp` 的产物与 `out/paper/*.sgp`、`out/stress/*` 做断言；
只读本机证据，不联网、不写 `out/`、不造数据，也不触碰 `scripts/` 与模拟器。

- 位置：仓库内 `tools/checks`，只读同仓的 `tools/sgp`、`out/paper`、`out/stress`。
- **独立性**：`sgpcheck/wire.py` 不 import `tools/sgp`，两者只通过磁盘字节与黑盒 CLI 相遇
  （`sgpcheck/crosscheck.py` 跑 `tools/sgp/run.py verify` 与 `export --local`，逐字段比对
  报告、每帧 action/time/put/remove/answer、场景项顺序与问答）。
- 本目录不产生任何生成物：回归测试全部写在系统临时目录。

## 运行

```powershell
# 独立校验任意 .sgp（可多个）
python tools/checks/run.py verify out/paper/paper.sgp
python tools/checks/run.py verify tools/sgp/out/derivation.sgp tools/sgp/out/draft.sgp
python tools/checks/run.py verify out/paper/ink.sgp --strict --json

# out/paper 页面日志证据
python tools/checks/run.py paper

# 20 次强关压力证据 out/stress/after-20.sgp + force-stop.json
python tools/checks/run.py stress

# 自测（等价于 python -m unittest discover -s tools/checks/tests -t tools/checks）
python tools/checks/run.py selftest
```

选项：`--json` 输出 `sgp-checks/1` 信封；`--no-cross-check` 跳过与 `tools/sgp` 的交叉核对
（`tools/sgp/run.py` 不存在时自动降级为警告）；`verify --strict` 把残尾/重复帧也当失败。

## 退出码

| 码 | 含义 |
| --- | --- |
| 0 | 全部通过 |
| 1 | 读文件失败（`verify` 目标不存在） |
| 2 | 格式错误（未知签名、长度校验失败、非末帧 CRC 错、CRC 通过但负载不可解码） |
| 3 | 断言失败 |
| 4 | 证据缺失（例如 `after-20.sgp` 尚未产出 → `PENDING`，**不算通过**） |

## 断言内容

**通用 spec**（`verify` / `paper` / `stress` 共用，来自 `store/FORMAT.md`）

- 文件签名 `SGP1\r\n\x1a\n`；帧 `u32 n` + `u32 ~n` + `n` 字节负载 + `u32 CRC-32`；`n ∈ 1..67,108,864`。
- 帧首尾相接铺满文件（首帧从字节 8 开始，`good_bytes` 等于末帧末尾）；负载必须恰好用尽。
- 严格最小 varuint（≤5 字节、末组 ≤0x0f、无多余零组）、bool 仅 0/1、UTF-8 严格解码、枚举取值合法、每笔至少一点。
- **规范重编码**：解码后再编码必须与原始负载逐字节相同（证明字段读尽且编码最小）。
- **帧唯一**：各帧负载 SHA-256 与 CRC 两两不同（`paper`/`stress` 下为硬失败，`verify` 默认仅警告）。
- `Edit.time` 不回退（警告）。
- 残尾规则：空文件 = 空页；签名严格前缀；短帧头 / 声明数据越过文件尾 / 末帧 CRC 不符 → 可截断残尾并保留完整前缀；未知签名 / 长度校验失败 / 非末帧 CRC 错 / 负载不可解码 → 格式错误。

**out/paper（页面日志证据）**

- `ink.sgp` 2 帧、`paper.sgp` 8 帧、`reopened.sgp` 9 帧，动作序列
  `ink,ink` / `+answer×3,keep,fold,insert` / `+ink`；三份文件**逐字节前缀链**（只追加）。
- 场景与历史计数（项/笔/对象/作者/正反面/kept/临时/可导出/问答）。
- 两笔 USER 正面笔迹（PEN、非绿、同稳定行 id）；3 条问答：QA id `Q1:c0..c2`、目标 = 题目的行 id、
  `apply` 效果的 `id`/`name`/`arguments` 与落纸项互相对应（`mark` 落成 AI 绿笔迹；`write` 的
  `text`/`near` 与对象 body/目标一致；≤48 字留在旁边、>48 字进纸缝 `seam`）。
- 临时回答 `kept=false` → `keep` 帧**同 id** 重新 put 且只改 `kept=true` → `fold` 帧只把纸缝项折起 →
  `insert` 帧插入 USER 公式对象。
- **绿色只属 AI**（笔迹颜色绿 ⇒ 作者 AI，且 AI 笔迹为绿）；背面笔迹只出现在 `reopened`，
  且不在可导出集（正面 + kept）。

**out/stress（`after-20.sgp` + `force-stop.json`）**

- **恰好 20 笔用户已完成笔迹**：20 帧、每帧恰一笔 USER 正面 PEN 笔迹（kept、无 qa、无 remove、无问答）；
  场景里没有 AI 笔迹、没有对象、没有背面、没有临时项、没有问答；历史 20 条、20 个 put。
- **无残尾**：`status=ok`、`tail_bytes=0`、`good_bytes` = 文件字节数。
- **每帧唯一**：负载 SHA-256、CRC、笔迹 id、起点 `started`、外框两两不同；一笔至少一点（首点 ms=0 与严格递增为警告）。
- **关联 `force-stop.json`**：20 条、`round` 1..20 顺序、`prefix`/`reopened` 全为 `true`；
  每轮 `bytes` **恰等于第 i 帧末尾**（故每轮恰追加一帧）、严格递增、末轮等于文件字节数。
- 与 `tools/sgp verify` 的 status/bytes/frames/sha256/history/scene 完全一致。

## 证据边界

- 只读本机文件；缺文件即退出码 4 并打印 `PENDING`，**绝不把未运行或缺失的证据报成通过**。
- 未实际运行过的验证不报通过；`--no-cross-check` 或缺 `tools/sgp` 时会在输出中标注。

## 目录

| 路径 | 内容 |
| --- | --- |
| `run.py` | 入口（把本目录加入 `sys.path`） |
| `sgpcheck/wire.py` | 独立 SGP v1 解码、规范重编码、残尾判定 |
| `sgpcheck/replay.py` | 回放（put/remove/answer）、场景与历史计数、绿色判定 |
| `sgpcheck/checks.py` | `Finding`/`Report` 与通用 spec 断言 |
| `sgpcheck/evidence.py` | `out/paper` 证据断言 |
| `sgpcheck/stress.py` | `after-20.sgp` 与 `force-stop.json` 关联断言 |
| `sgpcheck/crosscheck.py` | 与 `tools/sgp` 的黑盒交叉核对 |
| `sgpcheck/cli.py` | 命令行与退出码 |
| `tests/` | 回归：手算字节向量、真实 Kotlin 写出样本（162 字节）、容器/负载负例、回放、证据与压力变异、CLI、实测交叉 |
