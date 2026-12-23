package sgline.app.chrome

import sgline.app.i18n.UiLanguage
import sgline.scene.Brush
import sgline.scene.Tool

/** 保持既有筆跡與 Notebook 的儲存介面，色值集中在 design。 */
typealias InkColors = sgline.app.design.SGlineInk

/** 工具條上的四支筆；[action] 是點擊時交給 onAction 的字串。 */
internal enum class PenSlot(val action: String, val label: (UiLanguage) -> String) {
    BLACK("black", UiLanguage::blackPen),
    BLUE("blue", UiLanguage::bluePen),
    RED("red", UiLanguage::redPen),
    HIGHLIGHT("highlight", UiLanguage::highlighter),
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
