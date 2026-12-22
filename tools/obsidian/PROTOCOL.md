# SGline 桌面同步协议 v1（G-obsidian ⇄ G-sync）

> 归属：`tools/obsidian`（G-obsidian）。对接方：`app/.../app/sync` 的 `DesktopSync.sync(context, baseUrl, code, library): String`（G-sync）。
> 平板主动连电脑：**外挂（电脑）监听等待，平板（G-sync）发起**。所有路径均为相对 URL，不绑定本机绝对路径，不出区网。
> 实现：`tools/obsidian/src/server.js`（服务端）与 `tools/obsidian/src/store.js`（vault 落盘）。测试：`tools/obsidian/test/run.js`。

## 0. 一句话

平板把「只正面、已过滤」的公开笔记（`note.md` + 每页 `NNN.sgp` 原稿 + `NNN.png` 预览）**增量**推给电脑上的 Obsidian 外挂；外挂按指纹记录文章、在面板里提问、写回主题 Markdown；平板每次同步顺带取走一段「续写」文字。

## 1. 传输与常量

| 项 | 值 |
| --- | --- |
| 协议版本 | `v = 1`（请求/响应 JSON 的 `v` 字段） |
| 前缀 | `/sgline/v1` |
| 默认端口 | `47823`（外挂设置可改；`baseUrl` 形如 `http://192.168.1.20:47823`） |
| 编码 | JSON 一律 UTF-8；二进制页文件为 `application/octet-stream` |
| 认证头 | `X-SGline-Token: <64 位小写十六进制>`（`/ping`、`/pair` 之外全部必带） |
| 摘要头 | `X-SGline-Sha256: <64 位小写十六进制>`（仅 `PUT` 页文件） |
| 上限 | JSON 体 1 MiB；单个页文件 8 MiB；`note.md` 1 MiB；单笔记 ≤ 999 页 |
| 区网限制 | 外挂只接受私有/环回来源地址（`10/8`、`172.16/12`、`192.168/16`、`127/8`、`fc00::/7`、`fe80::/10`、`::1`），其余 403 `lan`；不跟随重定向，不外发任何请求 |

标识符规则（与 `Library` / `PublicNote` 一致）：

- `noteId`：`^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$`（即 `library` 目录名）。
- 页码 `number`：`1..999`；文件名固定 `%03d`（`001`、`010`…）。
- 设备名 `device`：`^[a-z0-9_-]{1,16}$`（默认 `pad`）。
- 路径参数只允许上述字符；服务端不接受 `..`、斜杠、百分号解码后的其他字符。

## 2. 配对

外挂面板上有一个「开始接收平板」开关与 6 位数字**临时配对码** `code`。关闭开关、插件卸载或点「重新配对」后，码与已发令牌全部失效（`401 token`）。

### `GET /sgline/v1/ping`（免认证）

响应 `200`：

```json
{"app":"sgline-obsidian","v":1,"pair":true,"name":"<vault 名>"}
```

`pair` 表示外挂正在监听且配对码有效。平板用它确认可达与版本（不返回任何笔记内容）。

### `POST /sgline/v1/pair`（免认证）

请求：

```json
{"code":"123456","device":"pad","name":"SM-X620"}
```

`device`、`name` 可省（`name` ≤ 64 字）。响应 `200`：

```json
{"v":1,"token":"<64 位小写十六进制>","vault":"<vault 名>"}
```

错误：`403 {"error":"code"}`（码错/未开启配对）；`429 {"error":"rate"}`（同一来源 60 秒内失败 5 次）；`400 {"error":"body"}`。

令牌在插件本次监听期间有效；`stop()` 后失效。平板收到 `401` 时重新 `/pair` 一次即可（配对码不变则无需用户重输）。

## 3. 同步（核心）

### `POST /sgline/v1/sync`（认证）

平板每次同步只发一份清单（**不传背面、不传临时回答、不传任何未选数据**）。请求：

```json
{
  "v": 1,
  "device": "pad",
  "notes": [
    {
      "id": "n1",
      "title": "微積分筆記",
      "pages": 10,
      "updated": 1734825600000,
      "trash": false,
      "noteMd": "# 微積分筆記\n\n## 第 1 页\n…",
      "manifest": [
        {"number": 1, "sgp": "<sha256>", "png": "<sha256>"},
        {"number": 2, "sgp": "<sha256>", "png": "<sha256>"}
      ]
    }
  ]
}
```

