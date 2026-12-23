package sgline.app.i18n

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

internal val LocalUiLanguage = staticCompositionLocalOf { UiLanguage.Chinese }

/** Keep Material's built-in accessibility strings and pickers in the same locale as the app.
 * The locale affects this composition only. Numeric data and other applications keep their locale.
 */
@Composable
internal fun LanguageProvider(language: UiLanguage, content: @Composable () -> Unit) {
    val base = LocalContext.current
    val current = LocalConfiguration.current
    val configuration = remember(current, language) {
        Configuration(current).apply { setLocale(Locale.forLanguageTag(language.tag)) }
    }
    val context = remember(base, configuration) {
        ContextThemeWrapper(base, 0).apply { applyOverrideConfiguration(configuration) }
    }
    CompositionLocalProvider(
        LocalUiLanguage provides language,
        LocalConfiguration provides configuration,
        LocalContext provides context,
        content = content,
    )
}
