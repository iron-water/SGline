package sgline.app.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import sgline.app.i18n.UiLanguage
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Page

object Export {
    fun markdown(pages: List<Page>, title: String, ui: UiLanguage = UiLanguage.Chinese): String =
        noteMarkdown(pages, title, ui)

    /** [images] are rendered from the public page items, with seam sheets in export order. */
    fun pdf(images: List<Bitmap>, output: OutputStream) {
        require(images.isNotEmpty() && images.none { it.isRecycled }) { "No usable PDF pages" }
        pdfPages(output) { consume -> images.forEach(consume) }
    }

    /** Consume pages as the renderer produces them, releasing each bitmap after finishPage. */
    fun pdfPages(output: OutputStream, render: ((Bitmap) -> Unit) -> Unit) {
        val document = PdfDocument()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var index = 0
        try {
            render { image ->
                val info = PdfDocument.PageInfo.Builder(PAGE_W.toInt(), PAGE_H.toInt(), ++index).create()
                val bitmap = if (image.config == Bitmap.Config.HARDWARE) {
                    image.copy(Bitmap.Config.ARGB_8888, false) ?: throw IOException("Cannot read PDF page bitmap")
                } else image
                try {
                    val page = document.startPage(info)
                    try {
                        val scale = minOf(PAGE_W / bitmap.width, PAGE_H / bitmap.height)
                        val x = (PAGE_W - bitmap.width * scale) / 2
                        val y = (PAGE_H - bitmap.height * scale) / 2
                        page.canvas.drawColor(Color.WHITE)
                        page.canvas.drawBitmap(bitmap, null, RectF(x, y, PAGE_W - x, PAGE_H - y), paint)
                    } finally { document.finishPage(page) }
                } finally { if (image !== bitmap) bitmap.recycle() }
            }
            require(index > 0) { "No usable PDF pages" }
            document.writeTo(output)
        } finally { document.close() }
    }

    fun importAsset(context: Context, uri: Uri, dir: File): List<String> {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open import document")
        return input.use { importPngs(it, dir) }
    }

    fun importBytes(bytes: ByteArray, dir: File): List<String> {
        require(bytes.size in 1..MAX_IMPORT_BYTES) { "Import must contain 1 byte to 32 MiB" }
        return ByteArrayInputStream(bytes).use { importPngs(it, dir) }
    }
}
