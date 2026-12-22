# SGline 區網互傳 v1

平板使用者開啟「傳到電腦」後，將畫面顯示的 HTTP 網址與六位數配對碼交給電腦端。`GET /` 提供同源網頁。電腦工具可直接使用下列 API。保留配對碼前導零。請使用可信任區網，區網連線使用明文 HTTP。服務監聽開啟當下 Wi-Fi、有線網路的私有 IPv4 位址並限制同子網，另在同一埠監聽 `127.0.0.1`。模擬器轉接後從電腦使用 `http://127.0.0.1:<轉接埠>/`。

| 方法及路徑 | 請求 | 成功回應 |
| --- | --- | --- |
| `POST /api/pair` | `Content-Type: application/json`，UTF-8 `{"code":"012345"}` | `200`，JSON `{"token":"…","expiresIn":600}`，`expiresIn` 為剩餘秒數 |
| `POST /api/upload` | `Authorization: Bearer <token>`，原始檔案或 UTF-8 文字，`Content-Type` 見下文。`X-SGline-Pin: true` 為釘成題目，省略或 `false` 為傳入目前正面 | `204` |
| `GET /api/download?type=md` | `Authorization: Bearer <token>`。`type` 必須是 `png`、`pdf`、`md` 或 `tex` | `200`，原始匯出內容，帶 `Content-Type` 及附件檔名 |
| `DELETE /api/pair` | `Authorization: Bearer <token>` | `204`，撤銷配對及同次開啟的配對碼 |

上傳接受 `text/plain`（UTF-8，傳輸上限 256 KiB）、`image/png`、`image/jpeg`、`image/webp`、`image/gif` 和 `application/pdf`（最多 16 MiB）。`POST` 需送 `Content-Length`，可加 `Expect: 100-continue`。平板匯入器仍會驗證內容及版面限制。下載最多 32 MiB。`png`、`pdf`、`md`、`tex` 的回應類型依序為 `image/png`、`application/pdf`、`text/markdown; charset=utf-8`、`application/x-tex; charset=utf-8`。

每次開啟只配對一次，配對碼與權杖最長有效 10 分鐘。關閉服務、到期或電腦端斷開後，請在平板重新開啟互傳取得新碼。客戶端以記憶體保存權杖，從配對時的同一 IP 使用。瀏覽器 API 僅接受同源，權杖只可放 `Authorization`。配對和傳輸分別每分鐘最多 5 和 30 次。請逐項傳輸，遇 `429` 或 `503` 依 `Retry-After` 等候。錯誤為 JSON `{"error":"…"}`。`401` 表示配對碼或權杖無效，`409` 表示本次已配對或斷開，`404` 可表示目前沒有可匯出的內容。

## Android 接線

`sgline.app.transfer.Exchange(context, receive, send)` 實作 `Closeable`。App 只在使用者操作後呼叫 `start(): String`，再讀取 `code: String` 顯示。`close()` 停止監聽並使舊配對失效。App 可重用實例再 `start()`。`receive(bytes, mime, pin)` 和 `send(type)` 在服務 IO 執行緒上呼叫，每次只執行一筆傳輸。回呼應等待操作完成後返回。`send` 回傳空位元組代表目前沒有可匯出的內容。已進入 App 回呼的操作由 App 管理，提交前再次檢查互傳面板與正面。

App 按目前正面與使用者選取範圍處理回呼，匯出只取可公開的保留項目。服務只提供這兩個回呼及隨 App 打包的網頁，沒有筆記庫路徑、原始日誌或背景同步端點。Obsidian 的平板主動增量同步走其獨立協定。
