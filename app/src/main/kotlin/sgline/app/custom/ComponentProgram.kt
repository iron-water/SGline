package sgline.app.custom

import sgline.app.i18n.UiLanguage
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import sgline.scene.Box
import sgline.scene.Pt
import kotlin.math.round

internal const val COMPONENT_TIMEOUT_MS = 200
internal const val MAX_COMPONENT_BYTES = 512 * 1024
private const val MAX_CODE_CHARS = 48 * 1024
private const val MAX_STATE_CHARS = 24 * 1024
internal const val MAX_COMPONENT_TEXT_CHARS = 1200
private const val MAX_DEPTH = 24
private const val MAX_BLOCKS = 64
private const val MAX_POINTS = 512
private const val MAX_VIEW_POINTS = 4096
private const val MAX_COORDINATE = 32768.0
private val partName = Regex("[A-Za-z0-9_-]{1,48}")
private val imageName = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,119}\\.(png|jpg|jpeg|webp)", RegexOption.IGNORE_CASE)

internal data class ComponentDefinition(val title: String, val code: String, val state: JSONObject) {
    fun encode(): String = JSONObject().put("title", title).put("code", code).put("state", state).toString()

    companion object {
        fun read(data: JSONObject, inherited: ComponentDefinition? = null): ComponentDefinition {
            val title = data.field<String>("title") ?: inherited?.title ?: "自定义组件"
            val code = data.field<String>("code") ?: requireNotNull(inherited).code
            require(title.isNotBlank() && title.length <= 96 && code.isNotBlank() && code.length <= MAX_CODE_CHARS)
            val state = data.field<JSONObject>("state") ?: inherited?.state ?: JSONObject()
            return ComponentDefinition(title, code, checkedState(state))
        }
    }
}

internal data class ComponentView(val state: JSONObject, val blocks: List<Block>)

internal sealed interface Block {
    val id: String
    val box: Box

    data class Ink(override val id: String, override val box: Box, val points: List<Pt>) : Block
    data class Text(override val id: String, override val box: Box, val text: String, val latex: String?) : Block
    data class Shape(override val id: String, override val box: Box, val kind: String, val points: List<Pt>, val label: String) : Block
    data class Link(override val id: String, override val box: Box, val points: List<Pt>, val arrow: Boolean) : Block
    data class Image(override val id: String, override val box: Box, val asset: String, val label: String) : Block
    data class Control(
        override val id: String, override val box: Box, val kind: String, val label: String,
        val value: Any?, val slider: Slider?,
    ) : Block {
        fun tapValue(x: Float): Any? = when (kind) {
            "choice", "fold" -> value != true
            "slider" -> requireNotNull(slider).at(((x - box.left).toDouble() / box.width).coerceIn(0.0, 1.0))
            else -> value
        }
    }
}

internal data class Slider(val min: Double, val max: Double, val value: Double, val step: Double) {
    val fraction get() = ((value - min) / (max - min)).toFloat()

    fun at(fraction: Double): Double {
        if (fraction == 0.0) return min
        if (fraction == 1.0) return max
        val offset = fraction * (max - min)
        val snapped = if (step == 0.0) offset else round(offset / step) * step
        return (min + snapped).coerceIn(min, max)
    }
}

internal fun program(def: ComponentDefinition, width: Float, height: Float, event: JSONObject?): String {
    val args = JSONObject().put("state", def.state).put("event", event ?: JSONObject.NULL)
        .put("size", JSONObject().put("width", width.toDouble()).put("height", height.toDouble()))
    return buildString {
        appendLine("(() => {")
        appendLine("const input = JSON.parse(${JSONObject.quote(args.toString())});")
        appendLine("const output = (function (state, event, size) {")
        appendLine(def.code)
        appendLine("})(input.state, input.event, input.size);")
        appendLine("if (Array.isArray(output)) return { blocks: output, state: input.state };")
        appendLine("return { blocks: output.blocks, state: output.state === undefined ? input.state : output.state };")
        append("})()")
    }
}

internal fun readView(source: String): ComponentView {
    val data = componentObject(source)
    val blocks = requireNotNull(data.field<JSONArray>("blocks"))
    require(blocks.length() <= MAX_BLOCKS)
    val seen = HashSet<String>()
    var points = 0
    return ComponentView(checkedState(requireNotNull(data.field<JSONObject>("state"))), List(blocks.length()) { index ->
        val block = readBlock(blocks.getJSONObject(index))
        require(seen.add(block.id)) { "元件部件編號重複" }
        points += when (block) {
            is Block.Ink -> block.points.size
            is Block.Shape -> block.points.size
            is Block.Link -> block.points.size
            else -> 0
        }
        require(points <= MAX_VIEW_POINTS) { "元件圖形點數過多" }
        block
    })
}

internal fun componentObject(source: String): JSONObject {
    require(source.length <= MAX_COMPONENT_BYTES && source.encodeToByteArray().size <= MAX_COMPONENT_BYTES)
    // Android's JSON reader recursively descends containers. Check depth before invoking it.
    var depth = 0
    var quoted = false
    var escaped = false
    var previous = '\u0000'
    for (char in source) {
        if (quoted) {
            require(char >= ' ') { "元件需要 JSON 資料" }
            if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
            continue
        }
        when (char) {
            ' ', '\t', '\r', '\n' -> continue
            '"' -> {
                require(previous in "\u0000{[,:") { "元件需要 JSON 資料" }
                quoted = true
            }
            '{', '[' -> require(++depth <= MAX_DEPTH) { "元件資料層級過深" }
            '}', ']' -> require(--depth >= 0)
            ':', ',', '-', '+', '.', in '0'..'9', in "truefalsnE" -> Unit
            else -> throw IllegalArgumentException("元件需要 JSON 資料")
        }
        previous = char
    }
    require(depth == 0 && !quoted)
    val reader = JSONTokener(source)
    val value = reader.nextValue()
    require(value is JSONObject && reader.nextClean() == '\u0000') { "元件需要 JSON 物件" }
    return value
}

