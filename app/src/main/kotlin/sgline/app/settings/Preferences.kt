package sgline.app.settings

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import sgline.app.i18n.UiLanguage
import sgline.scene.Brush
import sgline.scene.Paper
import sgline.scene.Tool

internal data class Preferences(
    val dark: Boolean = false,
    val left: Boolean = false,
    val paper: Paper = Paper.DOTS,
    val brush: Brush = Brush(),
    val disk: Boolean = true,
    val auto: Boolean = false,
    val every: Int = 40,
    val talk: String = "quiet",
    val idle: Boolean = false,
    val charging: Boolean = false,
    val language: UiLanguage = UiLanguage.Chinese,
)

internal class PreferencesStore(context: Context) {
    private val data = context.getSharedPreferences("desk", Context.MODE_PRIVATE)
    private val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    var value by mutableStateOf(Preferences(
        language = UiLanguage.fromTag(data.getString("language", null)),
        dark = data.getBoolean("dark", night), left = data.getBoolean("left", false),
        paper = Paper.entries.firstOrNull { it.name == data.getString("paper", null) } ?: Paper.DOTS,
        brush = Brush(Tool.entries.firstOrNull { it.name == data.getString("tool", null) } ?: Tool.PEN,
            data.getInt("ink", Brush().color), data.getFloat("width", Brush().width).takeIf { it in .1f..48f } ?: Brush().width),
        disk = data.getBoolean("disk", true), auto = data.getBoolean("auto", false),
        every = data.getInt("every", 40).coerceIn(20, 200),
        talk = data.getString("talk", null)?.takeIf { it in setOf("quiet", "normal", "always") } ?: "quiet",
        idle = data.getBoolean("idle", false), charging = data.getBoolean("charging", false),
    ))
        private set

    fun update(next: Preferences) {
        if (value == next) return
        value = next
        with(next) {
            data.edit().putString("language", language.tag).putBoolean("dark", dark).putBoolean("left", left).putString("paper", paper.name)
                .putString("tool", brush.tool.name).putInt("ink", brush.color).putFloat("width", brush.width)
                .putBoolean("disk", disk).putBoolean("auto", auto).putInt("every", every).putString("talk", talk)
                .putBoolean("idle", idle).putBoolean("charging", charging).apply()
        }
    }
}
