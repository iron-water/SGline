package sgline.app.custom

import sgline.app.i18n.UiLanguage
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject
import sgline.ai.QuickJs
import sgline.math.Formula
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Pt
import sgline.scene.Side

private const val MAX_FRAMES = 48
private const val MAX_PREPARED_IMAGE_BYTES = 24L * 1024 * 1024
private val emptyArt = ComponentArt()

/** A component instance stays in the notebook. The optional image resolver supplies prepared, authorized assets. */
class Custom internal constructor(
    root: File,
    private val formula: ((String) -> Formula)?,
    private val image: ((String) -> Bitmap?)?,
    private val evaluate: (String, Int) -> String,
) {
    constructor(root: File, formula: ((String) -> Formula)? = null, image: ((String) -> Bitmap?)? = null) :
        this(root, formula, image, QuickJs::eval)

    private data class Key(val body: String, val width: Float, val height: Float)
    private data class Frame(val definition: ComponentDefinition, val blocks: List<Block>, val art: ComponentArt, val imageBytes: Long)
    private val library = ComponentLibrary(root)
    private val frames = LinkedHashMap<Key, Frame?>(16, .75f, true)
    private var cachedImageBytes = 0L

    fun sample(ui: UiLanguage = UiLanguage.Chinese): String = counterDefinition(ui).encode()

    /** Expands the tool's {id, state} reference into a body that can open without the library. */
    fun materialize(body: String): String = resolve(body).encode()

    /** Runs code and loads any referenced local drawing resources on a worker. */
    fun prepare(o: Obj) {
        if (o.kind != "component") return
        val key = key(o)
        synchronized(frames) { if (frames.containsKey(key)) return }
        val frame = recover {
            val definition = resolve(o.body)
            val blocks = run(definition, o.box).blocks
            val (art, imageBytes) = resources(blocks)
            Frame(definition, blocks, art, imageBytes)
        }
        synchronized(frames) {
            if (frames.containsKey(key)) return
            frames[key] = frame
            cachedImageBytes += frame?.imageBytes ?: 0L
            val entries = frames.values.iterator()
            while (frames.size > MAX_FRAMES || cachedImageBytes > MAX_PREPARED_IMAGE_BYTES) {
                cachedImageBytes -= entries.next()?.imageBytes ?: 0L
                entries.remove()
            }
        }
    }

    fun draw(c: Canvas, o: Obj, dark: Boolean, ui: UiLanguage = UiLanguage.Chinese) {
        if (o.kind != "component") return
        val frame = cached(o)
        drawComponent(c, o, dark, frame?.blocks, frame?.art ?: emptyArt, ui)
    }

    fun parts(o: Obj): Map<String, Box> {
        val frame = cached(o) ?: return emptyMap()
        return buildMap {
            for (block in frame.blocks) {
                val id = "${o.id}.${block.id}"
                visible(o, block.box)?.let { put(id, it) }
                val formula = frame.art.formulas[block.id] ?: continue
                val scale = formulaScale(formula, block.box)
                for ((part, bounds) in formula.parts) {
                    val local = Box(bounds.left * scale, bounds.top * scale, bounds.right * scale, bounds.bottom * scale)
                        .translate(block.box.left, block.box.top)
                    val clipped = intersection(local, block.box) ?: continue
                    visible(o, clipped)?.let { put("$id.$part", it) }
                }
            }
        }
    }

    /** A lightweight hit test for the host gesture handler. [p] is in page coordinates. */
    fun controlAt(o: Obj, p: Pt): String? = cached(o)?.let { control(o, it, p) }?.let { "${o.id}.${it.id}" }

    fun fillTarget(o: Obj, p: Pt): String? = cached(o)?.let { control(o, it, p) }
        ?.takeIf { it.kind == "fill" }?.let { "${o.id}.${it.id}" }

    /** Runs a click on a worker. The caller commits the returned instance as an edit. */
    fun tap(o: Obj, p: Pt): Obj? {
        if (!o.box.contains(p.x, p.y)) return null
        prepare(o)
        val frame = cached(o) ?: return null
        val block = control(o, frame, p) ?: return null
        return interact(o, frame, pointerEvent("tap", o, block, p))
    }

    /** Sliders capture drags starting on their bounds. Other drags remain handwriting. */
    fun canDrag(o: Obj, start: Pt): Boolean = cached(o)?.let { control(o, it, start) }?.kind == "slider"

    fun drag(o: Obj, start: Pt, end: Pt): Obj? {
        if (!end.x.isFinite() || !end.y.isFinite()) return null
        prepare(o)
        val frame = cached(o) ?: return null
        val block = control(o, frame, start)?.takeIf { it.kind == "slider" } ?: return null
        val event = pointerEvent("drag", o, block, end)
            .put("fromX", start.x.toDouble() - o.box.left).put("fromY", start.y.toDouble() - o.box.top)
        return interact(o, frame, event)
    }

    /** Delivers text explicitly submitted for a fill control. */
    fun fill(o: Obj, part: String, text: String): Obj? {
        if (text.length > MAX_COMPONENT_TEXT_CHARS) return null
        prepare(o)
        val frame = cached(o) ?: return null
        val id = part.removePrefix("${o.id}.")
        val block = frame.blocks.filterIsInstance<Block.Control>().firstOrNull {
            it.id == id && it.kind == "fill" && visible(o, it.box) != null
        } ?: return null
        return interact(o, frame, event("fill", block, text))
    }

    fun save(o: Obj): String {
        require(o.kind == "component" && o.side == Side.FRONT && o.kept) { "請先留下正面的元件" }
        prepare(o)
        val frame = requireNotNull(cached(o)) { "元件無法顯示" }
        val name = library.save(frame.definition)
        synchronized(frames) { frames.values.removeAll { it == null } }
        return name
    }

    fun list(): List<String> = library.list()

    fun load(name: String): String = library.read(name).encode()

    /** Plain Markdown for public exports. It contains the rendered content and current control values. */
    fun markdown(o: Obj, ui: UiLanguage = UiLanguage.Chinese): String {
        if (o.kind != "component" || o.side != Side.FRONT || !o.kept) return ""
        val key = key(o)
        val frame = synchronized(frames) {
            if (frames.containsKey(key)) frames[key] ?: return "[${ui.componentError}]" else null
        }
        val definition = frame?.definition ?: recover { resolve(o.body) } ?: return "[${ui.componentError}]"
        val blocks = frame?.blocks ?: recover { run(definition, o.box).blocks } ?: return "[${ui.componentError}]"
        return buildString {
            appendLine("**${plain(definition.title)}**")
            for (block in blocks) {
                if (visible(o, block.box) == null) continue
                val text = when (block) {
                    is Block.Ink -> ui.inkStrokes
                    is Block.Text -> listOfNotNull(block.text.takeIf(String::isNotEmpty), block.latex).joinToString(" ")
                    is Block.Shape -> block.label.ifEmpty { ui.shape }
                    is Block.Link -> if (block.arrow) ui.arrow else ui.connection
                    is Block.Image -> block.label.ifEmpty { ui.image }
                    is Block.Control -> listOfNotNull(block.label.takeIf(String::isNotEmpty), controlValue(block, ui)).joinToString(" ")
                }
                if (text.isNotBlank()) appendLine("- ${plain(text)}")
            }
        }.trimEnd()
    }

    private fun resolve(body: String): ComponentDefinition {
        val data = componentObject(body)
        if (data.has("code")) return ComponentDefinition.read(data)
        val name = requireNotNull(data.field<String>("id")) { "缺少元件編號或程式碼" }
        val template = if (name == "counter") counterDefinition else library.read(name)
        return ComponentDefinition.read(data, template)
    }

    private fun run(definition: ComponentDefinition, box: Box, event: JSONObject? = null): ComponentView {
        require(box.width.isFinite() && box.height.isFinite() && box.width > 0f && box.height > 0f)
        return readView(evaluate(program(definition, box.width, box.height, event), COMPONENT_TIMEOUT_MS))
    }

    private fun interact(o: Obj, frame: Frame, event: JSONObject): Obj? = recover {
        val definition = frame.definition
        val next = run(definition, o.box, event).state
        if (next.toString() == definition.state.toString()) null else o.copy(body = definition.copy(state = next).encode())
    }

    private fun control(o: Obj, frame: Frame, p: Pt): Block.Control? {
        if (!o.box.contains(p.x, p.y)) return null
        return frame.blocks.lastOrNull { it is Block.Control && visible(o, it.box)?.contains(p.x, p.y) == true }
            as? Block.Control
    }

    private fun event(type: String, block: Block.Control, value: Any?): JSONObject = JSONObject()
        .put("type", type).put("id", block.id).put("kind", block.kind).put("value", value ?: JSONObject.NULL)

    private fun pointerEvent(type: String, o: Obj, block: Block.Control, p: Pt): JSONObject {
        val x = p.x.toDouble() - o.box.left
        val y = p.y.toDouble() - o.box.top
        return event(type, block, block.tapValue(x.toFloat())).put("x", x).put("y", y)
    }

    private fun resources(blocks: List<Block>): Pair<ComponentArt, Long> {
        val formulas = mutableMapOf<String, Formula>()
        val images = mutableMapOf<String, Bitmap>()
        val byAsset = mutableMapOf<String, Bitmap?>()
        var bytes = 0L
        for (block in blocks) when (block) {
            is Block.Text -> block.latex?.let { source ->
                recover { formula?.invoke(source) }?.let { formulas[block.id] = it }
            }
            is Block.Image -> {
                if (!byAsset.containsKey(block.asset)) {
                    val bitmap = recover { image?.invoke(block.asset) }
                    val memory = bitmap?.byteCount?.toLong() ?: 0L
                    byAsset[block.asset] = if (bytes + memory <= MAX_PREPARED_IMAGE_BYTES) {
                        bytes += memory
                        bitmap
                    } else null
                }
                byAsset[block.asset]?.let { images[block.id] = it }
            }
            else -> Unit
        }
        return ComponentArt(formulas, images) to bytes
    }

    private fun key(o: Obj) = Key(o.body, o.box.width, o.box.height)
    private fun cached(o: Obj): Frame? = if (o.kind == "component") synchronized(frames) { frames[key(o)] } else null
}

private fun visible(o: Obj, local: Box) = intersection(local.translate(o.box.left, o.box.top), o.box)

private fun intersection(a: Box, b: Box): Box? {
    val clipped = Box(maxOf(a.left, b.left), maxOf(a.top, b.top), minOf(a.right, b.right), minOf(a.bottom, b.bottom))
    return clipped.takeIf { it.width > 0f && it.height > 0f }
}

private fun controlValue(block: Block.Control, ui: UiLanguage): String? = when (block.kind) {
    "choice" -> if (block.value == true) ui.checked else ui.unchecked
    "fold" -> if (block.value == true) ui.expanded else ui.collapsed
    "slider" -> block.value.toString().removeSuffix(".0")
    "fill" -> (block.value as String).ifEmpty { "＿＿" }
    else -> null
}

private fun plain(text: String) = buildString {
    for (char in text) {
        if (char in "\\`*_[]<>#!&~") append('\\')
        append(if (char.isISOControl()) ' ' else char)
    }
}

private inline fun <T> recover(block: () -> T): T? = try {
    block()
} catch (_: IllegalArgumentException) {
    null
} catch (_: JSONException) {
    null
} catch (_: IOException) {
    null
} catch (_: LinkageError) {
    null
}
