package desktop.ui.gaps

import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.seasonal.HolidayMixes
import desktop.data.Played
import desktop.foryou.HolidayMixesStore
import desktop.foryou.NewReleases
import desktop.ui.homelib.FakeSource
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.screens.HomeBlock
import desktop.ui.screens.OwnSections
import desktop.ui.screens.YourLists
import desktop.ui.screens.homeBlocks
import desktop.ui.screens.topGenres
import desktop.ui.state.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** The rules under Home's newer sections on the desktop, as the phone's. */
class HomeSectionsRulesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val day = 86_400_000L
    private val now = LocalDate.of(2026, 12, 12).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 12 * 3_600_000L

    private fun layout(vararg keys: String) = AppSettings().let { s ->
        s.copy(home = s.home.copy(layout = keys.map { HomeSectionConfig(it, it.substringAfterLast(':')) }), autoAddSections = false)
    }

    // ------------------------------------------------------------------ which sections Home places

    @Test fun theNewSectionsArePlacedInTheLayoutsOrder() {
        val s = layout(
            HomeSections.ON_REPEAT, HomeSections.NEW_RELEASES, HomeSections.SEASONAL, HomeSections.ON_THIS_DAY, HomeSections.GENRES,
            HomeSections.MOODS, HomeSections.REPEAT_REWIND, HomeSections.FORGOTTEN, HomeSections.pinKey("album", "MPREb_1"),
            HomeSections.LIKED_MONTH, HomeSections.yearKey(2025), HomeSections.UNPLAYED_DOWNLOADS, HomeSections.DOWNLOADS, HomeSections.REPLAY,
        )
        val blocks = homeBlocks(s, emptyList(), null, LocalDate.of(2026, 12, 12))
        assertEquals(
            listOf(
                HomeSections.ON_REPEAT, HomeSections.NEW_RELEASES, HomeSections.SEASONAL, HomeSections.ON_THIS_DAY, HomeSections.GENRES,
                HomeSections.MOODS, HomeSections.REPEAT_REWIND, HomeSections.FORGOTTEN, "pin:album:MPREb_1", HomeSections.LIKED_MONTH, "rule:year:2025",
                HomeSections.REPLAY,
            ),
            blocks.map { it.key },
        )
        // December's is "Holiday music"; downloads wait for that feature. The Replay card is drawn since Replay came.
        assertEquals("Holiday music", (blocks.first { it is HomeBlock.Holiday }).title)
    }

    @Test fun theHolidaySectionOnlyInItsSeason() {
        val s = layout(HomeSections.SEASONAL)
        assertEquals("Thanksgiving", homeBlocks(s, emptyList(), null, LocalDate.of(2026, 11, 20)).single().title)
        assertTrue(homeBlocks(s, emptyList(), null, LocalDate.of(2026, 6, 1)).isEmpty())
        // A holiday mix pinned on its own: only in its season too.
        val pinned = layout(HomeSections.pinKey(HomeSections.HOLIDAY_PIN, HolidayMixes.on(LocalDate.of(2026, 12, 12)).first().key))
        assertEquals(1, homeBlocks(pinned, emptyList(), null, LocalDate.of(2026, 12, 12)).size)
        assertTrue(homeBlocks(pinned, emptyList(), null, LocalDate.of(2026, 7, 1)).isEmpty())
    }

    @Test fun aPinShowsAsATileOnlyWhenSetToAndItHasAPage() {
        val s = AppSettings().let { it.copy(home = it.home.copy(layout = listOf(
            HomeSectionConfig(HomeSections.pinKey("album", "MPREb_1"), "Made-up album", tile = true, art = "https://covers.test/a.png"),
            HomeSectionConfig(HomeSections.pinKey("mix", "RDCLAK_1"), "Made-up mix", tile = true),
        )), autoAddSections = false) }
        val (album, mix) = homeBlocks(s, emptyList(), null).map { it as HomeBlock.Own }
        assertTrue(album.tile)
        assertEquals("https://covers.test/a.png", album.art)
        assertFalse("a mix has no page: its songs show", mix.tile)
    }

    // ------------------------------------------------------------------ On repeat, Repeat rewind, Forgotten favorites

    private fun played(s: Song, daysAgo: Double) = Played(s, now - (daysAgo * day).toLong(), 180_000)

    @Test fun onRepeatIsThisMonthsMostPlayedTwiceOrMore() {
        val songs = (1..6).map { song(it, artist = "Made-up Artist $it") }
        val plays = songs.take(5).flatMapIndexed { i, s -> (0..i).map { played(s, 1.0 + it) } } + played(songs[5], 40.0) + played(songs[5], 41.0)
        val lists = YourLists.of(plays, emptyList(), now)
        // Played 5, 4, 3, 2 times this month (the one played once stays out; the last was last month).
        assertEquals(listOf("s5", "s4", "s3", "s2"), lists.onRepeat.map { it.id })
    }

    @Test fun aListNeedsFourSongs() {
        val songs = (1..3).map { song(it, artist = "Made-up Artist $it") }
        val plays = songs.flatMap { s -> listOf(played(s, 1.0), played(s, 2.0)) }
        assertTrue(YourLists.of(plays, emptyList(), now).onRepeat.isEmpty())
    }

    @Test fun repeatRewindAndForgottenFavorites() {
        val old = (1..4).map { song(it, artist = "Made-up Artist $it") }
        val plays = old.flatMap { s -> (0..2).map { played(s, 100.0 + it) } }
        val likedLongAgo = (5..8).map { song(it, artist = "Made-up Artist $it") }
        val lists = YourLists.of(plays, likedLongAgo, now)
        assertEquals(old.map { it.id }.toSet(), lists.repeatRewind.map { it.id }.toSet())
        assertEquals("likes not played in three months", likedLongAgo.map { it.id }.toSet(), lists.forgotten.map { it.id }.toSet())
    }

    @Test fun videosStayOutOfTheLists() {
        val songs = (1..5).map { song(it, artist = "Made-up Artist $it", video = it == 1) }
        val plays = songs.flatMap { s -> listOf(played(s, 1.0), played(s, 2.0)) }
        assertFalse("s1" in YourLists.of(plays, emptyList(), now).onRepeat.map { it.id })
    }

    @Test fun onThisDayIsAYearAgoTodayMostHeardFirst() {
        val today = LocalDate.of(2026, 12, 12)
        val zone = ZoneOffset.UTC
        val yearAgo = LocalDate.of(2025, 12, 12).atStartOfDay(zone).toInstant().toEpochMilli()
        val a = song(1); val b = song(2); val c = song(3)
        val plays = listOf(Played(a, yearAgo + 3_600_000, 1), Played(b, yearAgo + 7_200_000, 1), Played(b, yearAgo + 9_000_000, 1), Played(c, yearAgo - 3_600_000, 1))
        assertEquals(listOf("s2", "s1"), YourLists.onThisDay(plays, today, zone).map { it.id })
    }

    @Test fun mostPlayedInAYear() {
        val zone = ZoneOffset.UTC
        val in2025 = LocalDate.of(2025, 5, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val plays = listOf(Played(song(1), in2025, 1), Played(song(2), in2025, 1), Played(song(2), in2025 + 1, 1), Played(song(3), now, 1))
        assertEquals(listOf("s2", "s1"), YourLists.mostPlayedIn(plays, 2025, zone).map { it.id })
    }

    @Test fun topGenresCountsTheLikedSongs() {
        assertEquals(listOf("Made-up Pop" to 2, "Made-up Jazz" to 1), topGenres(mapOf("a" to "Made-up Pop", "b" to "Made-up Pop", "c" to "Made-up Jazz", "d" to "")))
    }

    // ------------------------------------------------------------------ pins and rules

    @Test fun pinsAndRulesFillFromTheirSources() = runBlocking {
        val albumSongs = listOf(song(1), song(2))
        val source = FakeSource(
            onAlbum = { id -> CollectionPage(id, CollectionKind.ALBUM, "", "", thumbnail = null, songs = albumSongs) },
            onPlaylist = { id -> CollectionPage(id, CollectionKind.PLAYLIST, "", "", thumbnail = null, songs = listOf(song(3))) },
            onArtist = { id -> ArtistPage(id, "Made-up Artist", null, null, null, listOf(Shelf("Top songs", items = listOf(SongItem(song(4))))), null, null) },
        )
        val likedAsked = mutableListOf<Long>()
        val sources = OwnSections.Sources(
            music = source, plays = { emptyList() }, likedSince = { likedAsked += it; listOf(song(9)) },
            holidayMix = { id -> if (HolidayMixes.isId(id)) listOf(song(7)) else emptyList() }, now = { now },
            own = { id -> if (id == "prism:drive") listOf(song(5)) else null },
        )
        assertEquals(albumSongs, OwnSections.songs("pin:album:MPREb_1", sources))
        assertEquals(listOf("s3"), OwnSections.songs("pin:playlist:PL1", sources).map { it.id })
        // One of Prism's own, pinned on the phone: read here, never asked of YouTube.
        assertEquals(listOf("s5"), OwnSections.songs("pin:playlist:prism:drive", sources).map { it.id })
        assertTrue(OwnSections.songs("pin:playlist:prism:gone", sources).isEmpty())
        assertEquals(listOf("s4"), OwnSections.songs("pin:artist:UC1", sources).map { it.id })
        assertEquals(listOf("s7"), OwnSections.songs("pin:holiday:christmas_classics", sources).map { it.id })
        assertEquals(listOf("s9"), OwnSections.songs(HomeSections.LIKED_MONTH, sources).map { it.id })
        assertEquals("the last 30 days", listOf(now - 30 * day), likedAsked)
        assertTrue(OwnSections.songs("pin:nonsense", sources).isEmpty())
    }

    @Test fun whereAPinOpens() {
        assertEquals(Route.Album("MPREb_1", "A"), OwnSections.pageOf("pin:album:MPREb_1", "A"))
        assertEquals(Route.PlaylistPage("PL1", "P"), OwnSections.pageOf("pin:playlist:PL1", "P"))
        assertEquals(Route.SmartPlaylist("prism:drive", "D"), OwnSections.pageOf("pin:playlist:prism:drive", "D"))
        assertEquals(Route.Artist("UC1", "R"), OwnSections.pageOf("pin:artist:UC1", "R"))
        assertEquals(Route.Mix(HolidayMixes.PREFIX + "x", "H"), OwnSections.pageOf("pin:holiday:x", "H"))
        assertNull(OwnSections.pageOf("pin:mix:RD1"))
        assertFalse("downloads wait", OwnSections.shows(HomeSections.UNPLAYED_DOWNLOADS))
        assertTrue(OwnSections.shows(HomeSections.LIKED_MONTH))
    }

    // ------------------------------------------------------------------ New from your artists

    private fun page(vararg albums: Pair<String, String>) = ArtistPage(
        "UC1", "Made-up Artist", null, null, null,
        listOf(Shelf("Albums", items = albums.map { (id, sub) -> AlbumItem(id, "Made-up $id", sub, null) }), Shelf("Songs", items = listOf(SongItem(song(1))))),
        null, null,
    )

    @Test fun theFirstLookIsAQuietBaselineThenNewOnesShow() = runBlocking {
        var p = page("old1" to "Album • 2019", "old2" to "Single • 2025")
        var clock = now
        val r = NewReleases(File(tmp.root, "release_radar.json"), { p }, pageGapMs = 0, now = { clock })
        val artists = listOf(NewReleases.Artist("UC1", "Made-up Artist"))
        assertTrue(r.due())
        assertEquals(0, r.refresh(artists))
        assertTrue("the back catalogue isn't new", r.fresh.value.isEmpty())
        assertFalse("not due again for three days", r.due())
        assertEquals(0, r.refresh(artists))
        // Three days on, a single appears.
        clock += 3 * day + 1
        p = page("new1" to "Single • 2026", "old1" to "Album • 2019", "old2" to "Single • 2025")
        assertEquals(1, r.refresh(artists))
        assertEquals(listOf("new1"), r.fresh.value.map { it.id })
        assertEquals("Single · Made-up Artist", r.fresh.value.single().asItem().subtitle)
        // Kept between runs.
        val again = NewReleases(File(tmp.root, "release_radar.json"), { p }, pageGapMs = 0, now = { clock })
        assertEquals(listOf("new1"), again.fresh.value.map { it.id })
        assertFalse(again.due())
    }

    @Test fun kindsYearsAndTheWatchList() {
        assertEquals("Single" to 2026, NewReleases.kindAndYear("Single • 2026"))
        assertEquals("Album" to 2024, NewReleases.kindAndYear("2024"))
        assertEquals("EP" to 2025, NewReleases.kindAndYear("EP · 2025"))
        val played = (1..40).map { NewReleases.Artist("p$it", "P$it") }
        val library = listOf(NewReleases.Artist("p1", "P1"), NewReleases.Artist("l1", "L1"))
        val list = NewReleases.watchList(played, library)
        assertEquals(31, list.size)
        assertEquals("l1", list.last().id)
    }

    // ------------------------------------------------------------------ holiday mixes

    @Test fun holidayMixesAreMadeOnceKeptForTheSeasonAndOnlyInIt() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var builds = 0
            val made = (1..25).map { song(it, artist = "Made-up Singer $it") }
            val store = HolidayMixesStore(File(tmp.root, "seasonal"), scope, { _, _ -> builds++; made }, aheadAfterMs = 0)
            store.clock = Clock.fixed(LocalDate.of(2026, 12, 12).atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC)
            val mix = HolidayMixes.on(LocalDate.of(2026, 12, 12)).first()
            val first = store.mix(mix.id)!!
            assertEquals(25, first.songs.size)
            assertEquals(mix.id, first.id)
            store.mix(mix.id)
            assertEquals("kept, not made again", 1, builds)
            // Read back from its file by a new store.
            val again = HolidayMixesStore(File(tmp.root, "seasonal"), scope, { _, _ -> builds++; emptyList() })
            again.clock = store.clock
            assertEquals(25, again.mix(mix.id)!!.songs.size)
            assertEquals(1, builds)
            // Out of its season: nothing.
            again.clock = Clock.fixed(LocalDate.of(2026, 7, 1).atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC)
            assertNull(again.mix(mix.id))
        } finally { scope.cancel() }
    }

    @Test fun tooFewSongsAreNotKept() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = HolidayMixesStore(File(tmp.root, "seasonal2"), scope, { _, _ -> listOf(song(1)) })
            store.clock = Clock.fixed(LocalDate.of(2026, 12, 12).atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC)
            assertNull(store.mix(HolidayMixes.on(LocalDate.of(2026, 12, 12)).first().id))
        } finally { scope.cancel() }
    }
}
