package sgline.app.sync

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import org.json.JSONException
import sgline.app.Objects
import sgline.app.library.Library
import sgline.app.snapshot.Sheets
import sgline.scene.Obj
import sgline.scene.Paper

/** Result of a user-confirmed attempt. A continuation already received survives a later upload error. */
data class SyncResult(val continuation: String = "", val error: String? = null)

object DesktopSync {
    private data class Pairing(val origin: URI, val code: String, val token: String)
    private var pairing: Pairing? = null

    /** Blocking. Pulls a continuation when the user has authorized no book upload. */
    fun sync(context: Context, baseUrl: String, code: String, library: Library): String =
        attempt(context, baseUrl, code, library, null, Paper.DOTS).continuation

    /** Blocking. The caller flushes pending edits and passes the exact book named in the confirmation. */
    fun sync(
        context: Context,
        baseUrl: String,
        code: String,
        library: Library,
        bookId: String,
        paper: Paper = Paper.DOTS,
    ): SyncResult = attempt(context, baseUrl, code, library, bookId, paper)

    fun syncSelected(
        context: Context,
        baseUrl: String,
        code: String,
        library: Library,
        bookId: String,
        paper: Paper = Paper.DOTS,
    ): SyncResult = sync(context, baseUrl, code, library, bookId, paper)

    @Synchronized
    private fun attempt(
        context: Context,
        baseUrl: String,
        code: String,
        library: Library,
        bookId: String?,
        paper: Paper,
    ): SyncResult {
        var continuation = ""
        val error = try {
            if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) {
                throw SyncFailure("區網 HTTP 同步僅適用於偵錯版本")
            }
            val origin = desktopAddress(baseUrl)
            val enteredCode = code.trim()
            require(pairingCode.matches(enteredCode)) { "請輸入六位數配對碼" }
            val book = bookId?.let(library::open)
            if (book != null && !book.trashed && book.pages !in 1..MAX_SYNC_PAGES) {
                throw SyncFailure("每本筆記最多可同步 999 頁")
            }
            val cached = pairing?.takeIf { it.origin == origin && it.code == enteredCode }?.token
            val peer = DesktopPeer(DesktopHttp(origin), enteredCode, cached) { token ->
                pairing = token?.let { Pairing(origin, enteredCode, it) }
            }
            peer.checkAvailable()
            if (book == null || book.trashed) {
                peer.sync(book, null) { continuation = it }
            } else {
                val staging = Files.createTempDirectory(context.cacheDir.toPath(), "sgline-sync-").toFile()
                try {
                    val objects = Objects(context, staging)
                    val archive = stageArchive(library.directory(book.id), staging) { page, output ->
                        for (item in page.items.filterIsInstance<Obj>()) objects.prepare(item)
                        val bitmap = Sheets.render(page.items, paper) { canvas, item -> objects.draw(canvas, item, false) }
                        try {
                            output.outputStream().use {
                                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) {
                                    throw SyncFailure("無法建立頁面預覽")
                                }
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    peer.sync(book, archive) { continuation = it }
                } finally {
                    staging.deleteRecursively()
                }
            }
            null
        } catch (failure: SyncFailure) {
            failure.message
        } catch (failure: SyncHttpFailure) {
            when (failure.status) {
                401 -> "配對失效，請確認電腦上的配對碼"
                403 -> "配對碼有誤或電腦拒絕區網連線"
                413 -> "同步資料超過電腦的接收上限"
                429 -> "配對嘗試過多，請稍後再試"
                else -> "電腦同步失敗（HTTP ${failure.status}）"
            }
        } catch (failure: IllegalArgumentException) {
            failure.message ?: "同步資料不正確"
        } catch (_: NoSuchElementException) {
            "找不到所選的筆記"
        } catch (_: JSONException) {
            "電腦的同步回應格式不正確"
        } catch (_: IOException) {
            "無法完成電腦同步，請確認區網連線後重試"
        } catch (_: SecurityException) {
            "此裝置未允許電腦同步所需的區網連線"
        } catch (_: LinkageError) {
            "無法載入頁面預覽所需的引擎"
        }
        return SyncResult(continuation, error)
    }
}
