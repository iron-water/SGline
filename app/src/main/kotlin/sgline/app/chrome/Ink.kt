package sgline.app.chrome

import sgline.scene.Brush
import sgline.scene.Tool

/**
 * 寫進 [Brush.color] 的墨水色（不透明 ARGB），與畫面 02 的調色一致。
 *
 * [BLACK] 正好等於 [Brush] 的預設色，所以 `Brush()` 會落在「黑筆」上。
 * 深色模式只換顯示色，不改已經記下的筆跡顏色；[BLUE_DARK]、[RED_DARK]、
 * [HIGHLIGHT_DARK] 只是為了讓工具條能認出深色模式下選的同一支筆。
 * AI 的綠墨不屬於這裡，它由 AI 內容自己的顏色決定。
 */
object InkColors {
    val BLACK: Int = 0xFF232323.toInt()
    val BLUE: Int = 0xFF1F4FD8.toInt()
    val RED: Int = 0xFFCF2630.toInt()
    val HIGHLIGHT: Int = 0xFFFFD23F.toInt()

    val BLUE_DARK: Int = 0xFF7DA2FF.toInt()
    val RED_DARK: Int = 0xFFFF7A7A.toInt()
    val HIGHLIGHT_DARK: Int = 0xFFC9A21A.toInt()
}

/** 工具條上的四支筆；[action] 是點擊時交給 onAction 的字串。 */
internal enum class PenSlot(val action: String, val label: String) {
    BLACK("black", "黑筆"),
    BLUE("blue", "藍筆"),
    RED("red", "紅筆"),
    HIGHLIGHT("highlight", "螢光筆"),
}

/** 目前 [Brush] 落在哪一支筆上；橡皮、套索等非筆工具回傳 null。 */
internal fun penSlot(brush: Brush): PenSlot? = when {
    brush.tool == Tool.HIGHLIGHTER -> PenSlot.HIGHLIGHT
    brush.tool != Tool.PEN -> null
    brush.color == InkColors.BLUE || brush.color == InkColors.BLUE_DARK -> PenSlot.BLUE
    brush.color == InkColors.RED || brush.color == InkColors.RED_DARK -> PenSlot.RED
    brush.color == InkColors.HIGHLIGHT || brush.color == InkColors.HIGHLIGHT_DARK -> PenSlot.HIGHLIGHT
    else -> PenSlot.BLACK
}
