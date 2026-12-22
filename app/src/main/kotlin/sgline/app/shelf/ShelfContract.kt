package sgline.app.shelf

/**
 * [Shelf] 對外發出的動作名稱，也就是 `onAction(action, id)` 的第一個參數。
 *
 * 第二個參數一律是 `id`：
 * - [TRASH]、[RESTORE]、[RENAME]：目標筆記的 [Book.id]。
 * - [COURSES]：課程的 [Book.id]；未指定課程時是空字串。
 * - [SEARCH]、[MEMORY]：空字串。
 *
 * 契約凍結在共享事實板（A-shelf 一行），不得增減或改名。
 */
object ShelfAction {
    /** 移到回收筒（不是真刪；30 天內可還原）。 */
    const val TRASH = "trash"

    /** 從回收筒還原回書架。 */
    const val RESTORE = "restore"

    /** 要求改名。書架不自己收新標題：由 app 的對話框採集後寫回 [Book.title]。 */
    const val RENAME = "rename"

    /** 打開搜尋（手寫或打字），id 為空字串。 */
    const val SEARCH = "search"

    /** 打開課程格子；id 是課程（[Book]）的 id，空字串表示未指定課程。 */
    const val COURSES = "courses"

    /** 打開「AI 記得的」，id 為空字串。 */
    const val MEMORY = "memory"

    /** 六個動作，順序固定。 */
    val ALL: List<String> = listOf(TRASH, RESTORE, RENAME, SEARCH, COURSES, MEMORY)
}
