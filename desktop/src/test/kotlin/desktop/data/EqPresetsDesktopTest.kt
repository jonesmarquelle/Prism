package desktop.data

import android.content.FilePrefsContext
import com.prism.music.data.prefs.EqPresetStore
import com.prism.music.data.prefs.EqSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Your equalizer presets on the desktop (the phone's EqPresetStore, kept in the data folder), renaming one, the preset
 * picked for the sound device playing, and the device's name read without the player ever waiting for it.
 */
class EqPresetsDesktopTest {
    private fun dir(): File = Files.createTempDirectory("eqp-").toFile()
    private fun store(d: File = dir()) = EqPresetStore(FilePrefsContext(d))
    private val bright = EqSettings(enabled = true, preset = "Custom", bands = List(10) { it * 0.5f }, preampDb = -2f, bassBoost = 300)

    @Test fun presetsAreKeptAndComeBack() {
        val d = dir()
        store(d).save("Late night", bright)
        val again = store(d)
        assertEquals(listOf("Late night"), again.saved.value.map { it.name })
        assertEquals(bright.bands, again.saved.value.single().bands)
        assertEquals(-2f, again.saved.value.single().preampDb)
    }

    @Test fun aCodeCopiedOnOneComputerPastesOnAnother() {
        val p = store().save("Car", bright)
        val code = EqPresetStore.code(p)
        assertTrue(code.startsWith("PRISMEQ1:"))
        assertFalse("URL-safe, no padding (as the phone makes it)", code.substringAfter(':').any { it == '+' || it == '/' || it == '=' })
        assertEquals(p, EqPresetStore.parse("Car: an equalizer preset for Prism\n$code"))
        assertNull(EqPresetStore.parse("not a code"))
    }

    @Test fun theBase64StandInMatchesAndroids() {
        // Android's Base64 with URL_SAFE | NO_WRAP | NO_PADDING writes "-" and "_" and no "=".
        val flags = android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        assertEquals("-_8", android.util.Base64.encodeToString(byteArrayOf(0xfb.toByte(), 0xff.toByte()), flags))
        assertEquals(listOf(0xfb.toByte(), 0xff.toByte()), android.util.Base64.decode("-_8", flags).toList())
    }

    @Test fun renamingKeepsTheDevicesThatPlayThroughIt() {
        val s = store()
        s.save("Car", bright); s.save("Gym", EqSettings())
        s.bind("win:Speakers", "Car")
        assertTrue(EqPresetsOnDesktop.rename(s, "Car", "  Drive  "))
        assertEquals(setOf("Gym", "Drive"), s.saved.value.map { it.name }.toSet())
        assertEquals(bright.bands, s.saved.value.first { it.name == "Drive" }.bands)
        assertEquals("Drive", s.outputs.value["win:Speakers"])
        assertFalse("another of yours has it", EqPresetsOnDesktop.rename(s, "Drive", "gym"))
        assertFalse("blank", EqPresetsOnDesktop.rename(s, "Drive", "  "))
        assertFalse("no such preset", EqPresetsOnDesktop.rename(s, "Nope", "X"))
        assertTrue("only its case", EqPresetsOnDesktop.rename(s, "Drive", "DRIVE"))
        assertEquals("DRIVE", s.outputs.value["win:Speakers"])
    }

    @Test fun deletingOneLetsItsDevicesPlayAsSet() {
        val s = store()
        s.save("Car", bright); s.bind("win:Speakers", "Car")
        s.delete("Car")
        assertTrue(s.saved.value.isEmpty())
        assertTrue(s.outputs.value.isEmpty())
    }

    @Test fun theDevicePlayingPlaysThroughItsPreset() {
        val s = store()
        s.save("Car", bright)
        val asSet = EqSettings(enabled = false)
        val speakers = HeadphoneCorrections.Output("win:Speakers", "Speakers")
        assertEquals("nothing picked: as set", asSet, EqPresetsOnDesktop.effective(asSet, speakers, s))
        s.bind(speakers.key, "Car")
        val eq = EqPresetsOnDesktop.effective(asSet, speakers, s)
        assertTrue(eq.enabled)
        assertEquals(bright.bands, eq.bands)
        assertEquals("Car", eq.preset)
        assertEquals("another device: as set", asSet, EqPresetsOnDesktop.effective(asSet, HeadphoneCorrections.Output("win:Phones", "Phones"), s))
        assertEquals("not read yet: as set", asSet, EqPresetsOnDesktop.effective(asSet, null, s))
        // One of Prism's presets can be picked for a device too.
        s.bind(speakers.key, "Rock")
        assertEquals("Rock", EqPresetsOnDesktop.effective(asSet, speakers, s).preset)
    }

    @Test fun thePlayersReadNeverWaitsForWindows() {
        val release = CountDownLatch(1)
        var reads = 0
        val c = HeadphoneCorrections(null, outputName = { reads++; release.await(10, TimeUnit.SECONDS); "Speakers (Made-up)" })
        val t0 = System.nanoTime()
        assertNull("not read yet", c.outputNow())
        assertNull(c.activeNow())
        assertNull(c.outputNow())
        val ms = (System.nanoTime() - t0) / 1e6
        assertTrue("came back at once ($ms ms)", ms < 500)
        release.countDown()
        val until = System.currentTimeMillis() + 5_000
        while (c.outputNow() == null && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals("win:Speakers (Made-up)", c.outputNow()?.key)
        assertEquals("one look at a time", 1, reads)
        assertNotNull(c.output())
    }

    @Test fun refreshReadsTheDeviceAgain() {
        var name = "Speakers"
        val c = HeadphoneCorrections(null, outputName = { name })
        assertEquals("Speakers", c.output().name)
        name = "Headphones"
        assertEquals("cached for a moment", "Speakers", c.output().name)
        assertEquals("Headphones", c.refreshOutput().name)
        assertEquals("Headphones", c.output().name)
    }
}
