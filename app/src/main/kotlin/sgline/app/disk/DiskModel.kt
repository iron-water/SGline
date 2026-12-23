package sgline.app.disk

import sgline.app.i18n.UiLanguage
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * 圓盤可發出的動作名（凍結於共享事實板 A-disk 一行）。
 *
 * 第一個參數一律是這裡的動作名；第二個 Float：
 * - [WIDTH]：新的粗細，單位 mm。
 * - [REWIND]：相對步數（正 = 重做，負 = 倒回），見 [DiskModel.rewindSteps]。
 * - 其餘動作：0f。
 */
object DiskAction {
    const val ASK = "ask"
    const val HINT = "hint"
    const val CHECK = "check"
    const val DRAW = "draw"
    const val EXPLAIN = "explain"
    const val LASSO = "lasso"
    const val COPY = "copy"
    const val CONVERT = "convert"
    const val LINE = "line"
    const val PIN = "pin"
    const val FORMULA = "formula"
    const val IMAGE = "image"
    const val FIGURE = "figure"
    const val PLOT = "plot"
    const val ERASE = "erase"
    const val PARTIAL = "partial"
    const val ERASE_LINE = "eraseLine"
    const val ERASE_AI = "eraseAI"
    const val UNDO = "undo"
    const val REWIND = "rewind"
    const val BLACK = "black"
    const val BLUE = "blue"
    const val RED = "red"
    const val HIGHLIGHT = "highlight"
    const val WIDTH = "width"

    /** 全部 25 個動作。 */
    val ALL: List<String> = listOf(
        ASK, HINT, CHECK, DRAW, EXPLAIN,
        LASSO, COPY, CONVERT, LINE, PIN,
        FORMULA, IMAGE, FIGURE, PLOT,
        ERASE, PARTIAL, ERASE_LINE, ERASE_AI,
        UNDO, REWIND,
        BLACK, BLUE, RED, HIGHLIGHT,
        WIDTH,
    )
}

/** 第二圈是旋鈕的兩組：復原（繞圈倒帶）與粗細（沿弧調整）。其餘是條目組。 */
enum class DiskDial { NONE, UNDO, WIDTH }

/**
 * 第二圈的一個條目。
 *
 * @param action 提交時發出的動作名（[DiskAction]）。
 * @param label 第二圈上顯示的字。
 * @param slot 相對組方向的格位（每格 28°）；0 是正對方向的預設格（短推的預設）。
 * @param centerName 選中時圓盤中央顯示的名字；鉛筆組用「黑筆」等全名，其餘同 [label]。
 */
data class DiskChoice(
    val action: String,
    val label: String,
    val slot: Int,
    val centerName: String = label,
)

/**
 * 第一圈的一個方向。
 *
 * @param id 內部識別：ask / pick / insert / eraser / undo / pen / width（只用於繪製）。
 * @param angle 羅盤角（0° 正上、順時針）。第一圈方向固定，右下 135° 留空給握筆的手。
 * @param name 圓盤中央顯示的短推名字（如「問」「擦整筆」）。
 * @param title 選單分節標題（如「插入」「橡皮」）。
 * @param dial 此組是旋鈕（[DiskDial.UNDO]、[DiskDial.WIDTH]）還是條目組（[DiskDial.NONE]）。
 * @param choices 條目組的第二圈，[DiskChoice.slot] 由負到正排列；預設是 slot == 0 的那格。
 */
data class DiskGroup(
    val id: String,
    val angle: Float,
    val name: String,
    val title: String = name,
    val dial: DiskDial = DiskDial.NONE,
    val choices: List<DiskChoice> = emptyList(),
) {
    /** 短推（未展開第二圈的放開）時提交的條目。 */
    val preset: DiskChoice get() = choices.first { it.slot == 0 }

    val minSlot: Int get() = choices.minOf { it.slot }
    val maxSlot: Int get() = choices.maxOf { it.slot }
}

/**
 * 圓盤的即時狀態。全部是純數值，同一串指標位移必得同一結果。
 *
 * @param level 1 = 第一圈；2 = 第二圈已展開。
 * @param groupIndex [DiskModel.groups] 的索引；null = 中心（取消）。
 * @param choiceIndex 展開後選中的 [DiskGroup.choices] 索引。
 * @param angle 最近一次指標的羅盤角。
 * @param sweep 復原旋鈕自展開起累積的帶號角度（順時針為正）；其他組恆為 0。
 */
