package com.prism.music

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.prefs.QuickPicksSource
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** I316 (1.9.0, #826): "YouTube's Home only", built on Home's own section and hide-kind settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HomeYouTubeOnlyTest {
    private val repo by lazy { SettingsRepository(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default)) }

    @Before fun fresh() = runBlocking { repo.editNow { it.clear() } }
    @After fun tidy() = runBlocking { repo.editNow { it.clear() } }

    private fun read(cond: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { repo.stored.first(cond) } }

    /** A Home as a listener left it: some sections hidden, one renamed, a pin, YouTube's shelves, podcasts hidden. */
    private val mine = listOf(
        HomeSectionConfig(HomeSections.REPLAY, "Replay teaser", visible = false),
        HomeSectionConfig(HomeSections.GREETING, HomeSections.TILES_TITLE),
        HomeSectionConfig(HomeSections.QUICK_PICKS, "Quick picks"),
        HomeSectionConfig(HomeSections.MADE_FOR_YOU, "Made for you", name = "My mixes"),
        HomeSectionConfig(HomeSections.pinKey("album", "MPREb_x"), "An album"),
        HomeSectionConfig(HomeSections.yearKey(2020), "2020", visible = false),
        HomeSectionConfig(HomeSections.SPEED_DIAL, "Speed dial"),
        HomeSectionConfig(HomeSections.MOODS, "Moods & genres"),
        HomeSectionConfig(HomeSections.shelfKey("Albums for you"), "Albums for you"),
        HomeSectionConfig(HomeSections.shelfKey("Hidden shelf"), "Hidden shelf", visible = false),
    )

    private fun setUp(): AppSettings {
        repo.setHomeLayout(mine)
        repo.setHomeHideKind(HomeSections.KIND_PODCASTS, true)
        return read { it.home.layout.map { c -> c.key } == mine.map { c -> c.key } && HomeSections.KIND_PODCASTS in it.home.hideKinds }
    }

    @Test fun offByDefaultAndHomeIsAsStored() {
        assertFalse(AppSettings().home.youtubeOnly)
        val s = AppSettings()
        assertSame(s, s.homeAsShown())
        val stored = setUp()
        assertSame(stored, stored.homeAsShown())
    }

    @Test fun onShowsOnlyYouTubesSectionsAndNoVideosButPodcasts() {
        setUp()
        repo.setHomeYouTubeOnly(true)
        val shown = read { it.home.youtubeOnly }.homeAsShown()
        val visible = shown.home.layout.filter { it.visible }.map { it.key }
        // Prism's own (tiles, mixes, pins, rules, Replay) are off; YouTube's that were on stay on; one the listener hid stays hidden.
        assertEquals(
            listOf(HomeSections.QUICK_PICKS, HomeSections.SPEED_DIAL, HomeSections.MOODS, HomeSections.shelfKey("Albums for you")),
            visible,
        )
        assertTrue(shown.home.layout.none { !HomeSections.isYouTubes(it.key) && it.visible })
        assertTrue(HomeSections.KIND_VIDEOS in shown.home.hideKinds)
        // Podcasts come back even though the listener had hidden them.
        assertFalse(HomeSections.KIND_PODCASTS in shown.home.hideKinds)
        assertEquals(QuickPicksSource.YOUTUBE, shown.behavior.quickPicksSource)
        assertTrue(shown.speedDialYouTubeOnly)
    }

    @Test fun turningItOffPutsEverythingBackExactly() {
        val before = setUp()
        repo.setHomeYouTubeOnly(true)
        val on = read { it.home.youtubeOnly }
        // Stored as they were while it is on: only the one switch changed.
        assertEquals(before.home.layout, on.home.layout)
        assertEquals(before.home.hideKinds, on.home.hideKinds)
        assertEquals(before.behavior.quickPicksSource, on.behavior.quickPicksSource)
        repo.setHomeYouTubeOnly(false)
        val off = read { !it.home.youtubeOnly }
        assertEquals(mine.map { it.key to it.visible to it.name }, off.home.layout.map { it.key to it.visible to it.name })
        assertEquals(before.home.hideKinds, off.home.hideKinds)
        assertEquals(before.speedDialYouTubeOnly, off.speedDialYouTubeOnly)
        assertSame(off, off.homeAsShown())
    }

    @Test fun editsWhileItIsOnSurviveToo() {
        setUp()
        repo.setHomeYouTubeOnly(true)
        // A section hidden or added in Customize Home meanwhile is kept for later.
        repo.setHomeLayout(mine + HomeSectionConfig(HomeSections.LIKED, "Liked songs"))
        repo.setHomeYouTubeOnly(false)
        val off = read { !it.home.youtubeOnly && it.home.layout.size == mine.size + 1 }
        assertTrue(off.home.layout.last { it.key == HomeSections.LIKED }.visible)
    }

    @Test fun isStoredAndKeptOutOfLooks() {
        assertTrue("home_youtube_only" in repo.allKeyNames)
        assertTrue("home_youtube_only" in repo.notLookNames)
        assertFalse("home_youtube_only" in repo.lookKinds)
    }
}
