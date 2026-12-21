package desktop.ui.screens

import com.prism.music.R
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.MoodItem
import com.prism.music.data.model.PodcastItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.model.quickPicks
import com.prism.music.data.model.speedDial
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.prefs.HomeShortcut
import com.prism.music.tr
import desktop.data.Played
import desktop.data.playCounts
import java.time.LocalDate

/**
 * Home on the desktop, as the phone builds it (ui/screens/HomeScreen.kt): the sections of Customize Home in their order,
 * then (with "Add new sections automatically") YouTube's shelves the layout doesn't name, less the kinds left off Home.
 * The sections the desktop can't show yet (Downloads, and "Downloads you haven't played") are skipped, as a section
 * with nothing in it is on the phone.
 */
sealed interface HomeBlock {
    val key: String
    val title: String

    /** The shortcut tiles and recently played albums ("local:greeting"). */
    data class Tiles(override val title: String) : HomeBlock { override val key = HomeSections.GREETING }
    data class QuickPicks(override val title: String) : HomeBlock { override val key = HomeSections.QUICK_PICKS }
    data class MadeForYou(override val title: String) : HomeBlock { override val key = HomeSections.MADE_FOR_YOU }
    data class Discover(override val key: String, override val title: String) : HomeBlock
    data class Recent(override val title: String) : HomeBlock { override val key = HomeSections.RECENT }
    data class Liked(override val title: String) : HomeBlock { override val key = HomeSections.LIKED }
    data class SpeedDial(override val title: String) : HomeBlock { override val key = HomeSections.SPEED_DIAL }
    /** Replay's card (the year so far) and last month's recap (desktop.replay.ui.ReplayHomeSection). */
    data class Replay(override val title: String) : HomeBlock { override val key = HomeSections.REPLAY }
    /** One of YouTube's shelves: named in the layout, or added by itself. */
    data class YouTube(override val key: String, override val title: String, val shelf: Shelf) : HomeBlock
    /** On repeat, Repeat rewind or Forgotten favorites: lists from this computer's own plays ([YourLists]). */
    data class Yours(override val key: String, override val title: String) : HomeBlock
    /** New from your artists (desktop.foryou.NewReleases). */
    data class NewReleases(override val title: String) : HomeBlock { override val key = HomeSections.NEW_RELEASES }
    /** Prism's holiday mixes, in their season only (Thanksgiving in November, Holiday music in December). */
    data class Holiday(override val title: String) : HomeBlock { override val key = HomeSections.SEASONAL }
    /** What was played a year ago today. */
    data class OnThisDay(override val title: String) : HomeBlock { override val key = HomeSections.ON_THIS_DAY }
    /** Your top genres, from your liked songs. */
    data class Genres(override val title: String) : HomeBlock { override val key = HomeSections.GENRES }
    /** YouTube Music's moods and genres, picked for you. */
    data class Moods(override val title: String) : HomeBlock { override val key = HomeSections.MOODS }
    /** A pin (album, playlist, artist, mix, holiday mix) or a rule section ([OwnSections]); [tile]: one tile, not its songs. */
    data class Own(override val key: String, override val title: String, val tile: Boolean, val art: String?) : HomeBlock
}

/** What kind of section a YouTube shelf is, for "Hide from Home" (the phone's shelfKind): mostly music videos, or podcasts. */
fun shelfKind(shelf: Shelf): String? {
    val n = shelf.items.size.takeIf { it > 0 } ?: return null
    val podcasts = shelf.items.count { it is PodcastItem || (it is SongItem && it.song.isEpisode) }
    if (podcasts * 2 > n) return HomeSections.KIND_PODCASTS
    val videos = shelf.items.count { it is SongItem && it.song.isVideo }
    return if (videos * 2 > n) HomeSections.KIND_VIDEOS else null
}

