package sgline.app.export

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import kotlin.math.roundToInt

internal const val MAX_IMPORT_BYTES = 32 * 1024 * 1024
private const val MAX_PDF_PAGES = 32
private const val MAX_EDGE = 2048
private const val MAX_PNG_BYTES = 96L * 1024 * 1024
private val pdfHeader = "%PDF-".toByteArray(Charsets.US_ASCII)
private val pngBasename = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,119}\\.png", RegexOption.IGNORE_CASE)

internal fun isPngAssetName(name: String): Boolean = pngBasename.matches(name)

internal fun importPngs(input: InputStream, dir: File): List<String> {
    val assets = dir.toPath()
    Files.createDirectories(assets)
    require(!Files.isSymbolicLink(assets)) { "Invalid asset directory" }
    val staging = Files.createTempDirectory(assets, ".import-").toFile()
    val committed = mutableListOf<File>()
    try {
        val encoded = File(staging, "input")
        encoded.outputStream().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_IMPORT_BYTES) { "Import exceeds 32 MiB" }
                output.write(buffer, 0, count)
            }
            require(total != 0) { "Import is empty" }
        }

        val rendered = mutableListOf<File>()
        var pngBytes = 0L
        fun writePng(bitmap: Bitmap) {
            val png = File(staging, "asset-${UUID.randomUUID()}.png")
            png.outputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw IOException("Cannot encode imported page as PNG")
                }
                output.fd.sync()
            }
            pngBytes += png.length()
            require(pngBytes <= MAX_PNG_BYTES) { "Imported PNGs exceed 96 MiB" }
            rendered.add(png)
        }

        val isPdf = encoded.inputStream().buffered().use { stream ->
            pdfHeader.all { stream.read() == it.toInt() }
        }
        if (isPdf) {
            renderPdf(encoded, ::writePng)
        } else {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(encoded)) { decoder, info, _ ->
                val (width, height) = boundedSize(info.size.width, info.size.height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(width, height)
            }
            try {
                writePng(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
        for (png in rendered) {
            val destination = File(dir, png.name)
            Files.move(png.toPath(), destination.toPath())
            committed.add(destination)
        }
        return committed.map { it.name }
    } catch (failure: Exception) {
        for (file in committed) {
            try {
                Files.deleteIfExists(file.toPath())
            } catch (cleanup: IOException) {
                failure.addSuppressed(cleanup)
            }
        }
        throw failure
    } finally {
        staging.deleteRecursively()
    }
}

private fun renderPdf(input: File, writePng: (Bitmap) -> Unit) {
    val fd = ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer = try {
        PdfRenderer(fd)
    } catch (failure: Exception) {
        try {
            fd.close()
        } catch (cleanup: IOException) {
            failure.addSuppressed(cleanup)
        }
        throw failure
    }
    renderer.use { pdf ->
        require(pdf.pageCount in 1..MAX_PDF_PAGES) { "PDF must have 1 to 32 pages" }
        for (index in 0 until pdf.pageCount) {
            pdf.openPage(index).use { page ->
                val (width, height) = boundedSize(page.width, page.height, allowUpscaling = true)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.WHITE)
                    val transform = Matrix().apply {
                        setScale(width.toFloat() / page.width, height.toFloat() / page.height)
                    }
                    page.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    writePng(bitmap)
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}

private fun boundedSize(width: Int, height: Int, allowUpscaling: Boolean = false): Pair<Int, Int> {
    require(width > 0 && height > 0) { "Invalid image dimensions" }
    val fit = MAX_EDGE.toDouble() / maxOf(width, height)
    val scale = if (allowUpscaling) fit else minOf(1.0, fit)
    return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
}
