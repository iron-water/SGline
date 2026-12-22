# tools/mcp — SGline MCP 服务（stdio）

> G 阶段（G-mcp）：给 FuFuCode 和其他 agent 用的 MCP 服务。**无第三方依赖**（Node ≥ 20，只用内置模块）。
> 协议事实源：`app/src/main/kotlin/sgline/app/transfer/PROTOCOL.md`（G-lan 区网互传 v1）与
> `ai/src/main/assets/starry/PROTOCOL.md`（C-starry 知识核心 v1）。

## 做什么 / 不做什么

做两件事：

1. **经配对调用 G-lan 读写平板正面**：`sgline_pair` → `sgline_write`（文字 / 图片 / PDF 落到目前正面或钉成题目）
   / `sgline_fetch`（取走 png / pdf / md / tex）/ `sgline_unpair`。
2. **对用户明确指定的本地 Starry 资料目录重算与倒查**：`starry_rebuild` / `starry_ways` / `starry_remember`（只读）。

不做：

- **无外发**：只接受本机 / 局域网 HTTP 地址（`localhost`、`127.0.0.1`、`10/8`、`172.16/12`、`192.168/16`、`169.254/16`、
  `::1`、`fe80::/10`、`fc00::/7`、`*.local`），拒绝公网主机、https 与带账号密码的网址。
- 不写 Starry 记录、不碰背面、不复制 Starry 核心（直接加载仓库里唯一一份 `ai/src/main/assets/starry/starry.js`）。
- 令牌不落盘（协议要求「客户端以内存保存令牌」），也不回显到工具结果里。

## 启动

```powershell
node tools/mcp/server.js
```

MCP 客户端（stdio）配置示例：

```json
{
  "mcpServers": {
    "sgline": { "command": "node", "args": ["tools/mcp/server.js"] }
  }
}
```

- stdout 只写协议消息（每行一条 JSON-RPC）；诊断只走 stderr。
- 分帧：换行分隔 JSON（MCP 标准），另容忍 `Content-Length: N` + 空行 + N 字节（少数客户端）。
- 协议版本：`2025-06-18` / `2025-03-26` / `2024-11-05`，其它请求回退 `2024-11-05`。
- 方法：`initialize`、`notifications/initialized`、`ping`、`tools/list`、`tools/call`；未知方法 `-32601`，未知工具 `-32602`。

环境变量（都可选）：

| 变量 | 作用 |
| --- | --- |
| `SGLINE_STARRY_JS` | 指向同一份 Starry 核心 `starry.js` 的另一位置（默认仓库内 `ai/src/main/assets/starry/starry.js`） |
| `SGLINE_MCP_OUT` | `sgline_fetch` 未给 `out` 时的落盘目录（默认系统临时目录下的 `sgline-mcp/`） |

## 工具（8 个）

每个结果都是证据信封：`{ ok, source?, facts?, limitations?, hint? }`；失败是
`{ ok:false, error:{ code, message, hint, status?, retryAfter? } }` 且 MCP `isError: true`。
`structuredContent` 与 `content[0].text` 的 JSON 一致。

| 工具 | 参数 | 返回（facts） |
| --- | --- | --- |
| `sgline_pair` | `url`, `code`（六位数字，保留前导零） | `url`, `expiresIn`, `expiresAt`（不回显 token） |
| `sgline_status` | 无（不发网络请求） | `paired`, `url`, `expiresIn`, `expiresAt`, `lastUpload`, `lastDownload` |
| `sgline_write` | `text` 或 `file`（二选一）, `pin?` | `sent`（text/file）, `bytes`, `mime`, `pin`, `name`, `url` |
| `sgline_fetch` | `type`（png/pdf/md/tex）, `out?` | `type`, `file`, `bytes`, `sha256`, `contentType`, `text?`（md/tex ≤ 64 KiB 直接带回，超出标 `truncated`） |
| `sgline_unpair` | 无 | `paired:false`, `revoked`, `status?` |
| `starry_rebuild` | `dir`, `now?`, `limit?` | `version`, `counts{nodes,edges,claims,bad}`, `problems`, `alias`, `splits`, `graph[]`, `graphTotal`, `truncated` |
| `starry_ways` | `dir`, `goal`, `known?`, `limit?` | `goal`, `known`, `routes[{need,via}]`, `total` |
| `starry_remember` | `dir`, `node` | `id`, `name`, `kind`, `text`, `claims`, `evidence`, `needs` |

### 互传（sgline_*）

- `sgline_pair`：平板先打开「传到电脑」，把它显示的网址与六位数字配对码传进来。
- `sgline_write`：`text` 是 UTF-8 文字（≤ 256 KiB，`text/plain`）；`file` 是本地 PNG/JPEG/WebP/GIF/PDF（≤ 16 MiB，
  按魔数识别并校验与扩展名一致）。`pin=true` 加 `X-SGline-Pin: true` 钉成题目，否则落到目前正面。
  上传带 `Expect: 100-continue`：平板在读取正文前先校验授权 / 忙碌 / 限流（`TransferServer.beginTransfer`），
  被拒时直接回最终状态，客户端不必把正文写完。
