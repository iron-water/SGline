# Starry 协议 v1（F 阶段接入）

> 纯 JS、无 UI、无宿主依赖。同一份 `starry.js` 跑在 SGline 的 QuickJS、Obsidian 外挂、MCP 服务与 Node 测试里。
> 文件所有权：`ai/src/main/assets/starry/` 与 `tools/starry/`（C-starry）。

## 1. 一句话

**原始记录（只增不改）＋ 操作记录（只追加，每条能撤回）→ `rebuild` 算出知识；`ways` 倒着查定理；`remember` 给 AI 背景。**
知识不是存出来的：删掉重建，结果一样（顺序无关、重复送达无关、多装置离线合并一致）。

三条原则（源自蓝图）全部落成硬校验：

1. **命题要写全条件**：`proposition` 必须带 `conds`（数组，可为空＝公理）与 `concl`，缺了整条 op 被拒。
2. **关系要有理由**：关系只能是 `def / cond / proof / case / counter / equiv` 六种之一，必须带 `why` 与 `src`，没有笼统的「相关」。
3. **整批检查后才写入**：AI 产出的 op 先过 `Starry.check(batch, {raw, base})`，`ok` 才追加到操作记录。

## 2. 文件与加载

| 路径 | 内容 |
| --- | --- |
| `ai/src/main/assets/starry/starry.js` | 唯一核心。加载后挂 `globalThis.Starry`；在 Node 里也可 `require()` |
| `ai/src/main/assets/starry/PROTOCOL.md` | 本协议 |
| `ai/src/main/assets/starry/samples/calc.raw.json` | 可复用样本：原始记录（文章段落、手写页、背面草稿、对话） |
| `ai/src/main/assets/starry/samples/calc.ops.json` | 可复用样本：两台装置（`pad` / `pc`）的操作记录，含改错、撤回、合并、拆开、推翻 |
| `ai/src/main/assets/starry/samples/calc.expect.json` | 上述样本的期望结果（回归与回放基线） |
| `tools/starry/test.js` | Node 回归，39 条：`node tools/starry/test.js`（无第三方依赖） |
| `tools/starry/replay.js` | 回放 CLI：`node tools/starry/replay.js [--ops x.json] [--raw y.json] [--ways <目标> --known a,b] [--remember <节点>] [--check]` |

QuickJS 里怎么用：读入 `starry.js` 源码 → `eval`（或 `QuickJs.eval`）→ 用 `Starry.rebuild(...)` 等。
核心不读文件、不联网、不看时钟；时间（`now`）由调用方传，结果与运行环境无关。

## 3. 原始记录（raw，第一层）

只增加，不修改。每台装置写自己的文件（建议 `starry/raw-<device>.jsonl`），合并＝把所有行放进一个数组。

| 字段 | 说明 |
| --- | --- |
| `id` | 稳定唯一编号（`src` / `spot.raw` 引用它） |
| `kind` | `article`（文章段落）/ `page`（手写页）/ `talk`（对话）…（rebuild 只认 `by` 与 `side`，`kind` 留给 UI 与转写流程） |
| `by` | `article`（原文）/ `me`（使用者手写、提问）/ `ai`（AI 说过的话） |
| `side` | `front` / `back`。**`back` 永不沉淀**：不能当 `src`，不能当 `spot.raw` |
| 其他 | `text`（转写，可选）、`file`、`page`、`at`（ms）… 原样保留 |

`rebuild(events, {raw})` 需要把 raw 索引（数组或 `{id: record}` 对象）传进去才能校验「出处存在」与「背面」。不传 raw 时只校验 `src` 非空——**生产链必须传 raw**。

## 4. 操作记录（op，第二层）

只追加，每条都能撤回。每台装置写自己的文件（建议 `starry/ops-<device>.jsonl`）。

### 4.1 公共字段

| 字段 | 说明 |
| --- | --- |
| `id` | 操作编号，永久唯一（建议 `<device>-<seq>`，如 `pc17`）。重复送达到同 id 只认排序后的第一条 |
| `t` | 装置时钟（整数）。**Lamport**：`t = 1 + 本机见过的最大 t`（见过别台文件后取大者） |
| `d` | 装置名（`pad` / `pc` …）。与 `t` 一起决定次序 |
| `by` | `article`（原文）/ `ai`（AI 整理）/ `me`（使用者亲手） |
| `do` | 操作名，见下表 |

