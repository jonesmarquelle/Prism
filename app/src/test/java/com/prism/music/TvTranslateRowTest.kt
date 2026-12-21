package com.prism.music

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.ui.tv.TvSettingAction
import com.prism.music.ui.tv.tvTranslateRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * I10 (1.8.8.5, #611): the TV's Lyrics settings turn translated lyrics on and off ("Translate into": Off or a
 * language), as the phone's do. The TV drew a translation already, but only a phone could switch it on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TvTranslateRowTest {
    private val repo by lazy { SettingsRepository(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default)) }

    @Before fun fresh() = runBlocking { repo.editNow { it.clear() } }
    @After fun tidy() = runBlocking { repo.editNow { it.clear() } }

    private fun read(cond: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { repo.stored.first(cond) } }

    private fun pick(s: AppSettings, label: String) {
        val choose = tvTranslateRow(s, repo).action as TvSettingAction.Choose
        choose.options.first { it.first == label }.second()
    }

    @Test fun theTvTurnsTranslationOnAndOff() {
        val start = read { true }
        assertEquals("Off", tvTranslateRow(start, repo).setting.value)
        pick(start, "English")
        val on = read { it.lyrics.translate && it.lyrics.translateTo == "en" }
        assertEquals("English", tvTranslateRow(on, repo).setting.value)
        pick(on, "Off")
        read { !it.lyrics.translate }
    }
}
