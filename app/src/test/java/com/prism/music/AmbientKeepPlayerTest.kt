package com.prism.music

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.ui.tv.AMBIENT_KEEP_PLAYER
import com.prism.music.ui.tv.TvSettingAction
import com.prism.music.ui.tv.ambientAllowed
import com.prism.music.ui.tv.ambientDue
import com.prism.music.ui.tv.keepScreenOn
import com.prism.music.ui.tv.tvAmbientRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * I251: TV Ambient screen "Keep the player on" ([AMBIENT_KEEP_PLAYER], -1) keeps the screen on while music plays on TV
 * without showing the ambient screen, and behaves like Never on a phone in desk mode.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AmbientKeepPlayerTest {
    private val repo by lazy { SettingsRepository(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default)) }

    @Before fun fresh() = runBlocking { repo.editNow { it.clear() } }
    @After fun tidy() = runBlocking { repo.editNow { it.clear() } }

    private fun read(cond: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { repo.stored.first(cond) } }

    @Test fun keepPlayerOnTvPlayingKeepsScreenOnWithoutAmbient() {
        val allowed = ambientAllowed(onTv = true, minutes = AMBIENT_KEEP_PLAYER, deskMode = false, charging = false, video = false, singing = false)
        assertFalse(allowed)
        assertFalse(ambientDue(playing = true, allowed = allowed, minutes = AMBIENT_KEEP_PLAYER, idleMs = 30 * 60_000L))
        assertTrue(keepScreenOn(playing = true, allowed = allowed, onTv = true, video = false, singing = false, keepPlayer = true))
    }

    @Test fun keepPlayerOnTvPausedAllowsScreenToSleep() {
        val allowed = ambientAllowed(onTv = true, minutes = AMBIENT_KEEP_PLAYER, deskMode = false, charging = false, video = false, singing = false)
        assertFalse(allowed)
        assertFalse(keepScreenOn(playing = false, allowed = allowed, onTv = true, video = false, singing = false, keepPlayer = true))
    }

    @Test fun keepPlayerOnPhoneDeskModeBehavesLikeNever() {
        val allowed = ambientAllowed(onTv = false, minutes = AMBIENT_KEEP_PLAYER, deskMode = true, charging = true, video = false, singing = false)
        assertFalse(allowed)
        assertFalse(ambientDue(playing = true, allowed = allowed, minutes = AMBIENT_KEEP_PLAYER, idleMs = 30 * 60_000L))
        assertFalse(keepScreenOn(playing = true, allowed = allowed, onTv = false, video = false, singing = false, keepPlayer = true))
    }

    @Test fun neverAndTimedChoicesUnchanged() {
        // 0 (Never): ambient not allowed, screen not kept on for music, still kept on for video or Sing on TV.
        val neverAllowed = ambientAllowed(onTv = true, minutes = 0, deskMode = false, charging = false, video = false, singing = false)
        assertFalse(neverAllowed)
        assertFalse(keepScreenOn(playing = true, allowed = neverAllowed, onTv = true, video = false, singing = false, keepPlayer = false))
        assertTrue(keepScreenOn(playing = true, allowed = neverAllowed, onTv = true, video = true, singing = false, keepPlayer = false))
        assertTrue(keepScreenOn(playing = true, allowed = neverAllowed, onTv = true, video = false, singing = true, keepPlayer = false))

        // 3 (default): ambient allowed on TV, screen kept on while playing, sleeps when paused.
        val timedAllowed = ambientAllowed(onTv = true, minutes = 3, deskMode = false, charging = false, video = false, singing = false)
        assertTrue(timedAllowed)
        assertTrue(keepScreenOn(playing = true, allowed = timedAllowed, onTv = true, video = false, singing = false, keepPlayer = false))
        assertFalse(keepScreenOn(playing = false, allowed = timedAllowed, onTv = true, video = false, singing = false, keepPlayer = false))
    }

    @Test fun settingStoresAndReadsBackKeepPlayer() {
        repo.setTvAmbientMinutes(AMBIENT_KEEP_PLAYER)
        val after = read { it.tv.ambientMinutes != 3 }
        assertEquals(AMBIENT_KEEP_PLAYER, after.tv.ambientMinutes)

        // Values below -1 clamp to AMBIENT_KEEP_PLAYER.
        repo.setTvAmbientMinutes(-5)
        val clamped = read { it.tv.ambientMinutes == AMBIENT_KEEP_PLAYER }
        assertEquals(AMBIENT_KEEP_PLAYER, clamped.tv.ambientMinutes)
    }

    @Test fun tvAmbientRowListsKeepPlayerShowsItsValueAndInfo() {
        val start = read { true }
        assertEquals(3, start.tv.ambientMinutes)

        val row = tvAmbientRow(start, repo)
        assertEquals("After 3 min without the remote", row.setting.value)
        val labels = (row.action as TvSettingAction.Choose).options.map { it.first }
        assertEquals(
            listOf(
                "After 1 min without the remote",
                "After 3 min without the remote",
                "After 5 min without the remote",
                "After 10 min without the remote",
                "Never",
                "Keep the player on",
            ),
            labels,
        )
        assertEquals(
            "${tr(R.string.tv_ambient_info)}\n\n${tr(R.string.tv_ambient_keep_info)}",
            row.setting.info,
        )

        // Pick "Keep the player on": stores -1 and shows "Keep the player on".
        row.action.options.first { it.first == "Keep the player on" }.second()
        val kept = read { it.tv.ambientMinutes == AMBIENT_KEEP_PLAYER }
        assertEquals("Keep the player on", tvAmbientRow(kept, repo).setting.value)

        // Pick "Never": stores 0 and shows "Never".
        (tvAmbientRow(kept, repo).action as TvSettingAction.Choose).options.first { it.first == "Never" }.second()
        val never = read { it.tv.ambientMinutes == 0 }
        assertEquals("Never", tvAmbientRow(never, repo).setting.value)
    }
}
