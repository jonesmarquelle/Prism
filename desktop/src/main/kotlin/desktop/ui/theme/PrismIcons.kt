package desktop.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Crisp, zero-dependency vector icons for Prism Desktop. */
object PrismIcons {
    private fun icon(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()

    private val stroke = SolidColor(Color.Black)

    val Search: ImageVector by lazy {
        icon("Search") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(11f, 4f)
                arcToRelative(7f, 7f, 0f, true, true, 0f, 14f)
                arcToRelative(7f, 7f, 0f, true, true, 0f, -14f)
                moveTo(16.2f, 16.2f)
                lineTo(20.5f, 20.5f)
            }
        }
    }

    val Home: ImageVector by lazy {
        icon("Home") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 10.5f)
                lineTo(12f, 4f)
                lineTo(20f, 10.5f)
                verticalLineTo(19f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, -1.5f, 1.5f)
                horizontalLineTo(5.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 4f, 19f)
                close()
            }
        }
    }

    val Explore: ImageVector by lazy {
        icon("Explore") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3f)
                arcToRelative(9f, 9f, 0f, true, true, 0f, 18f)
                arcToRelative(9f, 9f, 0f, true, true, 0f, -18f)
                moveTo(15.5f, 8.5f)
                lineTo(13.6f, 13.6f)
                lineTo(8.5f, 15.5f)
                lineTo(10.4f, 10.4f)
                close()
            }
        }
    }

    val Library: ImageVector by lazy {
        icon("Library") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 5f)
                verticalLineTo(19f)
                moveTo(10f, 5f)
                verticalLineTo(19f)
                moveTo(14.5f, 5.5f)
                lineTo(19.5f, 18.5f)
            }
        }
    }

    val Replay: ImageVector by lazy {
        icon("Replay") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6f, 19f)
                verticalLineTo(13f)
                moveTo(12f, 19f)
                verticalLineTo(5f)
                moveTo(18f, 19f)
                verticalLineTo(9.5f)
            }
        }
    }

    val Play: ImageVector by lazy {
        icon("Play") {
            path(fill = stroke, pathFillType = PathFillType.NonZero) {
                moveTo(8f, 5.5f)
                lineTo(19f, 12f)
                lineTo(8f, 18.5f)
                close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        icon("Pause") {
            path(fill = stroke) {
                moveTo(6.5f, 5f)
                horizontalLineTo(10f)
                verticalLineTo(19f)
                horizontalLineTo(6.5f)
                close()
                moveTo(14f, 5f)
                horizontalLineTo(17.5f)
                verticalLineTo(19f)
                horizontalLineTo(14f)
                close()
            }
        }
    }

    val SkipPrevious: ImageVector by lazy {
        icon("SkipPrevious") {
            path(fill = stroke) {
                moveTo(6f, 6f)
                horizontalLineTo(8.2f)
                verticalLineTo(18f)
                horizontalLineTo(6f)
                close()
                moveTo(18f, 6f)
                lineTo(9.5f, 12f)
                lineTo(18f, 18f)
                close()
            }
        }
    }

    val SkipNext: ImageVector by lazy {
        icon("SkipNext") {
            path(fill = stroke) {
                moveTo(15.8f, 6f)
                horizontalLineTo(18f)
                verticalLineTo(18f)
                horizontalLineTo(15.8f)
                close()
                moveTo(6f, 6f)
                lineTo(14.5f, 12f)
                lineTo(6f, 18f)
                close()
            }
        }
    }

    val Shuffle: ImageVector by lazy {
        icon("Shuffle") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 7f)
                horizontalLineTo(8f)
                lineTo(16f, 17f)
                horizontalLineTo(20f)
                moveTo(17.5f, 14.5f)
                lineTo(20f, 17f)
                lineTo(17.5f, 19.5f)
                moveTo(4f, 17f)
                horizontalLineTo(8f)
                lineTo(10.5f, 13.8f)
                moveTo(13.5f, 10.2f)
                lineTo(16f, 7f)
                horizontalLineTo(20f)
                moveTo(17.5f, 4.5f)
                lineTo(20f, 7f)
                lineTo(17.5f, 9.5f)
            }
        }
    }

    val Repeat: ImageVector by lazy {
        icon("Repeat") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(17f, 4f)
                lineTo(20f, 7f)
                lineTo(17f, 10f)
                moveTo(4f, 11f)
                verticalLineTo(9f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                horizontalLineTo(20f)
                moveTo(7f, 20f)
                lineTo(4f, 17f)
                lineTo(7f, 14f)
                moveTo(20f, 13f)
                verticalLineTo(15f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                horizontalLineTo(4f)
            }
        }
    }

    val HeartFilled: ImageVector by lazy {
        icon("HeartFilled") {
            path(fill = stroke) {
                moveTo(12f, 20.4f)
                lineTo(10.6f, 19.1f)
                curveTo(5.4f, 14.4f, 2f, 11.3f, 2f, 7.6f)
                curveTo(2f, 4.6f, 4.4f, 2.5f, 7.3f, 2.5f)
                curveTo(9f, 2.5f, 10.7f, 3.3f, 12f, 4.7f)
                curveTo(13.3f, 3.3f, 15f, 2.5f, 16.7f, 2.5f)
                curveTo(19.6f, 2.5f, 22f, 4.6f, 22f, 7.6f)
                curveTo(22f, 11.3f, 18.6f, 14.4f, 13.4f, 19.1f)
                close()
            }
        }
    }

    val HeartOutline: ImageVector by lazy {
        icon("HeartOutline") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 20f)
                lineTo(10.6f, 18.7f)
                curveTo(5.6f, 14.2f, 2.5f, 11.3f, 2.5f, 7.8f)
                curveTo(2.5f, 5.1f, 4.7f, 3f, 7.4f, 3f)
                curveTo(9f, 3f, 10.6f, 3.8f, 12f, 5.2f)
                curveTo(13.4f, 3.8f, 15f, 3f, 16.6f, 3f)
                curveTo(19.3f, 3f, 21.5f, 5.1f, 21.5f, 7.8f)
                curveTo(21.5f, 11.3f, 18.4f, 14.2f, 13.4f, 18.7f)
                close()
            }
        }
    }

    val VolumeUp: ImageVector by lazy {
        icon("VolumeUp") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 9.5f)
                horizontalLineTo(8f)
                lineTo(13f, 5.5f)
                verticalLineTo(18.5f)
                lineTo(8f, 14.5f)
                horizontalLineTo(4f)
                close()
                moveTo(16.5f, 9f)
                arcToRelative(4.2f, 4.2f, 0f, false, true, 0f, 6f)
                moveTo(19f, 6.5f)
                arcToRelative(7.5f, 7.5f, 0f, false, true, 0f, 11f)
            }
        }
    }

    val VolumeOff: ImageVector by lazy {
        icon("VolumeOff") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 9.5f)
                horizontalLineTo(8f)
                lineTo(13f, 5.5f)
                verticalLineTo(18.5f)
                lineTo(8f, 14.5f)
                horizontalLineTo(4f)
                close()
                moveTo(16.5f, 9.5f)
                lineTo(21f, 14.5f)
                moveTo(21f, 9.5f)
                lineTo(16.5f, 14.5f)
            }
        }
    }

    val Back: ImageVector by lazy {
        icon("Back") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(15f, 6f)
                lineTo(9f, 12f)
                lineTo(15f, 18f)
            }
        }
    }

    val Forward: ImageVector by lazy {
        icon("Forward") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 6f)
                lineTo(15f, 12f)
                lineTo(9f, 18f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        icon("ChevronDown") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6f, 9f)
                lineTo(12f, 15f)
                lineTo(18f, 9f)
            }
        }
    }

    val Info: ImageVector by lazy {
        icon("Info") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 3f)
                arcToRelative(9f, 9f, 0f, true, true, 0f, 18f)
                arcToRelative(9f, 9f, 0f, true, true, 0f, -18f)
                moveTo(12f, 11f)
                verticalLineTo(16.5f)
                moveTo(12f, 7.6f)
                verticalLineTo(7.7f)
            }
        }
    }

    val OpenInNew: ImageVector by lazy {
        icon("OpenInNew") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(13f, 4f)
                horizontalLineTo(20f)
                verticalLineTo(11f)
                moveTo(20f, 4f)
                lineTo(11f, 13f)
                moveTo(18f, 14.5f)
                verticalLineTo(18.5f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, -1.5f, 1.5f)
                horizontalLineTo(5.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 4f, 18.5f)
                verticalLineTo(7.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 5.5f, 6f)
                horizontalLineTo(9.5f)
            }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Minimize: ImageVector by lazy {
        icon("Minimize") {
            path(stroke = stroke, strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round) {
                moveTo(5f, 12f)
                horizontalLineTo(19f)
            }
        }
    }

    val Maximize: ImageVector by lazy {
        icon("Maximize") {
            path(stroke = stroke, strokeLineWidth = 1.5f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5.5f, 5.5f)
                horizontalLineTo(18.5f)
                verticalLineTo(18.5f)
                horizontalLineTo(5.5f)
                close()
            }
        }
    }

    val DragHandle: ImageVector by lazy {
        icon("DragHandle") {
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(5f, 9f)
                horizontalLineTo(19f)
                moveTo(5f, 15f)
                horizontalLineTo(19f)
            }
        }
    }

    val ThemeSun: ImageVector by lazy {
        icon("ThemeSun") {
            path(stroke = stroke, strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 7.5f)
                arcToRelative(4.5f, 4.5f, 0f, true, true, 0f, 9f)
                arcToRelative(4.5f, 4.5f, 0f, true, true, 0f, -9f)
                moveTo(12f, 2.5f); verticalLineTo(4.5f)
                moveTo(12f, 19.5f); verticalLineTo(21.5f)
                moveTo(2.5f, 12f); horizontalLineTo(4.5f)
                moveTo(19.5f, 12f); horizontalLineTo(21.5f)
                moveTo(5.3f, 5.3f); lineTo(6.7f, 6.7f)
                moveTo(17.3f, 17.3f); lineTo(18.7f, 18.7f)
                moveTo(18.7f, 5.3f); lineTo(17.3f, 6.7f)
                moveTo(6.7f, 17.3f); lineTo(5.3f, 18.7f)
            }
        }
    }

    val ThemeMoon: ImageVector by lazy {
        icon("ThemeMoon") {
            path(stroke = stroke, strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(19f, 14.5f)
                arcToRelative(7.2f, 7.2f, 0f, true, true, -9.5f, -9.5f)
                arcToRelative(5.6f, 5.6f, 0f, false, false, 9.5f, 9.5f)
                close()
            }
        }
    }

    val MiniWindow: ImageVector by lazy {
        icon("MiniWindow") {
            path(stroke = stroke, strokeLineWidth = 1.7f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 5f)
                horizontalLineTo(20f)
                verticalLineTo(19f)
                horizontalLineTo(4f)
                close()
                moveTo(12f, 11.5f)
                horizontalLineTo(18f)
                verticalLineTo(16.5f)
                horizontalLineTo(12f)
                close()
            }
        }
    }

    val MoreVert: ImageVector by lazy {
        icon("MoreVert") {
            path(fill = stroke) {
                moveTo(12f, 5.5f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, 0f, 3f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, 0f, -3f)
                moveTo(12f, 10.5f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, 0f, 3f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, 0f, -3f)
                moveTo(12f, 15.5f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, 0f, 3f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, 0f, -3f)
            }
        }
    }

    val Plus: ImageVector by lazy {
        icon("Plus") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 5f)
                verticalLineTo(19f)
                moveTo(5f, 12f)
                horizontalLineTo(19f)
            }
        }
    }
}
