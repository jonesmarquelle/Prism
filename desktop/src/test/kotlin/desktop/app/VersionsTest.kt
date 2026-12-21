package desktop.app

import desktop.ui.about.versionLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The desktop's numbers follow the phone's, the installer's stay in Windows Installer's form, and both keep rising. */
class VersionsTest {
    @Test
    fun theVersionIsThePhones() {
        val phone = Regex("""versionName\s*=\s*"([^"]+)"""").find(File("../app/build.gradle.kts").readText())!!.groupValues[1]
        assertEquals(phone, BuildInfo.VERSION)
    }

    @Test
    fun theInstallersNumberIsTheBuildScriptsRule() {
        assertEquals(Versions.msiVersionOf(BuildInfo.VERSION), BuildInfo.MSI_VERSION)
        assertEquals("1.8.906", Versions.msiVersionOf("1.8.9.6"))
        assertEquals("1.8.905", Versions.msiVersionOf("1.8.9.5"))
        assertEquals("1.9.0", Versions.msiVersionOf("1.9.0"))
        assertEquals("1.9.5", Versions.msiVersionOf("1.9.0.5"))
        assertEquals("1.9.100", Versions.msiVersionOf("1.9.1"))
        assertEquals("2.0.0", Versions.msiVersionOf("2.0"))
    }

    @Test
    fun installerNumbersRiseWithThePhones() {
        val order = listOf("1.8.9.5", "1.8.9.6", "1.8.9.7", "1.8.9.9", "1.9.0", "1.9.0.5", "1.9.1", "1.9.1.2", "1.9.9", "2.0")
        fun parts(v: String) = v.split('.').map { it.toInt() }
        order.zipWithNext().forEach { (a, b) ->
            val x = parts(Versions.msiVersionOf(a)); val y = parts(Versions.msiVersionOf(b))
            assertTrue("$a < $b as installers ($x, $y)", compareValuesBy(x, y, { it[0] }, { it[1] }, { it[2] }) < 0)
            assertTrue("and for the update check", DesktopUpdates.isNewer(b, a))
            assertTrue("each fits Windows Installer", y[0] <= 255 && y[1] <= 255 && y[2] <= 65535)
        }
    }

    @Test
    fun aPhoneReleaseTagIsOfferedToTheDesktopBeforeIt() {
        assertTrue(DesktopUpdates.isNewer("1.8.9.7", "1.8.9.6"))
        assertTrue(!DesktopUpdates.isNewer("1.8.9.6", "1.8.9.6"))
    }

    @Test
    fun aboutSaysPreviewWhileItIsOne() {
        assertEquals("Version 1.8.9.6 (preview)", versionLine("1.8.9.6", preview = true))
        assertEquals("Version 1.8.9.6", versionLine("1.8.9.6", preview = false))
    }
}