- `noteMd`：平板 `PublicNote` 过滤重建的 `note.md` 全文（正面且 `kept=true` 的公开导出，≤ 1 MiB）。清单里可以省略；省略时服务端按已有副本判定是否缺。
- `manifest`：**平板本地已有**的页文件摘要。`sgp` 是过滤后 `pages/NNN.sgp` 的 SHA-256（小写十六进制），`png` 是 `pages/NNN.png` 的摘要；某类缺失时省略该键或置 `null`。
- `trash: true`：平板已把该笔记移到回收筒。服务端把对应文件夹移入 `<vault>/SGline/.trash/`（只移动，不删除）。`trash` 笔记不参与 `want`。
- 笔记列表之外的任何字段被忽略；服务端不保存清单本身。

响应 `200`：

```json
{
  "v": 1,
  "want": [
    {"id": "n1", "pages": [{"number": 3, "need": ["sgp", "png"]}, {"number": 7, "need": ["png"]}]}
  ],
  "continue": {"id": "c-1", "text": "…", "title": "…",
               "article": {"path": "文章/逐項積分的條件.md", "title": "逐項積分的條件", "fingerprint": "…"},
               "question": "那要用什麼辦法說明？"}
}
```

- `want`：电脑上缺的或摘要不一致的页文件（按 `number` 升序；`need` 只含 `sgp`/`png`）。平板只上传 `want` 里的文件。清单为空、电脑也空时，`want` 会列出全部 10 页的 `sgp`+`png`（首次同步）。
- 某个 `want` 条目若电脑缺 `note.md` 且本次请求没带 `noteMd`，会附 `"noteMd": true`：平板下次 `/sync` 带上该笔记的 `noteMd` 即可（平板正常每次都带就不出现）。
- `continue`：桌面面板「在平板上接着写」留下的**一段**续写文字；**送达即清**（只返回一次），没有则为 `null`。`DesktopSync.sync` 返回它的 `text`，无则返回空串。

服务端不推送、不索取清单以外的内容；桌面自己的笔记（`topics/` 等）不会被回传给平板。

### `PUT /sgline/v1/note/{id}/page/{number}/{kind}`（认证）

`kind` ∈ `sgp`（过滤后的公开原稿）| `png`（该页预览图）。

- 头：`X-SGline-Sha256: <hex>`（必填）、`Content-Type: application/octet-stream`。
- 体：原始字节，≤ 8 MiB。
- 服务端校验 `id`、`number`、`kind`、长度、SHA-256 后原子落盘（临时文件 + rename），并记入 `manifest.json`。
- 响应 `200`：`{"ok":true,"id":"n1","number":3,"kind":"sgp","sha256":"…"}`。
- 错误：`409 {"error":"sha"}`（摘要不符，未写入）；`413 {"error":"size"}`；`400 {"error":"id"|"page"|"kind"|"sha-missing"}`；`401 {"error":"token"}`。

平板按 `want` 顺序逐个 `PUT` 即可；每个成功即增量生效（中途断开，下次 `/sync` 只补剩下的）。

### `PUT /sgline/v1/note/{id}/meta`（认证）

`/sync` 已带 `title/pages/updated/noteMd` 时外挂会一并落盘，此接口供补写（可选）：请求体为 `{"title":"…","pages":10,"updated":1734…,"noteMd":"…"}`（`noteMd` 可省）。

## 4. 回收筒

`/sync` 中 `trash: true` 的笔记 → 服务端把 `<vault>/SGline/notes/<folder>` 移到 `<vault>/SGline/.trash/<folder>-<epochMs>/`。同一 `id` 之后重新出现（平板「复原」）时按新笔记重建；旧副本留在 `.trash/` 等用户自己清理。桌面删除永远不调用删除 API。

## 5. 续写（面板 → 平板）

桌面面板点「在平板上接着写」时，外挂生成一条续写记录放入队列（落盘 `<vault>/SGline/.state/continue.json`，只存最近 16 条）：

```json
{"id":"c-1","text":"【接着写】逐項積分的條件\n> 要注意這只是充分條件。…\n問題：那要用什麼辦法說明？",
 "title":"逐項積分的條件","article":{"path":"文章/逐項積分的條件.md","title":"逐項積分的條件","fingerprint":"<hex>"},
 "question":"那要用什麼辦法說明？","at":1734825600000}
```

