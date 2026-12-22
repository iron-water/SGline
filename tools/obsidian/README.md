# tools/obsidian · SGline 桌面外掛（Obsidian）

G-obsidian 独占区。桌面外掛骨架：**接收平板（G-sync）同步、文章指纹提问面板、续写、Starry 主题回写**。
纯 Node/JS，**零第三方依赖、不连外网、不绑定本机私有路径**；协议见 [`PROTOCOL.md`](PROTOCOL.md)（G-sync 对接以此为准）。

## 目录

| 路径 | 内容 |
| --- | --- |
| `PROTOCOL.md` | 同步协议 v1（配对、`/sync`、页文件 `PUT`、续写、回收筒、Starry 日志、指纹） |
| `manifest.json` · `main.js` · `styles.css` | Obsidian 外掛入口（`Plugin` / `ItemView` / 设置页 / 面板） |
| `src/protocol.js` | 常量、校验、区网地址判定、配对码/令牌、文件名安全化 |
| `src/server.js` | 同步服务端 `SyncServer`（`node:http`，不依赖 Obsidian，可独立启动与测试） |
| `src/store.js` | vault 落盘 `VaultStore`：`<vault>/SGline/notes/<标题 (id)>/{note.md,note.json,manifest.json,pages/NNN.sgp,pages/NNN.png}`、`topics/`、`starry/`、`.trash/` |
| `src/fingerprint.js` | 文章指纹（NFKC + 空白折叠 + SHA-256）与定位（移动/改名仍命中；原文被改判 `changed`） |
| `src/harness-bridge.js` | 复用 `ai/src/main/assets/harness/harness.js`：`ask → model → call → apply/query → result → end`，`apply` 回执并收集为面板回答 |
| `src/starry-bridge.js` | 复用 `ai/src/main/assets/starry/starry.js`：读各装置只追加日志 → `rebuild` → 主题 Markdown（双链、AI 标明、推翻留痕、增量、不覆盖用户手写文件）；`appendRaw` 写 `raw-pc.jsonl` |
| `src/panel.js` | 续写文字 `【接著寫】…`、续写记录、面板原始记录 |
| `test/` | 离线 Node 测试（`node:test` 风格的极简 runner，无依赖）+ 夹具（真实 SGP v1 帧、1×1 PNG、模拟平板） |
| `scripts/build.mjs` | 零依赖打包 `dist/sgline/`（单文件 `main.js` + manifest + styles + `assets/harness` + `assets/starry`） |
| `scripts/check.mjs` · `scripts/smoke.mjs` | 全部 JS `node --check`；用 `obsidian` 桩加载 dist 产物确认可解析 |
| `scripts/simulate-10-pages.mjs` | 离线 10 页同步模拟（临时 vault 落在已忽略的 `work/sim-vault`） |

## 命令（均为秒级）

```powershell
node tools/obsidian/test/run.js               # 18 条离线测试
node tools/obsidian/scripts/check.mjs         # 语法检查
node tools/obsidian/scripts/build.mjs         # 打包 dist/sgline（gitignore）
node tools/obsidian/scripts/smoke.mjs         # 打包产物冒烟（obsidian 桩）
node tools/obsidian/scripts/simulate-10-pages.mjs   # 模拟 10 页同步/增量/续写
```

`dist/`、`work/` 已在 `tools/obsidian/.gitignore` 忽略，不提交。

## 装到 Obsidian（桌面）

1. `node tools/obsidian/scripts/build.mjs`。
2. 把 `tools/obsidian/dist/sgline/` 整个目录复制到 `<vault>/.obsidian/plugins/sgline/`（含 `main.js`、`manifest.json`、`styles.css`、`assets/`）。
3. Obsidian 设置 → 第三方插件 → 启用 **SGline**；右侧栏打开 **SGline 面板**（或命令面板「打開 SGline 面板」）。
4. 面板点「開始接收平板」→ 显示 6 位配对码与端口（默认 47823）；平板的 `DesktopSync.sync(baseUrl, code, library)` 按 `PROTOCOL.md` §10 连入。
5. 在文章里选一段文字 → 输入问题 →「提問」（记录指纹 + 走 harness；需在设置里填本地模型网关才会出回答，未填只记录）；「在平板上接著寫」把续写排入队列，平板下次同步取走。
6. 命令「回寫 Starry 主題到 vault」或每次同步后自动：`<vault>/SGline/topics/*.md`（只覆盖带 `sgline: generated` 的文件）。

