package com.prism.music

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.ui.tv.TvSettingAction
import com.prism.music.ui.tv.TvSettingRow
import com.prism.music.ui.tv.tvSoundRows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #617 (1.8.8.5): Crossfade on the TV. The TV's Sound settings carry the phone's Crossfade choice (Off, Automatic,
 * Fixed length, Automix) on the same stored settings, and a Length row only with a fixed length.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TvCrossfadeRowTest {
    private val repo by lazy { SettingsRepository(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default)) }

    @Before fun fresh() = runBlocking { repo.editNow { it.clear() } }
    @After fun tidy() = runBlocking { repo.editNow { it.clear() } }

    private fun read(cond: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { repo.stored.first(cond) } }

    private fun row(s: AppSettings, title: String): TvSettingRow? = tvSoundRows(s, repo).firstOrNull { it.setting.title == title }

    private fun pick(s: AppSettings, title: String, label: String) {
        val choose = row(s, title)!!.action as TvSettingAction.Choose
        choose.options.first { it.first == label }.second()
    }

    @Test fun crossfadeIsOnTheTvSoundPageOffByDefault() {
        val start = read { true }
        val crossfade = row(start, "Crossfade")
        assertNotNull("Crossfade row on the TV's Sound page", crossfade)
        assertEquals("Off", crossfade!!.setting.value)
        val labels = (crossfade.action as TvSettingAction.Choose).options.map { it.first }
        assertEquals(listOf("Off", "Automatic", "Fixed length", "Automix"), labels)
        assertNull("no Length row while Crossfade is off", row(start, "Length"))
    }

    @Test fun aFixedLengthStoresAsThePhoneDoesAndShowsLength() {
        pick(read { true }, "Crossfade", "Fixed length")
        val fixed = read { it.mix.on && !it.mix.auto && !it.mix.automix }
        assertEquals("Fixed length", row(fixed, "Crossfade")!!.setting.value)
        val length = row(fixed, "Length")
        assertNotNull("Length row with a fixed length", length)
        assertEquals("${fixed.mix.seconds} s", length!!.setting.value)
        val target = if (fixed.mix.seconds == 10) 12 else 10
        pick(fixed, "Length", "$target s")
        val longer = read { it.mix.seconds == target }
        assertEquals("$target s", row(longer, "Length")!!.setting.value)
    }

    @Test fun automaticAndAutomixStoreAsThePhoneDoesAndHideLength() {
        pick(read { true }, "Crossfade", "Automatic")
        val auto = read { it.mix.on && it.mix.auto && !it.mix.automix }
        assertNull(row(auto, "Length"))
        pick(auto, "Crossfade", "Automix")
        val automix = read { it.mix.on && it.mix.auto && it.mix.automix }
        assertNull(row(automix, "Length"))
        pick(automix, "Crossfade", "Off")
        // Off keeps automatic and Automix for when it's turned back on, as on the phone.
        val off = read { !it.mix.on }
        assertEquals("Off", row(off, "Crossfade")!!.setting.value)
        assertNull(row(off, "Length"))
        assertFalse(off.mix.on)
    }
}
