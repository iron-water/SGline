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
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Page

object Export {
    fun markdown(pages: List<Page>, title: String): String = noteMarkdown(pages, title)

    /** [images] are rendered from the public page items, with seam sheets in export order. */
    fun pdf(images: List<Bitmap>, output: OutputStream) {
        require(images.isNotEmpty() && images.none { it.isRecycled }) { "No usable PDF pages" }
        val document = PdfDocument()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val converted = mutableListOf<Bitmap>()
        try {
            images.forEachIndexed { index, image ->
                val info = PdfDocument.PageInfo.Builder(PAGE_W.toInt(), PAGE_H.toInt(), index + 1).create()
                val bitmap = if (image.config == Bitmap.Config.HARDWARE) {
                    val copy = image.copy(Bitmap.Config.ARGB_8888, false) ?: throw IOException("Cannot read PDF page bitmap")
                    converted.add(copy)
                    copy
                } else {
                    image
                }
                val page = document.startPage(info)
                try {
                    val scale = minOf(PAGE_W / bitmap.width, PAGE_H / bitmap.height)
                    val insetX = (PAGE_W - bitmap.width * scale) / 2
                    val insetY = (PAGE_H - bitmap.height * scale) / 2
                    page.canvas.drawColor(Color.WHITE)
                    page.canvas.drawBitmap(bitmap, null, RectF(insetX, insetY, PAGE_W - insetX, PAGE_H - insetY), paint)
                } finally {
                    document.finishPage(page)
                }
            }
            document.writeTo(output)
        } finally {
            try {
                document.close()
            } finally {
                converted.forEach(Bitmap::recycle)
            }
        }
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