data class DiskState(
    val level: Int = 1,
    val groupIndex: Int? = null,
    val choiceIndex: Int = 0,
    val angle: Float = 0f,
    val sweep: Float = 0f,
)

/** 放開指標的結果：要嘛提交一個動作，要嘛取消（不提交）。 */
sealed interface DiskOutcome {
    data class Commit(val action: String, val value: Float) : DiskOutcome
    data object Cancel : DiskOutcome
}

/**
 * 圓盤的純邏輯（設計稿「05 圓盤試用」～「09 圓盤 倒帶」）。
 *
 * 判定（與原型 `aim`／`commit` 同構，設計規劃「圓盤」一節）：
 * - 按住時只看位移；超過 [ENTER_RADIUS] 選定方向，超過 [EXPAND_RADIUS] 展開第二圈。
 * - 第二圈退回第一圈：條目組 < [ITEM_KEEP_RADIUS]，旋鈕組 < [DIAL_KEEP_RADIUS]。
 * - 方向以 ±[GROUP_HALF_ANGLE] 命中，按 [groups] 順序取第一個；135° 留空即取消。
 * - 第二圈條目以 [ITEM_STEP_DEGREES] 一格，取角度最近的格子。
 * - 復原旋鈕每 [REWIND_STEP_DEGREES] 一步；粗細旋鈕 0.2～1.6 mm、每 [WIDTH_STEP_MM] 一階。
 * - 放開時才提交（[commit]）；推回中心或空方向放開即取消，不提交。
 *
 * 所有距離單位是 dp，角度是羅盤角（0° 正上、順時針）。呼叫端先把螢幕像素換成 dp。
 */
object DiskModel {
    // 第一圈與第二圈的幾何（dp／度）
    const val INNER_RADIUS = 84f
    const val OUTER_RADIUS = 152f
    const val INNER_BAND = 58f
    const val HOT_BAND = 48f
    const val HOT_HALF_ANGLE = 7f
    const val ITEM_HOT_HALF_ANGLE = 5f
    const val CANCEL_ANGLE = 135f

    // 判定門檻
    const val ENTER_RADIUS = 20f
    const val EXPAND_RADIUS = 116f
    const val ITEM_KEEP_RADIUS = 66f
    const val DIAL_KEEP_RADIUS = 36f
    const val GROUP_HALF_ANGLE = 22.5f
    const val ITEM_STEP_DEGREES = 28f
    const val REWIND_STEP_DEGREES = 24f

    // 粗細旋鈕（mm）與弧（以 315° 為中心 ±70°）
    const val WIDTH_CENTER_DEGREES = 315f
    const val WIDTH_HALF_SWEEP = 70f
    const val WIDTH_START_DEGREES = WIDTH_CENTER_DEGREES - WIDTH_HALF_SWEEP
    const val WIDTH_END_DEGREES = WIDTH_CENTER_DEGREES + WIDTH_HALF_SWEEP
    const val WIDTH_MIN_MM = 0.2f
    const val WIDTH_MAX_MM = 1.6f
    const val WIDTH_STEP_MM = 0.05f

    /** 短推「切換粗細」送出的預設值：原型預設筆寬 0.5 mm 切換後是 1.0 mm。 */
    const val WIDTH_PRESET_MM = 1.0f

    /** 圓盤中央與選單滑桿的起始粗細：粗細弧正對方向（315°）中間的值。 */
    const val WIDTH_DEFAULT_MM = 0.9f

    /** 滑桿由 0.2 到 1.6、每階 0.05，中間刻度數 = 28 - 1。 */
    val WIDTH_SLIDER_STEPS: Int = ((WIDTH_MAX_MM - WIDTH_MIN_MM) / WIDTH_STEP_MM).roundToInt() - 1

    /** 選單倒帶滑桿的半徑（步）：與原型示範的 0..7 步一致。 */
    const val REWIND_MENU_RANGE = 7

    // 中心圓與螢幕邊距（圓盤外緣 152 + 29 = 181，留 7）
    const val CENTER_RADIUS = 41f
    const val SCREEN_MARGIN = 188f

