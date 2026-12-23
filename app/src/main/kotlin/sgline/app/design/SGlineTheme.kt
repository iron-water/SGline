package sgline.app.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.annotation.FontRes

object SGlineSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val touch = 48.dp
}

private val sglineShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** 墨水以原始 ARGB 存檔。深色版只用來顯示筆樣，不能寫回筆跡。 */
object SGlineInk {
    val BLACK = 0xFF232323.toInt()
    val BLUE = 0xFF1F4FD8.toInt()
    val RED = 0xFFCF2630.toInt()
    val HIGHLIGHT = 0xFFFFD23F.toInt()
    val BLUE_DARK = 0xFF7DA2FF.toInt()
    val RED_DARK = 0xFFFF7A7A.toInt()
    val HIGHLIGHT_DARK = 0xFFC9A21A.toInt()
    val AI = 0xFF00725A.toInt()
    val AI_DARK = 0xFF76D8AE.toInt()
}

/** 紙、墨、工具底色與分隔線的唯一來源。彈窗、選單和工具條共用同一組角色。 */
@Immutable
internal class SGlineColors(val dark: Boolean) {
    val bar = if (dark) Color(0xFF202020) else Color(0xFFEAEAEA)
    val paper = if (dark) Color(0xFF292929) else Color(0xFFFAFAFA)
    val cover = if (dark) Color(0xFF404040) else Color(0xFF303030)
    val onCover = Color(0xFFFAFAFA)
    val ink = if (dark) Color(0xFFEEEEEE) else Color(0xFF191919)
    val mute = if (dark) Color(0xFFB3B3B3) else Color(0xFF595959)
    val line = if (dark) Color(0xFF484848) else Color(0xFFCDCDCD)
    val edge = if (dark) Color(0xFF858585) else Color(0xFF737373)
    // 選中底色仍保留 AI 綠墨與底色至少 4.5:1 的對比。
    val sel = if (dark) Color(0xFF404040) else Color(0xFFE2E2E2)
    val shade = if (dark) Color(0x80000000) else Color(0x3D1C1C1C)
    val spines = listOf(ink, mute, edge, line)
    val ai = Color(if (dark) SGlineInk.AI_DARK else SGlineInk.AI)
    val blue = Color(if (dark) SGlineInk.BLUE_DARK else SGlineInk.BLUE)
    val red = Color(if (dark) SGlineInk.RED_DARK else SGlineInk.RED)
    val highlight = Color(if (dark) SGlineInk.HIGHLIGHT_DARK else SGlineInk.HIGHLIGHT)

    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = ink, onPrimary = paper, primaryContainer = sel, onPrimaryContainer = ink,
        secondary = ink, onSecondary = paper, secondaryContainer = sel, onSecondaryContainer = ink,
        tertiary = ink, onTertiary = paper, tertiaryContainer = sel, onTertiaryContainer = ink,
        background = bar, onBackground = ink, surface = paper, onSurface = ink,
        surfaceVariant = sel, onSurfaceVariant = mute, surfaceTint = ink,
        surfaceDim = if (dark) bar else sel, surfaceBright = if (dark) sel else paper,
        surfaceContainerLowest = if (dark) Color(0xFF181818) else paper,
        surfaceContainerLow = if (dark) Color(0xFF242424) else Color(0xFFF7F7F7),
        surfaceContainer = if (dark) paper else bar,
        surfaceContainerHigh = if (dark) Color(0xFF343434) else Color(0xFFE5E5E5),
        surfaceContainerHighest = sel, outline = edge, outlineVariant = line,
        inverseSurface = ink, inverseOnSurface = paper, inversePrimary = paper, scrim = Color.Black,
        // 錯誤提示與容器走 Material 角色，紅筆樣本保留原始墨水色。
        error = if (dark) Color(0xFFFFAAA7) else Color(0xFFA31D2C),
        onError = if (dark) Color(0xFF58000E) else Color.White,
        errorContainer = if (dark) Color(0xFF7A0C1B) else Color(0xFFFFDAD8),
        onErrorContainer = if (dark) Color(0xFFFFDAD8) else Color(0xFF720017),
    )
}

private val light = SGlineColors(dark = false)
private val darkColors = SGlineColors(dark = true)
internal val LocalSGlineColors = staticCompositionLocalOf { light }

internal fun sglineTypography(family: FontFamily): Typography {
    fun type(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
        fontFamily = family,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = height.sp,
        letterSpacing = 0.sp,
    )
    return Typography(
        displayLarge = type(48, 60, FontWeight.Bold),
        displayMedium = type(40, 52, FontWeight.Bold),
        displaySmall = type(34, 44, FontWeight.Bold),
        headlineLarge = type(30, 40, FontWeight.Bold),
        headlineMedium = type(28, 36, FontWeight.Bold),
        headlineSmall = type(24, 32, FontWeight.Bold),
        titleLarge = type(21, 30, FontWeight.SemiBold),
        titleMedium = type(18, 26, FontWeight.SemiBold),
        titleSmall = type(16, 24, FontWeight.Medium),
        bodyLarge = type(16, 26),
        bodyMedium = type(15, 23),
        bodySmall = type(13, 20),
        labelLarge = type(15, 22, FontWeight.Medium),
        labelMedium = type(14, 20, FontWeight.Medium),
        labelSmall = type(12, 18, FontWeight.Medium),
    )
}

/** 将界面使用的四个字重映射到本地字体子集的 wght 轴。 */
@OptIn(ExperimentalTextApi::class)
internal fun sglineFontFamily(@FontRes font: Int) = FontFamily(
    (400..700 step 100).map { weight ->
        Font(
            resId = font,
            weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
        )
    },
)

@Composable
fun SGlineTheme(dark: Boolean = isSystemInDarkTheme(), family: FontFamily, content: @Composable () -> Unit) {
    val typography = androidx.compose.runtime.remember(family) { sglineTypography(family) }
    val colors = if (dark) darkColors else light
    CompositionLocalProvider(LocalSGlineColors provides colors) {
        MaterialTheme(colorScheme = colors.scheme, typography = typography, shapes = sglineShapes, content = content)
    }
}