- `text` 是给平板直接显示/落纸的纯文本，由外挂拼好（文章标题 + 选段原文 + 问题）。
- `/sync` 响应里的 `continue` 取队列最旧一条并立即出队（送达即清）。平板不需要 ack。

## 6. Starry 日志（可选，增量补齐）

每台装置只写自己的两个只追加文件（见 `ai/src/main/assets/starry/PROTOCOL.md`）：`raw-<device>.jsonl`、`ops-<device>.jsonl`。外挂在 `<vault>/SGline/starry/` 保存全部装置的文件；平板自己的文件用 `PUT` 追加、电脑的文件用 `GET` 取回：

- `GET /sgline/v1/starry/{name}`（认证）：`name` 匹配 `^(raw|ops)-[a-z0-9_-]{1,16}\.jsonl$`。存在返回 `200` 原始字节（`text/plain; charset=utf-8`），否则 `404 {"error":"missing"}`。响应头 `X-SGline-Offset: <字节数>`。
- `PUT /sgline/v1/starry/{name}`（认证）：头 `X-SGline-Offset: <平板已知的文件当前字节数>`，体为要追加的原始行（UTF-8，≤ 1 MiB）。只有 offset 等于服务端当前长度才**追加**并返回 `200 {"ok":true,"length":<新长度>}`；否则 `409 {"error":"offset","length":<服务端当前长度>}`（平板重新 `GET` 对齐后再追加）。服务端不改写、不重排已有内容。

`starry` 是可选能力：不做也不影响 10 页同步与续写。

## 7. 桌面 vault 落盘布局

```
<vault>/SGline/
  notes/<安全标题> (<noteId>)/        # 每本笔记一个文件夹
    note.md                           # 平板 PublicNote 的 note.md 原文
    note.json                         # {v:1,id,title,pages,updated}
    manifest.json                     # {v:1,id,files:{"3":{"sgp":"<sha>","png":"<sha>"}},noteMdSha}
    pages/001.sgp                     # 过滤后的公开原稿（只正面）
    pages/001.png                     # 每页一张图
  topics/<主题名>.md                  # 主题回写（带双链，见 §8）
  starry/raw-pc.jsonl, ops-pc.jsonl, raw-pad.jsonl, ops-pad.jsonl
  .state/continue.json                # 续写队列
  .state/questions.jsonl              # 面板问过的段落（指纹）
  .trash/<folder>-<epochMs>/          # 平板删除的笔记
```

- 外挂按 `note.json` 的 `id` 找笔记（不依赖文件夹名）：用户手动移动/改名文件夹仍找得到。标题变化时外挂尝试把文件夹改名为新标题。
- 所有写入先写同目录临时文件再原子替换；写入只发生在 `SGline/` 下（Obsidian 用户的文章、`topics/` 里用户自己写的文件都不动）。
- `topics/` 下只有带 `sgline: generated` frontmatter 的文件会被外挂覆盖；没有该标记的文件（用户手写）永远不覆盖。

## 8. 主题回写（桌面 → vault Markdown）

外挂用 Starry 的 `rebuild(allOps, {raw: allRaw})` 算知识图，对每个 `proposition`/`concept` 等节点写一份 `SGline/topics/<安全主题名>.md`：

```markdown
---
sgline: generated
topic: p-int
kind: proposition
aliases: ["逐项积分定理"]
---
# 逐项积分定理

> 命題：每项连续（没碰过）、一致收敛（做錯過還沒做對） ⊢ 可逐项积分

## 條件

- 每项连续（`c-cont`） · 没碰过
- 一致收敛（`c-uni`） · 做錯過還沒做對

## 掌握

- 做錯過還沒做對

## 說法

- 每项连续且一致收敛，则积分与求和可交换（原文，出處 art-int）
- 还需要一致收敛（AI 說的（不算事實），出處 art-int）

## 出處

- [[SGline/notes/微積分筆記 (n1)/note|微積分筆記]] · 第 2 頁 · 原始紀錄 `pad-w3`
- [[文章/逐項積分的條件]]
```

- 生成器：`src/starry-bridge.js` 的 `buildTopicMarkdown` / `writeTopics`（内容以它为准）。

- 双向链接：主题 → 笔记（`[[SGline/notes/<folder>/note|标题]]`）与文章路径（`[[文章/逐項積分的條件]]`）；笔记 `note.md` 不反向改写（平板下次同步会覆盖它），另在外挂面板与 `topics/` 之间互链即可满足 Obsidian 搜索。
- 增量：内容与磁盘上现有文件一致就不写；被推翻的说法（`void`）不出现在主题页；背面原始记录永不进主题页。
- 文件名：主题名做安全化（去 `\ / : * ? " < > |` 与控制符，≤ 48 字），冲突时加节点 id 后缀。