/** The sections Home shows for [s], from YouTube's [shelves] (signed in as [owner]). */
fun homeBlocks(s: AppSettings, shelves: List<Shelf>, owner: String? = s.accountName.ifBlank { null }, today: LocalDate = LocalDate.now()): List<HomeBlock> {
    val layout = HomeSections.inSeason(s.home.layout, today).map(HomeSections::inYourLanguage)
    val hidden = s.home.hideKinds
    val picks = shelves.quickPicks(owner)
    val dialOn = layout.any { it.key == HomeSections.SPEED_DIAL && it.visible }
    // The Speed dial section shows YouTube's own, so it isn't added again as a shelf of its own.
    val dial = shelves.speedDial(owner)?.takeIf { dialOn }
    val byKey = LinkedHashMap<String, Shelf>()
    shelves.forEach { byKey.putIfAbsent(HomeSections.shelfKey(it.title), it) }
    val placed = HashSet<String>()
    val out = ArrayList<HomeBlock>()
    for (cfg in layout) {
        if (!cfg.visible) continue
        val title = cfg.titled()
        val block = when (cfg.key) {
            HomeSections.GREETING -> HomeBlock.Tiles(title)
            HomeSections.QUICK_PICKS -> HomeBlock.QuickPicks(cfg.titled(tr(R.string.quick_picks)))
            HomeSections.MADE_FOR_YOU -> HomeBlock.MadeForYou(cfg.titled(tr(R.string.made_for_you)))
            HomeSections.NEW_TO_YOU, HomeSections.DEEP_CUTS -> HomeBlock.Discover(cfg.key, title)
            HomeSections.RECENT -> HomeBlock.Recent(title)
            HomeSections.LIKED -> HomeBlock.Liked(cfg.titled(tr(R.string.liked_songs)))
            HomeSections.SPEED_DIAL -> HomeBlock.SpeedDial(cfg.titled(tr(R.string.section_speed_dial)))
            HomeSections.REPLAY -> HomeBlock.Replay(title)
            HomeSections.ON_REPEAT, HomeSections.REPEAT_REWIND, HomeSections.FORGOTTEN -> HomeBlock.Yours(cfg.key, title)
            HomeSections.NEW_RELEASES -> HomeBlock.NewReleases(title)
            // The season's own name (Thanksgiving, Holiday music) unless the listener renamed it.
            HomeSections.SEASONAL -> com.prism.music.data.seasonal.Holiday.on(today)?.let { HomeBlock.Holiday(cfg.titled(tr(it.section))) }
            HomeSections.ON_THIS_DAY -> HomeBlock.OnThisDay(title)
            HomeSections.GENRES -> HomeBlock.Genres(cfg.titled(tr(R.string.your_top_genres)))
            HomeSections.MOODS -> HomeBlock.Moods(title)
            else -> if (OwnSections.isOwn(cfg.key)) {
                if (OwnSections.shows(cfg.key)) HomeBlock.Own(cfg.key, title, cfg.tile && OwnSections.canTile(cfg.key), cfg.art) else null
            } else if (cfg.key.startsWith(HomeSections.YT_PREFIX)) {
                byKey[cfg.key]?.takeIf { it !== picks && it !== dial && shelfKind(it) !in hidden }?.let { shelf ->
                    placed += cfg.key
                    HomeBlock.YouTube(cfg.key, cfg.name ?: shelf.title, shelf)
                }
            } else null
        }
        if (block != null && out.none { it.key == block.key }) out += block
    }
    if (s.autoAddSections) {
        val known = layout.map { it.key }.toSet()
        shelves.filter { sh ->
            val k = HomeSections.shelfKey(sh.title)
            k !in known && k !in placed && sh !== picks && sh !== dial && shelfKind(sh) !in hidden
        }.distinctBy { HomeSections.shelfKey(it.title) }.forEach { sh ->
            out += HomeBlock.YouTube(HomeSections.shelfKey(sh.title), sh.title, sh)
        }
    }
    return out
}

/** The greeting: the listener's own words, else the time of day's (the phone's hours). */
fun homeGreeting(s: AppSettings, hour: Int): String = s.greetingText.trim().ifBlank {
    when (hour) { in 5..11 -> tr(R.string.good_morning); in 12..17 -> tr(R.string.good_afternoon); else -> tr(R.string.good_evening) }
}

/** Speed dial's rows per page: 3, 5 or 6 (the phone's normalizedDialRows). */
fun speedDialRows(rows: Int): Int = if (rows in listOf(3, 5, 6)) rows else 3

/**
 * Speed dial's tiles (the phone's speedDialTiles, as it is): YouTube's first, then the listener's own most played
 * ([mine]) and, while the last page still has gaps, their recent plays and likes ([more]). With [youtubeOnly] only
 * YouTube's own; with [yoursFirst] yours lead. Up to three pages of 3 × [rows].
 */
fun speedDialTiles(
    youtube: List<BrowseItem>, mine: List<BrowseItem>, more: List<BrowseItem>, youtubeOnly: Boolean, yoursFirst: Boolean = false, rows: Int = 3,
): List<BrowseItem> {
    val perPage = 3 * speedDialRows(rows)
    val maxTiles = perPage * 3
    val theirs = youtube.filter { it !is MoodItem }
    if (youtubeOnly) return theirs.distinctBy { it.id }.take(maxTiles)
    val first = (if (yoursFirst) mine + theirs else theirs + mine).distinctBy { it.id }.take(maxTiles)
    val pages = minOf(maxTiles / perPage, (first.size + perPage - 1) / perPage)
    if (first.size >= pages * perPage) return first
    val shown = first.map { it.id }.toSet()
    return (first + more.filter { (it as? SongItem)?.song?.album?.id !in shown }).distinctBy { it.id }.take(pages * perPage)
}

