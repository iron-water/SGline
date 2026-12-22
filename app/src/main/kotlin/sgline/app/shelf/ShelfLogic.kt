package sgline.app.shelf

import java.time.Instant
import java.time.ZoneId

/** 書架目前顯示的層。 */
enum class ShelfView {
    /** 書架本體（設計稿「14 書架」）：繼續寫、散頁、書卡。 */
    SHELF,

    /** 回收筒：已刪除的筆記，可還原。 */
    TRASH,
}

/**
 * 書架的純邏輯：分組、排序、日期標籤與文案。
 *
 * 不碰 Android、Compose 與檔案系統，可在 JVM 上直接測。
 * 時間一律由呼叫端傳入 `now` 與 `zone`，同一輸入必得同一輸出。
 */
object ShelfLogic {
    private val byRecency: Comparator<Book> = compareByDescending<Book> { it.updated }.thenBy { it.id }

    /** 書架上的筆記（不在回收筒），最後改動的在前。 */
    fun alive(books: List<Book>): List<Book> = books.filterNot { it.trashed }.sortedWith(byRecency)

    /** 回收筒裡的筆記，最後改動的在前。 */
    fun trashed(books: List<Book>): List<Book> = books.filter { it.trashed }.sortedWith(byRecency)

    /** 「繼續寫」指向最後改動的那本；書架是空的時回傳 null。 */
    fun continueWriting(books: List<Book>): Book? = alive(books).firstOrNull()

    /** 今天（依 [zone] 的本地日期）改動過的筆記，順序同 [alive]。 */
    fun writtenToday(books: List<Book>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Book> {
        val today = localDate(now, zone)
        return alive(books).filter { localDate(it.updated, zone) == today }
    }

    /** 最後一頁的頁碼；還沒有任何頁面時算第 1 頁。 */
    fun lastPage(pages: Int): Int = pages.coerceAtLeast(1)

    /** 日期標籤：今天、昨天、同年級的「月/日」，跨年帶年份。 */
    fun day(epochMs: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val d = localDate(epochMs, zone)
        val t = localDate(now, zone)
        return when {
            d == t -> "今天"
            d == t.minusDays(1) -> "昨天"
            d.year == t.year -> "${d.monthValue}/${d.dayOfMonth}"
            else -> "${d.year}/${d.monthValue}/${d.dayOfMonth}"
        }
    }

    /** 書名；尚未命名時給「未命名」。 */
    fun displayTitle(book: Book): String = if (book.title.isBlank()) "未命名" else book.title

    /** 書卡第二行：「37 頁，昨天」。 */
    fun meta(book: Book, now: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        "${book.pages.coerceAtLeast(0)} 頁，${day(book.updated, now, zone)}"

    /** 「繼續寫」卡片右側：「函數列的一致收斂，第 3 頁」。 */
    fun continueCaption(book: Book): String = "${displayTitle(book)}，第 ${lastPage(book.pages)} 頁"

    /** 散頁區標題：「今天寫了 5 本」；今天還沒動筆時說「今天還沒寫」。 */
    fun todayHeadline(count: Int): String = if (count > 0) "今天寫了 $count 本" else "今天還沒寫"

    /** 改名用的清理：去掉前後空白；空白字串代表取消（回傳 null）。 */
    fun cleanTitle(raw: String): String? = raw.trim().ifEmpty { null }

    /** 書脊灰階（0..3），只由 [Book.id] 穩定決定。 */
    fun spineTone(book: Book): Int = (book.id.hashCode() and 0x7fffffff) % 4

    private fun localDate(epochMs: Long, zone: ZoneId) =
        Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
}
