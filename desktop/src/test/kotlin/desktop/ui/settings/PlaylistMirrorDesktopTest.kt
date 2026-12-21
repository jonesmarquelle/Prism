package desktop.ui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.AppContainer
import com.prism.music.R
import com.prism.music.data.PrismLibrary
import com.prism.music.data.PrismPlaylistMirror
import com.prism.music.data.mirror.MirrorAccount
import com.prism.music.data.mirror.MirrorMarker
import com.prism.music.data.mirror.RemoteItem
import com.prism.music.data.mirror.RemoteList
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.tr
import com.prism.music.ui.theme.LocalContainer
import desktop.test.TestSettings
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files

/**
 * Sync 1b on the desktop: the phone's switch ("Keep Prism's playlists in your YouTube account", `playlist_mirror`) on
 * Accounts & sharing, and the phone's PrismPlaylistMirror running on the desktop's playlist file with a made-up account
 * (never YouTube). The rules themselves are :core's PlaylistMirrorTest.
 */
class PlaylistMirrorDesktopTest {
    @get:Rule val rule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun close() = scope.cancel()

    private fun signIn(repo: SettingsRepository) = runBlocking {
        repo.saveAccount("SAPISID=made-up; HSID=made-up", "made-up-visitor", "made-up-channel||")
        withTimeout(5_000) { repo.flow.first { it.isLoggedIn } }
    }

    private fun turnOn(repo: SettingsRepository) = runBlocking {
        repo.setPlaylistMirror(true)
        withTimeout(5_000) { repo.flow.first { it.library.mirror } }
    }

    @Test fun theSwitchIsOnAccountsAndSharingOffAsPrismComes() {
        val repo = TestSettings.fresh()
        assertFalse(repo.current.library.mirror)
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(repo, SettingsPage.ACCOUNTS_SHARING, {}, actions = SettingsActions())
                }
            }
        }
        rule.onNodeWithText(tr(R.string.mirror_title)).performScrollTo().performClick()
        rule.waitUntil(5_000) { repo.current.library.mirror && repo.current.library.mirrorOffered }
    }

    /** A made-up account in memory. */
    private class Fake : MirrorAccount {
        val lists = LinkedHashMap<String, Triple<String, String, MutableList<String>>>() // id -> title, description, songs
        override suspend fun playlists() = synchronized(this) { lists.mapValues { it.value.first } }
        override suspend fun read(id: String): RemoteList? = synchronized(this) {
            lists[id]?.let { (t, d, s) -> RemoteList(t, d, s.map { RemoteItem(Song(it, it), "slot-$it") }) }
        }
        override suspend fun create(title: String, description: String, videoIds: List<String>): String {
            synchronized(this) { val id = "PLdesk${lists.size}"; lists[id] = Triple(title, description, videoIds.toMutableList()); return id }
        }
        override suspend fun add(id: String, videoIds: List<String>): List<String> { synchronized(this) { lists.getValue(id).third += videoIds }; return emptyList() }
        override suspend fun remove(id: String, items: List<Pair<String, String>>) { synchronized(this) { lists.getValue(id).third.removeAll(items.map { it.first }.toSet()) } }
        override suspend fun move(id: String, slot: String, before: String?) {}
        override suspend fun edit(id: String, title: String?, description: String?) {
            synchronized(this) { val (t, d, s) = lists.getValue(id); lists[id] = Triple(title ?: t, description ?: d, s) }
        }
        override suspend fun delete(id: String) { synchronized(this) { lists.remove(id) } }
    }

    @Test fun theDesktopsPlaylistsAreMirroredAndADeleteDeletesTheMirror() = runBlocking {
        val repo = TestSettings.fresh()
        val dir = Files.createTempDirectory("mirror-desktop").toFile()
        val lib = PrismLibrary(dir)
        val fake = Fake()
        val mirror = PrismPlaylistMirror(dir, lib, fake, repo, scope).also { it.start() }
        val id = lib.create("Desk", listOf(Song("aaaaaaaaaaa", "A"), Song("bbbbbbbbbbb", "B")))
        assertTrue("off and signed out: nothing", mirror.engine.sync().skipped)
        signIn(repo); turnOn(repo)
        mirror.engine.sync()
        val made = fake.lists.keys.single()
        assertEquals(id, MirrorMarker.prismIdIn(fake.lists.getValue(made).second))
        assertEquals(listOf("aaaaaaaaaaa", "bbbbbbbbbbb"), fake.lists.getValue(made).third)
        // Changed on the phone: the desktop's file follows.
        synchronized(fake) { fake.lists.getValue(made).third.remove("aaaaaaaaaaa") }
        mirror.engine.sync()
        assertEquals(listOf("bbbbbbbbbbb"), lib.list(id)!!.songs.map { it.id })
        // The phone's question isn't asked on the desktop: the switch is already on here.
        assertFalse(mirror.ask())
        lib.delete(id)
        mirror.engine.sync()
        assertTrue(fake.lists.isEmpty())
    }
}
