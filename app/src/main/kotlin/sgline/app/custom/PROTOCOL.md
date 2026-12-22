# 自製元件腳本

紙面物件的 `body` 是含 `title`、`code`、`state` 的 JSON 物件。`code` 是 JavaScript 函式本體，可讀取 `state`、`event` 和 `size`，其中 `size.width` 與 `size.height` 以頁面點為單位。使用 `return` 回傳積木陣列，或回傳 `{blocks, state}`。後者的 `state` 可取代原有狀態。陣列形式也可在事件處理時直接修改 `state`。

```js
const n = state.n ?? 0;
if (event?.id === 'next') state.n = n + 1;
return [
    {id: 'readout', type: 'text', box: [12, 8, 200, 24], text: `計數 ${state.n ?? n}`},
    {id: 'next', type: 'control', kind: 'button', box: [12, 40, 84, 30], label: '加一'},
];
```

`event` 在首次顯示、重開和匯出時為 `null`。這些情況請依既有狀態產生畫面。每次操作開一個新的 QuickJS 引擎，執行與回傳資料共用 200 ms、16 MiB 上限。腳本只能取得這個元件的資料。

## 積木

每塊積木都有唯一的 `id` 和 `box: [x, y, width, height]`。`box` 和 `points: [[x, y], ...]` 以元件左上角為原點。頁面上的部件編號由物件編號和積木 ID 組成，例如 `C1.next`。部件會裁切至積木和元件外框。

| `type` | 欄位 |
| --- | --- |
| `ink` | `points`，單點或折線 |
| `text` | `text` 或 `latex`。有公式時用排版引擎繪製，`text` 可做純文字退化 |
| `shape` | `kind` 為 `rect`、`ellipse`、`point`、`node`、`axes`、`line` 或 `polyline`。後兩種提供 `points`。可加 `label` |
| `link` | `points`。`arrow` 預設為 `true` |
| `image` | `asset` 為本地預備圖片的檔名。可加 `label`。若主程式尚未提供圖片則顯示標籤 |
| `control` | `kind` 和 `label`。`choice`、`fold` 用布林 `value`，`fill` 用字串 `value`，`slider` 用數值 `value`、`min`、`max`、`step`。`button` 只需文字 |

點按控件時，`event.type` 為 `tap`，並帶積木的 `id`、`kind`、候選 `value` 和元件座標 `x`、`y`。拖動滑桿時，類型為 `drag`，另帶起點 `fromX`、`fromY`。提交填空時，類型為 `fill`，`value` 是使用者輸入。腳本可依事件決定要不要更新狀態。更新後的元件交給筆記用原本的編輯紀錄儲存。

## 元件庫

留下的正面元件可儲存在元件庫。名稱取自標題，若重複則附加序號。檔案保存程式與狀態。AI 工具的固定參數 `{id, state}` 可引用元件庫名稱，也能引用內建的 `counter`。將引用展開成含程式的紙面資料後，重開或匯入筆記時可直接執行。紙面匯出 Markdown 時，文字、公式、圖標籤與控件目前的值可供閱讀。
