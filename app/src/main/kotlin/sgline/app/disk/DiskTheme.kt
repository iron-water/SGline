package sgline.app.disk

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * 圓盤配色，取自設計稿「05 圓盤試用」～「09 圓盤 倒帶」（淺色）與「13 深色」。
 *
 * 圓盤和選單都用中性灰階，綠色留給 AI 墨水。
 * 藍、紅、螢光黃是墨水的顏色，只出現在筆的圖示上。
 */
@Immutable
internal data class DiskColors(
    val paper: Color,
    val ink: Color,
    val mute: Color,
    val edge: Color,
    val sel: Color,
    val blue: Color,
    val red: Color,
    val highlight: Color,
    val shade: Color,
)

internal val LightDiskColors = DiskColors(
    paper = Color(0xFFFFFFFF),
    ink = Color(0xFF191919),
    mute = Color(0xFF5A5A5A),
    edge = Color(0xFFB1B1B1),
    sel = Color(0xFFD9D9D9),
    blue = Color(0xFF1F4FD8),
    red = Color(0xFFCF2630),
    highlight = Color(0xFFFFD23F),
    shade = Color(0x3D1C1C1C),
)

internal val DarkDiskColors = DiskColors(
    paper = Color(0xFF292929),
    ink = Color(0xFFEEEEEE),
    mute = Color(0xFFAAAAAA),
    edge = Color(0xFF616161),
    sel = Color(0xFF3C3C3C),
    blue = Color(0xFF7DA2FF),
    red = Color(0xFFFF7A7A),
    highlight = Color(0xFFC9A21A),
    shade = Color(0x80000000),
)

/** 深色模式跟隨 MaterialTheme 的 surface 明度（與工具條 chromePalette 相同慣例）。 */
@Composable
internal fun diskDark(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

@Composable
internal fun diskColors(): DiskColors = if (diskDark()) DarkDiskColors else LightDiskColors

/** 把圓盤配色接到 Material 3 色票，選單的按鈕、滑桿等預設元件才會跟著紙色走。 */
@Composable
internal fun DiskTheme(dark: Boolean, content: @Composable () -> Unit) {
    val c = if (dark) DarkDiskColors else LightDiskColors
    val scheme = if (dark) {
        darkColorScheme(
            primary = c.ink,
            onPrimary = c.paper,
            tertiary = c.ink,
            onTertiary = c.paper,
            background = c.paper,
            onBackground = c.ink,
            surface = c.paper,
            onSurface = c.ink,
            surfaceVariant = c.sel,
            onSurfaceVariant = c.mute,
            outline = c.edge,
            outlineVariant = c.edge,
            scrim = Color(0xFF000000),
        )
    } else {
        lightColorScheme(
            primary = c.ink,
            onPrimary = c.paper,
            tertiary = c.ink,
            onTertiary = c.paper,
            background = c.paper,
            onBackground = c.ink,
            surface = c.paper,
            onSurface = c.ink,
            surfaceVariant = c.sel,
            onSurfaceVariant = c.mute,
            outline = c.edge,
            outlineVariant = c.edge,
            scrim = Color(0xFF000000),
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
