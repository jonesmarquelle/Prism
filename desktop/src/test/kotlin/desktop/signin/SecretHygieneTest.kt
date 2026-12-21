package desktop.signin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The sign-in never shows up in text: not printed or logged by the sign-in code. (The settings are the phone's own
 * AppSettings now, whose toString is the phone's; that the sign-in never reaches the settings file is
 * desktop.data.DesktopSettingsTest.)
 */
class SecretHygieneTest {
    /**
     * The phone's HMsg.SignIn (and its values) prints the cookie in its own toString; the desktop's sign-in code never
     * prints or logs anything, so none of it can end up on the console or in a log.
     */
    @Test fun theSignInCodeNeverPrints() {
        val roots = listOf(File("src/main/kotlin/desktop/signin"), File("src/main/kotlin/desktop/ui/signin"))
        val files = roots.flatMap { r -> r.walkTopDown().filter { it.extension == "kt" }.toList() }
        assertTrue("no sign-in sources found from ${File(".").absolutePath}", files.size >= 8)
        val banned = Regex("""\bprintln\(|\bprint\(|System\.(out|err)|printStackTrace|java\.util\.logging|\bLogger\b|\blog\(""")
        for (f in files) {
            f.readLines().forEachIndexed { i, line ->
                assertFalse("${f.name}:${i + 1} prints: ${line.trim()}", banned.containsMatchIn(line))
            }
        }
    }
}
