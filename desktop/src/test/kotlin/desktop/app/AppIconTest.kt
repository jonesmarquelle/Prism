package desktop.app

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIconTest {
    @Test
    fun theWindowAndTrayIconLoadsFromTheApp() {
        val size = AppIcon.painter.intrinsicSize
        assertEquals(512f, size.width)
        assertEquals(512f, size.height)
    }

    /** The installer, Prism.exe and the Start menu take their picture from this file (iconFile in build.gradle.kts). */
    @Test
    fun theInstallerIconHoldsEverySizeWindowsAsksFor() {
        val ico = File("icons/prism.ico").readBytes()
        val b = ByteBuffer.wrap(ico).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, b.getShort(0).toInt()) // reserved
        assertEquals(1, b.getShort(2).toInt()) // 1 = icon
        val count = b.getShort(4).toInt()
        val sizes = (0 until count).map { i -> (ico[6 + 16 * i].toInt() and 0xFF).let { if (it == 0) 256 else it } }.toSet()
        assertTrue("sizes in the .ico: $sizes", sizes.containsAll(listOf(16, 24, 32, 48, 256)))
    }
}
