package sgline.app.chrome

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 工具條與頂欄的手繪圖示（24×24、1.75 圓頭筆畫），對照《總設計》畫面 02 的 SVG 路徑。
 * 不依賴 material-icons-extended；`Icon` 只負責上色。
 */
internal object ChromeIcons {
    private fun vector(name: String, build: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(build).build()

    val Menu: ImageVector by lazy {
        vector("ChromeMenu") {
            strokePath {
                moveTo(5f, 7f)
                horizontalLineTo(19f)
                moveTo(5f, 12f)
                horizontalLineTo(14f)
                moveTo(5f, 17f)
                horizontalLineTo(19f)
            }
        }
    }

    val Transfer: ImageVector by lazy {
        vector("ChromeTransfer") {
            strokePath {
                moveTo(12f, 15f)
                verticalLineTo(4f)
                moveTo(8f, 7.5f)
                lineTo(12f, 4f)
                lineTo(16f, 7.5f)
                moveTo(5f, 13f)
                verticalLineTo(19.5f)
                horizontalLineTo(19f)
                verticalLineTo(13f)
            }
        }
    }

    val More: ImageVector by lazy {
        vector("ChromeMore") {
            path(fill = SolidColor(Color.Black)) {
                dot(12f, 6f)
                dot(12f, 12f)
                dot(12f, 18f)
            }
        }
    }

    val Undo: ImageVector by lazy {
        vector("ChromeUndo") {
            strokePath {
                moveTo(8f, 5f)
                lineTo(4f, 9f)
                lineTo(8f, 13f)
                moveTo(4f, 9f)
                horizontalLineTo(14f)
                arcTo(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 14f, y1 = 19f)
                horizontalLineTo(9f)
            }
        }
    }

    val Redo: ImageVector by lazy {
        vector("ChromeRedo") {
            strokePath {
                moveTo(16f, 5f)
                lineTo(20f, 9f)
                lineTo(16f, 13f)
                moveTo(20f, 9f)
                horizontalLineTo(10f)
                arcTo(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = false, x1 = 10f, y1 = 19f)
                horizontalLineTo(15f)
            }
        }
    }

    val Eraser: ImageVector by lazy {
        vector("ChromeEraser") {
            strokePath {
                moveTo(9.5f, 19.5f)
                lineTo(4f, 14f)
                lineTo(14f, 4f)
                lineTo(20f, 10f)
                lineTo(10.5f, 19.5f)
                close()
                moveTo(9f, 9f)
                lineTo(15f, 15f)
                moveTo(9.5f, 19.5f)
                horizontalLineTo(20f)
            }
        }
    }

    val Lasso: ImageVector by lazy {
        vector("ChromeLasso") {
            strokePath {
                moveTo(12f, 4.5f)
                curveTo(17f, 4.5f, 20.5f, 6.7f, 20.5f, 9.5f)
                curveTo(20.5f, 12.3f, 17f, 14.5f, 12f, 14.5f)
                curveTo(7f, 14.5f, 3.5f, 12.3f, 3.5f, 9.5f)
                curveTo(3.5f, 6.7f, 7f, 4.5f, 12f, 4.5f)
                close()
                moveTo(7f, 14f)
                curveToRelative(-2.2f, 0.8f, -2.4f, 3.2f, -0.3f, 3.4f)
                curveToRelative(2.4f, -3.2f, 2f, 2.2f, 0.3f, 3.1f)
            }
        }
    }

    val Plus: ImageVector by lazy {
        vector("ChromePlus") {
            strokePath {
                moveTo(12f, 5f)
                verticalLineTo(19f)
                moveTo(5f, 12f)
                horizontalLineTo(19f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        vector("ChromeChevronDown") {
            strokePath(width = 2f) {
                moveTo(6f, 10f)
                lineTo(12f, 16f)
                lineTo(18f, 10f)
            }
        }
    }

    val ChevronLeft: ImageVector by lazy {
        vector("ChromeChevronLeft") {
            strokePath(width = 2f) {
                moveTo(14.5f, 6f)
                lineTo(8.5f, 12f)
                lineTo(14.5f, 18f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        vector("ChromeChevronRight") {
            strokePath(width = 2f) {
                moveTo(9.5f, 6f)
                lineTo(15.5f, 12f)
                lineTo(9.5f, 18f)
            }
        }
    }

    /** 最後一頁的「新增一頁」：一張紙加一個加號（仍走 next 動作，由總控追加新頁）。 */
    val PageAdd: ImageVector by lazy {
        vector("ChromePageAdd") {
            strokePath {
                moveTo(8f, 3.5f)
                horizontalLineTo(16f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 18f, y1 = 5.5f)
                verticalLineTo(18.5f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 16f, y1 = 20.5f)
                horizontalLineTo(8f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 6f, y1 = 18.5f)
                verticalLineTo(5.5f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 8f, y1 = 3.5f)
                close()
                moveTo(12f, 8.5f)
                verticalLineTo(15.5f)
                moveTo(8.5f, 12f)
                horizontalLineTo(15.5f)
            }
        }
    }
}

private fun ImageVector.Builder.strokePath(width: Float = 1.75f, block: PathBuilder.() -> Unit) {
    path(
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = width,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = block,
    )
}

private fun PathBuilder.dot(cx: Float, cy: Float, r: Float = 2f) {
    moveTo(cx, cy - r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = cx, y1 = cy + r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = cx, y1 = cy - r)
    close()
}