**排序：`(t, d, id)` 升序**，与到达顺序无关；同一份日志在任何装置、任何顺序下折叠结果逐字节相同。
生产纪律：op 只能引用「已经见过」的节点 → 被引用者 `t` 必定更小（样本与测试都有这项断言）。

### 4.2 节点 `node`

```json
{"id":"pad3","t":3,"d":"pad","by":"article","do":"node","node":"p-int",
 "kind":"proposition","name":"逐项积分定理",
 "conds":[{"text":"每项连续","of":"c-cont"},{"text":"一致收敛","of":"c-uni"}],
 "concl":"可逐项积分","src":["art-int"]}
```

- 公共必填：`node`（节点 id）、`kind`、`name`、`by`、`src`（**节点本身也是知识句子，没有出处不收**）。
- 各 `kind` 必填：
  - `concept`：`def`（定义）。「定义里用到的其他概念」用 `rel kind=def` 表示。
  - `proposition`：`conds`（数组，元素 `{text, of?}`，`of` 必须是已存在的概念节点 id）、`concl`。
  - `method`：`when`（什么情况用）、`how`（怎么做）。
  - `question`：`ask`（真正想问的）；可选 `plain`（最后让人懂的说法）、`stuck`（卡在哪）、`solved`（是否解决）。
  - `chapter`：`course`（课程）、`order`（数字顺序）。一个概念属于多门课用多个 chapter 节点的关系表达。
- 节点 id 不可重定义；被合并／拆开带走的 id 也不能再当新节点。

### 4.3 说法 `claim`

```json
{"id":"pc1","t":14,"d":"pc","by":"ai","do":"claim","node":"p-int",
 "text":"还需要一致收敛：每项连续且一致收敛才可逐项积分","src":["art-int"],"fixes":"pad8"}
```

- 必填：`node`（已存在的节点，按合并/拆开解析）、`text`（非空）、`by`、`src`（非空）。
- `by:'ai'` 的说法输出 `fact:false`（**AI 的说法不变成事实**）；`article` / `me` 为 `fact:true`。
- `fixes`：推翻旧说法。旧说法标 `status:'void'`、`replacedBy:<新 claim id>`，**不再给 AI 用**（`remember` 过滤掉）；连到新的，留痕可查。`fixes` 指向不存在的说法 → 拒（`fixes-missing`）。

### 4.4 关系 `rel`

```json
{"id":"pad5","t":5,"d":"pad","by":"ai","do":"rel","from":"p-int","to":"c-uni",
 "rel":"cond","why":"一致收敛是逐项积分成立的条件之一","src":["art-int"]}
```

- `rel` ∈ `def`（定义里用到）/ `cond`（作为条件）/ `proof`（证明里用到）/ `case`（特例）/ `counter`（反例）/ `equiv`（等价）。
- 必填：`from`、`to`（不同节点）、`rel`、`why`（非空）、`by`、`src`（非空）。
- 输出：`node.rels` 带全部六种；`node.needs` 只收 `def / cond / proof / equiv` 的目标（做图、`ways` 用）。

### 4.5 修订 `rename` / `merge` / `apart` / `split`

| do | 字段 | 语义与 AI 限制 |
| --- | --- | --- |
| `rename` | `node`, `name`, `by` | 改名（原名进 `names` 历史）。`by:'me'` 会**钉住**这个名字：之后 `by!=='me'` 的改名被拒（`rename-pinned`） |
| `merge` | `from`, `into`, `by` | 合并，`from` 的旧 id 仍指得到 `into`（`alias`）。AI 不可：合并使用者说过要分开的（`apart`，`merge-apart`）、合并不同 `kind`（`merge-kind`）、盖掉使用者的命名（`merge-pinned`）、合并规则不同的两个命题（`merge-rule`，同名不同规则不行，如 Abel 引理 ≠ Abel 定理） |
| `apart` | `a`, `b`, `by` | 使用者说这两个不是一回事 → 双向钉子，挡 AI 合并 |
| `split` | `node`, `parts[]`, `by` | 拆开。`parts` 至少两个节点规格（同 `node` 的字段；各自带 `by`、`src`）。旧 id → 主新节点 `parts[0].node`，旧名进主新节点 `names`，`splits[旧]` 列出全部新 id。拆分前的说法跟到主新节点。拆出的 id 不能已存在／重复／等于旧 id |

