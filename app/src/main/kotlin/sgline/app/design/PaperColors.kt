package sgline.app.design

import androidx.compose.ui.graphics.toArgb
import sgline.scene.Author
import sgline.scene.Obj

/** Native painters use the same colors as the Compose interface without reading composition state. */
internal class PaperColors private constructor(colors: SGlineColors) {
    val foreground = colors.ink.toArgb()
    val paper = colors.paper.toArgb()
    val muted = colors.mute.toArgb()
    val line = colors.line.toArgb()
    val surface = colors.scheme.surfaceContainerLow.toArgb()
    val selection = colors.sel.toArgb()
    private val ai = colors.ai.toArgb()
    private val suggestion = colors.ai.copy(alpha = .78f).toArgb()

    fun ink(item: Obj) = when {
        item.author != Author.AI -> foreground
        item.kept -> ai
        else -> suggestion
    }

    companion object {
        private val light by lazy { PaperColors(SGlineColors(false)) }
        private val night by lazy { PaperColors(SGlineColors(true)) }
        fun forMode(dark: Boolean) = if (dark) night else light
    }
}