    /**
     * 第一圈七個方向（原型 `GROUPS`）：上問、右上套索、右公式、下擦整筆、左下復原、
     * 左黑筆、左上粗細；右下 135° 留空。
     */
    val groups = buildGroups(UiLanguage.Chinese)
    private val english = buildGroups(UiLanguage.English)
    internal fun groups(ui: UiLanguage) = if (ui == UiLanguage.English) english else groups

    private fun buildGroups(ui: UiLanguage): List<DiskGroup> = listOf(
        DiskGroup(
            id = "ask", angle = 0f, name = ui.ask, title = ui.ask, choices = listOf(
                DiskChoice(DiskAction.HINT, ui.hint, -2),
                DiskChoice(DiskAction.CHECK, ui.check, -1),
                DiskChoice(DiskAction.ASK, ui.ask, 0),
                DiskChoice(DiskAction.DRAW, ui.draw, 1),
                DiskChoice(DiskAction.EXPLAIN, ui.explain, 2),
            ),
        ),
        DiskGroup(
            id = "pick", angle = 45f, name = ui.lasso, title = ui.lasso, choices = listOf(
                DiskChoice(DiskAction.COPY, ui.copy, -2),
                DiskChoice(DiskAction.CONVERT, ui.convert, -1),
                DiskChoice(DiskAction.LASSO, ui.lasso, 0),
                DiskChoice(DiskAction.LINE, ui.selectLine, 1),
                DiskChoice(DiskAction.PIN, ui.pin, 2),
            ),
        ),
        DiskGroup(
            id = "insert", angle = 90f, name = ui.formula, title = ui.insert, choices = listOf(
                DiskChoice(DiskAction.IMAGE, ui.image, -3),
                DiskChoice(DiskAction.FIGURE, ui.geometry, -2),
                DiskChoice(DiskAction.PLOT, ui.axes, -1),
                DiskChoice(DiskAction.FORMULA, ui.formula, 0),
            ),
        ),
        DiskGroup(
            id = "eraser", angle = 180f, name = ui.eraseStroke, title = ui.eraser, choices = listOf(
                DiskChoice(DiskAction.ERASE, ui.wholeStroke, 0),
                DiskChoice(DiskAction.PARTIAL, ui.partial, 1),
                DiskChoice(DiskAction.ERASE_LINE, ui.eraseLine, 2),
                DiskChoice(DiskAction.ERASE_AI, ui.eraseAi, 3),
            ),
        ),
        DiskGroup(id = "undo", angle = 225f, name = ui.undo, title = ui.undoAndRewind, dial = DiskDial.UNDO),
        DiskGroup(
            id = "pen", angle = 270f, name = ui.blackPen, title = ui.pen, choices = listOf(
                DiskChoice(DiskAction.HIGHLIGHT, ui.highlight, -2, centerName = ui.highlighter),
                DiskChoice(DiskAction.RED, ui.red, -1, centerName = ui.redPen),
                DiskChoice(DiskAction.BLACK, ui.black, 0, centerName = ui.blackPen),
                DiskChoice(DiskAction.BLUE, ui.blue, 1, centerName = ui.bluePen),
            ),
        ),
        DiskGroup(id = "width", angle = 315f, name = ui.width, title = ui.width, dial = DiskDial.WIDTH),
    )

    // ---- 基礎幾何 ----

    /** 把角度收進 [-180, 180)。 */
    fun wrap(degrees: Float): Float {
        val r = (degrees + 180f) % 360f
        return (if (r < 0f) r + 360f else r) - 180f
    }

