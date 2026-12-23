package sgline.app.shelf

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val previewDispatcher = Dispatchers.IO.limitedParallelism(2)

/** 換書或快照更新時先清空舊圖。卡片離開畫面後，過期解碼不能回填下一張卡。 */
@Composable
internal fun rememberPreview(book: Book, maxWidthPx: Int): ImageBitmap? {
    val file = book.preview ?: return null
    return key(book.id, book.updated, file, maxWidthPx) {
        produceState<ImageBitmap?>(initialValue = null) {
            value = withContext(previewDispatcher) { loadPreview(file, maxWidthPx) }
        }.value
    }
}

/** 同時限制兩軸，避免異常狹長圖整張進入記憶體。A4 的高度小於寬度的兩倍。 */
internal fun previewSample(width: Int, height: Int, maxWidthPx: Int): Int? {
    if (width <= 0 || height <= 0 || maxWidthPx <= 0) return null
    var sample = 1
    while (width > maxWidthPx.toLong() * sample || height > 2L * maxWidthPx * sample) {
        if (sample >= (1 shl 30)) return null
        sample *= 2
    }
    return sample
}

internal fun loadPreview(file: File?, maxWidthPx: Int): ImageBitmap? {
    if (file == null || maxWidthPx <= 0) return null
    return try {
        if (!file.isFile || file.length() == 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val sample = previewSample(bounds.outWidth, bounds.outHeight, maxWidthPx) ?: return null
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** 只反轉快照明度，保留藍筆、紅筆等色相與原始透明度。原圖與匯出檔不改動。 */
internal fun previewMatrix(paper: Float, ink: Float): FloatArray {
    // 來源是 PaperRaster 的淺色紙面 (252) 和預設墨水 (35)。
    val contrast = (ink - paper) / (252f - 35f)
    val bias = ink + contrast * 35f
    val chroma = 0.9f
    val r = -(contrast + chroma) * 0.2126f
    val g = -(contrast + chroma) * 0.7152f
    val b = -(contrast + chroma) * 0.0722f
    return floatArrayOf(
        chroma + r, g, b, 0f, bias,
        r, chroma + g, b, 0f, bias,
        r, g, chroma + b, 0f, bias,
        0f, 0f, 0f, 1f, 0f,
    )
}
