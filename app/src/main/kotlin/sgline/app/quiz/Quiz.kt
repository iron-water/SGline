package sgline.app.quiz

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject
import sgline.math.Formula
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Pt
import kotlin.math.roundToInt

/**
 * 題目元件：`choice` 選擇題、`fill` 填空題、`steps` 分步提示。
 *
 * `Obj.body` 是 D-ops 落紙時的原始 arguments JSON，再加上互動狀態：
 * - choice：`selected`（0 起算的選項序號；也容忍讀取舊的 `picked`）
 * - fill：`answers`（字串陣列，對應每個填空）、`active`（目前要作答的填空序號）
 * - steps：`open`（已展開的步驟序號陣列）
 *
 * `prepare` 在工作執行緒排版並放進快取；`draw` 只讀快取。
 * 傳進 `draw` 的畫布已由總控平移至 `obj.box` 左上角並裁切，所有座標都是相對於框的 pt。
 * `tap` 收到的是頁面絕對座標，內部再換算回框內座標。
 * 互動只回傳新的 [Obj]（body 已更新）或 null，持久化交給上層。
 */
object Quiz {
    /** 這個物件支援的 `Obj.kind`。 */
    val kinds: List<String> = listOf("choice", "fill", "steps")

    private const val CACHE_LIMIT = 96

    private data class Key(val kind: String, val body: String, val width: Int, val height: Int)

