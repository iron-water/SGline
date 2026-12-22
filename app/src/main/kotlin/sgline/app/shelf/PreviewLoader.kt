package sgline.app.shelf

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File

/**
 * 書卡用的頁面快照。快照由 app 存檔時產生（[Book.preview]），
 * 這裡只負責讀進來；讀不到就回 null，由畫面改畫佔位圖，不影響書架其餘部分。
 */
@Composable
internal fun rememberPreview(book: Book, maxWidthPx: Int): ImageBitmap? {
    val file = book.preview
    val key = buildString {
        append(book.id).append('\u0000')
        append(book.updated).append('\u0000')
        append(file?.path ?: "").append('\u0000')
        append(maxWidthPx)
    }
    return remember(key) { loadPreview(file, maxWidthPx) }
}

/**
 * 讀快照圖並降到不超過 [maxWidthPx] 的取樣，避免整張大圖進記憶體。
 * 任何失敗（檔案不在、不是圖、解碼爆掉）都回 null。
 */
internal fun loadPreview(file: File?, maxWidthPx: Int): ImageBitmap? {
    if (file == null || maxWidthPx <= 0) return null
    return try {
        decodeSampled(file, maxWidthPx)
    } catch (t: Throwable) {
        null
    }
}

private fun decodeSampled(file: File, maxWidthPx: Int): ImageBitmap? {
    if (!file.isFile || file.length() <= 0L) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxWidthPx) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
}
