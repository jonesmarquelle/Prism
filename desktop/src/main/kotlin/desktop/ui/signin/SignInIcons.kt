package desktop.ui.signin

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** The sidebar's account icon (a head and shoulders), drawn like PrismIcons; it can move there at merge. */
object SignInIcons {
    val Person: ImageVector by lazy {
        ImageVector.Builder("Person", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 4f)
                arcToRelative(4f, 4f, 0f, true, true, 0f, 8f)
                arcToRelative(4f, 4f, 0f, true, true, 0f, -8f)
                moveTo(4.5f, 20f)
                curveTo(5.5f, 16.4f, 8.4f, 14.5f, 12f, 14.5f)
                curveTo(15.6f, 14.5f, 18.5f, 16.4f, 19.5f, 20f)
            }
        }.build()
    }
}
