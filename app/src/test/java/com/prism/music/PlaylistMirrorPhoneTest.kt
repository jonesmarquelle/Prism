package com.prism.music

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.prism.music.data.PrismAccount
import com.prism.music.data.PrismLibrary
import com.prism.music.data.PrismLists
import com.prism.music.data.PrismPlaylistMirror
import com.prism.music.data.SmartRules
import com.prism.music.data.mirror.MirrorAccount
import com.prism.music.data.mirror.MirrorMarker
import com.prism.music.data.mirror.MirrorStore
import com.prism.music.data.mirror.RemoteItem
import com.prism.music.data.mirror.RemoteList
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.screens.settings.PlaylistMirrorOfferContent
import com.prism.music.ui.screens.settings.SettingsPageId
import com.prism.music.ui.screens.settings.accountsSharingIndex
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files

/**
 * Sync 1b on the phone: "Keep Prism's playlists in your YouTube account". The switch on Accounts & sharing (off as Prism
 * comes, a search line), the one question for the pairing flow (D2) and its sheet, and the phone's class around the
 * shared engine on Prism's real playlist file with a made-up account (never YouTube). The engine's own rules are
 * :core's PlaylistMirrorTest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h4000dp-xhdpi", application = android.app.Application::class)
class PlaylistMirrorPhoneTest : ListeningPageHarness(SettingsPageId.ACCOUNTS_SHARING) {
    private val title get() = tr(R.string.mirror_title)

    /** A made-up account's cookie: enough for "signed in", reaches nothing. */
    private fun signIn() = runBlocking {
        container.settings.saveAccount("SAPISID=made-up; HSID=made-up", "made-up-visitor", "made-up-channel||")
        until("signed in") { it.isLoggedIn }
    }

    @Test fun theSwitchIsOnAccountsOffAsPrismComesAndFoundBySearch() {
        assertFalse(AppSettings().library.mirror)
        show()
        assertTrue(hasRow(title))
        assertEquals("settings:row:switch", typeOf(title))
        tap(title)
        until("on, and the question at pairing never asked") { it.library.mirror && it.library.mirrorOffered }
        tap(title)
        until("off again") { !it.library.mirror }
        assertTrue(accountsSharingIndex.any { it.title == title && it.group == tr(R.string.accounts) })
    }

    @Test fun signedOutTheSwitchSaysItStartsAtSignIn() {
        container.settings.setPlaylistMirror(true)
        until("on") { it.library.mirror }
        show()
        assertEquals(tr(R.string.mirror_signed_out), valueOf(title))
    }

    @Test fun theQuestionIsAskedOnceAndOnlyWhenItMeansSomething() {
        val m = container.playlistMirror
        assertFalse("signed out", m.ask())
        signIn()
        assertTrue(m.ask())
        assertTrue(m.offer.value)
        m.answer(false)
        until("Not now answered") { it.library.mirrorOffered && !it.library.mirror }
        assertFalse(m.offer.value)
        assertFalse("never again", m.ask())
    }

    @Test fun yesTurnsTheSwitchOn() {
        signIn()
        assertTrue(container.playlistMirror.ask())
        compose.setContent {
            CompositionLocalProvider(LocalContainer provides container) {
                PrismTheme(AppSettings(), artworkColor = null) { PlaylistMirrorOfferContent { container.playlistMirror.answer(it) } }
            }
        }
        compose.onNodeWithTag("mirror_offer_yes").performClick()
        until("on and answered") { it.library.mirror && it.library.mirrorOffered }
        assertFalse(container.playlistMirror.offer.value)
    }

    @Test fun whenTheQuestionIsDue() {
        val signedIn = AppSettings(cookie = "SAPISID=made-up")
        assertTrue(PrismPlaylistMirror.offerDue(signedIn))
        assertFalse(PrismPlaylistMirror.offerDue(AppSettings()))
        assertFalse(PrismPlaylistMirror.offerDue(signedIn.copy(library = signedIn.library.copy(mirror = true))))
        assertFalse(PrismPlaylistMirror.offerDue(signedIn.copy(library = signedIn.library.copy(mirrorOffered = true))))
        assertEquals(null, PrismPlaylistMirror.accountKey(AppSettings()))
    }

    /** A made-up account in memory, its calls counted. */
    private class Fake : MirrorAccount {
        val lists = LinkedHashMap<String, Pair<String, MutableList<String>>>() // id -> description, songs
        val titles = HashMap<String, String>()
        val calls = ArrayList<String>()
        override suspend fun playlists() = synchronized(this) { titles.toMap() }
        override suspend fun read(id: String): RemoteList? = synchronized(this) { lists[id]?.let { (d, s) -> RemoteList(titles.getValue(id), d, s.map { RemoteItem(Song(it, it), "slot-$it") }) } }
        override suspend fun create(title: String, description: String, videoIds: List<String>): String {
            synchronized(this) { calls += "create"; val id = "PLmade${lists.size}"; lists[id] = description to videoIds.toMutableList(); titles[id] = title; return id }
        }
        override suspend fun add(id: String, videoIds: List<String>): List<String> { synchronized(this) { calls += "add"; lists.getValue(id).second += videoIds }; return emptyList() }
        override suspend fun remove(id: String, items: List<Pair<String, String>>) { synchronized(this) { calls += "remove"; lists.getValue(id).second.removeAll(items.map { it.first }.toSet()) } }
        override suspend fun move(id: String, slot: String, before: String?) { synchronized(this) { calls += "move" } }
        override suspend fun edit(id: String, title: String?, description: String?) { synchronized(this) { calls += "edit"; title?.let { titles[id] = it } } }
        override suspend fun delete(id: String) { synchronized(this) { calls += "delete"; lists.remove(id); titles.remove(id) } }
    }

    @Test fun prismsPlaylistFileFollowsItsMirrorAndADeleteDeletesTheMirror() = runBlocking {
        val dir = Files.createTempDirectory("mirror").toFile()
        val lib = PrismLibrary(dir)
        val fake = Fake()
        val mirror = PrismPlaylistMirror(dir, lib, fake, container.settings, container.scope)
        mirror.start()
        val a = Song("aaaaaaaaaaa", "First")
        val b = Song("bbbbbbbbbbb", "Second")
        val file = Song(Song.LOCAL_PREFIX + "7", "A file on the phone")
        val id = lib.create("Evening", listOf(a, file, b), "Calm")
        lib.createSmart("Smart one", SmartRules())
        // Off: nothing.
        assertTrue(mirror.engine.sync().skipped)
        signIn()
        container.settings.setPlaylistMirror(true)
        until("on") { it.library.mirror }
        mirror.engine.sync()
        val made = fake.lists.keys.single()
        assertEquals("the smart playlist isn't mirrored", listOf("create"), fake.calls)
        assertEquals(listOf("aaaaaaaaaaa", "bbbbbbbbbbb"), fake.lists.getValue(made).second)
        assertEquals(id, MirrorMarker.prismIdIn(fake.lists.getValue(made).first))
        // Changed on another device: a song added there, renamed. The phone's file follows; its file keeps its place.
        synchronized(fake) { fake.lists.getValue(made).second += "ccccccccccc"; fake.titles[made] = "Evening walk" }
        mirror.engine.sync()
        val now = lib.list(id)!!
        assertEquals("Evening walk", now.title)
        assertEquals(listOf("aaaaaaaaaaa", file.id, "bbbbbbbbbbb", "ccccccccccc"), now.songs.map { it.id })
        // Deleted here: its mirror goes (the delete listener), and nothing else is deleted.
        val mine = "PLmine"
        synchronized(fake) { fake.lists[mine] = "My own" to mutableListOf("aaaaaaaaaaa"); fake.titles[mine] = "Evening walk" }
        lib.delete(id)
        mirror.engine.sync()
        assertFalse(made in fake.lists)
        assertTrue(mine in fake.lists)
        assertEquals(1, fake.calls.count { it == "delete" })
    }

    @Test fun prismListsLeavesSmartPlaylistsOut() {
        val lib = PrismLibrary(Files.createTempDirectory("lists").toFile())
        lib.create("Plain", listOf(Song("aaaaaaaaaaa", "A")))
        lib.createSmart("Smart", SmartRules())
        assertEquals(listOf("Plain"), PrismLists(lib).all().map { it.title })
    }

    @Test fun theLinksFileNamesNoAccount() = runBlocking {
        val dir = Files.createTempDirectory("names").toFile()
        val lib = PrismLibrary(dir)
        val mirror = PrismPlaylistMirror(dir, lib, Fake(), container.settings, container.scope)
        lib.create("Morning", listOf(Song("aaaaaaaaaaa", "A")))
        signIn()
        container.settings.setPlaylistMirror(true)
        until("on") { it.library.mirror }
        mirror.engine.sync()
        val text = dir.resolve(MirrorStore.FILE).readText()
        assertFalse(text.contains("made-up"))
        assertTrue(text.contains(PrismPlaylistMirror.accountKey(container.settings.current)!!))
    }

    // ------------------------------------------------------------------ Release check 1.9.0, B3

    /** Signed in with the switch on, a mirror on [lib] with the phone's own rule for what it leaves out. */
    private fun mirrorOn(lib: PrismLibrary, dir: java.io.File, fake: Fake): PrismPlaylistMirror {
        signIn()
        container.settings.setPlaylistMirror(true)
        until("on") { it.library.mirror }
        return PrismPlaylistMirror(dir, lib, fake, container.settings, container.scope, leaveOut = container::mirrorLeavesOut)
    }

    /** B3: Bring over's copies of the account's own playlists aren't mirrored (the account would hold each twice). */
    @Test fun broughtCopiesAreNeverMirrored() = runBlocking {
        val dir = Files.createTempDirectory("brought").toFile()
        val lib = PrismLibrary(dir)
        val copy = lib.create("Gym", listOf(Song("aaaaaaaaaaa", "A")), "From YouTube Music")
        lib.create("Mine", listOf(Song("bbbbbbbbbbb", "B")))
        container.account.create("Sam")
        java.io.File(container.app.filesDir, "account/profile.json")
            .writeText("""{"name":"Sam","createdAt":1,"brought":{"PLmadeup1":"$copy"},"broughtAt":100}""")
        container.account.reload()
        val fake = Fake()
        val r = mirrorOn(lib, dir, fake).engine.sync()
        assertEquals(1, r.created)
        assertEquals(listOf("Mine"), fake.titles.values.toList())
    }

    /** B3: Spotify's playlists kept in Prism aren't mirrored (Spotify's next refresh writes over them). */
    @Test fun spotifyCopiesAreNeverMirrored() = runBlocking {
        val dir = Files.createTempDirectory("spotify").toFile()
        val lib = PrismLibrary(dir)
        val fromSpotify = lib.create("Road trip", listOf(Song("aaaaaaaaaaa", "A")))
        lib.create("Mine", listOf(Song("bbbbbbbbbbb", "B")))
        assertEquals(listOf("Mine"), PrismLists(lib) { it == fromSpotify }.all().map { it.title })
        val fake = Fake()
        signIn()
        container.settings.setPlaylistMirror(true)
        until("on") { it.library.mirror }
        val m = PrismPlaylistMirror(dir, lib, fake, container.settings, container.scope, leaveOut = { it == fromSpotify })
        assertEquals(1, m.engine.sync().created)
        assertEquals(listOf("Mine"), fake.titles.values.toList())
    }

    /** B3: a brought copy that got a mirror before has it deleted cleanly (after a read shows Prism's marker), not left half-linked. */
    @Test fun aBroughtCopyMirroredBeforeHasItsMirrorDeleted() = runBlocking {
        val dir = Files.createTempDirectory("before").toFile()
        val lib = PrismLibrary(dir)
        val copy = lib.create("Gym", listOf(Song("aaaaaaaaaaa", "A")))
        lib.create("Mine", listOf(Song("bbbbbbbbbbb", "B")))
        val fake = Fake()
        signIn()
        container.settings.setPlaylistMirror(true)
        until("on") { it.library.mirror }
        // Mirrored by a build without the rule.
        assertEquals(2, PrismPlaylistMirror(dir, lib, fake, container.settings, container.scope).engine.sync().created)
        val copyMirror = fake.lists.entries.single { MirrorMarker.prismIdIn(it.value.first) == copy }.key
        val m = PrismPlaylistMirror(dir, lib, fake, container.settings, container.scope, leaveOut = { it == copy })
        assertEquals(1, m.engine.sync().deleted)
        assertFalse(copyMirror in fake.lists)
        assertEquals(listOf("Mine"), fake.titles.values.toList())
        assertEquals(1, m.engine.mirrorIds().size)
        assertEquals("the copy itself stays in Prism", "Gym", lib.list(copy)?.title)
    }

    /** B3: the same when Prism holds nothing but copies: the library did load, so the old mirror isn't left half-linked. */
    @Test fun aLibraryOfOnlyCopiesStillCleansUpTheirOldMirrors() = runBlocking {
        val dir = Files.createTempDirectory("only").toFile()
        val lib = PrismLibrary(dir)
        val copy = lib.create("Gym", listOf(Song("aaaaaaaaaaa", "A")))
        val fake = Fake()
        signIn()
        container.settings.setPlaylistMirror(true)
        until("on") { it.library.mirror }
        assertEquals(1, PrismPlaylistMirror(dir, lib, fake, container.settings, container.scope).engine.sync().created)
        val m = PrismPlaylistMirror(dir, lib, fake, container.settings, container.scope, leaveOut = { it == copy })
        assertEquals(1, m.engine.sync().deleted)
        assertTrue(fake.lists.isEmpty())
        assertTrue(m.engine.mirrorIds().isEmpty())
        // No playlists at all still looks like a file that didn't load: nothing is deleted.
        val other = Files.createTempDirectory("unread").toFile()
        val full = PrismLibrary(other).also { it.create("Mine", listOf(Song("bbbbbbbbbbb", "B"))) }
        PrismPlaylistMirror(other, full, fake, container.settings, container.scope).engine.sync()
        val unread = PrismLibrary(Files.createTempDirectory("empty").toFile())
        assertEquals(0, PrismPlaylistMirror(other, unread, fake, container.settings, container.scope).engine.sync().deleted)
        assertEquals(listOf("Mine"), fake.titles.values.toList())
    }

    /** B3: Bring over never brings a mirror back in as a new playlist: by this device's links, or by Prism's marker. */
    @Test fun bringSkipsPlaylistsWithPrismsMarker() {
        val marked = MirrorMarker.description("Calm songs", "prism:abc")
        assertTrue(PrismAccount.isPrismMirror("PLany", marked, emptySet()))
        assertTrue("linked here, no read needed", PrismAccount.isPrismMirror("VLPLmine", null, setOf("PLmine")))
        assertFalse(PrismAccount.isPrismMirror("PLown", "Made with Prism, sort of", emptySet()))
        assertFalse(PrismAccount.isPrismMirror("PLown", null, setOf("PLmine")))
    }
}