合并时若 `from` 的名字是使用者钉住的（`rename by:'me'`），使用者自己的 `merge` 会把该名字带到 `into` 并续钉。

### 4.6 落点 `spot`（掌握程度的唯一来源）

```json
{"id":"pad10","t":10,"d":"pad","by":"ai","do":"spot","node":"p-int",
 "raw":"pad-w3","nature":"wrong","cond":"一致收敛"}
```

- 必填：`node`、`raw`（**必须指向存在的原始记录，且不能是背面**）、`nature` ∈ `def` / `example` / `asked` / `wrong` / `fix` / `right` / `wrote`、`by`。
- 可选：`cond`（命题的条件：下标或条件文字）、`at`（ms，算「很久没碰」用）。
- 证据归属 `ev`：传了 raw 索引时取 `raw.by`，否则取 `op.ev` 或 `op.by`。**`ev==='ai'` 的落点不提升程度**（关于使用者的，不拿 AI 说的话当依据）。
- 程度由程序算，op 里没有「等级」字段，AI 改不动：

| 落点 nature | 效果（`ev !== 'ai'` 才计） |
| --- | --- |
| `def` / `example` | 读过（level 1） |
| `asked` | 问过（2） |
| `wrote` | 自己写出来过（3） |
| `wrong` | 自己写出来过（3）＋ `wrong=true`（做错还没做对） |
| `fix` | 订正（3），不清 `wrong` |
| `right` | 独立做对过（4）＋ 清 `wrong`（使用者说「我会了」也记成这一条证据） |

- 命题的掌握记到每个条件上：`spot.cond` 指到哪个条件就记哪个；不带 `cond` 记在整条规则上。
  `node.level = max(自身, 各条件)`，`node.wrong = 任一 wrong`。
- `stale`（很久没碰）：传了 `opts.now` 且有带 `at` 的落点时计算，默认阈值 14 天（`opts.staleMs` 可改）。
- 掌握等级名：0 没碰过 / 1 读过 / 2 问过 / 3 自己写出来过 / 4 独立做对过（`node.levelName`）。

### 4.7 撤回 `undo`

```json
{"id":"pc19","t":32,"d":"pc","by":"me","do":"undo","undo":"pc18"}
```

- 任何 op 都能撤回（节点、说法、关系、改名、合并、拆开、落点、甚至另一条撤回）。
- 语义：`live(id)` ＝ 没有任何仍生效的撤回指向它。**撤回一条撤回 = 被撤的重新生效**。
- 指向不存在的 op → 拒（`undo-target`）；撤回互相指向成环 → 报 `undo-cycle` 并按生效处理，不死循环。
- 撤回只是「折叠时跳过」，日志本身永远不改写。

### 4.8 拒收代码（`problems[].code`，附 `hint`）

`op-id` `op-do` `by` `src-empty` `src-unknown` `src-back` `node-kind` `node-name` `node-exists` `node-absent` `concept-def` `prop-rule` `cond-of` `method-how` `question-ask` `chapter-course` `claim-text` `claim-node` `fixes-missing` `rel-kind` `rel-same` `rel-why` `rename-name` `rename-pinned` `merge-same` `merge-apart` `merge-kind` `merge-pinned` `merge-rule` `split-parts` `split-used` `spot-nature` `spot-node` `spot-raw` `spot-cond` `undo-target` `undo-cycle`

被拒的 op 计入 `bad`，不中断整次重建（坏的进不来，好的照算）。

## 5. `rebuild(events, opts)` 与输出

```js
const state = Starry.rebuild(events, { raw: rawRecords, now: Date.now() });
// opts: { raw?: 数组|{id:rec}, brief?: boolean, now?: ms, staleMs?: ms }
```

- `events`：全部装置的操作记录合并（顺序任意、可重复；也接受 `{events:[...]}`）。
- 全量返回：

