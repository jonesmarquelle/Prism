package desktop.replay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.prism.music.data.StoryPart
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.screens.replayGradient
import desktop.data.DesktopDatabase
import desktop.replay.ui.ReplayHomeSection
import desktop.replay.ui.ReplayPage
import desktop.replay.ui.ShareCard
import desktop.replay.ui.SharePicture
import desktop.replay.ui.StoryView
import desktop.replay.ui.SummaryCard
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Pictures of Replay (its page in light and dark, the Rewind story's slides, Home's card and a share picture) into
 * `desktop/build/shots/replay/`, for judging by eye. Made-up songs; covers are Prism's placeholders.
 */
class ReplayShotsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir = File("build/shots/replay").apply { mkdirs() }
    private var db: DesktopDatabase? = null
    @After fun close() { db?.close() }

    private fun settings(dark: Boolean) = AppSettings().copy(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)

    private fun shot(name: String, dark: Boolean, width: Int = 1200, height: Int = 900, content: @Composable () -> Unit): File {
        val s = settings(dark)
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
            PrismDesktopTheme(settings = s, systemDark = dark) {
                Box(Modifier.fillMaxSize().background(PrismDesktopTheme.colors.material.background)) { content() }
            }
        }
        return try {
            // The page reads the database off the main thread: give it time between frames.
            var t = 0L
            repeat(40) { scene.render(t); t += 50_000_000L; Thread.sleep(40) }
            val bytes = scene.render(t).encodeToData(EncodedImageFormat.PNG)?.bytes ?: error("no PNG for $name")
            File(dir, "$name.png").apply { writeBytes(bytes) }
        } finally {
            scene.close()
        }
    }

    private fun replayAt(now: Long): Replay {
        val d = db ?: ReplayFixtures.seeded(tmp.root, until = now).also { db = it }
        return ReplayFixtures.replay(d, tmp.root, now, genres = mapOf("s0" to "pop", "s1" to "pop", "s2" to "indie", "s4" to "electronic"))
    }

    @Test fun pictures() {
        val replay = replayAt(ReplayFixtures.at(2026, 12, 5, 12))
        val files = ArrayList<File>()
        for (dark in listOf(false, true)) {
            val mode = if (dark) "dark" else "light"
            files += shot("page-$mode", dark, height = 1400) { ReplayPage(onPlaySongs = { _, _ -> }, onNavigate = {}, replay = replay, storyAutoAdvance = false) }
            files += shot("home-card-$mode", dark, height = 420) { Box(Modifier.padding(24.dp)) { ReplayHomeSection(replay, onNavigate = {}) } }
        }
        val story = ReplayFixtures.everySlide()
        for (part in listOf(StoryPart.INTRO, StoryPart.MINUTES, StoryPart.TOP_SONG, StoryPart.TOP_ARTISTS, StoryPart.CLOCK, StoryPart.CALENDAR, StoryPart.MILESTONES, StoryPart.SUMMARY)) {
            val i = story.parts.indexOf(part)
            if (i < 0) continue
            files += shot("story-${part.name.lowercase()}", dark = true, width = 1280, height = 800) {
                StoryView(story, onClose = {}, onPlay = {}, Modifier.fillMaxSize(), autoAdvance = false, start = i)
            }
        }
        val png = SharePicture.render { ShareCard(replayGradient(), "Prism", "Rewind 2026", "Made-up listener") { SummaryCard(story) } }
        files += File(dir, "share-summary.png").apply { writeBytes(png) }
        assertTrue(files.all { it.length() > 5_000 })
    }
}