    /** 位移 (dx, dy)（x 往右、y 往下）對應的羅盤角：0° 正上、順時針，範圍 [0, 360)。 */
    fun compassAngle(dx: Float, dy: Float): Float {
        val a = Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble())).toFloat()
        return (a + 360f) % 360f
    }

    /** 螢幕邊緣內縮：小於 2×[margin] 的邊置中，否則是 [margin]..[size] - margin。 */
    fun clampAxis(value: Float, size: Float, margin: Float): Float =
        if (size > margin * 2f) value.coerceIn(margin, size - margin) else size / 2f

    /** 粗細換算：角度落在 245°～385° 之間，夾在弧內，四捨五入到 0.05 mm。 */
    fun widthMm(angle: Float): Float {
        val delta = wrap(angle - WIDTH_CENTER_DEGREES).coerceIn(-WIDTH_HALF_SWEEP, WIDTH_HALF_SWEEP)
        val t = (delta + WIDTH_HALF_SWEEP) / (WIDTH_HALF_SWEEP * 2f)
        val mm = WIDTH_MIN_MM + (WIDTH_MAX_MM - WIDTH_MIN_MM) * t
        return round(mm * 20f) / 20f
    }

    /** 選單滑桿的吸附：夾在範圍內並對齊 0.05 mm。 */
    fun snapWidth(mm: Float): Float =
        (round(mm * 20f) / 20f).coerceIn(WIDTH_MIN_MM, WIDTH_MAX_MM)

    /** 顯示粗細：「0.90」。 */
    fun formatMm(mm: Float): String = String.format(Locale.ROOT, "%.2f", mm)

    /** 復原旋鈕累積角度對應的相對步數：每 24° 一步，四捨五入（與原型 `Math.round` 相同）。 */
    fun rewindSteps(sweep: Float): Int = (sweep / REWIND_STEP_DEGREES).roundToInt()

    /** 選單倒帶文案：正值重做、負值倒回。 */
    fun rewindLabel(steps: Int, ui: UiLanguage = UiLanguage.Chinese): String = when {
        steps == 0 -> ui.now
        steps < 0 -> ui.stepsBack(-steps)
        else -> ui.stepsAhead(steps)
    }

    // ---- 判定 ----

    /** [id] 在 [groups] 的索引。 */
    fun groupIndexOf(id: String): Int = groups.indexOfFirst { it.id == id }

    /** 狀態命中的組；null 表示中心（取消）。 */
    fun groupOf(state: DiskState, ui: UiLanguage = UiLanguage.Chinese): DiskGroup? =
        state.groupIndex?.let { groups(ui).getOrNull(it) }

    /** 選中的條目；旋鈕組或尚未展開時為 null。 */
    fun choiceOf(state: DiskState): DiskChoice? {
        val g = groupOf(state) ?: return null
        if (state.level != 2 || g.choices.isEmpty()) return null
        return g.choices[state.choiceIndex.coerceIn(0, g.choices.lastIndex)]
    }

    /**
     * 由指標相對圓盤中心的位移（dp）推進狀態。
     *
     * @param leftHanded 左手模式左右對調（先把 x 鏡射再當右手座標判定）。
     */
    fun point(state: DiskState, dx: Float, dy: Float, leftHanded: Boolean): DiskState =
        aim(state, if (leftHanded) -dx else dx, dy)

    /**
     * [aim] 的右手座標版本：dx 往右、dy 往下，單位 dp。
     *
     * 與原型 `aim(ring, p)` 逐步對應：先看是否從第二圈退回第一圈，再在第一圈找方向、
     * 過 116 dp 展開第二圈；在第二圈更新選中條目與旋鈕累積角度。
     */
    fun aim(state: DiskState, dx: Float, dy: Float): DiskState {
        val distance = hypot(dx, dy)
        val angle = compassAngle(dx, dy)
        var result = state
        // 沒有組卻標成第二圈的狀態正規化回第一圈
        var level = if (result.groupIndex == null) 1 else result.level
        var sweep = if (result.groupIndex == null) 0f else result.sweep
        val current = groupOf(result)

        if (level == 2 && current != null) {
            val keep = if (current.dial == DiskDial.NONE) ITEM_KEEP_RADIUS else DIAL_KEEP_RADIUS
            if (distance < keep) {
                level = 1
                if (current.dial == DiskDial.UNDO) sweep = 0f
            }
        }

        if (level == 1) {
            if (distance < ENTER_RADIUS) {
                return result.copy(level = 1, groupIndex = null, sweep = sweep)
            }
            val hit = groups.indexOfFirst { abs(wrap(angle - it.angle)) <= GROUP_HALF_ANGLE }
            if (hit < 0) {
                return result.copy(level = 1, groupIndex = null, sweep = sweep)
            }
            if (distance < EXPAND_RADIUS) {
                return result.copy(level = 1, groupIndex = hit, sweep = sweep)
            }
            result = result.copy(level = 2, groupIndex = hit, angle = angle, sweep = 0f)
        } else {
            result = result.copy(level = 2, sweep = sweep)
        }

        val group = groups[result.groupIndex!!]
        val offset = wrap(angle - group.angle)
        if (group.dial == DiskDial.UNDO) {
            result = result.copy(sweep = result.sweep + wrap(angle - result.angle))
        }
        result = result.copy(angle = angle)
        if (group.choices.isNotEmpty()) {
            result = result.copy(choiceIndex = nearestChoice(group, offset))
        }
        return result
    }

    /** 角度 [offset]（相對組方向）最接近的格子索引；同距取前面的。 */
    private fun nearestChoice(group: DiskGroup, offset: Float): Int {
        var best = 0
        for (i in group.choices.indices) {
            val d = abs(offset - group.choices[i].slot * ITEM_STEP_DEGREES)
            val b = abs(offset - group.choices[best].slot * ITEM_STEP_DEGREES)
            if (d < b) best = i
        }
        return best
    }

    /**
     * 提交目前的狀態（放開指標時呼叫；呼叫端先用最後位置 [point] 更新過）。
     *
     * - 中心或空方向 → [DiskOutcome.Cancel]（不提交）。
     * - 條目組：第一圈放開 = 該組正對的預設格；第二圈放開 = 選中的格子。
     * - 復原旋鈕：第一圈放開 = 一步 [DiskAction.UNDO]；第二圈放開 = [DiskAction.REWIND] 相對步數。
     * - 粗細旋鈕：第一圈放開 = [WIDTH_PRESET_MM]；第二圈放開 = [widthMm]。
     */
    fun commit(state: DiskState): DiskOutcome {
        val group = groupOf(state) ?: return DiskOutcome.Cancel
        val two = state.level == 2
        return when (group.dial) {
            DiskDial.UNDO -> if (!two) {
                DiskOutcome.Commit(DiskAction.UNDO, 0f)
            } else {
                DiskOutcome.Commit(DiskAction.REWIND, rewindSteps(state.sweep).toFloat())
            }
            DiskDial.WIDTH -> {
                val mm = if (two) widthMm(state.angle) else WIDTH_PRESET_MM
                DiskOutcome.Commit(DiskAction.WIDTH, mm)
            }
            DiskDial.NONE -> {
                val choice = if (two) {
                    group.choices[state.choiceIndex.coerceIn(0, group.choices.lastIndex)]
                } else {
                    group.preset
                }
                DiskOutcome.Commit(choice.action, 0f)
            }
        }
    }

    /** 以 [point] 更新後提交（放開時的一步到位版本）。 */
    fun release(state: DiskState, dx: Float, dy: Float, leftHanded: Boolean): DiskOutcome =
        commit(point(state, dx, dy, leftHanded))

    // ---- 圓盤中央的文字 ----

    /** 中央主字：未選組「取消」；粗細顯示 mm；復原顯示步數；第二圈顯示條目名；第一圈顯示組名。 */
    fun centerLabel(state: DiskState, ui: UiLanguage = UiLanguage.Chinese): String {
        val group = groupOf(state, ui) ?: return ui.cancel
        val two = state.level == 2
        return when (group.dial) {
            DiskDial.WIDTH -> if (two) formatMm(widthMm(state.angle)) else group.name
            DiskDial.UNDO -> if (!two) group.name else {
                val steps = rewindSteps(state.sweep)
                if (steps == 0) ui.now else ui.stepCount(abs(steps))
            }
            DiskDial.NONE -> if (!two) group.name else {
                group.choices[state.choiceIndex.coerceIn(0, group.choices.lastIndex)].centerName
            }
        }
    }

    /** 中央副字：粗細「mm」；復原「倒回／重做」；其餘空字串。 */
    fun centerSub(state: DiskState, ui: UiLanguage = UiLanguage.Chinese): String {
        val group = groupOf(state, ui) ?: return ""
        if (state.level != 2) return ""
        return when (group.dial) {
            DiskDial.WIDTH -> "mm"
            DiskDial.UNDO -> {
                val steps = rewindSteps(state.sweep)
                when {
                    steps < 0 -> ui.rewindBack
                    steps > 0 -> ui.redo
                    else -> ""
                }
            }
            DiskDial.NONE -> ""
        }
    }

    // ---- 選單等價 ----

    /**
     * [DiskMenu] 的條目組分節：與圓盤相同的第一圈順序，只列條目組（旋鈕組由選單的
     * 粗細／倒帶控制項呈現）。選單直接由此產生，故與圓盤動作集合必然相同。
     */
    val menuChoiceGroups: List<DiskGroup> get() = groups.filter { it.dial == DiskDial.NONE }
}