```json
{
  "version": 1,
  "graph": { "<nodeId>": { /* 见下 */ } },
  "bad": 10,
  "problems": [{ "id": "pc16", "code": "merge-apart", "hint": "……" }],
  "alias": { "c-bundle": "c-pt", "c-uni2": "c-uni" },
  "splits": { "c-bundle": ["c-pt", "c-uni2"] }
}
```

- `brief:true` 只回 `{version, nodes, edges, claims, bad}`（claims 只数 `live`）。
- `graph` 的节点：

```json
{
  "id": "p-int", "kind": "proposition", "by": "article",
  "name": "逐项积分定理", "names": ["逐项积分定理"],
  "src": ["art-int"],
  "claims": [{ "id": "pad7", "by": "article", "text": "…", "src": ["art-int"],
               "fact": true, "status": "live", "replacedBy": null }],
  "rels": [{ "id": "pad5", "to": "c-uni", "rel": "cond", "why": "…", "by": "ai", "src": ["art-int"] }],
  "needs": ["c-cont", "c-uni"],
  "spots": [{ "id": "pad10", "raw": "pad-w3", "nature": "wrong", "by": "ai",
              "ev": "me", "cond": 1, "ts": null }],
  "level": 3, "levelName": "自己写出来过", "wrong": true, "stale": false,
  "conds": [{ "text": "每项连续", "of": "c-cont", "level": 0, "wrong": false },
            { "text": "一致收敛", "of": "c-uni", "level": 3, "wrong": true }],
  "concl": "可逐项积分"
}
```

  各 `kind` 的专有字段与 `node` op 一致（`def` / `conds`+`concl` / `when`+`how` / `ask`+`plain`+`stuck`+`solved` / `course`+`order`）。`claims` 按 id 排序；`rels` 按 `(to, rel, id)` 排序；`needs` 去重排序。

## 6. `ways(state, goal, known, opts?)` —— 倒着查定理

```js
Starry.ways(state, '可逐项积分', ['每项连续', '闭区间'])
// → [{need:['一致收敛'], via:['逐项积分定理']},
//    {need:['每项非负','和函数连续'], via:['逐项积分定理','Dini 定理']}, …]
```

- `state`：`rebuild` 的结果（或 `graph` 本身）。
- 规则来自 `proposition` 节点：`conds → concl`（已撤回/被拒的不在图上）。
- `goal`：想要的结论文字（也可传节点 id 或定理名）。`known`：纸上已有的条件（数组或 `Set`；条件文字、概念名或节点 id 都认）。
- 返回：每条路 `{need:[还缺的条件], via:[从目标往回经过的定理名]}`。
  条件本身能用别的定理推出来时，会同时给「直接缺这个条件」和「用某某定理补上」的走法；成环会截断；**自身依赖的伪路已去掉**。
- 排序确定：`need` 条数 → `via` 条数 → 文字序；默认最多 8 条（`opts.limit`）。
- 文字比对用 `fold`：转小写、去空白、去标点；**不做「定理/引理」后缀裁剪**（避免 Abel 引理与 Abel 定理被当成同一个）。
- `known` 里已经有目标 → `[{need:[], via:[]}]`；推不出来 → `[]`。

## 7. `remember(state, nodeIdOrName)` —— 给 AI 的背景

```js
const mem = Starry.remember(state, 'p-int');
mem.text;      // 直接当新消息追加进会话（不改前缀）
mem.claims;    // 只有 live 的说法（被推翻的不再给 AI 用）
mem.evidence;  // 只有 ev !== 'ai' 的落点（AI 说的不算使用者的证据）
mem.needs;     // [{id, name, rel}]
```

`text` 例：

```
【命题】逐项积分定理：每项连续（没碰过）、一致收敛（自己写出来过，做错过还没做对） ⊢ 可逐项积分
· 原文：每项连续且一致收敛，则积分与求和可交换（出处 art-int）
· AI 说的（不算事实）：还需要一致收敛：每项连续且一致收敛才可逐项积分（出处 art-int）
· 使用者纪录：wrong（原始纪录 pad-w3）
前置：每项连续（cond）、一致收敛（cond）
```

## 8. `check(events, opts)` —— 整批检查后才写入

```js
const res = Starry.check(batch, { raw: rawRecords, base: existingOps });
// → { ok: true, problems: [] }        不 ok 就把 problems（含 code + hint）回给模型改，不写日志
```