## 9. 文章指纹（面板记录，随 `continue` 外带）

划选或提问过的段落记成一条记录（也追加为 Starry 原始记录 `kind:"article", by:"article", side:"front"`）：

```json
{"id":"q-1","path":"文章/逐項積分的條件.md","title":"逐項積分的條件",
 "excerpt":"要注意這只是充分條件。不一致收斂時，兩邊仍然可能相等…",
 "fingerprint":"<sha256(规范化 excerpt)>","before":"…前文摘要…","after":"…后文摘要…",
 "question":"那要用什麼辦法說明？","at":1734825600000}
```

- 规范化：Unicode NFKC → 空白（含换行）折叠为单个空格 → 去首尾空白；`fingerprint = sha256(规范化文本)` 小写十六进制。
- 定位（文章移动或改过仍找得到）：先按指纹在 vault 的 `.md` 里找原文（排除 `SGline/`、`.obsidian/`、`.trash/`），找到则返回当前路径；原文被改时按规范化文本的二元组相似度找最相近段落（≥ 0.6 标 `changed:true`），没有则 `missing`。
- 面板提问用同一套 harness（`ai/src/main/assets/harness/harness.js`，见 §10）；回答只显示在面板，不改动文章。

## 10. 平板侧对接清单（G-sync）

`DesktopSync.sync(context, baseUrl, code, library): String` 建议流程（秒级、无新依赖，`HttpURLConnection` 即可）：

1. `GET {baseUrl}/sgline/v1/ping`：确认 `v==1`；`pair==false` 则返回 `""`（或提示）。
2. `POST {baseUrl}/sgline/v1/pair` `{code, device:"pad"}`：拿 `token`（进程内缓存；`401` 时重试一次）。
3. 四参数入口只取续写，清单为空。用户明确选择一本笔记后调用 `DesktopSync.sync(context, baseUrl, code, library, bookId, paper)`。`stagePublicNote` 从选定笔记重建只含正面已保留项目的公开页，传输时只使用这些副本与重新渲染的预览。原始混合页面留在平板。
4. 组 `/sync` 请求：每本笔记 `id/title/pages/updated/trash/noteMd` + `manifest`（每页 `sgp`/`png` 的 SHA-256；没有的页不列或置 `null`）。请求体只在内存里，不写临时明文到公共目录。
5. 读 `want`：对每项按 `number` 升序 `PUT` 缺失文件（`X-SGline-Sha256`），全部成功即结束（不必二次 `/sync`；若要确认可再 `/sync` 一次，`want` 应为空）。
6. `continue` 非空 → 返回 `continue.text`（纯文本）；否则返回 `""`。
7. 网络错误、超时（建议连接 2 秒、读 15 秒）一律静默失败返回 `""`，**绝不影响书写与存盘**；只有用户在前台按钮明确同意后才发起。

Android 调试包仅向用户指定的 HTTP 私有 IPv4 和端口发起同步。允许 10/8、172.16/12、192.168/16，禁止代理、DNS、跳转和回环输入。桌面服务可仅监听回环做测试，模拟器使用宿主别名访问。正式包不开放明文同步。

## 11. 错误码

| HTTP | `error` | 含义 |
| --- | --- | --- |
| 400 | `body` / `id` / `page` / `kind` / `sha-missing` | 请求体或路径不合法 |
| 401 | `token` | 缺令牌/失效（重新 `/pair`） |
| 403 | `code` / `lan` | 配对码错；来源不是区网地址 |
| 404 | `missing` / `route` | 资源不存在；未知路由 |
| 405 | `method` | 方法不对 |
| 409 | `sha` / `offset` | 页文件摘要不符；Starry 日志偏移不符 |
| 413 | `size` | 超过上限 |
| 429 | `rate` | 配对失败过多 |

## 12. 不在本协议内

- 背面草稿、临时回答、问答原文、原始 `library` 文件：永不上行、永不下发。
- 从电脑送图/PDF/文字到平板当前页或钉题：归 G-lan 的区网网页（`app/.../transfer/PROTOCOL.md`），不走本协议。
- 模型调用：面板可选地调用用户自配的本地网关（Magpie）；协议本身不连外网，测试全部离线假模型。
