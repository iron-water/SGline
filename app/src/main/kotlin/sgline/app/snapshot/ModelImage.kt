package sgline.app.snapshot

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Base64
import java.io.ByteArrayOutputStream
import sgline.scene.Box

internal const val MODEL_EDGE = 1300
private const val MODEL_JPEG_BYTES = 384 * 1024

internal fun Bitmap.addNumbers(area: Box, labels: List<SnapshotTarget>) {
    val sx = width / area.width
    val sy = height / area.height
    val canvas = Canvas(this)
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff34383c.toInt()
        textSize = (10f * sy).coerceIn(9f, 18f)
    }
    val backing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xecffffff.toInt() }
    val gutter = 3f
    val labelHeight = text.descent() - text.ascent() + 2f
    for (target in labels) {
        val box = target.box
        if (!box.intersects(area)) continue
        val w = text.measureText(target.id) + 4f
        val left = (box.left - area.left) * sx - w - gutter
        val right = (box.right - area.left) * sx + gutter
        val center = (box.top + box.height / 2f - area.top) * sy - labelHeight / 2f
        val (x, y) = when {
            left >= 0f -> left to center
            right + w <= width -> right to center
            else -> (box.left - area.left) * sx to ((box.top - area.top) * sy - labelHeight - gutter)
        }
        val clampedX = x.coerceIn(0f, maxOf(0f, width - w))
        val clampedY = y.coerceIn(0f, maxOf(0f, height - labelHeight))
        canvas.drawRoundRect(clampedX, clampedY, clampedX + w, clampedY + labelHeight, 2f, 2f, backing)
        canvas.drawText(target.id, clampedX + 2f, clampedY + 1f - text.ascent(), text)
    }
}

/** Both the pixel and encoded byte limits apply even when the subject is a full-page photo. */
internal fun Bitmap.asModelImage(): String {
    val out = ByteArrayOutputStream()
    var image = this
    try {
        while (true) {
            for (quality in 88 downTo 56 step 16) {
                out.reset()
                check(image.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "Cannot encode page image" }
                if (out.size() <= MODEL_JPEG_BYTES) {
                    return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                }
            }
            val w = (image.width * .75f).toInt().coerceAtLeast(1)
            val h = (image.height * .75f).toInt().coerceAtLeast(1)
            check(w != image.width || h != image.height) { "Page image exceeds the encoded size limit" }
            val smaller = Bitmap.createScaledBitmap(image, w, h, true)
            if (image !== this) image.recycle()
            image = smaller
        }
    } finally {
        if (image !== this) image.recycle()
    }
}
