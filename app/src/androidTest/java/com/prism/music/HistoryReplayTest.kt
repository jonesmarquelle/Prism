package com.prism.music

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prism.music.data.HistoryPause
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.imports.ImportSource
import com.prism.music.data.prefs.ReplayGraph
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * History and Replay (1.8.1): pausing history (#296) from Settings and turning it back on from Replay, the play
 * threshold (#263), Replay's graphs by hour and by day (#286, #287), and Home's Replay card over the last 14 days saying
 * it counts Spotify too.
 */
@RunWith(AndroidJUnit4::class)
class HistoryReplayTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val shots = ScreenshotOnFailure()

    private val c get() = Fixture.container

    @Before fun start() = Fixture.ready()

    @After fun clean() {
        com.prism.music.ui.screens.homeReplayNow = null
        com.prism.music.ui.screens.forgetYearSoFar()
        runBlocking { c.settings.editNow { it.remove(androidx.datastore.preferences.core.longPreferencesKey("history_paused_until")) } }
        c.imports.setCounted(ImportSource.SPOTIFY, false)
    }

    /** A few minutes of [songs] played today and earlier this week, relative to [now], as Prism keeps plays. */
    private fun listened(now: Long = System.currentTimeMillis()) = runBlocking {
        val songs = Fixture.songs(3, "Replay test")
        songs.forEach { c.db.songs().upsert(it.toEntity(null)) }
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        fun at(d: java.time.LocalDate, h: Int) = d.atTime(h, 10).atZone(zone).toInstant().toEpochMilli().coerceAtMost(now - 60_000)
        // Today, in the first hour (always in the past), and every day of the week so far.
        c.db.plays().insert(PlayEventEntity(songId = songs[0].id, timestamp = at(today, 0), playedMs = 200_000))
        c.db.plays().insert(PlayEventEntity(songId = songs[1].id, timestamp = at(today, 0) + 1_000, playedMs = 180_000))
        (1..6).forEach { back -> c.db.plays().insert(PlayEventEntity(songId = songs[back % 3].id, timestamp = at(today.minusDays(back.toLong()), 12), playedMs = 120_000L * back)) }
    }

    @Test fun historyPausesAndComesBack() {
        Fixture.launch()
        // 1.8.4: Settings → Recommendations & history → History. "Pause history" is a row that opens its choices in a
        // sheet (they were chips on the page), and says until when under its name.
        compose.openSettingsPage(com.prism.music.ui.screens.settings.SettingsPageId.RECOMMENDATIONS_HISTORY)
        seeText("Pause history")
        compose.pickInSheet("Pause history", HistoryPause.Choice.HOUR.label)
        compose.waitUntil(5_000) { HistoryPause.paused(c.settings.current.behavior) }
        val until = c.settings.current.behavior.historyPausedUntil
        assertTrue("about an hour", until - System.currentTimeMillis() in 3_500_000L..3_600_000L)
        seeText("Paused until")

        // When a song counts: 30 seconds, and back to ten (chips of "Counts as a play after").
        compose.clickWhenFound(settingsChip("30 s", row = tr(R.string.hist_count_after)))
        compose.waitUntil(5_000) { c.settings.current.behavior.playCountSeconds == 30 }
        compose.clickWhenFound(settingsChip("10 s", row = tr(R.string.hist_count_after)))
        compose.waitUntil(5_000) { c.settings.current.behavior.playCountSeconds == 10 }

        // Replay says history is paused, and turns it back on.
        compose.tapTab("Replay")
        seeText("History is paused")
        compose.clickWhenFound(hasText("Turn back on") and hasClickAction())
        compose.waitUntil(5_000) { !HistoryPause.paused(c.settings.current.behavior) }
        assertEquals(0L, c.settings.current.behavior.historyPausedUntil)
    }

    @Test fun pausedUntilTurnedBackOnKeepsNoSearches() {
        runBlocking { c.settings.editNow { it[androidx.datastore.preferences.core.longPreferencesKey("history_paused_until")] = HistoryPause.FOREVER } }
        compose.waitUntil(5_000) { HistoryPause.paused(c.settings.current.behavior) }
        // Search's "Recently opened" isn't written while paused.
        val before = com.prism.music.ui.screens.SearchMemory.opened(Fixture.context)
        com.prism.music.ui.screens.SearchMemory.remember(Fixture.context, com.prism.music.data.model.SongItem(Fixture.songs(1, "Private")[0]))
        assertEquals(before, com.prism.music.ui.screens.SearchMemory.opened(Fixture.context))
        Fixture.launch()
        compose.tapTab("Replay")
        seeText("until you turn it back on")
    }

    @Test fun replayDrawsAWeekByDayAndADayByHour() {
        listened()
        Fixture.launch()
        compose.tapTab("Replay")
        pickPeriod("This week")
        seeText("Listening by day")
        seeText("Busiest day")
        pickPeriod("Today")
        seeText("Listening by hour")
        seeText("Busiest hour")
    }

    /** Outside December, Home's Replay card shows the last 14 days and counts Spotify without saying so (Replay does). */
    @Test fun homesCardShowsTheLastDaysWithoutSayingWhatItCounts() {
        val midYear = java.time.LocalDate.of(2026, 6, 15).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        com.prism.music.ui.screens.homeReplayNow = { midYear }
        com.prism.music.ui.screens.forgetYearSoFar()
        listened(midYear)
        c.settings.setReplayGraph(ReplayGraph.DAYS)
        c.imports.setCounted(ImportSource.SPOTIFY, true)
        compose.waitUntil(5_000) { c.settings.current.view.replayGraph == ReplayGraph.DAYS }
        Fixture.launch()
        seeText("Last 14 days")
        assertTrue(compose.onAllNodes(hasText("Includes Spotify", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    /** In December, Home's Replay card becomes the Rewind card ("Your year in music") instead of the 14-day graph. */
    @Test fun homesCardShowsDecemberRewindCard() {
        val december = java.time.LocalDate.of(2026, 12, 10).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        com.prism.music.ui.screens.homeReplayNow = { december }
        com.prism.music.ui.screens.forgetYearSoFar()
        listened(december)
        c.settings.setReplayGraph(ReplayGraph.DAYS)
        compose.waitUntil(5_000) { c.settings.current.view.replayGraph == ReplayGraph.DAYS }
        Fixture.launch()
        seeText(tr(R.string.your_year_in_music))
        assertTrue(compose.onAllNodes(hasText("Last 14 days", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    /**
     * Picks a period from the chips at the top. They're a row of their own, opened on the year in December, with "This
     * week" not built yet: a search of the whole page for it runs to the page's end, past the row (1.9.0's check).
     */
    private fun pickPeriod(text: String) {
        val row = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and hasScrollToNodeAction()
        val chip = hasText(text) and hasClickAction()
        val end = System.currentTimeMillis() + 15_000
        while (compose.onAllNodes(chip).fetchSemanticsNodes().isEmpty()) {
            if (System.currentTimeMillis() > end) throw AssertionError("No \"$text\" among Replay's periods")
            runCatching { compose.onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(0) }
            compose.waitForIdle()
            runCatching { compose.onAllNodes(row)[0].performScrollToNode(chip) }
            compose.waitForIdle()
        }
        compose.onAllNodes(chip)[0].performSemanticsAction(SemanticsActions.OnClick)
    }

    /** Waits for [text], scrolling the page's lists to it (as BringHistoryTest's). */
    private fun seeText(text: String, timeoutMs: Long = 15_000) {
        val matcher = hasText(text, substring = true, ignoreCase = true)
        val end = System.currentTimeMillis() + timeoutMs
        while (compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty()) {
            if (System.currentTimeMillis() > end) {
                val shown = compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes()
                    .mapNotNull { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString() }
                throw AssertionError("Not found: $text. On screen: ${shown.joinToString(" | ").take(1500)}")
            }
            compose.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction()).fetchSemanticsNodes().indices.forEach { i ->
                runCatching { compose.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction())[i].performScrollToNode(matcher) }
            }
            compose.waitForIdle()
            Thread.sleep(200)
        }
    }
}
