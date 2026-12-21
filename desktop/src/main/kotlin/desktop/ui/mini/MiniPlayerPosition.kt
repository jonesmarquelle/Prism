package desktop.ui.mini

import java.awt.GraphicsEnvironment
import java.io.File
import java.util.Properties

data class ScreenRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height
}

/**
 * Remembers and validates the mini player's screen position so it always reappears on a monitor that exists.
 */
object MiniPlayerPosition {
    private const val KEY_X = "mini.x"
    private const val KEY_Y = "mini.y"
    private const val MARGIN = 28

    fun currentScreens(): List<ScreenRect> = runCatching {
        GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { device ->
            val b = device.defaultConfiguration.bounds
            ScreenRect(b.x, b.y, b.width, b.height)
        }
    }.getOrDefault(listOf(ScreenRect(0, 0, 1920, 1080)))

    /**
     * Returns a position inside one of [screens]. If [saved] is null or lies mostly outside every screen
     * (e.g. a disconnected monitor), places the window at the top-right of the first screen.
     */
    fun resolve(
        saved: Pair<Int, Int>?,
        windowWidth: Int,
        windowHeight: Int,
        screens: List<ScreenRect> = currentScreens(),
    ): Pair<Int, Int> {
        val fallbackScreen = screens.firstOrNull() ?: ScreenRect(0, 0, 1920, 1080)
        if (saved == null) {
            return defaultPosition(windowWidth, windowHeight, fallbackScreen)
        }
        val (sx, sy) = saved
        val centerX = sx + windowWidth / 2
        val centerY = sy + windowHeight / 2
        val host = screens.firstOrNull { s ->
            centerX in s.x until s.right && centerY in s.y until s.bottom
        } ?: return defaultPosition(windowWidth, windowHeight, fallbackScreen)

        val maxX = (host.right - windowWidth).coerceAtLeast(host.x)
        val maxY = (host.bottom - windowHeight).coerceAtLeast(host.y)
        return sx.coerceIn(host.x, maxX) to sy.coerceIn(host.y, maxY)
    }

    private fun defaultPosition(windowWidth: Int, windowHeight: Int, screen: ScreenRect): Pair<Int, Int> {
        val x = (screen.right - windowWidth - MARGIN).coerceAtLeast(screen.x)
        val y = (screen.y + MARGIN).coerceAtMost((screen.bottom - windowHeight).coerceAtLeast(screen.y))
        return x to y
    }

    fun load(file: File): Pair<Int, Int>? = runCatching {
        if (!file.isFile) return null
        val props = Properties().apply { file.inputStream().use(::load) }
        val x = props.getProperty(KEY_X)?.toIntOrNull() ?: return null
        val y = props.getProperty(KEY_Y)?.toIntOrNull() ?: return null
        x to y
    }.getOrNull()

    fun save(file: File, x: Int, y: Int) {
        runCatching {
            file.parentFile?.mkdirs()
            val props = Properties()
            if (file.isFile) runCatching { file.inputStream().use(props::load) }
            props.setProperty(KEY_X, x.toString())
            props.setProperty(KEY_Y, y.toString())
            file.outputStream().use { props.store(it, "Prism Desktop window state") }
        }
    }
}
