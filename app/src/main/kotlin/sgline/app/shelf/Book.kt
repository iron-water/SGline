package sgline.app.shelf

import java.io.File

/**
 * 書架上的一本筆記（一本筆記本、一門課，或一疊散頁）。
 *
 * 書架只讀這份資料，不擁有它：書目、回收筒狀態與改名都由 app 保存，
 * [Shelf] 透過 `onAction(action, id)` 發出動作意圖，app 寫回新的清單。
 *
 * @param id 筆記的穩定識別碼（也是資料夾名稱）。
 * @param title 書名；空字串代表尚未命名，書架顯示「未命名」。
 * @param pages 頁數。
 * @param updated 最後一次改動時間（epoch 毫秒），書架用它排「繼續寫」與日期標籤。
 * @param preview 最後一頁的快照圖檔；null 或讀不到時書架顯示佔位圖示。
 * @param trashed 是否在回收筒裡；true 表示已刪除，30 天內都能還原。
 */
data class Book(
    val id: String,
    val title: String,
    val pages: Int,
    val updated: Long,
    val preview: File? = null,
    val trashed: Boolean = false,
)