- `sgline_fetch`：`type=md/tex` 把文字直接带回（完整内容在 `file`）；`png/pdf` 只落盘并回报路径、大小、sha256。
  `out` 给目录则按平板附件档名（`sgline.<type>`）放进去，重名自动 `-2`、`-3`…；给文件路径则原样写到该路径。
- `sgline_unpair`：`DELETE /api/pair` 撤销令牌；平板连不上时只清本地令牌并如实说明（`facts.remote = "unreachable"`）。

### 本地 Starry（starry_*）

资料目录布局（`ai/src/main/assets/starry/PROTOCOL.md` §10）：

```
<dir>/
  raw-<device>.jsonl    # 原始记录（只增不改）
  ops-<device>.jsonl    # 操作记录（只追加）
  # 或 raw.json / ops.json：数组，或 {raw:[…]} / {events:[…]}
```

- **只读**用户明确指定的这一个目录：不扫描旁边目录，不写任何文件（测试逐字节核对）。
- 读全部 `raw-*.jsonl` / `ops-*.jsonl`（或 `raw.json` / `ops.json`）合并后调用
  `Starry.rebuild(ops, { raw, now? })`；`starry_ways` 调 `Starry.ways(state, goal, known, {limit}?)`；
  `starry_remember` 调 `Starry.remember(state, node)`。
- `known` 接受字符串数组，也接受用逗号 / 顿号 / 分号分隔的字符串。
- 不传 `now` 就不算 `stale`（结果可复现）；`graph` 默认最多 100 行（`limit` 上限 500），超出 `truncated: true`。
- 错误：`starry-dir`（目录不存在/不是目录）、`starry-material`（没有资料、坏 JSON、jsonl 指到 `文件:行号`）、
  `starry-goal`、`starry-node`、`starry-node-missing`、`starry-core`、`starry-rebuild`。

## 与 G-lan 对齐（互传协议 v1）

对照 `app/src/main/kotlin/sgline/app/transfer/PROTOCOL.md` 与 `TransferServer.kt` 的实际行为：

| 方法及路径 | 请求 | 成功回应 |
| --- | --- | --- |
| `POST /api/pair` | `Content-Type: application/json; charset=utf-8`，`{"code":"012345"}` | `200 {"token":"…","expiresIn":N}` |
| `POST /api/upload` | `Authorization: Bearer <token>`，`Content-Length` 必填，`Content-Type` 为 `text/plain; charset=utf-8` 或图片/PDF 类型；`X-SGline-Pin: true` 钉题 | `204` |
| `GET /api/download?type=md` | `Authorization: Bearer <token>` | `200` 原始导出（`Content-Type` + `Content-Disposition: attachment; filename="sgline.<type>"`） |
| `DELETE /api/pair` | `Authorization: Bearer <token>` | `204` |

状态码 → 工具错误 `code`（`hint` 说明下一步）：

| 平板回应 | `code` | 说明 |
| --- | --- | --- |
| `401 bad_code` | `unauthorized` | 配对码不对（照抄平板画面，保留前导零） |
| `401 pair_required` / `session_expired` | `unauthorized` | 未配对 / 令牌失效 / 本次互传到期（≤ 10 分钟）→ 平板重新开启互传再 `sgline_pair` |
| `409 pair_used` | `conflict` | 本次开启已经配对过；每次开启只配对一次 |
| `403 host_forbidden` / `origin_forbidden` | `forbidden` | 用平板显示的 **IP 地址与端口原样**访问（平板校验 Host 必须等于本机地址） |
| `422 invalid_content` | `invalid-content` | 内容与类型不符或不是合法 UTF-8 |
| `413 body_too_large` / `export_too_large` | `too-large` | 文字 ≤ 256 KiB；图片/PDF ≤ 16 MiB；导出 ≤ 32 MiB |
| `404 nothing_to_export` | `not-found` | 目前正面没有可公开的保留内容 |
| `429 rate_limited` | `rate-limited` | 带 `retryAfter`（秒）；`≤ 5` 秒时自动等一次再试 |
| `503 busy` | `busy` | 另一笔传输进行中；`≤ 5` 秒时自动等一次再试 |
| 连不上（拒绝/超时） | `network` | 平板互传已关、网址不对、或不在同一区网 / adb forward 未建立 |

本地先判的错误：`not-paired`、`token-expired`（本地到期即清空）、`pair-code`、`transfer-url`、`transfer-not-lan`、
`upload-input`、`upload-empty`、`upload-too-large`、`upload-file`、`upload-type`、`download-type`、`download-mismatch`、
`download-save`、`pair-response`、`response-too-large`。

要点：

