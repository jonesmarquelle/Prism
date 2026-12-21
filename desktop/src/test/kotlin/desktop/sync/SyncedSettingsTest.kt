package desktop.sync

import com.prism.music.sync.LookKinds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings that sync ([LookKinds.SYNCED]) against the settings map: only class A settings (the same on a computer),
 * every class A one either syncs or is kept per device ([LookKinds.PER_DEVICE]), never both, and none of class B, C, D
 * or X (a desktop version, no meaning on a computer, not there yet, not a choice: sign-in, cookies, tokens) ever goes.
 */
class SyncedSettingsTest {
    private val rows: List<List<String>> = javaClass.classLoader.getResource("settings-map.tsv")!!.readText()
        .lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }

    private val classOf: Map<String, String> = rows.associate { it[1] to it[2] }

    @Test fun onlyClassASettingsSync() {
        val notA = LookKinds.SYNCED.filter { classOf[it] != "A" }
        assertTrue("not class A, or not in the map: $notA", notA.isEmpty())
    }

    @Test fun everyClassASettingSyncsOrIsKeptPerDeviceNeverBoth() {
        val classA = classOf.filterValues { it == "A" }.keys
        assertEquals(emptySet<String>(), LookKinds.SYNCED intersect LookKinds.PER_DEVICE)
        assertEquals("per-device ones are class A settings", emptyList<String>(), LookKinds.PER_DEVICE.filter { classOf[it] != "A" })
        assertEquals("class A settings neither synced nor kept per device", emptySet<String>(), classA - LookKinds.SYNCED - LookKinds.PER_DEVICE)
    }

    @Test fun theSwitchAndTheLibraryLayoutStayOnEachDevice() {
        for (name in listOf("sync_look_settings", "library_view", "library_start_tab", "performance_mode", "eq", "app_volume")) {
            assertTrue(name, name !in LookKinds.SYNCED)
        }
        assertTrue("a Look's colors sync", "accent" in LookKinds.SYNCED)
    }
}