设置项：监听埠（默认 47823）、JS 资产目录（留空依次找外掛 `assets/` 与仓库存放位置 `ai/src/main/assets/`）、模型网关地址/模型/密钥（可选，只存本机外掛数据）。

## 设计要点（与协议一致）

- **平板主动连**：服务端只监听，不主动出站；只接受私有/环回来源；配对码 6 位、5 次失败限流 60 秒；`rePair()`/停止后旧令牌全失效。
- **只收正面公开副本**：协议只收 `sgp`/`png`/`noteMd`，平板侧用 `PublicNote` 过滤重建；服务端不接触平板原始 `library` 目录，写入只发生在 `<vault>/SGline/`。
- **增量**：`/sync` 交换清单 → `want` 只列缺的/摘要不同的页文件；`note.md` 摘要相同不重写；主题页内容相同不重写。
- **删除只移回收筒**：`trash:true` → `SGline/.trash/<folder>-<epochMs>/`。
- **续写送达即清**：`/sync` 响应 `continue` 返回最旧一条并出队（队列上限 16）。
- **不伪造**：面板 `run`（sg 脚本）在桌面不可用，如实回失败；未配模型网关时不假装有回答。

## 已离线验证（Node v26，Windows）

- 配对/鉴权/限流/重新配对；10 页首次同步（20 个文件）→ 二次 `want` 为空；只改第 7 页 → 只补第 7 页；`noteMd` 缺失标记与 `PUT meta`；回收筒与复原；摘要不符 409 不落盘；非法 id/kind/页码 400；8 MiB 超限 413；续写送达即清；Starry 日志按 offset 只追加（409 对齐）。
- 指纹：改名/移动、改别处仍 `found`；原文被改 `changed`（相似度 ≥ 0.6）；跳过 `SGline/`；NFKC 归一。
- harness：`mark`+`write` 成为面板回答、未知工具/失败 query/`run` 脚本都如实回失败并续问一轮、`ways` 查询走真实 Starry 样本（`可逐项积分` 缺 `一致收敛`）。
- Starry：样本 `rebuild` → 主题页（`sgline: generated` frontmatter、命題摘要、`做錯過還沒做對`、`AI 說的（不算事實）`、被推翻说法不出现、`[[calculus/ch12]]` 双链）；第二次全 `unchanged`；用户手写同名文件 `skipped` 不覆盖；`remember` 含「前置」。
- 夹具 SGP 由 `tools/sgp` 的独立验证器 `verify` 通过（1 帧、2 笔 + 1 物件、5 点、全正面 kept）。

## 未验证 / 限制（如实）

- **未在真实 Obsidian 应用里加载**（本机无 Obsidian 运行时）：`main.js` 只做语法编译与 `obsidian` 桩加载冒烟，DOM/`ItemView`/`registerView`/`Setting` 实际行为待有 Obsidian 环境再验。
- 面板真实模型网关（OpenAI 兼容 `/chat/completions`）未联调；只测了离线假模型。`run` 脚本、`look`/`read_page`/`search_notes` 查询在桌面面板未实现（如实失败）。
- G-sync 的 Kotlin 侧 `DesktopSync` 尚未落地：协议按 PROTOCOL.md 由 `test/fake-tablet.js` 模拟；真机/模拟器联调与明文白名单配置由 G-sync 与总控完成。
- 主题回写依赖平板把自己的 `raw-pad.jsonl`/`ops-pad.jsonl` 推上来（协议 §6 可选）；平板日志格式中的 `note` 字段由 G-sync/F-core 约定，未联调。
- 未做全仓构建/提交（按任务约定，交回主代理）。
