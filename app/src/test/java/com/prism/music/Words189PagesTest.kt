package com.prism.music

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.screens.ReplayCardStyle
import com.prism.music.ui.components.RoundAction
import com.prism.music.ui.components.ScreenHeader
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.screens.ReplayCard
import com.prism.music.ui.screens.ReplayCardData
import com.prism.music.ui.screens.settings.SettingsPageId
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.layoutOf(text: String): TextLayoutResult {
    val results = ArrayList<TextLayoutResult>()
    onNode(hasText(text), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    return results.single()
}

/**
 * I90 (1.8.9): Japanese words on a 360 dp phone: Library's title and the Replay card's line. The words are written
 * here, not read from Japanese resources, which would stay with the tests after this one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h800dp-xxhdpi")
class Fit189Test {
    @get:Rule val compose = createComposeRule()

    /** Signed out, Library's header has four round buttons beside its title (Settings not among the tabs: five). */
    @Test fun libraryTitleIsWholeBesideItsButtons() {
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                ScreenHeader("ライブラリ", Modifier.width(360.dp)) {
                    repeat(4) { RoundAction(PrismIcons.Search, "a$it") {} }
                }
            }
        }
        compose.waitForIdle()
        val r = compose.layoutOf("ライブラリ")
        assertEquals(1, r.lineCount)
        assertFalse("the title is cut", r.isLineEllipsized(0) || r.didOverflowWidth)
    }

    /** Whatever of the line doesn't fit ends in "…", never in half a word with nothing after it. */
    @Test fun replayCardLineEndsWithAnEllipsisWhenCut() {
        val data = ReplayCardData(
            year = 2026, total = "82 時間 32 分", includes = "トップソング、アーティスト、ジャンル", bars = List(11) { 60_000L * (it + 1) }, topSong = "A", topSongArtist = "B", topArtist = "B",
            yearDone = 0.9f, songCount = 100,
        )
        var style = androidx.compose.runtime.mutableStateOf(ReplayCardStyle.WASH)
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) { ReplayCard(style.value, data, null, Modifier.width(360.dp)) {} }
        }
        for (s in listOf(ReplayCardStyle.WASH, ReplayCardStyle.FRAME, ReplayCardStyle.QUIET, ReplayCardStyle.STRIPE)) {
            style.value = s
            compose.waitForIdle()
            val r = compose.layoutOf(data.subtitle)
            val last = r.lineCount - 1
            val whole = r.getLineEnd(last, visibleEnd = true) >= data.subtitle.length
            assertTrue("$s cuts the line with no ellipsis: lines ${r.lineCount}, end ${r.getLineEnd(last, true)}/${data.subtitle.length}, over ${r.didOverflowWidth}/${r.didOverflowHeight}, ${r.size}", whole || r.isLineEllipsized(last))
        }
    }
}

/** I80 (1.8.9): the Mini player buttons' and Status bar's ⓘ. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h4000dp-xhdpi", application = android.app.Application::class)
class TabsInfo189Test : TextTabsPageHarness(SettingsPageId.TABS_MINI_PLAYER) {
    private fun openInfo(title: String) {
        compose.onNode(hasContentDescription(tr(R.string.more_about, title))).performClick()
        compose.waitForIdle()
    }

    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    @Test fun miniPlayerButtonsSayThreeSentences() {
        show()
        openInfo(tr(R.string.mini_player_buttons))
        assertEquals(1, shows("Swiping right goes back too. Swiping left skips too. The player and your phone's controls still have it."))
    }

    @Test fun statusBarSaysWhenItsHiddenOnThePlayer() {
        show()
        openInfo(tr(R.string.status_bar))
        assertEquals(1, shows(tr(R.string.the_clock_battery_and_notification_icons) + " Hidden on the player: only while the player, its lyrics or the queue are open."))
    }
}

/** I80 (1.8.9): each of Text & icons' three cover shapes has a short ⓘ of its own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h4000dp-xhdpi", application = android.app.Application::class)
class CoverInfo189Test : TextTabsPageHarness(SettingsPageId.TEXT_ICONS) {
    @Test fun threeRowsThreeInfos() {
        show()
        val said = listOf(R.string.songs_covers, R.string.albums_covers, R.string.artists_pictures).map { id ->
            compose.onNode(hasContentDescription(tr(R.string.more_about, tr(id)))).performClick()
            compose.waitForIdle()
            val long = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("text") { n ->
                n.config.any { it.key.name == "Text" }
            }, useUnmergedTree = true).fetchSemanticsNodes()
                .flatMap { n -> n.config[androidx.compose.ui.semantics.SemanticsProperties.Text].map { it.text } }
                .filter { it.endsWith(".") && it.length > 20 }
            compose.onNode(hasContentDescription(tr(R.string.hide_details))).performClick()
            compose.waitForIdle()
            long
        }
        assertEquals("one ⓘ each: $said", listOf(1, 1, 1), said.map { it.size })
        assertEquals("three different ones: $said", 3, said.flatten().toSet().size)
        assertTrue(said.flatten().all { it.length < 80 })
    }
}