- `opts.base`：已有日志（批里的 op 可以引用已存在的节点）；`opts.raw` 必须给。
- 只报批内 op 的问题；`check` 通过 ≠ 一定没语义冲突（撤回、合并的效果仍以 `rebuild` 为准）。

## 9. `resolve(state, id)` —— 旧编号仍指得到新的

```js
Starry.resolve(state, 'c-bundle'); // {id:'c-pt', parts:['c-pt','c-uni2']}  （拆开）
Starry.resolve(state, 'c-uni2');   // {id:'c-uni', parts:['c-uni']}          （合并）
Starry.resolve(state, 'nope');     // null
```

## 10. F 阶段接入协议（Kotlin 侧怎么做）

1. **落盘**：每台装置只写自己的两个只追加文件（`starry/raw-<device>.jsonl`、`starry/ops-<device>.jsonl`）。不合并文件，重建时读全部行。背面页面写 `side:'back'`，app 自己也不外送背面。
2. **谁写 raw**：app / Obsidian 直接写，不经 AI——手写页停下、文章划过或问过的段落、对话（`by` 标清 `article` / `me` / `ai`）。
3. **谁写 ops**：AI 沉淀批（arrangement）写。时机按蓝图：话题停 30 分钟或充电时；**优先电脑（Obsidian/MCP），没开才由平板做；同一批材料只沉淀一次**（两边都做了只认先完成的那份）。
4. **沉淀批的固定流程**：
   a. 原料只取碰过的原始记录（文章其余部分只供搜索）；**从原始记录重写**，不拿上次 AI 的说明当原料；背面不进。
   b. 模型输出 op 数组，`by:'ai'`（直接来自原文的结构可用 `by:'article'`，每个 op 都要 `src` 指回 raw）。
   c. `Starry.check(batch, { raw: allRaw, base: allOps })`；`ok` 才写入，不 ok 把 `problems` 回给模型重出。
   d. 写入前给每个 op 盖 `id = <device>-<seq>`、`d = device`、`t = 1 + 本机见过的最大 t`。
5. **重建与视图**：`state = Starry.rebuild(allOps, { raw: allRaw, now })`；课程格子/主题页/搜索读 `state.graph`；点一段跳回原稿用 `node.spots[].raw` 与 `node.claims[].src`（只引用原文，不复制笔迹）。
6. **给 AI 的背景**：写到或读到某概念/命题时 `Starry.remember(state, id)`，`text` 作为新消息追加，不改前缀。
7. **使用者的动作也写 op**：改名 `by:'me'`（钉住名字）；说「我会了」→ `spot nature:'right', by:'me'`；说两个不是一回事 → `apart`；撤回 → `undo`（圆盘倒带/删掉一条知识都写 `undo`）。
8. **AI 只有两种「改不动」**：使用者钉住的名字、使用者说分开的节点；其他修订都是追加 op，随时可撤回、可整批重建。
9. **验收对照**：每段能跳回原稿（`src`/`raw` 跳转）· AI 补充都有标明（`by:'ai'` / `fact:false`，`remember` 里写明「AI 说的（不算事实）」）· 删掉知识能完整重建（知识不落盘，只留 raw + ops 两份日志）。

## 11. 限制与未验证项（如实）

- 只在本机 Node（v26）与 `node:vm` 裸上下文跑过（证明无宿主 API、无 `require`/`process`）；**真实 QuickJS JNI 里的 16 MB / 50 ms 上限未实测**（本机无 gcc，C-js 负责编 sg_js）。
- 超 16 MB 的快照折叠（从快照起算）**尚未实现**，只在协议里预留：快照须带水位与可撤回 op 的 id 索引（否则 `undo` 指不回旧 op）。
- `ways` 只用样本与 6 条定理规则测过；沉淀内容质量、真实文章/对话语料未评测（蓝图列「待确认」）。
- 无 UI：课程格子、主题页、搜索、跳回原稿的画面归 F 阶段实现；本包只出数据与协议。
- 多台同时 `fixes` 同一条说法时，`replacedBy` 取 `(t,d,id)` 序上最后一条（两条修正都算 live）——属确定性约定，真实冲突策略待 F/G 观察。
