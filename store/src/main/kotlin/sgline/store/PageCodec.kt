package sgline.store

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Brush
import sgline.scene.Edit
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.Page
import sgline.scene.Pt
import sgline.scene.QA
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.Tool

internal const val MAX_PAYLOAD_BYTES = 64 * 1024 * 1024
internal const val LOG_DIGEST_BYTES = 32

internal class SavedPage(val logEnd: Long, val logDigest: ByteArray, val page: Page)

internal object PageCodec {
    fun encode(edit: Edit): ByteArray = PayloadWriter().apply {
        string(edit.action)
        long(edit.time)
        vector(edit.put) { item(it) }
        vector(edit.remove) { string(it) }
        optional(edit.answer) { answer(it) }
    }.bytes()

    fun decodeEdit(bytes: ByteArray): Edit = decode(bytes) {
        Edit(
            action = string(),
            time = long(),
            put = vector(minBytes = 6) { item() },
            remove = vector(minBytes = 1) { string() },
            answer = optional { answer() },
        )
    }

    fun encode(snapshot: SavedPage): ByteArray = PayloadWriter().apply {
        long(snapshot.logEnd)
        raw(snapshot.logDigest)
        vector(snapshot.page.items) { item(it) }
        vector(snapshot.page.answers) { answer(it) }
    }.bytes()

    fun decodeSnapshot(bytes: ByteArray): SavedPage = decode(bytes) {
        SavedPage(long(), raw(LOG_DIGEST_BYTES), Page(vector(minBytes = 6) { item() }, vector(minBytes = 3) { answer() }))
    }

    private fun <T> decode(bytes: ByteArray, read: PayloadReader.() -> T): T {
        val reader = PayloadReader(bytes)
        return reader.read().also { reader.requireEnd() }
    }
}

private val authors = listOf(Author.USER, Author.AI)
private val sides = listOf(Side.FRONT, Side.BACK)
private val tools = listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.LASSO, Tool.PAN, Tool.PARTIAL)
private const val STROKE = 1
private const val OBJECT = 2
// Tag 1 remains byte-for-byte SGP1. Tag 3 adds the strip anchor and fold bit before the points.
private const val STRIP_STROKE = 3

private class PayloadWriter {
    private val buffer = PayloadBuffer()
    private val data = DataOutputStream(buffer)
    private val utf8 = Charsets.UTF_8.newEncoder()

    fun bytes(): ByteArray = buffer.toByteArray()
    fun raw(bytes: ByteArray) = data.write(bytes)
    fun int(value: Int) = data.writeInt(Integer.reverseBytes(value))
    fun long(value: Long) = data.writeLong(java.lang.Long.reverseBytes(value))
    private fun float(value: Float) = int(value.toRawBits())
    private fun bool(value: Boolean) = data.writeBoolean(value)

    fun string(value: String) {
        if (value.length > MAX_PAYLOAD_BYTES) throw IOException("SGP string exceeds the payload limit")
        val encoded = utf8.encode(CharBuffer.wrap(value))
        val bytes = ByteArray(encoded.remaining())
        encoded.get(bytes)
        varUInt(bytes.size)
        data.write(bytes)
    }

    fun <T> vector(values: List<T>, write: PayloadWriter.(T) -> Unit) {
        varUInt(values.size)
        for (value in values) write(value)
    }

    fun <T : Any> optional(value: T?, write: PayloadWriter.(T) -> Unit) {
        bool(value != null)
        if (value != null) write(value)
    }

    private fun <T> enumCode(value: T, choices: List<T>) {
        val code = choices.indexOf(value)
        if (code < 0) throw IOException("No SGP code for $value")
        data.writeByte(code)
    }

    fun item(item: Item) {
        data.writeByte(when (item) {
            is Stroke -> if (item.seam == null) STROKE else STRIP_STROKE
            is Obj -> OBJECT
        })
        string(item.id)
        enumCode(item.author, authors)
        enumCode(item.side, sides)
        string(item.qa)
        bool(item.kept)
        when (item) {
            is Stroke -> {
                long(item.started)
                enumCode(item.brush.tool, tools)
                int(item.brush.color)
                float(item.brush.width)
                string(item.line)
                item.seam?.let {
                    float(it)
                    bool(item.folded)
                }
                points(item.points)
            }
            is Obj -> {
                string(item.kind)
                float(item.box.left)
                float(item.box.top)
                float(item.box.right)
                float(item.box.bottom)
                string(item.body)
                optional(item.seam) { float(it) }
                bool(item.folded)
                string(item.source)
            }
        }
    }

    fun answer(answer: QA) {
        string(answer.id)
        string(answer.target)
        string(answer.calls)
    }