- 客户端对 POST 显式带 `Content-Length`；单次一笔；默认 15 秒超时；`agent: false`（`Connection: close`，不占连接）。
- 上传带 `Expect: 100-continue`（平板 `TransferHttp.body()` 支持）：平板先做 `beginTransfer`（授权 / 忙碌 / 限流），
  拒绝时直接回最终状态，客户端不写正文；同意则等 `100 Continue` 再写。
- **令牌只保存在本进程内存**：进程退出、`sgline_unpair`、或超过 `expiresIn` 即失效；MCP 重启要重新配对。
- 平板校验 `Host`：局域网地址必须照抄平板显示的 IP（`http://192.168.x.x:<port>/`）；`localhost` 只在
  adb forward 的 loopback 转发时可用；`*.local` 在客户端守卫的区网范围内，但平板会回 `403 host_forbidden`。
- 导出只含平板可公开的正面保留内容；背面与临时回答不导出（由平板保证）。

## 测试

```powershell
# 全部定向套件（3 个套件，31 条；无第三方依赖）
node tools/mcp/test/run.js
```

| 套件 | 覆盖 |
| --- | --- |
| `test/starry.test.js`（10） | 样本基线（15 节点 / 7 边 / 2 说法 / 10 拒收）、jsonl 与 json 两种目录、`ways` 四条路逐条对齐 `calc.expect.json`、`remember`、只读（逐字节不变）、limit/截断、`stale` 需 `now`、错误路径、不读旁边目录 |
| `test/glan.test.js`（14） | URL 守卫（拒公网/https/账号密码）、配对（错码/格式/不回显 token/重复 409）、写文字与文件（Bearer、Content-Type、Content-Length、pin 头、`Expect: 100-continue`）、写校验、取走（md/tex/png、sha256、out 目录或文件、重名 `-2`）、404、令牌过期、429/503 重试与 `retryAfter`、403/422 映射、撤销、先拒时不写正文、连不上时只清本地令牌、status |
| `test/mcp.test.js`（7） | 真实拉起 `server.js`：`initialize`/版本回退、`tools/list`（8 个）、`starry_*` 经 stdio 与基线一致、错误信封 `isError`、互传端到端（pair → status → write 文字/图片 → fetch md/png → unpair）、参数校验、分帧（换行与 `Content-Length`）、坏 JSON/缺 method/批量/非对象参数、stdout 只有 JSON |

`test/mock-glan.js` 是按 `PROTOCOL.md` v1 与 `TransferServer.kt` 的实际状态码 / 错误 key / 档名 / 限额写的真实 HTTP mock。

### 真机 / 模拟器端到端（可选）

```powershell
# 1. 平板 app 打开「传到电脑」，记下网址里的端口与六位数字配对码
adb forward tcp:8080 tcp:<端口>
$env:SGLINE_TRANSFER_URL = 'http://127.0.0.1:8080/'
$env:SGLINE_TRANSFER_CODE = '012345'
node tools/mcp/test/e2e-live.js
```

流程经 MCP stdio 全链路：`initialize` → `sgline_pair` → `sgline_status` → 写一行文字 → 取 `md` / `tex` / `png` → `sgline_unpair`。
未设环境变量时打印 `skip` 并以 0 退出。平板当前正面需有可公开的保留内容（刚写入的文字即可）。

## 文件

| 文件 | 内容 |
| --- | --- |
| `server.js` | stdio 入口 |
| `lib/rpc.js` | MCP 传输与 JSON-RPC 分发（换行 + Content-Length 分帧） |
| `lib/tools.js` | 8 个工具的定义（名称 / 说明 / inputSchema）与分发 |
| `lib/glan.js` | G-lan 客户端（配对 / 写 / 取 / 撤销 / 状态、LAN 守卫、错误映射、限流重试） |
| `lib/starry.js` | 本地 Starry 资料加载与 `rebuild` / `ways` / `remember`（只读） |
| `lib/errors.js` | `ToolError`（code / message / hint） |
| `test/*` | 测试、mock G-lan、MCP 客户端、live e2e |

## 限制与未验证项（如实）

- 成员环境没有模拟器 / ADB 授权：**真机或模拟器上的 `e2e-live.js` 未实际跑过**；已跑的是 mock G-lan 起真实 HTTP +
  真实 `server.js` 子进程的 31 条定向测试，以及 `e2e-live.js` 的跳过路径。实机验收交总控 / 主代理。
- 令牌只在内存（协议要求）：MCP 进程重启、平板关闭互传、10 分钟到期或撤销后都要在平板重新开启互传并 `sgline_pair`。
- 每次开启只配对一次：`DELETE` 撤销后同次开启再配对会得到 `409 pair_used`。
- Starry 快照折叠（> 16 MB）未实现（见 `ai/src/main/assets/starry/PROTOCOL.md` §11）；`ways` 的质量取决于资料里的命题规则
  （样本只覆盖 6 条定理）。
- 本服务**只读** Starry 资料：沉淀、落点、改名等写入归平板与 Obsidian（F / G-obsidian 阶段）。
