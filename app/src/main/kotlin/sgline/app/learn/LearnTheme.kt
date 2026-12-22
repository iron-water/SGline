package sgline.app.learn

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * 課程／主題／AI 記得的用色，取自設計原稿 `Outer.dc.html`（畫面 15、16、17）。
 *
 * [ai] 只用於 AI 內容，灰框標出依賴，紅框 [red] 標出做錯過還沒做對的格子。
 * [levelBg]/[levelInk] 是五級掌握程度的格子底色與字色：沒碰過、讀過、問過、自己寫過、獨立做對。
 */
@Immutable
internal data class LearnColors(
    val bar: Color,
    val paper: Color,
    val ink: Color,
    val mute: Color,
    val line: Color,
    val edge: Color,
    val divider: Color,
    val shade: Color,
    val ai: Color,
    val sel: Color,
    val red: Color,
    val levelBg: List<Color>,
    val levelInk: List<Color>,
)

private val LightLevelBg = listOf(Color.Transparent, Color(0xFFFFFFFF), Color(0xFFC7C7C7), Color(0xFF626262), Color(0xFF191919))
private val LightLevelInk = listOf(Color(0xFF5A5A5A), Color(0xFF191919), Color(0xFF191919), Color(0xFFFFFFFF), Color(0xFFFFFFFF))

private val DarkLevelBg = listOf(Color.Transparent, Color(0xFF292929), Color(0xFF464646), Color(0xFF858585), Color(0xFFEEEEEE))
private val DarkLevelInk = listOf(Color(0xFFAAAAAA), Color(0xFFEEEEEE), Color(0xFFEEEEEE), Color(0xFF191919), Color(0xFF191919))

internal val LightLearnColors = LearnColors(
    bar = Color(0xFFECECEC),
    paper = Color(0xFFFFFFFF),
    ink = Color(0xFF191919),
    mute = Color(0xFF5A5A5A),
    line = Color(0xFFCACACA),
    edge = Color(0xFFB1B1B1),
    divider = Color(0xFFE2E2E2),
    shade = Color(0x3D1C1C1C),
    ai = Color(0xFF00705A),
    sel = Color(0xFFD9D9D9),
    red = Color(0xFFCF2630),
    levelBg = LightLevelBg,
    levelInk = LightLevelInk,
)

internal val DarkLearnColors = LearnColors(
    bar = Color(0xFF202020),
    paper = Color(0xFF292929),
    ink = Color(0xFFEEEEEE),
    mute = Color(0xFFAAAAAA),
    line = Color(0xFF454545),
    edge = Color(0xFF616161),
    divider = Color(0xFF3A3A3A),
    shade = Color(0x80000000),
    ai = Color(0xFF4CC3A1),
    sel = Color(0xFF3C3C3C),
    red = Color(0xFFFF7A7A),
    levelBg = DarkLevelBg,
    levelInk = DarkLevelInk,
)

internal fun learnColors(dark: Boolean): LearnColors = if (dark) DarkLearnColors else LightLearnColors

/** 把學習畫面配色接到 Material 3 色票上，改名對話框等預設元件才跟著紙色走。 */
@Composable
internal fun LearnTheme(c: LearnColors, dark: Boolean, content: @Composable () -> Unit) {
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
