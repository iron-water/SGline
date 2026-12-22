package sgline.app.chrome

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * 工具條與頂欄的配色，取自《總設計》畫面 02 的「ink」主題：
 * 介面只用黑、白、灰；有顏色的都是墨水；綠色只屬於 AI。
 * 深色模式跟隨 MaterialTheme 的 surface 明度（紙和墨水一起換色）。
 */
internal data class ChromePalette(
    val bar: Color,
    val ink: Color,
    val mute: Color,
    val line: Color,
    val slot: Color,
    val slotline: Color,
    val blue: Color,
    val red: Color,
    val highlight: Color,
) {
    companion object {
        val Light = ChromePalette(
            bar = Color(0xFFECECEC),
            ink = Color(0xFF191919),
            mute = Color(0xFF5A5A5A),
            line = Color(0xFFCACACA),
            slot = Color(0xFFFFFFFF),
            slotline = Color(0xFF191919),
            blue = Color(0xFF1F4FD8),
            red = Color(0xFFCF2630),
            highlight = Color(0xFFFFD23F),
        )
        val Dark = ChromePalette(
            bar = Color(0xFF202020),
            ink = Color(0xFFEEEEEE),
            mute = Color(0xFFAAAAAA),
            line = Color(0xFF454545),
            slot = Color(0xFF292929),
            slotline = Color(0xFFEEEEEE),
            blue = Color(0xFF7DA2FF),
            red = Color(0xFFFF7A7A),
            highlight = Color(0xFFC9A21A),
        )
    }
}

@Composable
internal fun chromePalette(): ChromePalette =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) ChromePalette.Dark else ChromePalette.Light