    private fun points(points: List<Pt>) {
        if (points.isEmpty()) throw IOException("SGP stroke has no points")
        varUInt(points.size)
        var previousX = 0
        var previousY = 0
        var previousPressure = 0
        var previousTilt = 0
        var previousMs = 0
        for (point in points) {
            val x = point.x.toRawBits()
            val y = point.y.toRawBits()
            val pressure = point.pressure.toRawBits()
            val tilt = point.tilt.toRawBits()
            val elapsed = point.ms - previousMs
            varUInt(x xor previousX)
            varUInt(y xor previousY)
            varUInt(pressure xor previousPressure)
            varUInt(tilt xor previousTilt)
            varUInt((elapsed shl 1) xor (elapsed shr 31))
            previousX = x
            previousY = y
            previousPressure = pressure
            previousTilt = tilt
            previousMs = point.ms
        }
    }

    private fun varUInt(value: Int) {
        var remaining = value
        do {
            val bits = remaining and 0x7f
            remaining = remaining ushr 7
            data.writeByte(if (remaining == 0) bits else bits or 0x80)
        } while (remaining != 0)
    }
}

private class PayloadBuffer : ByteArrayOutputStream() {
    override fun write(value: Int) {
        checkSize(1)
        super.write(value)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkSize(length)
        super.write(bytes, offset, length)
    }

    private fun checkSize(extra: Int) {
        if (extra > MAX_PAYLOAD_BYTES - size()) throw IOException("SGP payload exceeds the size limit")
    }
}

private class PayloadReader(bytes: ByteArray) {
    private val data = DataInputStream(ByteArrayInputStream(bytes))
    private val utf8 = Charsets.UTF_8.newDecoder()

    fun requireEnd() {
        if (data.available() != 0) throw IOException("Extra bytes in SGP payload")
    }

    fun int(): Int = Integer.reverseBytes(data.readInt())
    fun long(): Long = java.lang.Long.reverseBytes(data.readLong())
    private fun float(): Float = Float.fromBits(int())
    private fun bool(): Boolean = when (data.readUnsignedByte()) {
        0 -> false
        1 -> true
        else -> throw IOException("Invalid SGP boolean")
    }

    fun string(): String {
        val bytes = raw(count(minBytes = 1))
        return utf8.decode(ByteBuffer.wrap(bytes)).toString()
    }

    fun raw(size: Int): ByteArray = ByteArray(size).also { data.readFully(it) }

    fun <T> vector(minBytes: Int, read: PayloadReader.() -> T): List<T> {
        val count = count(minBytes)
        return buildList(minOf(count, 1024)) {
            repeat(count) { add(read()) }
        }
    }

    fun <T> optional(read: PayloadReader.() -> T): T? = if (bool()) read() else null

    private fun <T> enumCode(choices: List<T>): T =
        choices.getOrNull(data.readUnsignedByte()) ?: throw IOException("Unknown SGP enum code")

    fun item(): Item {
        val tag = data.readUnsignedByte()
        val id = string()
        val author = enumCode(authors)
        val side = enumCode(sides)
        val qa = string()
        val kept = bool()
        return when (tag) {
            STROKE, STRIP_STROKE -> {
                val started = long()
                val brush = Brush(enumCode(tools), int(), float())
                val line = string()
                val seam = if (tag == STRIP_STROKE) float() else null
                if (seam != null && !(seam > 0f && seam < PAGE_H)) throw IOException("Invalid SGP strip anchor")
                val folded = seam != null && bool()
                Stroke(id, points(), brush, started, author, side, qa, kept, line, seam, folded)
            }
            OBJECT -> Obj(
                id = id,
                kind = string(),
                box = Box(float(), float(), float(), float()),
                body = string(),
                author = author,
                side = side,
                qa = qa,
                kept = kept,
                seam = optional { float() },
                folded = bool(),
                source = string(),
            )
            else -> throw IOException("Unknown SGP item tag $tag")
        }
    }

    fun answer(): QA = QA(string(), string(), string())

    private fun points(): List<Pt> {
        var x = 0
        var y = 0
        var pressure = 0
        var tilt = 0
        var ms = 0
        val points = vector(minBytes = 5) {
            x = x xor varUInt()
            y = y xor varUInt()
            pressure = pressure xor varUInt()
            tilt = tilt xor varUInt()
            val elapsed = varUInt()
            ms += (elapsed ushr 1) xor -(elapsed and 1)
            Pt(Float.fromBits(x), Float.fromBits(y), Float.fromBits(pressure), Float.fromBits(tilt), ms)
        }
        if (points.isEmpty()) throw IOException("SGP stroke has no points")
        return points
    }

    private fun count(minBytes: Int): Int {
        val count = varUInt()
        if (count < 0 || count > data.available() / minBytes) throw IOException("SGP payload count exceeds remaining bytes")
        return count
    }

    private fun varUInt(): Int {
        var value = 0
        for (index in 0..4) {
            val byte = data.readUnsignedByte()
            val group = byte and 0x7f
            if (index == 4 && group > 0x0f) break
            value = value or (group shl (index * 7))
            if ((byte and 0x80) == 0) {
                if (index > 0 && group == 0) throw IOException("Nonminimal SGP varuint")
                return value
            }
        }
        throw IOException("SGP varuint exceeds 32 bits")
    }
}
