package desktop.app

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap

/**
 * Prism's icon (the phone's Classic launcher icon on a rounded square; source and renderer in `desktop/icons`), for
 * the windows' title-bar and taskbar picture and the tray. The installer and Prism.exe use `icons/prism.ico`.
 */
object AppIcon {
    const val RESOURCE = "/icons/prism.png"

    val painter: Painter by lazy {
        val bytes = AppIcon::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes() }
            ?: error("$RESOURCE is missing from the app")
        BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap())
    }
}