    private val cache = object : LinkedHashMap<Key, QuizLayout>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, QuizLayout>?): Boolean = size > CACHE_LIMIT
    }

    @Volatile private var metrics: TextMetrics = AndroidMetrics

    @Volatile private var math: (String) -> MathBox? = { null }

    private class FormulaBox(val formula: Formula) : MathBox {
        override val width: Float get() = formula.width
        override val height: Float get() = formula.height
    }

    // ── 排版 ────────────────────────────────────────────────────────────────

    /** 工作執行緒呼叫：解析 body、排版文字與公式，結果進快取供 draw/parts/tap 使用。 */
    fun prepare(o: Obj, formula: (String) -> Formula) {
        metrics = AndroidMetrics
        math = { tex -> runCatching { FormulaBox(formula(tex)) }.getOrNull() }
        layout(o)
    }

    /** 測試用入口：注入假的量測與公式來源。 */
    internal fun prepare(o: Obj, math: (String) -> MathBox?, metrics: TextMetrics) {
        this.metrics = metrics
        this.math = math
        layout(o)
    }

    /** 取得（必要時現算）版面。快取以 kind + body + 框尺寸為鍵，位置變動不必重排。 */
    internal fun layout(o: Obj): QuizLayout? {
        val width = o.box.width
        val height = o.box.height
        if (!width.isFinite() || !height.isFinite()) return null
        val w = (width * 10f).roundToInt()
        val h = (height * 10f).roundToInt()
        if (w <= 0 || h <= 0) return null
        val key = Key(o.kind, o.body, w, h)
        synchronized(cache) { cache[key]?.let { return it } }
        val built = runCatching {
            buildQuizLayout(o.kind, o.body, w / 10f, h / 10f, metrics, math)
        }.getOrNull() ?: return null
        synchronized(cache) { cache[key] = built }
        return built
    }

    // ── 繪製 ────────────────────────────────────────────────────────────────

    /** 畫布原點已在 `obj.box` 左上角且已裁切。 */
    fun draw(c: Canvas, o: Obj, dark: Boolean) {
        val layout = layout(o) ?: return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        val path = Path()
        for (shape in layout.shapes) {
            when (shape) {
                is Shape.Rect -> {
                    shape.fill?.let {
                        paint.style = Paint.Style.FILL
                        paint.color = color(it, dark)
                        c.drawRoundRect(shape.box.left, shape.box.top, shape.box.right, shape.box.bottom, shape.radius, shape.radius, paint)
                    }
                    shape.stroke?.let {
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = shape.strokeWidth
                        paint.color = color(it, dark)
                        c.drawRoundRect(shape.box.left, shape.box.top, shape.box.right, shape.box.bottom, shape.radius, shape.radius, paint)
                    }
                }
                is Shape.Text -> {
                    paint.style = Paint.Style.FILL
                    paint.textSize = shape.size
                    paint.typeface = Typeface.DEFAULT
                    paint.color = color(shape.tone, dark)
                    c.drawText(shape.text, shape.x, shape.baseline, paint)
                }
                is Shape.Math -> {
                    val formula = (shape.box as? FormulaBox)?.formula ?: continue
                    val saved = c.save()
                    try {
                        c.translate(shape.x, shape.y)
                        c.scale(shape.scale, shape.scale)
                        formula.draw(c, 0f, 0f, color(shape.tone, dark))
                    } finally {
                        c.restoreToCount(saved)
                    }
                }
                is Shape.Dot -> {
                    shape.fill?.let {
                        paint.style = Paint.Style.FILL
                        paint.color = color(it, dark)
                        c.drawCircle(shape.cx, shape.cy, shape.r, paint)
                    }
                    shape.stroke?.let {
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = shape.strokeWidth
                        paint.color = color(it, dark)
                        c.drawCircle(shape.cx, shape.cy, shape.r, paint)
                    }
                }
                is Shape.Check -> {
                    val r = shape.r
                    path.reset()
                    path.moveTo(shape.cx - r * 0.55f, shape.cy + r * 0.02f)
                    path.lineTo(shape.cx - r * 0.12f, shape.cy + r * 0.44f)
                    path.lineTo(shape.cx + r * 0.58f, shape.cy - r * 0.42f)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = r * 0.42f
                    paint.strokeCap = Paint.Cap.ROUND
                    paint.strokeJoin = Paint.Join.ROUND
                    paint.color = color(shape.tone, dark)
                    c.drawPath(path, paint)
                }
                is Shape.Chevron -> {
                    val s = shape.size
                    path.reset()
                    if (shape.down) {
                        path.moveTo(shape.cx - s, shape.cy - s * 0.45f)
                        path.lineTo(shape.cx, shape.cy + s * 0.55f)
                        path.lineTo(shape.cx + s, shape.cy - s * 0.45f)
                    } else {
                        path.moveTo(shape.cx - s * 0.45f, shape.cy - s)
                        path.lineTo(shape.cx + s * 0.55f, shape.cy)
                        path.lineTo(shape.cx - s * 0.45f, shape.cy + s)
                    }
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1.4f
                    paint.strokeCap = Paint.Cap.ROUND
                    paint.strokeJoin = Paint.Join.ROUND
                    paint.color = color(shape.tone, dark)
                    c.drawPath(path, paint)
                }
            }
        }
    }

    private fun color(tone: Tone, dark: Boolean): Int = when (tone) {
        Tone.INK -> if (dark) 0xffe6e8ea.toInt() else 0xff202124.toInt()
        Tone.MUTED -> if (dark) 0xff9aa0a6.toInt() else 0xff5f6368.toInt()
        Tone.LINE -> if (dark) 0xff4c5158.toInt() else 0xffc9ced4.toInt()
        Tone.SURFACE -> if (dark) 0xff2b2f33.toInt() else 0xfff4f6f8.toInt()
        Tone.ACCENT -> if (dark) 0xffeeeeee.toInt() else 0xff222222.toInt()
        Tone.ACCENT_SOFT -> if (dark) 0x22ffffff else 0x14000000
        Tone.ON_ACCENT -> if (dark) 0xff181818.toInt() else 0xffffffff.toInt()
    }

    // ── 編號與命中 ──────────────────────────────────────────────────────────

    /** 絕對座標的部件框，鍵含完整編號，例如 `C1.question`、`C1.option1`、`C1.blank1`、`C1.step1.body`。 */
    fun parts(o: Obj): Map<String, Box> {
        val layout = layout(o) ?: return emptyMap()
        val prefix = if (o.id.isBlank()) "" else "${o.id}."
        return layout.parts.entries.associate { (name, box) ->
            prefix + name to box.translate(o.box.left, o.box.top)
        }
    }

    /** 這一點是否落在可操作的控件上（選項、填空、步驟標頭），不論有無狀態變化。 */
    fun hit(o: Obj, p: Pt): Boolean {
        val layout = layout(o) ?: return false
        val x = p.x - o.box.left
        val y = p.y - o.box.top
        return layout.hits.any { it.box.contains(x, y) }
    }

    /** 點一下（絕對座標）。選項→選取、填空→切換作答格、步驟標頭→展開或收合；沒變化回 null。 */
    fun tap(o: Obj, p: Pt): Obj? {
        val layout = layout(o) ?: return null
        val x = p.x - o.box.left
        val y = p.y - o.box.top
        val hit = layout.hits.lastOrNull { it.box.contains(x, y) } ?: return null
        val json = runCatching { JSONObject(o.body) }.getOrNull() ?: return null
        return when (hit.type) {
            HitType.OPTION -> {
                if (o.kind != "choice") return null
                val current = ((json.opt("selected") ?: json.opt("picked")) as? Number)?.toInt() ?: -1
                if (current == hit.index) null else o.copy(body = json.put("selected", hit.index).toString())
            }
            HitType.BLANK -> {
                if (o.kind != "fill") return null
                if (layout.active == hit.index) null else o.copy(body = json.put("active", hit.index).toString())
            }
            HitType.STEP -> {
                if (o.kind != "steps") return null
                val open = readOpen(json)
                val next = if (hit.index in open) open - hit.index else open + hit.index
                val array = JSONArray()
                for (i in next.sorted()) array.put(i)
                o.copy(body = json.put("open", array).toString())
            }
        }
    }

    /** 把文字寫進目前（或第一個空白的）填空，回傳更新後的新物件。非填空題原樣傳回。 */
    fun fill(o: Obj, text: String): Obj {
        if (o.kind != "fill") return o
        val layout = layout(o) ?: return o
        val json = runCatching { JSONObject(o.body) }.getOrNull() ?: return o
        val count = blankCount(layout)
        if (count <= 0) return o
        val active = layout.active.coerceIn(0, count - 1)
        val answers = readAnswers(json, count)
        val clean = cleanAnswer(text)
        if (answers[active] == clean && (json.opt("active") as? Number)?.toInt() == active) return o
        answers[active] = clean
        var next = active
        for (j in active + 1 until count) {
            if (answers[j].isBlank()) {
                next = j; break
            }
        }
        json.put("answers", JSONArray(answers)).put("active", next)
        return o.copy(body = json.toString())
    }

    /** 供上層拉起輸入或手寫作答的絕對框：填空題是目前作答格，其餘題型回 null。 */
    fun answerBox(o: Obj): Box? {
        if (o.kind != "fill") return null
        val layout = layout(o) ?: return null
        if (layout.active < 0) return null
        val local = layout.parts["blank${layout.active + 1}"] ?: return null
        return local.translate(o.box.left, o.box.top)
    }

    private fun blankCount(layout: QuizLayout): Int =
        (layout.hits.filter { it.type == HitType.BLANK }.maxOfOrNull { it.index } ?: -1) + 1

    private fun readAnswers(json: JSONObject, count: Int): MutableList<String> {
        val array = json.opt("answers") as? JSONArray
        return MutableList(count) { i -> cleanAnswer(answerText(array?.opt(i))) }
    }

    // ── 示例 ────────────────────────────────────────────────────────────────

    /** 插入選單用的示例 body JSON，欄位與 D-ops 落紙的 arguments 一致。 */
    fun sample(kind: String): String = when (kind) {
        "choice" -> JSONObject()
            .put("near", "L1")
            .put("question", "設 \$f_n(x)=x^n\$，\$x\\in[0,1]\$。下列哪一項是 \$\\lim_{n\\to\\infty}\\int_0^1 f_n(x)\\,dx\$？")
            .put(
                "options",
                JSONArray().put("\$0\$").put("\$\\dfrac{1}{n}\$").put("\$1\$").put("極限不存在"),
            )
            .toString()
        "fill" -> JSONObject()
            .put("near", "L1")
            .put("question", "若 \$\\sin x=\\frac{1}{2}\$ 且 \$0<x<\\frac{\\pi}{2}\$，則 \$x=\$ ___。")
            .put("blanks", JSONArray().put("弧度"))
            .toString()
        "steps" -> JSONObject()
            .put("near", "L1")
            .put(
                "steps",
                JSONArray()
                    .put(JSONObject().put("label", "提示 1").put("body", "把 \$x^n\$ 看成指數函數。"))
                    .put(JSONObject().put("label", "提示 2").put("body", "對 \$x\$ 積分得 \$\\frac{1}{n+1}\$。"))
                    .put(JSONObject().put("label", "解答").put("body", "因此 \$\\lim_{n\\to\\infty}\\frac{1}{n+1}=0\$。")),
            )
            .toString()
        else -> throw IllegalArgumentException("未知的題目類型：$kind")
    }
}

/** 正式環境的文字量測：用 Android Paint，和 [Quiz.draw] 的 Typeface 一致。 */
private object AndroidMetrics : TextMetrics {
    private val paints: ThreadLocal<Paint> = ThreadLocal()

    private fun paint(size: Float): Paint {
        val thread = paints.get() ?: Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).also { paints.set(it) }
        thread.textSize = size
        return thread
    }

    override fun width(text: String, size: Float): Float = paint(size).measureText(text)

    override fun ascent(size: Float): Float = -paint(size).fontMetrics.ascent

    override fun descent(size: Float): Float = paint(size).fontMetrics.descent
}