private fun checkedState(state: JSONObject): JSONObject {
    require(requireNotNull(state.toString()).length <= MAX_STATE_CHARS) { "元件狀態過長" }
    return state
}

internal inline fun <reified T : Any> JSONObject.field(key: String): T? {
    if (!has(key)) return null
    val value = opt(key)
    require(value is T) { "元件欄位 $key 格式錯誤" }
    return value
}

private fun JSONObject.label(key: String) = field<String>(key).orEmpty().also { require(it.length <= MAX_COMPONENT_TEXT_CHARS) }

private fun readBlock(data: JSONObject): Block {
    val id = requireNotNull(data.field<String>("id"))
    require(partName.matches(id))
    val bounds = requireNotNull(data.field<JSONArray>("box"))
    require(bounds.length() == 4)
    val x = coordinate(bounds.get(0))
    val y = coordinate(bounds.get(1))
    val width = coordinate(bounds.get(2))
    val height = coordinate(bounds.get(3))
    val box = Box(x, y, x + width, y + height)
    require(box.right > box.left && box.bottom > box.top)
    return when (data.field<String>("type")) {
        "ink" -> Block.Ink(id, box, path(data, min = 1))
        "text" -> {
            val text = data.label("text")
            val latex = data.label("latex").takeIf(String::isNotEmpty)
            require(text.isNotEmpty() || latex != null)
            Block.Text(id, box, text, latex)
        }
        "shape" -> {
            val kind = data.field<String>("kind") ?: "rect"
            val points = when (kind) {
                "line", "polyline" -> path(data, min = 2)
                "rect", "ellipse", "point", "node", "axes" -> emptyList()
                else -> throw IllegalArgumentException("未知的元件圖形")
            }
            Block.Shape(id, box, kind, points, data.label("label"))
        }
        "link" -> Block.Link(id, box, path(data, min = 2), data.field<Boolean>("arrow") ?: true)
        "image" -> {
            val asset = requireNotNull(data.field<String>("asset"))
            require(imageName.matches(asset)) { "圖片需要本地檔名" }
            Block.Image(id, box, asset, data.label("label"))
        }
        "control" -> readControl(data, id, box)
        else -> throw IllegalArgumentException("未知的元件積木")
    }
}

private fun path(data: JSONObject, min: Int): List<Pt> {
    val points = requireNotNull(data.field<JSONArray>("points"))
    require(points.length() in min..MAX_POINTS)
    return List(points.length()) { index ->
        val point = points.getJSONArray(index)
        require(point.length() == 2)
        Pt(coordinate(point.get(0)), coordinate(point.get(1)))
    }
}

private fun coordinate(value: Any): Float {
    require(value is Number)
    val number = value.toDouble()
    require(number in -MAX_COORDINATE..MAX_COORDINATE)
    return number.toFloat()
}

private fun readControl(data: JSONObject, id: String, box: Box): Block.Control {
    val kind = requireNotNull(data.field<String>("kind"))
    val slider = if (kind == "slider") {
        val min = data.field<Number>("min")?.toDouble() ?: 0.0
        val max = data.field<Number>("max")?.toDouble() ?: 1.0
        val step = data.field<Number>("step")?.toDouble() ?: 0.0
        val value = data.field<Number>("value")?.toDouble() ?: min
        val span = max - min
        require(min.isFinite() && max.isFinite() && span.isFinite() && span > 0.0)
        require(value in min..max && step in 0.0..span && (step == 0.0 || (span / step).isFinite()))
        Slider(min, max, value, step)
    } else null
    val value = when (kind) {
        "button" -> null
        "choice", "fold" -> data.field<Boolean>("value") ?: false
        "fill" -> data.label("value")
        "slider" -> requireNotNull(slider).value
        else -> throw IllegalArgumentException("未知的元件控件")
    }
    return Block.Control(id, box, kind, data.label("label"), value, slider)
}

internal val counterDefinition: ComponentDefinition get() = counterDefinition(UiLanguage.Chinese)

internal fun counterDefinition(ui: UiLanguage): ComponentDefinition = ComponentDefinition(
    ui.counter,
    """
        let count = Number.isInteger(state.count) ? state.count : 0;
        let open = state.open === true;
        if (event?.id === 'minus') count -= 1;
        if (event?.id === 'plus') count += 1;
        if (event?.id === 'amount') count = event.value;
        if (event?.id === 'details') open = event.value;
        count = Math.max(0, Math.min(12, count));
        if (event) Object.assign(state, { count, open });
        const blocks = [
            { id:'count', type:'text', box:[12,8,300,30], text:'${ui.currentCount} ' + count },
            { id:'minus', type:'control', kind:'button', box:[12,43,70,30], label:'− 1' },
            { id:'plus', type:'control', kind:'button', box:[92,43,70,30], label:'＋ 1' },
            { id:'amount', type:'control', kind:'slider', box:[12,77,254,40], label:'${ui.adjustCount}', min:0, max:12, step:1, value:count },
            { id:'details', type:'control', kind:'fold', box:[12,122,138,30], label:'${ui.instructions}', value:open },
        ];
        if (open) blocks.push({ id:'hint', type:'text', box:[12,154,360,24], text:'${ui.counterHelp}' });
        return blocks;
    """.trimIndent(),
    JSONObject().put("count", 0).put("open", false),
)
