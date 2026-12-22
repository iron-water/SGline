package sgline.app.shelf

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * 書架用色，取自設計稿「14 書架」（淺色）與「13 深色」（深色）。
 *
 * 書架只用中性灰階，綠色留給 AI 墨水。
 * 藍與紅是墨水的顏色（只出現在快照圖裡），不是介面元件色。
 */
@Immutable
internal data class ShelfColors(
    val bar: Color,
    val paper: Color,
    val ink: Color,
    val mute: Color,
    val line: Color,
    val edge: Color,
    val sel: Color,
    val shade: Color,
    val spines: List<Color>,
)

internal val LightShelfColors = ShelfColors(
    bar = Color(0xFFECECEC),
    paper = Color(0xFFFFFFFF),
    ink = Color(0xFF191919),
    mute = Color(0xFF5A5A5A),
    line = Color(0xFFCACACA),
    edge = Color(0xFFB1B1B1),
    sel = Color(0xFFD9D9D9),
    shade = Color(0x3D1C1C1C),
    spines = listOf(Color(0xFF191919), Color(0xFF5A5A5A), Color(0xFF858585), Color(0xFFB1B1B1)),
)

internal val DarkShelfColors = ShelfColors(
    bar = Color(0xFF202020),
    paper = Color(0xFF292929),
    ink = Color(0xFFEEEEEE),
    mute = Color(0xFFAAAAAA),
    line = Color(0xFF454545),
    edge = Color(0xFF616161),
    sel = Color(0xFF3C3C3C),
    shade = Color(0x80000000),
    spines = listOf(Color(0xFFEEEEEE), Color(0xFFB1B1B1), Color(0xFF858585), Color(0xFF616161)),
)

internal fun shelfColors(dark: Boolean): ShelfColors = if (dark) DarkShelfColors else LightShelfColors

/** 把書架配色接到 Material 3 的色票上，彈出選單等預設元件才會跟著紙色走。 */
@Composable
internal fun ShelfTheme(c: ShelfColors, dark: Boolean, content: @Composable () -> Unit) {
    val scheme = if (dark) {
        darkColorScheme(
            primary = c.ink,
            onPrimary = c.paper,
            tertiary = c.ink,
            onTertiary = c.paper,
            tertiaryContainer = c.sel,
            onTertiaryContainer = c.ink,
            background = c.bar,
            onBackground = c.ink,
            surface = c.paper,
            onSurface = c.ink,
            surfaceVariant = c.sel,
            onSurfaceVariant = c.mute,
            outline = c.line,
        )
    } else {
        lightColorScheme(
            primary = c.ink,
            onPrimary = c.paper,
            tertiary = c.ink,
            onTertiary = c.paper,
            tertiaryContainer = c.sel,
            onTertiaryContainer = c.ink,
            background = c.bar,
            onBackground = c.ink,
            surface = c.paper,
            onSurface = c.ink,
            surfaceVariant = c.sel,
            onSurfaceVariant = c.mute,
            outline = c.line,
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
