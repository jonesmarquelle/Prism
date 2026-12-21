package desktop.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** RivaTuner's hook in Prism's process leaked about 300 MB a minute (1.9.0's check week): Prism keeps it out. */
class OverlayHooksTest {
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    @Test
    fun asksOnlyWhereRivaTunerIs() {
        assumeTrue(windows)
        var asked = 0
        assertFalse(OverlayHooks.keepOut(rtssHere = { false }, refuse = { asked++; true }))
        assertEquals("a computer without RivaTuner keeps Windows' own rules", 0, asked)
        assertTrue(OverlayHooks.keepOut(rtssHere = { true }, refuse = { asked++; true }))
        assertEquals(1, asked)
    }

    @Test
    fun aRefusalFromWindowsNeverStopsPrism() {
        assertFalse(OverlayHooks.keepOut(rtssHere = { true }, refuse = { throw UnsatisfiedLinkError("no such call") }))
        assertFalse(OverlayHooks.keepOut(rtssHere = { error("registry") }, refuse = { true }))
    }

    /** In a process of its own: the policy can't be taken back, and the test's process keeps its own. */
    @Test
    fun windowsTakesTheRefusal() {
        assumeTrue(windows)
        val java = File(System.getProperty("java.home"), "bin/java.exe").path
        val p = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), OverlayHooksProbe::class.java.name).redirectErrorStream(true).start()
        val said = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        assertTrue(said, said.contains("before=false asked=true after=true"))
    }

    /** The policy only counts for DLLs not in yet, so it comes before everything else in main. */
    @Test
    fun mainAsksBeforeAnythingElse() {
        val body = File("src/main/kotlin/desktop/app/Main.kt").readText().substringAfter("fun main(args: Array<String>) {")
        val first = body.lineSequence().map { it.trim() }.first { it.isNotEmpty() && !it.startsWith("//") }
        assertEquals("desktop.os.OverlayHooks.keepOut()", first)
    }
}

object OverlayHooksProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val before = OverlayHooks.refused()
        val asked = OverlayHooks.keepOut(rtssHere = { true })
        println("before=$before asked=$asked after=${OverlayHooks.refused()}")
    }
}
