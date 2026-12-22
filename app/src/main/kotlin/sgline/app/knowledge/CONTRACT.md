# Android Starry 對接契約

`sgline.app.knowledge.Knowledge(context: Context, root: File)` 的 `root` 是 Starry 資料夾，例如 `File(app.filesDir, "starry")`。在背景執行 `state()`、`remember()`、`record(...)`、`update(...)` 和 `ways(...)`。變更成功後重讀 `state()` 與 `remember()`。

## 課程和主題

- `state().graph` 沿用 `starry.js` 的完整節點結構，以節點 ID 為鍵。`node.spots` 有 `{id,raw,nature,by,ev,cond,ts}`。`node.src`、`claims[].src` 和 `rels[].src` 都是原始紀錄 ID。`node.needs` 為前置節點 ID，`node.conds[].of` 為對應概念 ID。`level` 為 0–4，`wrong` 和 `stale` 為獨立標記。
- `state().sources` 以原始紀錄 ID 為鍵。有 `id,kind,by,side`，可有 `text,file,at,sample`。有 `book,number,itemId` 三欄時，可以 `onJump(book,number,itemId)`。例如 `{"id":"…","kind":"page","by":"me","side":"front","book":"…","number":3,"itemId":"L1000017"}`。以當前頁面的 `Targets.index` 定位手寫行或物件，無行號的筆跡可按 `Item.id` 找。原稿中的項目可能已被移走或刪除，開頁後要重新找編號。
- `state().chapterMembers` 以章節 ID 為鍵，值是該章所含的主題 ID 陣列。章節自身取 `kind == "chapter"` 的節點，用 `course`、`order` 分組排序。示例課程有章節映射。未歸類的主題留在散頁或問題列。
- 內建微積分範例的來源帶 `sample:true`，可顯示來源文字和檔名。範例沒有本機書頁跳轉，也不帶合成的使用者掌握度。

## 寫入

- `record(book, number, items, topic, nature)` 接目前筆記、從 1 開始的頁碼和上層選擇的原稿範圍。僅收正面、作者為使用者、已保留的項目。相同手寫行在同次記錄合為一處。`topic` 用節點 ID，或精確的名稱；找不到時以手寫來源新增未歸類的問題。沒有合法原稿項目時回報錯誤。
- `nature` 固定為 `def`（定義）、`example`（例題）、`asked`（問過）、`wrong`（做錯）、`fix`（訂正）、`right`（做對）、`wrote`（寫過）。可用 `wrong:1` 之類的值指定命題條件，索引從 0 開始。
- `update(topicId, "rename", name)` 改主題名稱。`update(topicId, "mastered", "")` 記錄使用者自證，第三參數可給條件索引字串。`update(spotId, "undo", "")` 撤回個別證據；亦可用操作 ID 撤回其他 Starry 操作。`update(topicId, "delete", "")` 撤回主題建立操作。
- `ways(goal, known)` 直接轉回 `Starry.ways` 的陣列，每項為 `{need:[…],via:[…]}`。

## AI 記得的

`remember()` 回傳目前有使用者證據的主題摘要。每列有 `{id,node,name,kind,text,claims,evidence,needs}`。`id` 是 `memory:<節點ID>`，`node` 是原本的節點 ID。`evidence[].raw` 可查 `state.sources`，文字編修和刪除僅作用於這一列。

- `update(memoryId, "rename", text)` 以使用者文字取代摘要，可用 `update(memoryId, "undo", "")` 撤回最近一次記憶編修。
- `update(memoryId, "delete", "")` 隱藏這一列。主題和原始證據仍可在主題頁檢視。

## 本機日誌

`raw-<device>.jsonl` 與 `ops-<device>.jsonl` 沿用 Starry 的原始紀錄和操作紀錄格式。每行以換行結束，重開後傳全部紀錄給 `Starry.rebuild`。新增批次先過 `Starry.check`，進程中斷時按 `.pending` 保留的偏移還原。記憶摘要的使用者編修追加到本機 `memory-<device>.jsonl`。書頁落點只保存引用，原筆跡和物件內容留在 SGP 原稿。

目前重算會受 QuickJS 的輸入、輸出和執行時間限制。大量日誌的快照折疊留待後續接入。
