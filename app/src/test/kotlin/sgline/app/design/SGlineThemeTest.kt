package sgline.app.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.ResourceFont
import sgline.app.R
import sgline.app.SGlineFontFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SGlineThemeTest {
    @Test
    fun bothSchemesKeepTextLegibleAndShareTheirSurfaceRoles() {
        fun contrast(a: Color, b: Color): Float {
            val x = a.luminance()
            val y = b.luminance()
            return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
        }
        for (dark in listOf(false, true)) {
            val colors = SGlineColors(dark)
            assertEquals(colors.paper, colors.scheme.surface)
            assertTrue(contrast(colors.onCover, colors.cover) >= 4.5f)
            assertEquals(colors.ink, colors.scheme.onSurface)
            assertEquals(colors.bar, colors.scheme.background)
            assertEquals(colors.mute, colors.scheme.onSurfaceVariant)
            assertEquals(Color(if (dark) SGlineInk.AI_DARK else SGlineInk.AI), colors.ai)
            assertTrue(contrast(colors.scheme.onError, colors.scheme.error) >= 4.5f)
            assertTrue(contrast(colors.scheme.onErrorContainer, colors.scheme.errorContainer) >= 4.5f)
            for (surface in listOf(colors.paper, colors.bar, colors.sel)) {
                assertTrue(contrast(colors.ink, surface) >= 4.5f)
                assertTrue(contrast(colors.mute, surface) >= 4.5f)
                assertTrue(contrast(colors.ai, surface) >= 4.5f)
                assertTrue(contrast(colors.scheme.error, surface) >= 4.5f)
            }
        }
    }

    @OptIn(ExperimentalTextApi::class)
    @Test
    fun bundledFaceUsesItsWeightAxisForEveryRole() {
        val fonts = SGlineFontFamily as FontListFontFamily
        assertEquals(listOf(400, 500, 600, 700), fonts.map { it.weight.weight })
        for (font in fonts) {
            val face = font as ResourceFont
            assertEquals(R.font.noto_sans_sc, face.resId)
            assertEquals(FontVariation.Settings(FontVariation.weight(face.weight.weight)), face.variationSettings)
        }
    }

    @Test
    fun typeRampUsesTheSelectedFamilyAndComfortableLineHeight() {
        val type = sglineTypography(FontFamily.Serif)
        val styles = listOf(
            type.displayLarge, type.displayMedium, type.displaySmall,
            type.headlineLarge, type.headlineMedium, type.headlineSmall,
            type.titleLarge, type.titleMedium, type.titleSmall,
            type.bodyLarge, type.bodyMedium, type.bodySmall,
            type.labelLarge, type.labelMedium, type.labelSmall,
        )
        for (style in styles) {
            assertEquals(FontFamily.Serif, style.fontFamily)
            assertTrue(style.fontWeight?.weight in setOf(400, 500, 600, 700))
            assertTrue(style.lineHeight.value > style.fontSize.value)
        }
    }

    @Test
    fun diskOutlinesReuseSinglePathToolbarVectors() {
        val icons = listOf(SGlineIcons.Eraser, SGlineIcons.Lasso, SGlineIcons.Undo, SGlineIcons.Width, SGlineIcons.Plus)
        for (icon in icons) {
            assertEquals(24f, icon.viewportWidth, 0f)
            assertEquals(24f, icon.viewportHeight, 0f)
            assertTrue((icon.root.single() as VectorPath).pathData.isNotEmpty())
        }
    }

    @Test
    fun motionDefaultsAreBoundedAndShareTheEmphasizedCurve() {
        assertTrue(SGlineMotion.Fast in 1 until SGlineMotion.Standard)
        assertTrue(SGlineMotion.Standard < SGlineMotion.Slow)
        val tween = SGlineMotion.tween<Float>()
        assertEquals(SGlineMotion.Standard, tween.durationMillis)
        assertEquals(0f, tween.easing.transform(0f), 0f)
        assertEquals(1f, tween.easing.transform(1f), 0f)
        assertTrue(SGlineMotion.spring<Float>().dampingRatio > 0f)
    }
}
