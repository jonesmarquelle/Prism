package desktop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B49: what the installed app registers. Nothing here touches Prism's own keys. */
class WindowsRegistrationTest {
    private val exe = "C:\\Users\\Test\\AppData\\Local\\Prism\\Prism.exe"

    @Test fun prismLinksOpenTheInstalledApp() {
        val v = WindowsRegistration.values(exe)
        assertTrue(v.contains(WindowsRegistration.RegValue("HKCU\\Software\\Classes\\prism", "URL Protocol", "")))
        assertTrue(v.contains(WindowsRegistration.RegValue("HKCU\\Software\\Classes\\prism\\shell\\open\\command", null, "\"$exe\" \"%1\"")))
    }

    @Test fun musicTypesOnlyGetPrismInOpenWithNeverTheirDefault() {
        val v = WindowsRegistration.values(exe)
        for (ext in SUPPORTED_AUDIO_EXTENSIONS) {
            assertTrue(ext, v.contains(WindowsRegistration.RegValue("HKCU\\Software\\Classes\\.$ext\\OpenWithProgids", WindowsRegistration.PROG_ID, "")))
            // A type's own default value (its handler) is never written.
            assertFalse(ext, v.any { it.key == "HKCU\\Software\\Classes\\.$ext" })
        }
        // Everything stays under the current user.
        assertTrue(v.all { it.key.startsWith("HKCU\\Software\\Classes\\") })
    }

    @Test fun regArgumentsForDefaultAndNamedValues() {
        assertEquals(listOf("reg", "add", "K", "/ve", "/t", "REG_SZ", "/d", "x", "/f"), WindowsRegistration.addArgs(WindowsRegistration.RegValue("K", null, "x")))
        assertEquals(listOf("reg", "add", "K", "/v", "N", "/t", "REG_SZ", "/d", "", "/f"), WindowsRegistration.addArgs(WindowsRegistration.RegValue("K", "N", "")))
    }

    @Test fun writesOnlyWhenSomethingDiffers() {
        val current = "    (Default)    REG_SZ    \"$exe\" \"%1\""
        assertFalse(WindowsRegistration.needsWrite(current, openWithQuery = "Prism.AudioFile REG_SZ", exe = exe))
        assertTrue(WindowsRegistration.needsWrite("", openWithQuery = "x", exe = exe))
        assertTrue(WindowsRegistration.needsWrite(current.replace("Prism.exe", "Old.exe"), "x", exe))
        assertTrue(WindowsRegistration.needsWrite(current, openWithQuery = null, exe = exe))
    }

    @Test fun aDevelopmentRunRegistersNothing() {
        // Not the installed app (no jpackage.app-path): reg.exe is never run.
        var ran = false
        WindowsRegistration.registerIfInstalled { ran = true; null }
        Thread.sleep(50)
        assertFalse(ran)
    }

    @Test fun aTestCopyWithItsOwnDataFolderLeavesTheLinksAlone() {
        val app = java.io.File.createTempFile("Prism", ".exe")
        val before = listOf("jpackage.app-path", "prism.data").associateWith { System.getProperty(it) }
        try {
            System.setProperty("jpackage.app-path", app.path)
            System.setProperty("prism.data", app.parent)
            var ran = false
            WindowsRegistration.registerIfInstalled { ran = true; null }
            Thread.sleep(100)
            assertFalse(ran)
        } finally {
            before.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
            app.delete()
        }
    }

    /**
     * W3 (1.9.0 check): what reg.exe really writes. The open command holds quotes; passed as they were, Java let them end
     * the argument, reg.exe refused the call and prism:// links opened nothing. Writes one key of its own and removes it.
     */
    @Test fun theOpenCommandReachesTheRegistryWhole() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").orEmpty().startsWith("Windows"))
        val mine = "HKCU\\Software\\PrismRegistrationTest-${ProcessHandle.current().pid()}"
        try {
            // A folder with a space too: a Windows user name can have one.
            for (path in listOf(exe, "C:\\Users\\Test Name\\AppData\\Local\\Prism\\Prism.exe")) {
                val values = WindowsRegistration.values(path).map { it.copy(key = it.key.replace("HKCU\\Software\\Classes", mine)) }
                assertTrue(values.all { it.key.startsWith(mine) })
                for (v in values) assertTrue("$v", WindowsRegistration.runReg(WindowsRegistration.addArgs(v)) != null)
                for (v in values.filter { it.data.isNotEmpty() }) {
                    val read = WindowsRegistration.runReg(listOf("reg", "query", v.key) + if (v.name == null) listOf("/ve") else listOf("/v", v.name!!)).orEmpty()
                    assertTrue("${v.key}: $read", read.contains("REG_SZ    ${v.data}"))
                }
                assertFalse(WindowsRegistration.needsWrite(
                    WindowsRegistration.runReg(listOf("reg", "query", "$mine\\prism\\shell\\open\\command", "/ve")).orEmpty(),
                    WindowsRegistration.runReg(listOf("reg", "query", "$mine\\.mp3\\OpenWithProgids", "/v", WindowsRegistration.PROG_ID)), path,
                ))
            }
        } finally {
            WindowsRegistration.runReg(listOf("reg", "delete", mine, "/f"))
        }
    }
}
