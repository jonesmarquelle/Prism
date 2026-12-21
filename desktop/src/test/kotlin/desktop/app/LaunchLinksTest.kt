package desktop.app

import com.prism.music.Strings
import desktop.ui.state.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

class LaunchLinksTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun parsesYouTubeAndYouTubeMusicLinks() {
        assertEquals(
            LaunchTarget.Song("abc123XYZ01"),
            LaunchLinks.parseLink("https://music.youtube.com/watch?v=abc123XYZ01&si=foo"),
        )
        assertEquals(
            LaunchTarget.Song("abc123XYZ01"),
            LaunchLinks.parseLink("https://www.youtube.com/watch?v=abc123XYZ01"),
        )
        assertEquals(
            LaunchTarget.Song("abc123XYZ01"),
            LaunchLinks.parseLink("https://youtu.be/abc123XYZ01"),
        )
        assertEquals(
            LaunchTarget.Song("short123456"),
            LaunchLinks.parseLink("https://youtube.com/shorts/short123456"),
        )
        assertEquals(
            LaunchTarget.Playlist("PLtest12345"),
            LaunchLinks.parseLink("https://music.youtube.com/playlist?list=PLtest12345"),
        )
        assertEquals(
            LaunchTarget.Playlist("PLweb98765"),
            LaunchLinks.parseLink("https://www.youtube.com/playlist?list=PLweb98765"),
        )
        assertEquals(
            LaunchTarget.Album("MPREb_album123"),
            LaunchLinks.parseLink("https://music.youtube.com/browse/MPREb_album123"),
        )
        assertEquals(
            LaunchTarget.Podcast("MPSP_pod123"),
            LaunchLinks.parseLink("https://music.youtube.com/browse/MPSP_pod123"),
        )
        assertEquals(
            LaunchTarget.Artist("UCartist12345678901234"),
            LaunchLinks.parseLink("https://music.youtube.com/channel/UCartist12345678901234"),
        )
        assertNull(LaunchLinks.parseLink("just a normal search query"))
        assertNull(LaunchLinks.parseLink("https://example.com/watch?v=abc123XYZ01"))
    }

    @Test
    fun parsesPrismProtocolLinks() {
        assertEquals(
            LaunchTarget.PrismRoute(route = null, openPlayer = true),
            LaunchLinks.parseLink("prism://player"),
        )
        assertEquals(
            LaunchTarget.PrismRoute(Route.Search("ambient piano")),
            LaunchLinks.parseLink("prism://search?q=ambient+piano"),
        )
        assertEquals(
            LaunchTarget.PrismRoute(Route.PlaylistPage("LM")),
            LaunchLinks.parseLink("prism://liked"),
        )
        assertEquals(
            LaunchTarget.PrismRoute(Route.Replay, replayLink = "prism://rewind/2026"),
            LaunchLinks.parseLink("prism://rewind/2026"),
        )
        assertEquals(
            LaunchTarget.PrismRoute(Route.Settings("looks")),
            LaunchLinks.parseLink("prism://looks"),
        )
        assertEquals(
            LaunchTarget.PrismRoute(Route.Settings("playback")),
            LaunchLinks.parseLink("prism://settings/playback"),
        )
        assertEquals(
            LaunchTarget.PrismRoute(Route.Mix("daily:1")),
            LaunchLinks.parseLink("prism://mix/daily:1"),
        )
        assertEquals(
            LaunchTarget.Playlist("PLpinned1", autoPlay = true),
            LaunchLinks.parseLink("prism://play?list=PLpinned1"),
        )
    }

    @Test
    fun parsesCliArgsGroupingAudioFilesAndSkippingNonAudio() {
        val targets = LaunchLinks.parseArgs(
            listOf(
                "--some-flag",
                "https://music.youtube.com/watch?v=songId12345",
                "C:\\Music\\track1.flac",
                "C:\\Music\\notes.txt",
                "C:\\Music\\track2.mp3",
            ),
        )
        assertEquals(2, targets.size)
        assertEquals(LaunchTarget.Song("songId12345"), targets[0])
        val files = targets[1] as LaunchTarget.Files
        assertEquals(listOf(Path.of("C:\\Music\\track1.flac"), Path.of("C:\\Music\\track2.mp3")), files.paths)
    }

    @Test
    fun singleInstanceHandoffPassesArgsToPrimary() {
        val dir = temp.newFolder("instance-handoff")
        val activated = CountDownLatch(1)
        val argsLatch = CountDownLatch(1)
        var receivedArgs: List<String> = emptyList()

        val primary = SingleInstance.acquire(
            dataDir = dir,
            args = emptyList(),
            onActivate = { activated.countDown() },
            onArgs = {
                receivedArgs = it
                argsLatch.countDown()
            },
        ) as SingleInstance.AcquireResult.Primary

        try {
            val handed = listOf("prism://replay", "C:\\Music\\Album Name\\01 Track.flac")
            val secondary = SingleInstance.acquire(
                dataDir = dir,
                args = handed,
                onActivate = {},
                onArgs = {},
            ) as SingleInstance.AcquireResult.Secondary

            assertTrue("Secondary should notify primary", secondary.notifiedPrimary)
            assertTrue("Primary should be activated", activated.await(3, TimeUnit.SECONDS))
            assertTrue("Primary should receive args", argsLatch.await(3, TimeUnit.SECONDS))
            assertEquals(handed, receivedArgs)
        } finally {
            primary.close()
        }
    }

    @Test
    fun installerStaysPerUserAndNeverTakesOverAMusicType() {
        val root = listOf(File("."), File("desktop")).firstOrNull { File(it, "build.gradle.kts").isFile }
            ?: error("desktop/build.gradle.kts not found")
        val gradleText = File(root, "build.gradle.kts").readText()
        assertTrue("Installer must stay per-user", gradleText.contains("perUserInstall = true"))
        // File types are never associated by the installer (that can make Prism a type's default); the installed app
        // only adds itself to "Open with" and registers prism:// (WindowsRegistrationTest).
        assertTrue("No installer file associations", !gradleText.contains("fileAssociation("))
        assertTrue("prism:// is registered by the app, not a WiX fragment jpackage never includes",
            !File(root, "installer/windows/prism-protocol.wxs").exists())
    }
}