/** Speed dial's whole pages of 3 × [rows] (a short last page only when nothing may fill it, [keepShortPage]). */
fun <T> speedDialPages(items: List<T>, keepShortPage: Boolean = false, rows: Int = 3): List<List<T>> {
    val perPage = 3 * speedDialRows(rows)
    val whole = if (items.size > perPage && !keepShortPage) items.size - items.size % perPage else items.size
    return items.take(whole).chunked(perPage)
}

/** The last three months' most played (the phone's speedDialFromHistory): albums with two or more songs played, else songs. */
fun speedDialFromPlays(plays: List<Played>, now: Long = System.currentTimeMillis()): List<BrowseItem> {
    val songs = playCounts(plays.filter { now - it.at < 90L * DAY_MS }).map { it.first }.filter { !it.isEpisode && !it.isLive }.take(80)
    val perAlbum = songs.mapNotNull { it.album?.id }.groupingBy { it }.eachCount()
    return songs.map { s ->
        val album = s.album?.id?.takeIf { (perAlbum[it] ?: 0) >= 2 }
        if (album != null) AlbumItem(album, s.album!!.title, s.primaryArtist, s.thumbnail) else SongItem(s)
    }.distinctBy { it.id }
}

/**
 * Prism's Quick picks on the desktop: the phone makes them around the artists you play most (YourMusic.quickPicks); the
 * desktop does the same from its own plays, more simply. With too little to go on (under 15 plays in 90 days), it is
 * YouTube's own. Otherwise: your favourites by those artists not heard today, the day's own draw, between YouTube's picks.
 */
fun prismQuickPicks(youtube: List<Song>, plays: List<Played>, liked: List<Song>, now: Long = System.currentTimeMillis(), count: Int = 20): List<Song> {
    val recent = plays.filter { now - it.at < 90L * DAY_MS }
    if (recent.size < MIN_PICK_HISTORY) return youtube
    val aff = HashMap<String, Double>()
    recent.forEach { p ->
        val a = p.song.primaryArtist.lowercase()
        if (a.isNotBlank()) aff[a] = (aff[a] ?: 0.0) + Math.pow(0.5, (now - p.at) / (30.0 * DAY_MS))
    }
    liked.forEach { val a = it.primaryArtist.lowercase(); if (a.isNotBlank()) aff[a] = (aff[a] ?: 0.0) + 0.5 }
    val top = aff.values.maxOrNull()?.takeIf { it > 0 } ?: return youtube
    fun affinity(s: Song) = s.artists.maxOfOrNull { (aff[it.name.lowercase()] ?: 0.0) / top } ?: 0.0
    val heardToday = recent.filter { now - it.at < DAY_MS }.map { it.song.id }.toSet()
    val day = LocalDate.now().toString()
    fun jitter(id: String) = 0.85 + 0.3 * (((id + day).hashCode().toLong() and 0xffff) / 65535.0)
    val favorites = (recent.map { it.song } + liked).distinctBy { it.id }
        .filter { !it.isVideo && !it.isEpisode && it.id !in heardToday && affinity(it) > 0.15 }
        .sortedByDescending { affinity(it) * jitter(it.id) }
        .take(count / 2)
    val theirs = youtube.filter { y -> favorites.none { it.id == y.id } }
    val out = ArrayList<Song>()
    val a = favorites.iterator()
    val b = theirs.iterator()
    while (out.size < count && (a.hasNext() || b.hasNext())) {
        if (a.hasNext()) out += a.next()
        if (out.size < count && b.hasNext()) out += b.next()
    }
    return out
}

/** The shortcut tiles the desktop has a page for (Downloads, the equalizer and Listen together wait for those features). */
val desktopShortcuts = setOf(HomeShortcut.LIKED, HomeShortcut.REPLAY, HomeShortcut.LIBRARY, HomeShortcut.MOODS, HomeShortcut.SEARCH)

/** One tile per album, newest first (the phone's recently played tiles): [count] of them, 0 for none. */
fun recentTiles(recent: List<Song>, count: Int): List<Song> =
    recent.distinctBy { s -> s.album?.id ?: s.album?.title?.takeIf { it.isNotBlank() }?.let { "t:${it.lowercase()}|${s.primaryArtist.lowercase()}" } ?: s.id }
        .take(count.coerceAtLeast(0))

internal const val DAY_MS = 86_400_000L
private const val MIN_PICK_HISTORY = 15
