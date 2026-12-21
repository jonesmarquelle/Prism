package com.prism.music.data.innertube

import com.prism.music.core.CoreLog
import com.prism.music.core.CoreStrings
import com.prism.music.core.CoreText
import com.prism.music.data.model.AccountInfo
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.HomeFeed
import com.prism.music.data.model.NextResult
import com.prism.music.data.model.PlayerExtras
import com.prism.music.data.model.Related
import com.prism.music.data.model.SearchResult
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject

enum class SearchFilter(private val text: CoreText, val params: String?) {
    /** Everything, ranked by Prism (see [YouTubeMusic.searchTop]). */
    TOP(CoreText.TOP_RESULTS, null),
    SONGS(CoreText.SONGS, "EgWKAQIIAWoMEA4QChADEAQQCRAF"),
    VIDEOS(CoreText.VIDEOS, "EgWKAQIQAWoMEA4QChADEAQQCRAF"),
    ALBUMS(CoreText.ALBUMS, "EgWKAQIYAWoMEA4QChADEAQQCRAF"),
    ARTISTS(CoreText.ARTISTS, "EgWKAQIgAWoMEA4QChADEAQQCRAF"),
    /** Playlists made by YouTube Music itself (#130). */
    FEATURED_PLAYLISTS(CoreText.FEATURED_PLAYLISTS, "EgeKAQQoADgBagwQDhAKEAMQBBAJEAU%3D"),
    /** Playlists made by people. */
    PLAYLISTS(CoreText.COMMUNITY_PLAYLISTS, "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU%3D"),
    PODCASTS(CoreText.PODCASTS, "EgWKAQJQAWoMEA4QChADEAQQCRAF"),
    EPISODES(CoreText.EPISODES, "EgWKAQJIAWoMEA4QChADEAQQCRAF"),
    /** Streams on air now (lofi radios and the like), from youtube.com's search: YouTube Music has no such filter. */
    LIVE(CoreText.LIVE, null);

    val label: String get() = CoreStrings.text(text)
}

/** High-level YouTube Music operations built on [InnerTube]. */
class YouTubeMusic(
    private val api: InnerTube,
    private val songsEverywhere: () -> Boolean = { false },
    /**
     * Songs paired with their music videos while reading an album page (each song with the video it was listed as), for
     * the player's Video button and what the video plays as elsewhere ([com.prism.music.data.meta.PlaysAs]).
     */
    private val onPairs: (List<Pair<Song, String>>) -> Unit = {},
) {
    companion object {
        /** I305: the most releases (or other grid items) one "See all" page follows its continuations to. */
        const val GRID_LIMIT = 500
        /** I326: cap when following a finite temporary queue's `next` continuations into a playlist page. */
        private const val QUEUE_PLAYLIST_LIMIT = 500
        private val headerSep = Regex("\\s*[•·]\\s*")

        /**
         * Temporary queues (`TLGG…`, `TLPQ…`) and radio/mix lists (`RD…` except featured `RDCLAK…` and "New episodes"
         * `RDPN`) return an empty `browse` page and are served through `next` instead (I326).
         */
        internal fun isQueueOnlyList(playlistId: String): Boolean {
            val id = playlistId.removePrefix("VL")
            return id.startsWith("TL") || (id.startsWith("RD") && !id.startsWith("RDCLAK") && !isEpisodeList(id))
        }

        /**
         * Reads a playlist page's header from a YouTube Music `browse` response.
         * Keeps the full `secondSubtitle` length (including days, e.g. "3 days, 57 minutes") and strips the duplicate
         * privacy label from `subtitle` when `privacy` is already shown on the details line (#659).
         */
        internal fun parsePlaylistHeader(res: JsonObject, playlistId: String, signedIn: Boolean = false): CollectionPage {
            // The account's own playlists come with an edit header (and their visibility in it).
            val editable = res.findFirst("musicEditablePlaylistDetailHeaderRenderer")
            val header = res.findFirst("musicResponsiveHeaderRenderer")
                ?: editable.findFirst("musicResponsiveHeaderRenderer")
                ?: res.findFirst("musicDetailHeaderRenderer")
            val owned = editable != null && signedIn
            val privacy = if (owned) editable.findFirst("musicPlaylistEditHeaderRenderer").str("privacy") else null
            val strapline = header.obj("straplineTextOne").text()
            val rawSubtitle = strapline ?: header.obj("subtitle").text() ?: ""
            val subtitle = if (strapline != null) rawSubtitle else cleanPlaylistSubtitle(rawSubtitle, privacy)
            return CollectionPage(
                id = playlistId.removePrefix("VL"),
                kind = CollectionKind.PLAYLIST,
                title = header.obj("title").text() ?: "Playlist",
                subtitle = subtitle,
                secondSubtitle = header.obj("secondSubtitle").text() ?: "",
                description = header.obj("description").findFirst("description").text(),
                thumbnail = header.obj("thumbnail").bestThumbnail(),
                songs = emptyList(),
                playlistId = playlistId.removePrefix("VL"),
                owned = owned,
                privacy = privacy,
            )
        }

        internal fun cleanPlaylistSubtitle(subtitle: String, privacy: String?): String {
            if (subtitle.isBlank() || privacy == null) return subtitle
            val drop = when (privacy.uppercase()) {
                "PRIVATE" -> "private"
                "UNLISTED" -> "unlisted"
                "PUBLIC" -> "public"
                else -> return subtitle
            }
            return subtitle.split(headerSep)
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals("playlist", ignoreCase = true) && !it.equals(drop, ignoreCase = true) }
                .joinToString(" • ")
        }

        /**
         * L2 (1.8.8.5, #605): what of [ids] can go in a YouTube playlist: video ids (11 letters, digits, - and _), once
         * each, in order. A local file's, a feed episode's or any other id stays out of the request.
         */
        fun videoIdsFor(ids: List<String>): List<String> = ids.filter { VIDEO_ID.matches(it) }.distinct()

        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

        /** An artist page "id" that's looked up by name ([artistIdByName]). */
        const val ARTIST_BY_NAME = "name:"

        /** Words that only describe a video, not the recording ([songForVideo]). */
        val VIDEO_WORDS = setOf(
            "official", "music", "lyric", "lyrics", "video", "audio", "hd", "4k", "visualizer", "visualiser", "mv", "clip",
            "oficial", "officiel", "officielle", "offiziell", "offizielles", "ufficiale", "videoclip", "vidéo", "vídeo", "musikvideo",
        )
        private val SONG_FOR_VIDEO_BRACKETS = Regex("\\(.*?\\)|\\[.*?]")
        /** How far a video's length may be from its song's (an intro or outro on the video). */
        internal const val SONG_FOR_VIDEO_SLACK_SEC = 8
        /**
         * How much longer than its song an artist's own music video may run (intros and endings), 1.7.7; 90 s since
         * 1.7.9 (#202: "Punk Rocky"'s video runs 62 s past the song).
         */
        internal const val LONGER_VIDEO_SEC = 90
        /**
         * #588/#670: a video uploaded on the credited artist's own channel may have a longer intro/outro (e.g. Drake's
         * "God's Plan", 357 s for a 199 s song): allow up to 240 s longer when `officialChannel` matches a credited artist.
         * 240 since 1.8.9.5 (I219: Ella Langley's own "Choosin' Texas" runs 422 s for a 232 s song, 190 s over).
         */
        internal const val OWN_CHANNEL_LONGER_SEC = 240
        /**
         * How much shorter than its song an artist's own video may run (#383, 1.8.5): a film song's video is the scene's
         * cut of it, often 10 to 35 s short of the soundtrack's song ("Peniviti" 289 s for 310, "Kaun Tujhe" 216 for 242,
         * "Hey Idi Nenena" 221 for 255); of 34 videos two playlists missed, 13 were only this. Title and artist must agree.
         */
        internal const val SHORTER_VIDEO_SEC = 35
        /** "(feat. Dhanush & Samyuktha Menon)": who else is on it, written on the video or the song but rarely both. */
        private val FEAT_TAG = Regex("""\s*[(\[]\s*(?:feat\.?|ft\.?|featuring)\s[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
        /** What a label adds after the song's name: "… - Video Song", "… Full Video Song", "… Lyrical". */
        private val LABEL_TAIL = Regex("""\s*[-–:]?\s*(?:(?:full|official|lyrical|lyric|video|song|audio|hd|4k)\b\s*)+$""", RegexOption.IGNORE_CASE)
        /** A song's name in quotes in a video's title ('Artist - "Song" Label'), any kind of double quotes. */
        private val QUOTED_TITLE = Regex("[\"“”]([^\"“”]+)[\"“”]")

        /** The account's "New episodes" list (podcasts it follows), which YouTube makes itself; "SE" is "Episodes for later". */
        const val NEW_EPISODES = "RDPN"
        /** The account's "Episodes for later" list (#646, #672). */
        const val EPISODES_FOR_LATER = "SE"

        /** Whether [id] is the account's "Episodes for later" list ("SE" / "VLSE"). */
        fun isEpisodesForLater(id: String) = id.removePrefix("VL") == EPISODES_FOR_LATER

        /** One of the account's own lists of podcast episodes, which open as a page of episodes (not a radio). */
        fun isEpisodeList(id: String) = id.removePrefix("VL").let { it == NEW_EPISODES || it == EPISODES_FOR_LATER }

        /**
         * Each row's slot in an owned playlist, in order, one per row (video id, setVideoId): a song in it twice has two
         * (sync 1b, which takes out or moves one copy at a time).
         */
        internal fun setVideoIdEntriesIn(node: JsonElement?): List<Pair<String, String>> {
            val out = ArrayList<Pair<String, String>>()
            fun readRow(r: JsonObject, fallbackVideoId: String?) {
                val directId = r.str("playlistItemData", "videoId") ?: fallbackVideoId
                val directSlot = r.str("playlistItemData", "playlistSetVideoId")
                if (directId != null && !directSlot.isNullOrBlank()) {
                    out += directId to directSlot
                    return
                }
                for (ep in r.findAll("playlistEditEndpoint")) {
                    for (action in ep.arr("actions") ?: continue) {
                        val slot = action.str("setVideoId")?.takeIf { it.isNotBlank() } ?: continue
                        val vid = action.str("removedVideoId") ?: directId ?: continue
                        out += vid to slot
                        return
                    }
                }
            }
            node.findAll("musicResponsiveListItemRenderer").forEach { r -> readRow(r, null) }
            node.findAll("musicMultiRowListItemRenderer").forEach { r ->
                val vid = r.str("onTap", "watchEndpoint", "videoId")
                    ?: r.str("overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint", "videoId")
                readRow(r, vid)
            }
            return out
        }

        /**
         * A playlist page's rows as songs: song rows, and episode rows (`musicMultiRowListItemRenderer`), which is how
         * "New episodes" lists its episodes (thedarkknight_sl on Reddit, 1.7.9: it showed a count and a length but no
         * episodes, because only song rows were read).
         */
        internal fun playlistRows(node: JsonElement?): List<Song> = (node.arr("contents") ?: emptyList()).mapNotNull { row ->
            row.obj("musicResponsiveListItemRenderer")?.let { r -> (Parser.responsive(r) as? SongItem)?.song }
                ?: row.obj("musicMultiRowListItemRenderer")?.let { r -> Parser.episode(r)?.song }
        }

        /** An album page's track title and its playlist's are the same title (case, punctuation and spacing aside). */
        fun sameTrackTitle(a: String, b: String): Boolean {
            fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
            return norm(a).isNotEmpty() && norm(a) == norm(b)
        }

        /**
         * #383 (1.8.4.1): a film song's soundtrack tag, '(From "Sarrainodu")', names where the song is from, not another
         * recording: "Private Party (From "Sarrainodu")"'s video is the song "Private Party", and the video "Yeshanagula" is
         * the song 'Yeshanagula (From "The Paradise") (Telugu)'. Quoted, as the labels write it (the film's name may hold
         * brackets of its own: 'Dheema (From "Love Insurance Kompany (Telugu)")').
         */
        private val FROM_TAG = Regex("""\s*[(\[]\s*from\s+["“”][^"“”]*["“”]\s*[)\]]""", RegexOption.IGNORE_CASE)
        /** Languages a film song is dubbed into: '(Telugu)' tells the dub apart, so two different ones never match. */
        private val LANGUAGES = setOf(
            "telugu", "tamil", "hindi", "malayalam", "kannada", "bengali", "marathi", "punjabi", "gujarati", "odia", "bhojpuri",
        )
        private val VARIOUS = setOf("variousartist", "variousartists")
        /**
         * I219 (1.8.9.5): what a bracket may say about a release's wording without naming another recording: "Gin and Juice
         * (Explicit)", "(Clean)". Only inside brackets (a song can be named "Clean"), and only these words alone.
         */
        private val EDITION_WORDS = setOf("explicit", "clean", "uncensored", "censored", "dirty", "edited")
        /** What a video's own label may add in its bracket: "(Official HD Video - Edited)", "(Official Video - Extended Version)". */
        private val VIDEO_CUT_WORDS = setOf("version", "extended", "original", "full")
        /** Whole brackets that describe a music video's staging: "NKEMAKONAM (THE MOVIE)", "Old Town Road (Official Movie)". */
        private val FILM_PHRASES = setOf("the movie", "short film", "the short film", "official movie", "official short film")
        /** Mastering edition words in brackets: "[2007 Remaster]", "(Remastered 2014)". */
        private val REMASTER_WORDS = setOf("remaster", "remastered")
        private val YEAR_WORD = Regex("""(?:19|20)\d{2}""")
        /**
         * I219/I320: the cut or edition a release is sold as, not another recording: YouTube Music has Stromae's
         * "Alors on danse" only as "(Radio Edit)" and P-Square's "Personally" only as "(Bonus)". Taken only when no
         * song of the plain title fits.
         */
        private val RELEASE_TAG = Regex("""\s*[(\[]\s*(?:radio edit|radio version|single version|single edit|album version|bonus|bonus track)\s*[)\]]""", RegexOption.IGNORE_CASE)
        /** "… ft. Joeboy & Kuami Eugene" or "… ft Burna Boy" outside brackets (up to the next bracket). */
        private val OPEN_FEAT = Regex("""\s(?:(?:ft|feat)(?:\.|\s)|featuring\s)[^(\[|]*""", RegexOption.IGNORE_CASE)
        /** A take word an unbracketed "ft. …" may run into ("Water ft. Travis Scott Remix"): then it isn't dropped (second read). */
        private val TAKE_TAIL = Regex("""\b(?:remix|mix|live|acoustic|version|edit|slowed|sped|reverb|instrumental|cover|karaoke|extended|demo|session|unplugged|rework|vip|bootleg|flip|refix)\b""", RegexOption.IGNORE_CASE)
        /** A title that calls itself the official video: "(Official Music Video)", "Official HD Video", "(Clip Officiel)". */
        private val OFFICIAL_VIDEO = Regex(
            """\b(?:official|oficial|officiel|officielle|offiziell|offizielles|ufficiale)\b[\p{L}\s]{0,12}\b(?:video|vidéo|vídeo|clip|videoclip|musikvideo)\b|\b(?:clip|video|vidéo|vídeo|videoclip|musikvideo)\b[\p{L}\s]{0,12}\b(?:official|oficial|officiel|officielle|offiziell|offizielles|ufficiale)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val FEAT_PREFIX = Regex("""^\s*(?:feat\.?|ft\.?|featuring)\s+""", RegexOption.IGNORE_CASE)
        private val FEAT_SEP = Regex("""\s*(?:,|&|\band\b)\s*""", RegexOption.IGNORE_CASE)

        /** Featured artists named in [title]'s "(feat. …)" brackets or safe open "ft. …" tail, normalized. */
        internal fun featuredArtists(title: String): List<String> {
            val chunks = buildList {
                FEAT_TAG.findAll(title).forEach { m -> add(m.value.trim(' ', '(', ')', '[', ']')) }
                OPEN_FEAT.find(title)?.takeIf { !TAKE_TAIL.containsMatchIn(it.value) }?.let { add(it.value.trim()) }
            }
            return chunks.flatMap { chunk ->
                chunk.replace(FEAT_PREFIX, "").split(FEAT_SEP).map { matchNorm(it) }
            }.filter { it.length >= 2 }.distinct()
        }

        /** Whether a bracket's text ([inside], lowercase) says nothing about which recording it is. */
        private fun saysNothingOfTheTake(inside: String): Boolean {
            val words = inside.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) return false
            // "(Official Video)", "(Clip Officiel)" is the video's.
            if (words.all { it in VIDEO_WORDS }) return true
            // "(Explicit)", "(Dirty Version)"; with "video" in it, the video's own cut too.
            if (words.all { it in VIDEO_WORDS || it in EDITION_WORDS || it == "version" } && words.any { it in EDITION_WORDS }) return true
            if ("video" in words && words.all { it in VIDEO_WORDS || it in EDITION_WORDS || it in VIDEO_CUT_WORDS }) return true
            // I320 (#588): "[2007 Remaster]", "(Remastered 2014)" is a mastering edition, not another take.
            if (words.any { it in REMASTER_WORDS } && words.all { it in REMASTER_WORDS || it == "digital" || it == "version" || YEAR_WORD.matches(it) }) return true
            if (words.joinToString(" ") in FILM_PHRASES) return true
            // A sung hook as a subtitle: CKay's "love nwantiti (ah ah ah)".
            if (words.size >= 2 && words[0].length <= 3 && words[0].all { it.isLetter() } && words.all { it == words[0] }) return true
            // "(Telugu)" / "(Telugu Version)" is the dub's language, checked apart.
            return words.any { it in LANGUAGES } && words.all { it in LANGUAGES || it == "version" }
        }

        private fun matchNorm(s: String) = s.lowercase()
            .replace(FROM_TAG, " ")
            .replace(FEAT_TAG, " ")
            .replace(SONG_FOR_VIDEO_BRACKETS) { m -> if (saysNothingOfTheTake(m.value.trim('(', ')', '[', ']', ' '))) " " else m.value }
            .replace(Regex("\\b(${VIDEO_WORDS.joinToString("|")})\\b"), " ")
            .replace(Regex("[^\\p{L}\\p{N}]"), "")

        /** The dub languages a title names in its brackets (its soundtrack tag's included). */
        private fun languages(title: String): Set<String> =
            Regex("[(\\[][^)\\]]*[)\\]]").findAll(title.lowercase()).flatMap { Regex("\\p{L}+").findAll(it.value).map { w -> w.value } }
                .filter { it in LANGUAGES }.toSet()

        /**
         * [name] without a label's "Video Song" / "Lyrical" ([LABEL_TAIL]). A last "Song" or "Audio" alone stays when it's
         * half the name and no dash sets it apart: "Love Song" and "Radio Audio" are names. ("Kesariya Song" is matched
         * without it too: [pickSongForVideo].)
         */
        private fun withoutLabelTail(name: String): String {
            val tail = LABEL_TAIL.find(name) ?: return name
            val rest = name.removeRange(tail.range).trim()
            val words = rest.split(Regex("\\s+")).count { it.isNotEmpty() }
            val namelike = tail.value.none { it in "-–:" } &&
                tail.value.trim().split(Regex("\\s+")).all { it.lowercase() in NAME_WORDS }
            return if (words < 2 && namelike) name else rest
        }
        /** [LABEL_TAIL]'s words that are often a song's own name's too. */
        private val NAME_WORDS = setOf("song", "audio")

        /** The song's title and artist as a video's title and channel give them ([songForVideo]). */
        private fun videoParts(video: Song): Pair<String, String> {
            // #383 (1.8.5): a film label's title, "Chamkeela Angeelesi - Video Song | Dasara | Nani,Keerthy Suresh | …":
            // the song's name is what comes before the first bar, without the label's "Video Song".
            val full = video.title.takeIf { "| " in it }?.substringBefore("|")?.trim()?.let(::withoutLabelTail)
                ?.takeIf { matchNorm(it).isNotBlank() } ?: video.title
            // "Artist - Title (Live at …)" videos put the artist in the title.
            val channel = matchNorm(video.primaryArtist)
            val head = full.substringBefore(" - ", "")
            val headIsChannel = head.isNotEmpty() && matchNorm(head).let { a -> channel.isBlank() || a.contains(channel) || channel.contains(a) }
            // A label's or a music channel's upload (#202: 'Meg & Dia - "Monster" Doghouse Records' by BlankTV): the artist
            // before the dash, the song's name in quotes, the rest the label's.
            val quoted = if (head.isNotEmpty() && !headIsChannel) QUOTED_TITLE.find(full.substringAfter(" - "))?.groupValues?.get(1)?.trim() else null
            val artistName = if (quoted != null) head.trim() else video.primaryArtist
            val rawTitle = when {
                quoted != null -> quoted
                headIsChannel -> full.substringAfter(" - ")
                else -> full
            }
            return rawTitle to artistName
        }

        /** What's searched for a video's song: its title without brackets, and its artist. Null: no title to search with. */
        fun songForVideoQuery(video: Song): String? {
            val (rawTitle, artistName) = videoParts(video)
            if (matchNorm(rawTitle).isBlank()) return null
            return "${rawTitle.replace(FROM_TAG, " ").replace(SONG_FOR_VIDEO_BRACKETS, " ").trim()} $artistName".trim()
        }

        /**
         * I219: [songForVideoQuery] with the brackets that name a recording kept ("Water (Remix) Tyla"): without them the
         * search gives the plain song, which the matcher then refuses. Null when the title has none.
         */
        fun songForVideoTakeQuery(video: Song): String? {
            val (rawTitle, artistName) = videoParts(video)
            val kept = rawTitle.replace(FROM_TAG, " ").replace(FEAT_TAG, " ")
                .replace(SONG_FOR_VIDEO_BRACKETS) { m -> if (matchNorm(m.value).isBlank()) " " else m.value }
                .replace(Regex("\\s+"), " ").trim()
            if (matchNorm(rawTitle).isBlank()) return null
            return "$kept $artistName".trim().takeIf { SONG_FOR_VIDEO_BRACKETS.containsMatchIn(kept) }
        }

        /**
         * Two artist names that are one person's: one inside the other ("MC Vickey" / "M.C. Vickey & Co"), or a letter
         * apart, as names written from another script are ("Renjith" / "Ranjith", "Ram Miriyala" / "Ram Miryala",
         * "Shefali Alvares" / "Shefali Alvaris": #383, 1.8.5). Short names must be the same.
         */
        internal fun sameArtistName(a: String, b: String): Boolean {
            if (a.isBlank() || b.isBlank()) return false
            if (a.contains(b) || b.contains(a)) return true
            if (minOf(a.length, b.length) < 6 || kotlin.math.abs(a.length - b.length) > 1) return false
            // One letter changed, added or left out.
            var i = 0
            while (i < a.length && i < b.length && a[i] == b[i]) i++
            return when {
                a.length == b.length -> a.regionMatches(i + 1, b, i + 1, a.length - i - 1)
                a.length > b.length -> a.regionMatches(i + 1, b, i, b.length - i)
                else -> b.regionMatches(i + 1, a, i, a.length - i)
            }
        }

        /**
         * The song among search [results] that [video] is of, or null. Without YouTube's own pairing it must be the same
         * recording (GitHub #113: a live album's track, "Nos siguen pegando abajo (Pecado mortal)", played as the studio
         * song from another album). So only the video's own words go ("Official Video", "(Lyric Video)", "HD"), and a film
         * song's soundtrack and language tags (#383); anything else in brackets, and live or session takes, tell recordings
         * apart; and the lengths must agree.
         */
        fun pickSongForVideo(
            video: Song,
            results: List<Song>,
            anyLength: Boolean = false,
            /** I320 (#588): true when the video's watch page confirms it is the artist's official video. */
            officialVideo: Boolean = false,
            /**
             * #383 (1.8.7): for a song of the video's title that credits none of its artists, what else may confirm it
             * ([namesRelease]: the video's full title names the song's film or album). Without it such a song never counts.
             */
            confirm: ((Song) -> Boolean)? = null,
        ): Song? {
            val m = songMatches(video, results, anyLength, officialVideo) ?: return null
            return m.byName.ifEmpty { if (confirm == null) emptyList() else m.titleOnly.filter(confirm) }.minWithOrNull(m.order)
        }

        /**
         * Whether [pickSongForVideo] finds nothing by name but has songs of the video's title only a confirmation could
         * take ([songForVideo] then asks for the video's full title, one request, only then).
         */
        internal fun waitsOnConfirmation(video: Song, results: List<Song>, anyLength: Boolean = false): Boolean =
            songMatches(video, results, anyLength)?.let { it.byName.isEmpty() && it.titleOnly.isNotEmpty() } == true

        /** Whether a shorter own-channel video's match only waits on its watch page confirming "Official Video". */
        internal fun waitsOnOfficialVideo(video: Song, results: List<Song>, anyLength: Boolean = false): Boolean =
            !OFFICIAL_VIDEO.containsMatchIn(video.title) &&
                pickSongForVideo(video, results, anyLength) == null &&
                pickSongForVideo(video, results, anyLength, officialVideo = true) != null

        /** What [pickSongForVideo] chooses from: the songs that match by name, the ones of the title alone, and the order. */
        private class SongMatches(val byName: List<Song>, val titleOnly: List<Song>, val order: Comparator<Song>)

        private fun songMatches(video: Song, results: List<Song>, anyLength: Boolean, officialVideo: Boolean = false): SongMatches? {
            val (rawTitle, artistName) = videoParts(video)
            val title = matchNorm(rawTitle)
            if (title.isBlank()) return null
            // A label's title whose last "Song" was kept as the name's ([withoutLabelTail]) may still mean the song without it.
            // I219: "ft. …" written outside brackets names who else is on it, as "(feat. …)" does.
            val titles = setOfNotNull(
                title,
                matchNorm(rawTitle.replace(LABEL_TAIL, "")).takeIf { "| " in video.title && it.isNotBlank() },
                OPEN_FEAT.find(rawTitle)?.takeIf { !TAKE_TAIL.containsMatchIn(it.value) }?.let { matchNorm(rawTitle.replace(OPEN_FEAT, " ")) }?.takeIf { it.isNotBlank() },
            )
            val artist = matchNorm(artistName)
            val videoLanguages = languages(video.title)
            // An artist's own music video often runs longer than the song (an intro, a scene after it: "bad guy", 206 s for a
            // 194 s song), so it may be up to a minute and a half longer, never much shorter. A live or acoustic take is told apart by
            // its title, so the lengths only matter beyond that.
            val ownTake = !MusicVideoMatch.otherTake(video.title)
            // I320 (#588): stage-name changes (Diddy / Puff Daddy) and multi-script names share the same YouTube artist id.
            val creditedIds = video.artists.mapNotNull { it.id?.takeIf(String::isNotBlank) }.toSet()
            fun sameArtistId(s: Song): Boolean = creditedIds.isNotEmpty() && s.artists.any { it.id != null && it.id in creditedIds }
            fun isOwnChannel(s: Song): Boolean {
                if (sameArtistId(s)) return true
                val songArtists = s.artists.map { MusicVideoMatch.norm(it.name) }.filter { it.isNotBlank() }.toSet()
                if (songArtists.isEmpty()) return false
                return video.artists.any { a ->
                    val ch = MusicVideoMatch.officialChannel(MusicVideoMatch.norm(a.name))
                    ch.isNotBlank() && ch in songArtists
                }
            }
            fun lengthFits(s: Song): Boolean {
                // [anyLength]: only its cover is wanted (Reddit 1.7.9: "Carl Sagan"'s video is a 3:29 edit of the 3:53 song),
                // never its sound, so another length of the same title by the same artist is the same release.
                if (anyLength || video.durationSec <= 0 || s.durationSec <= 0) return true
                val longer = video.durationSec - s.durationSec
                val maxLonger = if (isOwnChannel(s)) OWN_CHANNEL_LONGER_SEC else LONGER_VIDEO_SEC
                return if (ownTake) longer in -SHORTER_VIDEO_SEC..maxLonger else kotlin.math.abs(longer) <= SONG_FOR_VIDEO_SLACK_SEC
            }
            fun byDirectArtist(s: Song, a: String) = s.artists.any { x -> sameArtistName(matchNorm(x.name), a) }
            // I320 (#588): collective/label releases credit the collective in s.artists ("Starboy") and the singers in
            // "(feat. Wizkid, …)" in s.title.
            fun byArtist(s: Song, a: String) = byDirectArtist(s, a) || featuredArtists(s.title).any { sameArtistName(it, a) }
            // Any of the video's artists will do (#383, 1.8.5): YouTube lists a film video's singers in another order than
            // the song's, or leads with one the song doesn't credit ("Yuvakula": Ranjith, Remo Fernandes, Revathy).
            val credited = video.artists.map { matchNorm(it.name) }.filter { it.isNotBlank() }
            val tieCredited = (credited + featuredArtists(video.title)).distinct()
            fun byAnyArtist(s: Song) = sameArtistId(s) || byArtist(s, artist) || credited.any { byArtist(s, it) }
            // Only an exact title counts; a near miss would put the wrong song's lyrics on the video. A Telugu dub isn't the Tamil song.
            fun sameLanguage(s: Song) = languages(s.title).let { l -> l.isEmpty() || videoLanguages.isEmpty() || l.any { it in videoLanguages } }
            val titled = results.filter { s -> !s.isVideo && matchNorm(s.title) in titles && sameLanguage(s) }
            val fits = titled.filter { s -> (artist.isBlank() || byAnyArtist(s)) && lengthFits(s) }
            // #383: a label's upload ("Junglee Music Telugu") of a soundtrack YouTube credits to "Various Artists" names no
            // singer to compare: it counts only as the one song of that title the search gives, and of a fitting length.
            val various = fits.ifEmpty {
                titled.singleOrNull()?.takeIf { s -> s.artists.isNotEmpty() && s.artists.all { matchNorm(it.name) in VARIOUS } && lengthFits(s) }?.let(::listOf).orEmpty()
            }
            // I219/I320: no song of the plain title: the same title sold as its radio edit, single version or bonus track.
            val released = various.ifEmpty {
                results.filter { s ->
                    !s.isVideo && RELEASE_TAG.containsMatchIn(s.title) && matchNorm(s.title.replace(RELEASE_TAG, " ")) in titles &&
                        sameLanguage(s) && (artist.isBlank() || byAnyArtist(s)) && lengthFits(s)
                }
            }
            // I219: an official video may be a cut-down edit of a long song (Eminem's "Beautiful": 255 s of 393). Only the
            // artist's own upload that calls itself the official video, and never under three fifths of the song.
            val isOfficial = officialVideo || OFFICIAL_VIDEO.containsMatchIn(video.title)
            val chosen = released.ifEmpty {
                if (!ownTake || video.durationSec <= 0 || !isOfficial) emptyList()
                else titled.filter { s -> isOwnChannel(s) && s.durationSec > video.durationSec && video.durationSec * 5 >= s.durationSec * 3 }
            }
            // #383 (1.8.7): a label's upload credits whom it likes ("Dandiya India": Mukesh, the song Suchitra): the same title
            // and a fitting length, but nobody shared. Only kept for a confirmation that doesn't rest on names.
            val titleOnly = titled.filter { s -> s !in chosen && lengthFits(s) }
            // The one directly crediting more of the video's artists (and featured singers) first, then featured matches, then nearest length.
            return SongMatches(
                chosen, titleOnly,
                compareBy<Song>(
                    { s -> -tieCredited.count { byDirectArtist(s, it) } },
                    { s -> -credited.count { byArtist(s, it) } },
                    { s -> if (video.durationSec > 0 && s.durationSec > 0) kotlin.math.abs(s.durationSec - video.durationSec) else 0 },
                ),
            )
        }

        /** A `player` answer's full video title: its page's (microformat); "videoDetails" carries the cut one. */
        internal fun fullVideoTitleOf(player: JsonObject): String? =
            (player.str("microformat", "microformatDataRenderer", "title") ?: player.str("videoDetails", "title"))?.takeIf { it.isNotBlank() }

        /** A film's name in a soundtrack tag, '(From "Nenu Sailaja")'. */
        private val FROM_NAME = Regex("""[(\[]\s*from\s+["“”]([^"“”]*)["“”]""", RegexOption.IGNORE_CASE)
        private fun nameWords(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        private fun List<String>.indexOfRun(run: List<String>): Int =
            if (run.isEmpty()) -1 else (0..size - run.size).firstOrNull { i -> subList(i, i + run.size) == run } ?: -1

        /**
         * #383 (1.8.7): whether a video's full title ([videoTitle], as its watch page gives it: a playlist row cuts a label's
         * "Oosaravelli Telugu Movie || Dandiya India Song With Lyrics || Jr.Ntr,Tamanna" down to "Dandiya India") names
         * the film or album [song] is from, apart from the song's own name. Never for another take (a cover, a live one).
         */
        internal fun namesRelease(videoTitle: String, song: Song): Boolean {
            if (MusicVideoMatch.otherTake(videoTitle)) return false
            val own = nameWords(song.title.replace(FROM_TAG, " ").replace(SONG_FOR_VIDEO_BRACKETS, " "))
            var words = nameWords(videoTitle)
            // "Sailaja Sailaja Full Song || Nenu Sailaja Songs": the song's name doesn't count as its film's.
            val at = words.indexOfRun(own)
            if (at >= 0) words = words.take(at) + words.drop(at + own.size)
            val names = listOfNotNull(
                FROM_NAME.find(song.title)?.groupValues?.get(1),
                song.album?.title?.let { a -> FROM_NAME.find(a)?.groupValues?.get(1) ?: a },
            ).map { nameWords(it.replace(SONG_FOR_VIDEO_BRACKETS, " ")) }
            // A single's album is the song itself: that names nothing more.
            return names.any { n -> n.joinToString("").length >= 4 && n != own && n.joinToString("") !in VARIOUS && words.indexOfRun(n) >= 0 }
        }

        /**
         * For an album page that lists music videos ([listed]), the songs its own playlist ([own]) lists in their place,
         * each with the video it replaces. Where both lists have as many tracks, by place and the same title. Where they
         * don't (#154's last gap, 1.8.7: a bonus track on one of them), each video on its own through [pickSongForVideo]
         * among the playlist's songs, its being on the song's album page the confirmation; a song is taken once.
         */
        internal fun pairAlbumTracks(listed: List<Song>, own: List<Song>): Map<Int, Pair<Song, String>> {
            if (own.size == listed.size) return listed.indices.mapNotNull { i ->
                val page = listed[i]
                val song = own[i]
                if (!page.isVideo || song.isVideo || song.id == page.id || !sameTrackTitle(page.title, song.title)) null
                else i to (song to page.id)
            }.toMap()
            val songs = own.filter { !it.isVideo }
            val taken = HashSet<String>()
            return listed.indices.mapNotNull { i ->
                val page = listed[i]
                if (!page.isVideo) return@mapNotNull null
                val song = pickSongForVideo(page, songs.filter { it.id != page.id && it.id !in taken }, confirm = { true }) ?: return@mapNotNull null
                taken += song.id
                i to (song to page.id)
            }.toMap()
        }
    }

    private suspend fun browse(browseId: String, params: String? = null): JsonObject {
        val body = buildJsonObject {
            put("browseId", browseId)
            params?.let { put("params", it) }
        }
        return try {
            api.post("browse", body)
        } catch (e: InnerTubeException) {
            // Signed in, a public page can be "not found" for the account (Podcasts outside the countries that have
            // them, #18) while it opens fine signed out. Library pages stay refused that way, so the error stands.
            if (e.code != 404) throw e
            runCatching { api.postAnonymous("browse", body) }.getOrElse { throw e }
        }
    }

    private suspend fun continueBrowse(token: String): JsonObject =
        api.post("browse", buildJsonObject { put("continuation", token) }, "&ctoken=$token&continuation=$token&type=next")

    // ---------------------------------------------------------------- Home & explore

    suspend fun home(continuation: String? = null): HomeFeed {
        val res = if (continuation == null) browse("FEmusic_home") else continueBrowse(continuation)
        // Continuation pages carry a (stale) "contents" block too; the next token lives in "continuationContents".
        return HomeFeed(Parser.shelves(res), Parser.continuation(res.obj("continuationContents") ?: res.obj("contents")))
    }

    /**
     * Loads the home feed plus a few continuation pages so the catalogue has plenty to offer.
     * Keeps paging (up to [maxPages]) while [satisfied] is false, so shelves the user pinned
     * that YouTube happens to serve further down the feed still turn up.
     */
    suspend fun fullHome(pages: Int = 3, maxPages: Int = pages, satisfied: (List<Shelf>) -> Boolean = { true }): List<Shelf> =
        fullHomePages(pages, maxPages, satisfied).first

    /** [fullHome], with the pages as YouTube sent them (Home keeps those to show straight away at the next start, #126). */
    suspend fun fullHomePages(
        pages: Int = 3, maxPages: Int = pages, satisfied: (List<Shelf>) -> Boolean = { true },
        /** Each page's shelves as they come (#371: Quick picks needn't wait for the pages after theirs). */
        onPage: (List<Shelf>) -> Unit = {},
    ): Pair<List<Shelf>, List<JsonObject>> {
        val all = mutableListOf<Shelf>()
        val raw = mutableListOf<JsonObject>()
        var res = browse("FEmusic_home")
        raw += res
        all += Parser.shelves(res)
        onPage(all)
        var next = Parser.continuation(res.obj("continuationContents") ?: res.obj("contents"))
        var n = 1
        while (next != null && (n < pages || (n < maxPages && !satisfied(all)))) {
            res = runCatching { continueBrowse(next!!) }.getOrNull() ?: break
            raw += res
            all += Parser.shelves(res)
            onPage(all)
            next = Parser.continuation(res.obj("continuationContents") ?: res.obj("contents"))
            n++
        }
        return all.distinctBy { it.title } to raw
    }

    /** D40 (1.8.3): kept for a day when the app gives a [moodsCache] (Home, Search and the Moods page all ask). */
    var moodsCache: com.prism.music.data.MoodsCache? = null

    suspend fun moodsAndGenres(): List<Shelf> = moodsCache?.get(api.pageLanguage, { browse("FEmusic_moods_and_genres") }, Parser::shelves)
        ?: Parser.shelves(browse("FEmusic_moods_and_genres"))

    /**
     * What a screen keeps its Moods & genres under (Home's and Search's last as long as the app): one per page language
     * and country, so after a new country in Settings they ask again instead of showing the old country's.
     */
    fun moodsLoadKey(): String = "moods:${api.pageLanguage}"

    /**
     * Explore's new releases, moods and genres, and trending. Asked without the account: it's the same public page, and
     * what was checked is what everyone gets.
     */
    suspend fun explore(): List<Shelf> =
        Explore.music(Parser.shelves(api.postAnonymous("browse", buildJsonObject { put("browseId", "FEmusic_explore") })))

    /** The charts of [country] (a [ChartCountry.code]), or of the country YouTube picks for the listener when null. */
    suspend fun charts(country: String? = null): ChartsPage = Explore.charts(
        api.postAnonymous("browse", buildJsonObject {
            put("browseId", "FEmusic_charts")
            if (country != null) putJsonObject("formData") { putJsonArray("selectedValues") { add(country) } }
        }),
    )

    suspend fun browseShelves(browseId: String, params: String? = null): List<Shelf> {
        val res = browse(browseId, params)
        val shelves = Parser.shelves(res)
        // A list of songs on its own (an artist's "From your library" opened whole, #69) comes a page at a time.
        // I305 (Reddit 1yizcil): an artist's Albums or Singles "See all" is one grid that stops at its first page (about
        // 100 releases); its continuation brings the rest.
        shelves.singleOrNull()?.takeIf { it.grid && it.items.isNotEmpty() }?.let { grid ->
            return listOf(grid.copy(items = gridWithContinuations(res, grid.items)))
        }
        val only = shelves.singleOrNull()?.takeIf { s -> s.items.isNotEmpty() && s.items.all { it is SongItem } } ?: return shelves
        var token = Parser.continuation(res.findFirst("musicShelfRenderer") ?: res.findFirst("musicPlaylistShelfRenderer"))
        val items = only.items.toMutableList()
        while (token != null && items.size < 2000) {
            val chunk = runCatching { playlistPage(token!!) }.getOrNull() ?: break
            if (chunk.songs.isEmpty()) break
            items += chunk.songs.map(::SongItem)
            token = chunk.next
        }
        return listOf(only.copy(items = items.distinctBy { it.id }))
    }

    /**
     * [first]'s grid items followed by those of the grid's continuation pages (the token is on the grid, or on a
     * continuation item at the end of its items), up to [GRID_LIMIT]. A token seen before, or a page with nothing new,
     * ends it; a page that fails keeps what came so far.
     */
    private suspend fun gridWithContinuations(res: JsonObject, first: List<BrowseItem>): List<BrowseItem> {
        val grid = res.findFirst("gridRenderer")
        var token = gridToken(grid)
        val items = first.toMutableList()
        val seen = HashSet<String>()
        val ids = items.mapTo(HashSet()) { it.id }
        while (token != null && items.size < GRID_LIMIT && seen.add(token)) {
            val page = runCatching { continueBrowse(token!!) }.getOrNull() ?: break
            val node = page.findFirst("gridContinuation") ?: page
            val fresh = (node.arr("items") ?: emptyList())
                .mapNotNull { Parser.parseItem(it) }.filter { ids.add(it.id) }
            if (fresh.isEmpty()) break
            items += fresh
            token = gridToken(node) ?: gridToken(page)
        }
        return items.take(GRID_LIMIT)
    }

    private fun gridToken(node: JsonElement?): String? =
        node.arr("continuations")?.let { Parser.continuation(it) }
            ?: node.arr("items")?.firstNotNullOfOrNull { it.obj("continuationItemRenderer") }?.findFirst("continuationCommand").str("token")
            ?: node.findAll("continuationItemRenderer").firstOrNull()?.findFirst("continuationCommand").str("token")

    // ---------------------------------------------------------------- Search

    suspend fun searchSuggestions(query: String): List<String> {
        if (query.isBlank()) return emptyList()
        val res = api.post("music/get_search_suggestions", buildJsonObject { put("input", query) })
        return res.findAll("searchSuggestionRenderer").mapNotNull { it.obj("suggestion").text() }.distinct()
    }

    /**
     * Typing suggestions (1.7.6 Search): the completions, and the artists, songs and albums YouTube Music offers beside
     * them (with their pictures), in one request. Asked without the account, as searches are (#27).
     */
    suspend fun searchSuggestionsWithItems(query: String): Pair<List<String>, List<BrowseItem>> {
        val res = api.postAnonymous("music/get_search_suggestions", buildJsonObject { put("input", query) })
        val texts = res.findAll("searchSuggestionRenderer").mapNotNull { it.obj("suggestion").text() }.distinct()
        val items = res.findAll("musicResponsiveListItemRenderer").mapNotNull { Parser.responsive(it) }.distinctBy { it.id }
        return texts to items
    }

    /**
     * Songs, albums, artists, playlists and videos at once, ranked by how well they match and how
     * well they fit the listener's [taste] ([SearchRank]).
     */
    suspend fun searchTop(query: String, taste: SearchRank.Taste = SearchRank.Taste.NONE): TopSearch = kotlinx.coroutines.coroutineScope {
        val kinds = listOf(SearchFilter.SONGS, SearchFilter.ALBUMS, SearchFilter.ARTISTS, SearchFilter.PLAYLISTS, SearchFilter.VIDEOS, SearchFilter.LIVE)
        // YouTube's own "Top result" card, from its unfiltered search: it reads abbreviations and typos well.
        val top = async { runCatching { youtubeTop(query) }.getOrNull() }
        val attempts = kinds.map { f -> async { f to runCatching { search(query, f).items } } }.awaitAll()
        val results = attempts.map { (f, r) -> f to r.getOrDefault(emptyList()) }
        // Every search failed: keep why (offline, a timeout…), so the message can say so.
        if (results.all { it.second.isEmpty() }) throw java.io.IOException("Search failed", attempts.firstNotNullOfOrNull { it.second.exceptionOrNull() })
        val (card, pageSongs) = top.await() ?: (null to emptyList())
        val ranked = SearchRank.rank(query, results, taste, card, pageSongs)
        // A title track on top whose album YouTube's album search left out (it varies from one request to the next:
        // "after hours" sometimes has no After Hours by The Weeknd): the song names its album, so look that up.
        val song = (ranked.top as? SongItem)?.song
        val ref = song?.album
        if (song == null || ref?.id == null || !SearchRank.namesItsAlbum(query, song)) return@coroutineScope ranked
        val page = runCatching { album(ref.id) }.getOrNull()
        if (page?.releaseKind != "Album") return@coroutineScope ranked
        SearchRank.withAlbumOnTop(ranked, com.prism.music.data.model.AlbumItem(
            ref.id, page.title, listOfNotNull("Album", page.artists.firstOrNull()?.name ?: song.primaryArtist, page.year?.toString()).joinToString(" • "),
            page.thumbnail, page.playlistId,
        ))
    }

    /** The card at the top of YouTube Music's unfiltered search, if it shows one. */
    suspend fun youtubeTopResult(query: String): BrowseItem? = youtubeTop(query).first

    /**
     * That card, and the songs (not videos) on the same page: they sometimes hold the song a title is known for when
     * the song search leaves it out ("halo": Beyoncé's, under a Halo game soundtrack card).
     */
    suspend fun youtubeTop(query: String): Pair<BrowseItem?, List<SongItem>> {
        fun read(res: JsonObject): Pair<BrowseItem?, List<SongItem>> {
            val card = res.findAll("musicCardShelfRenderer").firstOrNull()?.let { Parser.card(it) }
            val songs = res.findAll("musicResponsiveListItemRenderer").mapNotNull { Parser.responsive(it) as? SongItem }.filter { !it.song.isVideo }
            return card to songs
        }
        return searchAsked(query, SearchFilter.TOP, buildJsonObject { put("query", query) }, ::read) { it.first == null && it.second.isEmpty() }
    }

    /** #396: searches go with the account for the rest of the session ([SearchAccount]). */
    @Volatile private var searchWithAccount = false

    /**
     * A search request read by [read]: without the account (signed in, YouTube keeps every search in the account's
     * history, #27), unless [SearchAccount] says it goes with it, or asks it again with it when nothing was found.
     */
    private suspend fun <T> searchAsked(query: String, filter: SearchFilter, body: JsonObject, read: (JsonObject) -> T, nextPage: Boolean = false, urlQuery: String = "", empty: (T) -> Boolean): T {
        if (SearchAccount.withAccount(api.signedIn, searchWithAccount)) return read(api.post("search", body, urlQuery))
        val found = read(api.postAnonymous("search", body, urlQuery))
        if (!SearchAccount.askAgain(api.signedIn, query, filter, empty(found), nextPage)) return found
        val again = try { read(api.post("search", body, urlQuery)) } catch (e: java.io.IOException) { return found }
        if (empty(again)) return found
        searchWithAccount = true
        return again
    }

    suspend fun search(query: String, filter: SearchFilter, continuation: String? = null): SearchResult {
        if (filter == SearchFilter.LIVE) return searchLive(query, continuation)
        val body = if (continuation != null) buildJsonObject { put("continuation", continuation) } else buildJsonObject {
            put("query", query)
            filter.params?.let { put("params", it.replace("%3D", "=")) }
        }
        val urlQuery = if (continuation != null) "&ctoken=$continuation&continuation=$continuation&type=next" else ""
        return searchAsked(query, filter, body, { res ->
            val items = res.findAll("musicResponsiveListItemRenderer").mapNotNull { Parser.responsive(it) }
            SearchResult(items, Parser.continuation(res.obj("contents") ?: res.obj("continuationContents")))
        }, nextPage = continuation != null, urlQuery = urlQuery) { it.items.isEmpty() }
    }

    private suspend fun searchLive(query: String, continuation: String?): SearchResult {
        val res = api.webPost("search", buildJsonObject {
            if (continuation != null) put("continuation", continuation)
            else { put("query", query); put("params", LiveStreams.SEARCH_PARAMS) }
        })
        val items = LiveStreams.parse(res).map { SongItem(it) }
        // A page with nothing on air ends the list, rather than paging through past broadcasts.
        return SearchResult(items, LiveStreams.continuation(res)?.takeIf { items.isNotEmpty() })
    }

    /** What an artist's channel is streaming right now (Lofi Girl's radios, say), from its Live tab. */
    suspend fun liveStreams(channelId: String, owner: com.prism.music.data.model.ArtistRef): List<Song> {
        if (!channelId.startsWith("UC")) return emptyList()
        val res = api.webPost("browse", buildJsonObject {
            put("browseId", channelId)
            put("params", LiveStreams.CHANNEL_TAB_PARAMS)
        })
        return LiveStreams.parse(res, owner)
    }

    /**
     * YouTube's "Most replayed" curve for a video (song uploads have one too, once enough people have played them),
     * from youtube.com's own `next` answer; YouTube Music's doesn't carry it. Null when the video has none.
     */
    suspend fun heatmap(videoId: String): com.prism.music.data.Heatmap? =
        com.prism.music.data.Heatmap.parse(api.webPost("next", buildJsonObject { put("videoId", videoId) }))

    // ---------------------------------------------------------------- Collections

    private fun songsFrom(res: JsonObject): List<Song> =
        res.findAll("musicResponsiveListItemRenderer").mapNotNull { (Parser.responsive(it) as? SongItem)?.song }

    suspend fun album(browseId: String): CollectionPage {
        if (Parser.isUploadAlbum(browseId)) return uploadAlbum(browseId)
        val res = browse(browseId)
        val header = res.findFirst("musicResponsiveHeaderRenderer") ?: res.findFirst("musicDetailHeaderRenderer")
        val title = header.obj("title").text() ?: "Album"
        val artistLine = header.obj("straplineTextOne").text() ?: ""
        val thumb = header.obj("thumbnail").bestThumbnail()
        val artistRuns = header.obj("straplineTextOne").runs()
        val artists = Parser.artistsFromRuns(artistRuns)
        val albumRef = com.prism.music.data.model.AlbumRef(title, browseId)
        // The album's own playlist (OLAK5uy_…). Its canonical address first: on a long page the first play button found
        // can be another album's ("Imaginal Disk" played someone else's songs from it).
        val playlistId = res.findFirst("microformatDataRenderer").str("urlCanonical")?.substringAfter("list=", "")?.substringBefore('&')?.takeIf { it.isNotBlank() }
            ?: header.findFirst("watchPlaylistEndpoint").str("playlistId")
            ?: res.findFirst("watchPlaylistEndpoint").str("playlistId")
        val listed = songsFrom(res)
        // Signed out, YouTube now lists an album's tracks as their music videos where they have one (Reddit R1, 2026-10:
        // "Death & Romance" played its 8-minute video with another song in it, at the album's 5:15). The album's own
        // playlist still lists the songs, in the same order: one request puts them back.
        val songsOf = if (listed.any { it.isVideo } && playlistId != null) albumSongs(listed, playlistId) else emptyMap()
        val songs = listed.mapIndexed { i, s ->
            val song = songsOf[i]?.first
            (song ?: s).copy(
                // An album's tracks are its songs. Signed out, YouTube also lists the label's "Official Audio" /
                // "Lyric Video" uploads here, typed as music videos, and they opened in video mode. With "Songs, not
                // videos" everywhere they stay videos, so they're swapped for the song itself (#61).
                isVideo = song == null && s.isVideo && songsEverywhere(),
                artists = (song ?: s).artists.ifEmpty { artists },
                album = s.album ?: albumRef,
                thumbnail = s.thumbnail ?: thumb,
                explicit = s.explicit || song?.explicit == true,
                unavailable = s.unavailable,
            )
        }
        // Each song as the page shows it (its album and cover filled in), with the video it was listed as.
        if (songsOf.isNotEmpty()) onPairs(songsOf.mapNotNull { (i, pair) -> songs.getOrNull(i)?.let { it to pair.second } })
        // "Other versions" sits beside the track list (deluxe, clean, live editions).
        val others = Parser.shelves(res).firstOrNull { it.title.equals("Other versions", true) }?.items.orEmpty()
            .filter { it.id != browseId }
        return CollectionPage(
            id = browseId,
            kind = CollectionKind.ALBUM,
            title = title,
            subtitle = artistLine,
            secondSubtitle = Parser.canonical(header.obj("subtitle").text() ?: ""),
            description = header.obj("description").findFirst("description").text()
                ?: header.obj("description").text(),
            thumbnail = thumb,
            songs = songs,
            playlistId = playlistId,
            artists = artists,
            trackPlays = res.findAll("musicResponsiveListItemRenderer").mapNotNull { r ->
                val id = r.str("playlistItemData", "videoId") ?: return@mapNotNull null
                Parser.playCount(r)?.let { id to it }
            }.toMap().let { plays ->
                // A track played as its song keeps its play count under the song's id.
                val songFor = songsOf.values.associate { (song, video) -> video to song.id }
                if (songFor.isEmpty()) plays else plays.mapKeys { (id, _) -> songFor[id] ?: id }
            },
            artistThumbnail = header.obj("straplineThumbnail").bestThumbnail(),
            savedToLibrary = libraryToggle(header),
            libraryId = libraryTarget(header),
            otherVersions = others,
            explicit = header.arr("subtitleBadge")?.any { it.str("musicInlineBadgeRenderer", "icon", "iconType") == "MUSIC_EXPLICIT_BADGE" } == true,
        )
    }

    /**
     * For an album page that lists music videos ([listed]), the songs its own playlist lists in their place, each with
     * the video it replaces ([pairAlbumTracks]). Empty when the playlist can't be read (the page then stays as listed).
     */
    private suspend fun albumSongs(listed: List<Song>, playlistId: String): Map<Int, Pair<Song, String>> {
        val own = runCatching { playlist(playlistId).songs }.getOrNull() ?: return emptyMap()
        if (own.size != listed.size) log("album $playlistId: its playlist has ${own.size} tracks, the page ${listed.size}; each video matched on its own")
        return pairAlbumTracks(listed, own)
            .also { if (it.isNotEmpty()) log("album $playlistId: ${it.size} tracks listed as videos played as their songs") }
    }

    /** The header's bookmark ("Save to library") state; only meaningful when signed in. */
    private fun libraryToggle(header: JsonElement?): Boolean? {
        if (!api.signedIn) return null
        val toggle = header.arr("buttons")?.firstNotNullOfOrNull { it.obj("toggleButtonRenderer") } ?: return null
        return toggle.str("isToggled") == "true"
    }

    /**
     * The playlist id the header's own library button saves, as YouTube Music's app sends it (its like endpoint's
     * target). Saving by the album's canonical playlist id failed for some albums (Reddit, 1.7.9.1: "Couldn't add to
     * library" on Miki Matsubara's "WINK"); the button's own target is the one YouTube expects.
     */
    private fun libraryTarget(header: JsonElement?): String? {
        val toggle = header.arr("buttons")?.firstNotNullOfOrNull { it.obj("toggleButtonRenderer") } ?: return null
        return listOf("defaultServiceEndpoint", "toggledServiceEndpoint").firstNotNullOfOrNull { e ->
            toggle.obj(e).findFirst("likeEndpoint").str("target", "playlistId")
        }
    }

    /**
     * A playlist's songs' or episodes' setVideoIds (what removing or moving one needs), by video id.
     * Song rows carry `playlistItemData.playlistSetVideoId`; episode rows (`musicMultiRowListItemRenderer`, e.g.
     * "Episodes for later" #646/#672) may carry it there or inside their menu's `ACTION_REMOVE_VIDEO` endpoint.
     */
    internal fun setVideoIdsIn(node: JsonElement?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        setVideoIdEntriesIn(node).forEach { (vid, slot) -> out.putIfAbsent(vid, slot) }
        return out
    }

    /** An owned playlist read whole (sync 1b): its title, its description (null when the page had none to read), each entry with its own slot. */
    class OwnedPlaylist(val title: String, val description: String?, val entries: List<Pair<Song, String?>>)

    /**
     * Sync 1b: an owned playlist, every page, each song with the slot of its own row. Null when YouTube shows no such
     * playlist of the account's. Throws when it couldn't be read to the end (a page failed, or more than [limit] songs).
     */
    suspend fun ownedPlaylistWhole(playlistId: String, limit: Int = 10_000): OwnedPlaylist? {
        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        val res = browse(browseId)
        val base = parsePlaylistHeader(res, playlistId, signedIn = api.signedIn)
        if (!base.owned) return null
        val shelf = res.findFirst("musicPlaylistShelfRenderer") ?: res.findFirst("musicShelfRenderer")
        val songs = ArrayList(playlistRows(shelf))
        val entries = ArrayList(setVideoIdEntriesIn(shelf))
        var token = Parser.continuation(shelf) ?: res.findAll("continuationItemRenderer").firstOrNull()?.findFirst("continuationCommand").str("token")
        val seen = HashSet<String>()
        while (token != null && songs.size < limit) {
            if (!seen.add(token)) throw java.io.IOException("playlist pages went round")
            val page = continueBrowse(token)
            val more = page.findAll("musicResponsiveListItemRenderer").mapNotNull { (Parser.responsive(it) as? SongItem)?.song } +
                page.findAll("musicMultiRowListItemRenderer").mapNotNull { Parser.episode(it)?.song }
            songs += more
            entries += setVideoIdEntriesIn(page)
            token = page.findAll("continuationItemRenderer").firstOrNull()?.findFirst("continuationCommand").str("token")
                ?: page.findFirst("musicPlaylistShelfContinuation")?.let { Parser.continuation(it) }
                ?: page.findFirst("musicShelfContinuation")?.let { Parser.continuation(it) }
                ?: Parser.continuation(page.obj("continuationContents"))
            if (more.isEmpty() && token != null) throw java.io.IOException("an empty playlist page")
        }
        if (token != null) throw java.io.IOException("playlist not read to its end")
        val slots = HashMap<String, ArrayDeque<String>>()
        entries.forEach { (vid, slot) -> slots.getOrPut(vid) { ArrayDeque() }.addLast(slot) }
        return OwnedPlaylist(base.title, base.description, songs.map { it to slots[it.id]?.removeFirstOrNull() })
    }

    suspend fun playlist(playlistId: String): CollectionPage {
        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        val queueOnly = isQueueOnlyList(playlistId)
        val res = if (queueOnly) runCatching { browse(browseId) }.getOrNull() else browse(browseId)
        val editable = res?.findFirst("musicEditablePlaylistDetailHeaderRenderer")
        val header = res?.findFirst("musicResponsiveHeaderRenderer")
            ?: editable?.findFirst("musicResponsiveHeaderRenderer")
            ?: res?.findFirst("musicDetailHeaderRenderer")
        val shelf = res?.findFirst("musicPlaylistShelfRenderer") ?: res?.findFirst("musicShelfRenderer")
        val songs = playlistRows(shelf)
        val base = parsePlaylistHeader(res ?: JsonObject(emptyMap()), playlistId, signedIn = api.signedIn)
        // I326: temporary queues (TLGG…) and radio/mix lists (RD… except featured RDCLAK…) return an empty browse page
        // and carry their songs on `next` instead.
        if (songs.isEmpty() && queueOnly) return queueAsPlaylist(playlistId, base)
        val canEditSlots = base.owned || (isEpisodesForLater(playlistId) && api.signedIn)
        return base.copy(
            songs = songs,
            continuation = Parser.continuation(shelf)
                ?: res?.findAll("continuationItemRenderer")?.firstOrNull()?.findFirst("continuationCommand").str("token"),
            savedToLibrary = if (base.owned || isEpisodesForLater(playlistId)) null else libraryToggle(header),
            setVideoIds = if (canEditSlots) setVideoIdsIn(shelf) else emptyMap(),
        )
    }

    /** Loads a queue-only list (`TLGG…`, `RDAMPL…`…) through `next` when `browse` returned no songs (I326). */
    private suspend fun queueAsPlaylist(playlistId: String, base: CollectionPage): CollectionPage {
        val cleanId = playlistId.removePrefix("VL")
        val first = runCatching { next(null, cleanId) }.getOrNull() ?: return base.copy(songs = emptyList(), continuation = null)
        val songs = first.songs.toMutableList()
        if (!first.isInfinite) {
            var token = first.continuation
            val seenTokens = HashSet<String>()
            val ids = songs.mapTo(HashSet()) { it.id }
            while (token != null && songs.size < QUEUE_PLAYLIST_LIMIT && seenTokens.add(token)) {
                val more = runCatching { next(null, null, continuation = token) }.getOrNull() ?: break
                val fresh = more.songs.filter { ids.add(it.id) }
                if (fresh.isEmpty()) break
                songs += fresh
                token = more.continuation
            }
        }
        val unique = songs.distinctBy { it.id }
        return base.copy(
            title = first.title ?: base.title,
            thumbnail = base.thumbnail ?: unique.firstOrNull()?.thumbnail,
            songs = unique,
            continuation = null,
        )
    }

    /** One more page of a long playlist. */
    class PlaylistChunk(val songs: List<Song>, val next: String?, val setVideoIds: Map<String, String>)

    suspend fun playlistPage(token: String): PlaylistChunk {
        val res = continueBrowse(token)
        val items = res.findAll("musicResponsiveListItemRenderer").mapNotNull { (Parser.responsive(it) as? SongItem)?.song } +
            res.findAll("musicMultiRowListItemRenderer").mapNotNull { Parser.episode(it)?.song }
        val next = res.findAll("continuationItemRenderer").firstOrNull()?.findFirst("continuationCommand").str("token")
            ?: res.findFirst("musicPlaylistShelfContinuation")?.let { Parser.continuation(it) }
            ?: res.findFirst("musicShelfContinuation")?.let { Parser.continuation(it) }
            ?: Parser.continuation(res.obj("continuationContents"))
        return PlaylistChunk(items, next, setVideoIdsIn(res))
    }

    suspend fun playlistContinuation(token: String): Pair<List<Song>, String?> =
        playlistPage(token).let { it.songs to it.next }

    /**
     * A public playlist's songs as anyone sees it, never with the account (1.8.0's holiday mixes: Prism's own
     * lookups, which shouldn't end up in the listener's history): its first page, and more up to [limit].
     */
    suspend fun publicPlaylistSongs(playlistId: String, limit: Int = 100): List<Song> {
        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        val res = api.postAnonymous("browse", buildJsonObject { put("browseId", browseId) })
        val shelf = res.findFirst("musicPlaylistShelfRenderer") ?: res.findFirst("musicShelfRenderer")
        val songs = (shelf.arr("contents") ?: emptyList()).mapNotNull {
            it.obj("musicResponsiveListItemRenderer")?.let { r -> (Parser.responsive(r) as? SongItem)?.song }
        }.toMutableList()
        var token = Parser.continuation(shelf)
            ?: res.findAll("continuationItemRenderer").firstOrNull()?.findFirst("continuationCommand").str("token")
        while (token != null && songs.size < limit) {
            val t: String = token
            val more = runCatching { api.postAnonymous("browse", buildJsonObject { put("continuation", t) }, "&ctoken=$t&continuation=$t&type=next") }.getOrNull() ?: break
            val items = more.findAll("musicResponsiveListItemRenderer").mapNotNull { (Parser.responsive(it) as? SongItem)?.song }
            if (items.isEmpty()) break
            songs += items
            token = more.findAll("continuationItemRenderer").firstOrNull()?.findFirst("continuationCommand").str("token")
                ?: more.findFirst("musicPlaylistShelfContinuation").let { Parser.continuation(it) }
        }
        return songs.distinctBy { it.id }.take(limit)
    }

    /** Loads every song of a playlist, following continuations up to [limit]. */
    suspend fun playlistAll(playlistId: String, limit: Int = 2000, notAll: () -> Unit = {}): CollectionPage {
        val first = playlist(playlistId)
        val songs = first.songs.toMutableList()
        var token = first.continuation
        // I79/I108 (1.8.9): a token seen before, or a page with nothing new, ends it (it went on to [limit] songs).
        val seenTokens = HashSet<String>()
        val ids = songs.mapTo(HashSet()) { it.id }
        while (token != null && songs.size < limit && seenTokens.add(token)) {
            val (more, next) = runCatching { playlistContinuation(token!!) }.getOrNull() ?: break
            if (more.isEmpty()) break
            val fresh = more.filter { ids.add(it.id) }
            if (fresh.isEmpty()) break
            songs += fresh
            token = next
        }
        if (token != null) notAll()
        return first.copy(songs = songs.distinctBy { it.id }, continuation = null)
    }

    /**
     * An artist's page id from their name, for artists a song names without a link (#78: "In the City" by Charly García,
     * Sting only links García). Only an exact name match counts.
     */
    suspend fun artistIdByName(name: String): String? {
        val want = SearchRank.norm(name)
        if (want.isBlank()) return null
        artistIds[want]?.let { return it }
        val items = search(name, SearchFilter.ARTISTS).items.filterIsInstance<ArtistItem>()
        return items.firstOrNull { SearchRank.norm(it.title) == want }?.id?.also { artistIds[want] = it }
    }
    private val artistIds = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** [browseId] can be [ARTIST_BY_NAME] + a name, for an artist a song names without a link. */
    suspend fun artist(browseId: String): ArtistPage {
        if (browseId.startsWith(ARTIST_BY_NAME)) {
            val name = browseId.removePrefix(ARTIST_BY_NAME)
            return artist(artistIdByName(name) ?: throw java.io.IOException("Couldn't find $name in Prism Music"))
        }
        if (Parser.isUploadArtist(browseId)) return uploadArtist(browseId)
        val res = browse(browseId)
        val header = res.findFirst("musicImmersiveHeaderRenderer") ?: res.findFirst("musicVisualHeaderRenderer")
            ?: res.findFirst("musicResponsiveHeaderRenderer")
        val shelves = Parser.shelves(res)
        val mix = (header.findFirst("startRadioButton") ?: res.findFirst("startRadioButton")).findFirst("watchPlaylistEndpoint")
        // No "Mix" button (common when signed out): seed a radio from the artist's top song.
        val topSong = shelves.flatMap { it.items }.filterIsInstance<SongItem>().firstOrNull { !it.song.isVideo }?.song?.id
        // The "About" section has the full biography; the header's text is often just a promo line.
        val about = res.findFirst("musicDescriptionShelfRenderer")
        return ArtistPage(
            id = browseId,
            name = header.obj("title").text() ?: "Artist",
            thumbnail = header.obj("thumbnail").bestThumbnail() ?: header.obj("foregroundThumbnail").bestThumbnail(),
            description = about.obj("description").text()?.takeIf { it.isNotBlank() } ?: header.obj("description").text(),
            views = about.obj("subheader").text()?.takeIf { it.contains("view") },
            subscribers = header.obj("monthlyListenerCount").text()
                ?: header.findFirst("subscriberCountText").text()
                ?: header.obj("subscriptionButton", "subscribeButtonRenderer", "longSubscriberCountText").text(),
            shelves = shelves,
            radioPlaylistId = mix.str("playlistId") ?: topSong?.let { "RDAMVM$it" },
            radioParams = mix.str("params"),
            radioVideoId = if (mix.str("playlistId") == null) topSong else null,
            shufflePlaylistId = header.findFirst("playButton").let { b ->
                b.findFirst("watchEndpoint").str("playlistId") ?: b.findFirst("watchPlaylistEndpoint").str("playlistId")
            },
            shuffleVideoId = header.findFirst("playButton").findFirst("watchEndpoint").str("videoId"),
            shuffleParams = header.findFirst("playButton").let { b ->
                b.findFirst("watchEndpoint").str("params") ?: b.findFirst("watchPlaylistEndpoint").str("params")
            },
            channelId = header.findFirst("subscribeButtonRenderer").str("channelId"),
            subscribed = header.findFirst("subscribeButtonRenderer").str("subscribed") == "true",
        )
    }

    // ---------------------------------------------------------------- Queue / radio

    suspend fun next(
        videoId: String?,
        playlistId: String? = null,
        params: String? = null,
        continuation: String? = null,
        /** False when only the page around the song is wanted (its lyrics tab): the queue isn't fetched. */
        queue: Boolean = true,
    ): NextResult {
        fun body(token: String?) = buildJsonObject {
            if (token == null) {
                videoId?.let { put("videoId", it) }
                playlistId?.let { put("playlistId", it) }
                params?.let { put("params", it) }
            }
            (token ?: continuation)?.let { put("continuation", it) }
            put("isAudioOnly", true)
            put("enablePersistentPlaylistPanel", true)
            put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
        }
        val res = api.post("next", body(null))
        // Since late 2026 a single song's page comes without its queue, only a token to load it with (radios still
        // carry theirs): asked for once more when the songs are wanted.
        val reload = if (!queue || res.findFirst("playlistPanelRenderer") != null || res.findFirst("playlistPanelContinuation") != null) null
            else res.findFirst("reloadContinuationData").str("continuation")
        val panel = reload?.let { t -> runCatching { api.post("next", body(t)) }.getOrNull() } ?: res
        val counterparts = mutableMapOf<String, String>()
        val counterpartSongs = mutableMapOf<String, Song>()
        val songs = mutableListOf<Song>()
        val panelItems = (panel.findFirst("playlistPanelRenderer") ?: panel.findFirst("playlistPanelContinuation"))
            .arr("contents") ?: emptyList()
        for (item in panelItems) parsePanelItem(item, songs, counterparts, counterpartSongs)
        val tabs = res.findFirst("watchNextTabbedResultsRenderer").arr("tabs") ?: emptyList()
        val lyricsId = tabs.firstNotNullOfOrNull { t ->
            t.str("tabRenderer", "endpoint", "browseEndpoint", "browseId")?.takeIf { it.startsWith("MPLY") }
        }
        val cont = panel.findFirst("playlistPanelRenderer")?.let { Parser.continuation(it.arr("continuations")) }
            ?: Parser.continuation(panel.obj("continuationContents"))
        val relatedId = tabs.firstNotNullOfOrNull { t ->
            t.str("tabRenderer", "endpoint", "browseEndpoint", "browseId")?.takeIf { it.startsWith("MPTR") }
        }
        val title = (panel.findFirst("musicQueueHeaderRenderer") ?: res.findFirst("musicQueueHeaderRenderer"))
            .obj("subtitle").text()?.takeIf { it.isNotBlank() }
        val isInfinite = panel.findFirst("playlistPanelRenderer").str("isInfinite") == "true"
        return NextResult(songs, cont, lyricsId, counterparts, counterpartSongs, relatedId, title, isInfinite)
    }

    /** Songs in order for an ad-hoc list of video ids (`watch_videos?video_ids=…`), via YouTube Music's queue endpoint (I326). */
    suspend fun queue(videoIds: List<String>): List<Song> {
        val clean = videoIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return emptyList()
        val res = api.post("music/get_queue", buildJsonObject {
            putJsonArray("videoIds") { clean.forEach { add(it) } }
        })
        val songs = mutableListOf<Song>()
        val counterparts = mutableMapOf<String, String>()
        val counterpartSongs = mutableMapOf<String, Song>()
        for (item in res.arr("queueDatas") ?: emptyList()) {
            val content = item.obj("content") ?: continue
            parsePanelItem(content, songs, counterparts, counterpartSongs)
        }
        return songs.distinctBy { it.id }
    }

    private fun parsePanelItem(
        item: JsonElement,
        songs: MutableList<Song>,
        counterparts: MutableMap<String, String>,
        counterpartSongs: MutableMap<String, Song>,
    ) {
        item.obj("playlistPanelVideoRenderer")?.let { Parser.panelVideo(it)?.let(songs::add) }
        item.obj("playlistPanelVideoWrapperRenderer")?.let { w ->
            val primary = w.obj("primaryRenderer", "playlistPanelVideoRenderer")?.let { Parser.panelVideo(it) }
            if (primary != null) {
                songs += primary
                val other = w.arr("counterpart")?.firstOrNull()?.obj("counterpartRenderer", "playlistPanelVideoRenderer")
                other?.str("videoId")?.let { counterparts[primary.id] = it }
                other?.let { Parser.panelVideo(it) }?.let { counterpartSongs[primary.id] = it }
            }
        }
    }

    /**
     * What YouTube Music puts beside [videoId] on its Related tab (1.7.9): "You might also like" songs and "Similar
     * artists", for Prism's mixes and radio to find new music with. The tab also lists other performances of the same
     * song (covers, live takes): those are left out, by title. Found by kind of item, not by the shelves' names.
     */
    suspend fun related(videoId: String, title: String? = null): Related {
        val id = next(videoId, queue = false).relatedBrowseId ?: return Related(emptyList(), emptyList())
        val shelves = Parser.shelves(browse(id))
        fun core(t: String) = t.lowercase().replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "").trim()
        val own = (title ?: shelves.flatMap { it.items }.filterIsInstance<SongItem>().firstOrNull { it.song.id == videoId }?.song?.title)?.let(::core)
        val songs = shelves.filter { s -> s.items.isNotEmpty() && s.items.all { it is SongItem } }
            // "Other performances" is the same song again: a shelf mostly of its title.
            .filterNot { s -> own != null && s.items.count { core(it.title) == own } * 2 >= s.items.size }
            .flatMap { it.items }.filterIsInstance<SongItem>().map { it.song }
            .filter { it.id != videoId && (own == null || core(it.title) != own) }
        val artists = shelves.firstOrNull { s -> s.items.isNotEmpty() && s.items.all { it is ArtistItem } }?.items.orEmpty().filterIsInstance<ArtistItem>()
        return Related(songs.distinctBy { it.id }, artists)
    }

    /** An artist's top songs (the first shelf of songs on their page that aren't videos), for discovery. */
    suspend fun artistTopSongs(browseId: String): List<Song> =
        artist(browseId).shelves.firstOrNull { s -> s.items.any { it is SongItem && !it.song.isVideo } }
            ?.items.orEmpty().filterIsInstance<SongItem>().map { it.song }.filter { !it.isVideo && !it.isEpisode }
    /**
     * YouTube's own song ↔ video pairing for one item, if it still gives one. Signed out it stopped (2026-10-25: no
     * counterparts in `next`, not even in the queue it loads after), so then nothing's asked and Prism matches by search.
     */
    private suspend fun pairing(id: String): NextResult? = if (!api.signedIn) null else runCatching { next(id) }.getOrNull()

    /**
     * The song a music video or live performance belongs to. Official videos are paired with
     * their audio track in the watch queue; anything else (live sets, performances) is matched
     * by a song search on the cleaned-up title and artist, with the duration as a tie-breaker.
     */
    suspend fun songForVideo(video: Song, anyLength: Boolean = false, usePairing: Boolean = true): Song? {
        if (usePairing) pairing(video.id)?.let { r ->
            r.counterpartSongs[video.id]?.takeIf { !it.isVideo }?.let { return it }
            r.songs.firstOrNull { !it.isVideo && r.counterparts[it.id] == video.id }?.let { return it }
        }
        val query = songForVideoQuery(video) ?: return null
        val results = search(query, SearchFilter.SONGS).items.filterIsInstance<SongItem>().map { it.song }
        pickSongForVideo(video, results, anyLength)?.let { return it }
        // I219: a remix's video: asked again with the bracket that names it (one request, only when nothing fit).
        songForVideoTakeQuery(video)?.let { take ->
            runCatching { search(take, SearchFilter.SONGS).items.filterIsInstance<SongItem>().map { it.song } }.getOrNull()
                ?.let { pickSongForVideo(video, it, anyLength) }?.let { return it }
        }
        // I320 (#588): YouTube Music's playlist row often strips "(Official Music Video)" from a cut-down video's title
        // ("Dead Wrong": 244 s of 298 s); confirm on the watch page once only when a shorter own-channel song awaits it.
        if (waitsOnOfficialVideo(video, results, anyLength)) {
            val webTitle = runCatching { webVideoTitle(video.id) }.getOrNull()
            if (webTitle != null && OFFICIAL_VIDEO.containsMatchIn(webTitle)) {
                pickSongForVideo(video, results, anyLength, officialVideo = true)?.let { return it }
            }
        }
        // #383 (1.8.7): the title matches but nobody is shared. The video's title may name the song's film or album; a
        // playlist row's title is often cut to the song's name, so its watch page's full title is asked for then.
        if (!waitsOnConfirmation(video, results, anyLength)) return null
        pickSongForVideo(video, results, anyLength) { namesRelease(video.title, it) }?.let { return it }
        val full = runCatching { fullVideoTitle(video.id) }.getOrNull()?.takeIf { it != video.title } ?: return null
        return pickSongForVideo(video, results, anyLength) { namesRelease(full, it) }
            .also { log("song for ${video.id} \"${video.title}\": by its full title \"$full\": ${it?.id ?: "none"}") }
    }

    /** A video's title as its watch page gives it, in full (YouTube Music's own rows may carry only the song's name). */
    private suspend fun fullVideoTitle(videoId: String): String? =
        fullVideoTitleOf(api.post("player", buildJsonObject { put("videoId", videoId) }))

    /** A video's youtube.com watch title, which keeps "(Official Music Video)" that YouTube Music rows strip. */
    private suspend fun webVideoTitle(videoId: String): String? =
        api.webPost("player", buildJsonObject { put("videoId", videoId) }).str("videoDetails", "title")?.takeIf { it.isNotBlank() }

    /**
     * Finds the official music video for an audio track. Uses the pairing from
     * the watch queue when YouTube provides it, otherwise a filtered video search.
     */
    suspend fun findMusicVideo(song: Song): String? {
        pairing(song.id)?.counterparts?.get(song.id)?.let { log("video for ${song.id} \"${song.title}\": YouTube's own pairing $it"); return it }
        if (song.artists.isEmpty() || song.title.isBlank()) {
            log("video for ${song.id} \"${song.title}\": no artist or title to search with")
            return null
        }
        var videos = search("${song.title} ${song.primaryArtist}", SearchFilter.VIDEOS).items
            .filterIsInstance<SongItem>().map { it.song }
        var picked = MusicVideoMatch.pick(song, videos)
        // Fan uploads can crowd the artist's own video off the first page: ask once more, for the official one.
        if (picked == null) {
            val more = runCatching { search("${song.title} ${song.primaryArtist} official video", SearchFilter.VIDEOS).items.filterIsInstance<SongItem>().map { it.song } }.getOrDefault(emptyList())
            picked = MusicVideoMatch.pick(song, more)
            videos = videos + more
        }
        // What was looked at, so a "no video" can be told apart from a wrong rule (shared in playback diagnostics).
        log(
            "video for ${song.id} \"${song.title}\" by ${song.artistText} (${song.durationSec}s): " +
                (picked?.let { "picked $it" } ?: "none of") + " " +
                videos.take(6).joinToString("; ") { "\"${it.title}\" by ${it.artistText} ${it.durationSec}s ${it.id}" },
        )
        return picked
    }

    /**
     * The song's music video by search alone, leaving out [not] and any whose title [refused] (1.8.6 Canvas: where
     * YouTube's own pairing is the lyric video or an audio upload, the music video is usually the next result).
     */
    suspend fun otherMusicVideos(song: Song, not: Set<String>, refused: (String) -> Boolean): List<String> {
        if (song.artists.isEmpty() || song.title.isBlank()) return emptyList()
        val found = search("${song.title} ${song.primaryArtist} official video", SearchFilter.VIDEOS).items
            .filterIsInstance<SongItem>().map { it.song }.filter { it.id !in not && !refused(it.title) }
        val picked = MusicVideoMatch.pick(song, found)
        log("another video for ${song.id} \"${song.title}\": " + (picked ?: "none of") + " " + found.take(6).joinToString("; ") { "\"${it.title}\" ${it.id}" })
        return listOfNotNull(picked)
    }

    /**
     * The videos a listener may pick from for a song's canvas ("Pick another video"): YouTube's own pairing first, then
     * what a video search for the song finds, as it finds them (nothing is judged here: the listener is choosing).
     */
    suspend fun musicVideoChoices(song: Song): List<Song> {
        val own = runCatching { pairing(song.id)?.counterparts?.get(song.id) }.getOrNull()
        if (song.title.isBlank()) return emptyList()
        val found = search("${song.title} ${song.primaryArtist}".trim(), SearchFilter.VIDEOS).items.filterIsInstance<SongItem>().map { it.song }
        return (found.filter { it.id == own } + found.filter { it.id != own }).distinctBy { it.id }.take(10)
    }

    private fun log(message: String) { runCatching { CoreLog.i("PrismVideo", message) } }

    suspend fun lyrics(browseId: String): String? {
        val res = browse(browseId)
        return res.findFirst("musicDescriptionShelfRenderer").obj("description").text()
    }

    /**
     * YouTube Music's time-synced lyrics (LyricFind's, as its app shows them), as LRC; null when the song has only
     * plain text. Only the Android app's lyrics page carries the timings ([InnerTube.androidMusicPost]).
     */
    suspend fun syncedLyrics(browseId: String): String? {
        val res = api.androidMusicPost("browse", buildJsonObject { put("browseId", browseId) })
        val lines = res.findFirst("timedLyricsData") as? kotlinx.serialization.json.JsonArray ?: return null
        val out = StringBuilder()
        for (l in lines) {
            val ms = l.str("cueRange", "startTimeMilliseconds")?.toLongOrNull() ?: continue
            val text = l.str("lyricLine") ?: continue
            // Locale.ROOT: in Arabic or Persian the phone's digits (٠٥) made the times unreadable to the LRC reader (C46).
            out.append("[%02d:%02d.%02d]%s\n".format(java.util.Locale.ROOT, ms / 60_000, ms / 1000 % 60, ms % 1000 / 10, text.trim()))
        }
        return out.toString().takeIf { it.isNotBlank() }
    }

    /** Fetches loudness + playback tracking info for normalization and history sync. */
    /**
     * Fetches loudness + playback tracking info for normalization and history sync. [signatureTimestamp]
     * is the current player JS's: without it the player now answers "Video unavailable" with no
     * tracking URL, and plays never reach the account's history.
     */
    suspend fun playerExtras(videoId: String, signatureTimestamp: Int? = null): PlayerExtras {
        val res = api.post("player", buildJsonObject {
            put("videoId", videoId)
            put("racyCheckOk", true)
            put("contentCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                    if (signatureTimestamp != null) put("signatureTimestamp", signatureTimestamp)
                }
            }
        })
        return PlayerExtras(
            loudnessDb = res.str("playerConfig", "audioConfig", "loudnessDb")?.toDoubleOrNull(),
            trackingUrl = res.str("playbackTracking", "videostatsPlaybackUrl", "baseUrl"),
            watchtimeUrl = res.str("playbackTracking", "videostatsWatchtimeUrl", "baseUrl"),
            seen = YouTubeSeen.of(res).text,
        ).also {
            if (it.trackingUrl == null) {
                val why = "no tracking URL: ${res.str("playabilityStatus", "status")} ${res.str("playabilityStatus", "reason")} (signature timestamp ${if (signatureTimestamp != null) "known" else "NOT known"}), ${it.seen}"
                CoreLog.w("PrismHistory", "$videoId: $why")
                CoreLog.diag("history", "$videoId: not sent: $why")
            }
        }
    }

    /**
     * Registers a play in the user's YouTube Music history so recommendations stay in sync. Whether YouTube took it
     * (a 2xx answer): no tracking URL, no answer or a refusal is false.
     */
    suspend fun registerPlayback(extras: PlayerExtras, songId: String = "?"): Boolean {
        val base = extras.trackingUrl ?: return false
        val cpn = (1..16).map { "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".random() }.joinToString("")
        val sep = if (base.contains("?")) "&" else "?"
        val code = api.ping("$base${sep}ver=2&c=WEB_REMIX&cver=${api.clientVersion}&cpn=$cpn")
        CoreLog.i("PrismHistory", "play sent to YouTube Music: HTTP $code")
        // #377: a 204 taken for a request that isn't the account's would still not be in its history; so it says both.
        CoreLog.diag("history", "$songId: sent${if (api.brandChannel) " for the brand channel" else ""}, YouTube answered ${code?.let { "HTTP $it" } ?: "nothing (no connection?)"}; ${extras.seen ?: "not said if signed in"}")
        return code != null && code in 200..299
    }

    // ---------------------------------------------------------------- Account & library

    suspend fun accountInfo(): AccountInfo? {
        val res = api.post("account/account_menu")
        val h = res.findFirst("activeAccountHeaderRenderer") ?: return null
        return AccountInfo(
            name = h.obj("accountName").text() ?: "YouTube Music",
            email = h.obj("email").text() ?: h.obj("channelHandle").text(),
            avatar = h.obj("accountPhoto").bestThumbnail(),
        )
    }

    /**
     * Every channel Prism can switch to: each Google account signed in on this session (up to ten), with its own
     * channel and its brand accounts. [cookie]: a session other than the saved one (just after adding an account).
     */
    suspend fun accounts(cookie: String? = null): List<com.prism.music.data.model.YtAccount> {
        val out = mutableListOf<com.prism.music.data.model.YtAccount>()
        val emails = HashSet<String>()
        for (authUser in 0 until 10) {
            val res = (if (cookie != null) api.accountsList(authUser, cookie) else api.accountsList(authUser)) ?: break
            val email = res.findFirst("googleAccountHeaderRenderer").obj("email").text()
            // Past the last account YouTube answers with the first one again.
            if (email != null && !emails.add(email)) break
            val items = res.findAll("accountItem")
            if (items.isEmpty()) break
            for (item in items) {
                val name = item.obj("accountName").text() ?: continue
                val pageId = item.findFirst("pageIdToken").str("pageId")
                val sync = item.findFirst("datasyncIdToken").str("datasyncIdToken")
                    ?: if (pageId != null) "$pageId||brand" else "||"
                out += com.prism.music.data.model.YtAccount(
                    name = name,
                    byline = item.obj("channelHandle").text() ?: item.obj("accountByline").text(),
                    email = email,
                    avatar = item.obj("accountPhoto").bestThumbnail(),
                    authUser = authUser,
                    dataSyncId = sync,
                )
            }
        }
        return out.distinctBy { it.authUser to it.dataSyncId }
    }

    /**
     * The account's liked songs. [LikedRead.complete] is false when a page of them couldn't be read (or [limit] stopped
     * the read): the list is then only the start of them, and mustn't be taken as everything that's liked.
     */
    suspend fun likedSongs(limit: Int = 5000): LikedRead {
        var all = true
        val songs = playlistAll("LM", limit) { all = false }.songs
        return LikedRead(songs, all)
    }

    class LikedRead(val songs: List<Song>, val complete: Boolean)

    /** Every playlist in the library, following its continuations (YouTube sends the first ~25, Reddit R5). */
    suspend fun libraryPlaylists(): List<BrowseItem> = libraryItems("FEmusic_liked_playlists")

    /** The account this client's calls go to (its data sync id), or null signed out. */
    val accountDataSyncId: String? get() = api.accountDataSyncId

    /**
     * Sync 1b: every playlist in the library, read to the end, or an exception: a page that fails, or more pages than
     * [maxPages], throws instead of giving the start of the list (that a playlist isn't in it has to mean something).
     */
    suspend fun libraryPlaylistsWhole(maxPages: Int = 400): List<BrowseItem> = libraryItems("FEmusic_liked_playlists", maxPages, whole = true)

    /** A library page plus its continuations (they come 25 at a time). [whole]: throws rather than stop short. */
    private suspend fun libraryItems(browseId: String, maxPages: Int = 20, whole: Boolean = false): List<BrowseItem> {
        val out = mutableListOf<BrowseItem>()
        var res = browse(browseId)
        var pages = 0
        while (true) {
            out += res.findAll("musicTwoRowItemRenderer").mapNotNull { Parser.twoRow(it) }
            out += res.findAll("musicResponsiveListItemRenderer").mapNotNull { Parser.responsive(it) }
            val token = Parser.continuation(res) ?: break
            if (++pages >= maxPages) { if (whole) throw java.io.IOException("library list longer than $maxPages pages"); break }
            res = if (whole) continueBrowse(token) else runCatching { continueBrowse(token) }.getOrNull() ?: break
        }
        return out.distinctBy { it.id }
    }

    suspend fun libraryAlbums(): List<BrowseItem> =
        libraryItems("FEmusic_liked_albums").filterIsInstance<com.prism.music.data.model.AlbumItem>()

    /** Artists of songs in the library, then artists the account subscribes to. */
    suspend fun libraryArtists(): List<BrowseItem> {
        val tracks = runCatching { libraryItems("FEmusic_library_corpus_track_artists") }.getOrDefault(emptyList())
        val subs = runCatching { libraryItems("FEmusic_library_corpus_artists") }.getOrDefault(emptyList())
        return (tracks + subs).filterIsInstance<com.prism.music.data.model.ArtistItem>().distinctBy { it.id }
    }

    // ---------------------------------------------------------------- The listener's uploads (#332, #101)
    //
    // Browse ids as ytmusicapi uses them (mixins/uploads.py). Not yet checked against an account with uploads: see Parser.

    /** A page of the account's uploaded songs; [token] from the page before. */
    suspend fun uploadedSongsPage(token: String? = null): Parser.UploadRows<Song> =
        Parser.uploadSongRows(if (token == null) browse("FEmusic_library_privately_owned_tracks") else continueBrowse(token))

    /** Every card of the account's uploaded albums (they come a page at a time). [Parser.UploadRows.next]: a page didn't come. */
    suspend fun uploadedAlbums(maxPages: Int = 40): Parser.UploadRows<com.prism.music.data.model.AlbumItem> =
        allUploadPages(maxPages, browse("FEmusic_library_privately_owned_releases"), Parser::uploadAlbumCards)

    /** Every row of the account's uploaded artists. [Parser.UploadRows.next]: a page didn't come. */
    suspend fun uploadedArtists(maxPages: Int = 40): Parser.UploadRows<ArtistItem> =
        allUploadPages(maxPages, browse("FEmusic_library_privately_owned_artists"), Parser::uploadArtistRows)

    /**
     * Deletes an upload from the account for good (1.8.3, D49), as ytmusicapi's delete_upload_entity: a song's entity id
     * ([Parser.UploadRows.entities]) or an uploaded album's page id. Throws when YouTube refuses.
     */
    suspend fun deleteUpload(entityId: String) {
        val id = entityId.removePrefix("FEmusic_library_privately_owned_release_detail")
        val res = api.post("music/delete_privately_owned_entity", buildJsonObject { put("entityId", id) })
        res["error"]?.let { e -> throw InnerTubeException(e.str("message") ?: "YouTube Music didn't delete it") }
    }

    /** Uploads a music file to the account (1.8.3, D49): see [InnerTube.uploadSong]. */
    suspend fun uploadSong(fileName: String, size: Long, body: okhttp3.RequestBody) =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { api.uploadSong(fileName, size, body) }

    private suspend fun <T : com.prism.music.data.model.BrowseItem> allUploadPages(maxPages: Int, first: JsonObject, read: (JsonElement) -> Parser.UploadRows<T>): Parser.UploadRows<T> {
        var page = read(first)
        val items = page.items.toMutableList()
        var rows = page.rows
        var pages = 1
        var stoppedAt: String? = null
        while (page.next != null && pages++ < maxPages) {
            val token = page.next!!
            page = runCatching { read(continueBrowse(token)) }.getOrNull() ?: run { stoppedAt = token; null } ?: break
            items += page.items
            rows += page.rows
        }
        // Repeated across pages, one would crash a list keyed by id.
        return Parser.UploadRows(items.distinctBy { it.id }, rows, stoppedAt)
    }

    private suspend fun uploadAlbum(browseId: String): CollectionPage {
        val page = Parser.uploadAlbumPage(browseId, browse(browseId))
        val ref = com.prism.music.data.model.AlbumRef(page.title, browseId)
        val songs = page.songs.toMutableList()
        var token = page.continuation
        var pages = 1
        while (token != null && pages++ < 20) {
            val more = runCatching { Parser.uploadSongRows(continueBrowse(token!!), ref) }.getOrNull() ?: break
            songs += more.items.map { s -> s.copy(thumbnail = s.thumbnail ?: page.thumbnail, artists = s.artists.ifEmpty { page.artists }) }
            token = more.next
        }
        return page.copy(songs = songs.distinctBy { it.id }, continuation = null)
    }

    private suspend fun uploadArtist(browseId: String): ArtistPage {
        val res = browse(browseId)
        var page = Parser.uploadSongRows(res)
        val songs = page.items.toMutableList()
        var pages = 1
        while (page.next != null && pages++ < 200) {
            page = runCatching { Parser.uploadSongRows(continueBrowse(page.next!!)) }.getOrNull() ?: break
            songs += page.items
        }
        return Parser.uploadArtistPage(browseId, res, songs.distinctBy { it.id })
    }

    /**
     * A song's credits as YouTube Music's "View song credits" shows them ("Performed by", "Written by", "Produced by",
     * "Music metadata provided by"), each with its names. Empty when there are none (music videos usually have none).
     */
    suspend fun credits(videoId: String): List<Pair<String, List<String>>> {
        val r = browse("MPTC$videoId")
        fun find(e: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonObject? = when (e) {
            is kotlinx.serialization.json.JsonObject -> (e["dismissableDialogRenderer"] as? kotlinx.serialization.json.JsonObject)
                ?: e.values.firstNotNullOfOrNull { find(it) }
            is kotlinx.serialization.json.JsonArray -> e.firstNotNullOfOrNull { find(it) }
            else -> null
        }
        fun runs(o: kotlinx.serialization.json.JsonObject?): List<String> =
            (o?.get("runs") as? kotlinx.serialization.json.JsonArray).orEmpty()
                .mapNotNull { ((it as? kotlinx.serialization.json.JsonObject)?.get("text") as? kotlinx.serialization.json.JsonPrimitive)?.content }
        val dialog = find(r) ?: return emptyList()
        return (dialog["sections"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { s ->
            val sec = (s as? kotlinx.serialization.json.JsonObject)?.get("dismissableDialogContentSectionRenderer") as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            val title = runs(sec["title"] as? kotlinx.serialization.json.JsonObject).joinToString("").trim()
            val names = runs(sec["subtitle"] as? kotlinx.serialization.json.JsonObject).joinToString("").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (title.isEmpty() || names.isEmpty()) null else title to names
        }
    }

    /**
     * A song's or video's plays and dates (#211). Asked without the account: these are public, and only the plain web
     * client's answer carries the description with the release date. YouTube Music's own answer fills in what that one
     * lacks (it can refuse with a bot check). Fails only if neither could be asked.
     */
    suspend fun songFacts(videoId: String): SongFacts {
        val body = buildJsonObject {
            put("videoId", videoId)
            put("racyCheckOk", true)
            put("contentCheckOk", true)
        }
        val web = runCatching { SongFacts.parse(videoId, api.webPost("player", body)) }
        if (web.getOrNull()?.let { it.count != null && (it.releasedOn ?: it.publishedOn) != null } == true) return web.getOrThrow()
        val music = runCatching { SongFacts.parse(videoId, api.postAnonymous("player", body)) }
        if (web.isFailure && music.isFailure) throw music.exceptionOrNull()!!
        return (web.getOrNull() ?: SongFacts()).orElse(music.getOrNull() ?: SongFacts())
    }

    /** Only the artists the account subscribes to (follows) on YouTube Music. */
    suspend fun librarySubscriptions(): List<com.prism.music.data.model.ArtistItem> =
        libraryItems("FEmusic_library_corpus_artists").filterIsInstance<com.prism.music.data.model.ArtistItem>().distinctBy { it.id }

    suspend fun history(): List<Song> = songsFrom(browse("FEmusic_history"))

    /**
     * The account's history (what was played in the YouTube Music app, on the website and in Prism), as YouTube groups
     * it: "Today", "Yesterday", "This week"… (Library → History → Your account, #118).
     */
    suspend fun historySections(): List<Pair<String, List<Song>>> {
        val res = browse("FEmusic_history")
        val shelves = res.findAll("musicShelfRenderer")
        if (shelves.isEmpty()) return listOf("" to songsFrom(res)).filter { it.second.isNotEmpty() }
        return shelves.map { s -> (s.obj("title").text() ?: "") to songsFrom(s) }.filter { it.second.isNotEmpty() }
    }

    // ---------------------------------------------------------------- Podcasts

    /** YouTube Music's Podcasts page: popular shows and episodes, then shows by category. */
    suspend fun podcastsHome(): List<Shelf> = Parser.shelves(browse("FEmusic_non_music_audio"))

    /** Shows saved to the account's library. */
    suspend fun libraryPodcasts(): List<com.prism.music.data.model.PodcastItem> =
        libraryItems("FEmusic_library_non_music_audio_list", maxPages = 8).filterIsInstance<com.prism.music.data.model.PodcastItem>()

    /** The account's "Episodes for later" (YouTube's "SE" list), newest saved first. */
    suspend fun savedEpisodes(): List<Song> = runCatching { playlist("SE").songs.filter { it.isEpisode } }.getOrDefault(emptyList())

    /** A show's page: its header and the first episodes (newest first); more come from [podcastEpisodes]. */
    suspend fun podcast(browseId: String): com.prism.music.data.model.PodcastPage {
        val id = if (browseId.startsWith("MPSP")) browseId else "MPSP$browseId"
        val res = browse(id)
        val header = res.findFirst("musicResponsiveHeaderRenderer")
        val title = header.obj("title").text() ?: "Podcast"
        val authorRun = header.obj("straplineTextOne").runs().firstOrNull()
        val thumb = header.obj("thumbnail").bestThumbnail()
        val show = com.prism.music.data.model.PodcastItem(id, title, authorRun.str("text") ?: "", thumb)
        val shelf = res.findFirst("musicShelfRenderer")
        return com.prism.music.data.model.PodcastPage(
            id = id,
            title = title,
            author = authorRun?.let {
                com.prism.music.data.model.ArtistRef(it.str("text") ?: "", it.str("navigationEndpoint", "browseEndpoint", "browseId"))
            },
            description = header.obj("description").findFirst("description").text(),
            thumbnail = thumb,
            episodes = episodesIn(shelf, show),
            continuation = Parser.continuation(shelf),
            savedToLibrary = libraryToggle(header),
        )
    }

    /** One more page of a show's episodes. */
    suspend fun podcastEpisodes(token: String, show: com.prism.music.data.model.PodcastItem): Pair<List<com.prism.music.data.model.Episode>, String?> {
        val res = continueBrowse(token)
        val node = res.obj("continuationContents") ?: res
        return episodesIn(node, show) to (Parser.continuation(node) ?: res.findAll("continuationItemRenderer").firstOrNull()?.findFirst("continuationCommand").str("token"))
    }

    private fun episodesIn(node: JsonElement?, show: com.prism.music.data.model.PodcastItem): List<com.prism.music.data.model.Episode> =
        node.findAll("musicMultiRowListItemRenderer").mapNotNull { Parser.episode(it, show) }.distinctBy { it.song.id }

    suspend fun like(videoId: String, liked: Boolean) {
        val what = if (liked) "like" else "unlike"
        // L1 (1.8.8.5, #609): every like's answer goes in Share diagnostics (no song ids): likes made in Prism never
        // reached one listener's account, with nothing logged to say why.
        val who = buildString {
            append(if (api.brandChannel) "for the brand channel" else "for the account")
            if (api.plainNow) append(", plain context (after a refused request)")
        }
        val res = try {
            api.post(if (liked) "like/like" else "like/removelike", buildJsonObject {
                putJsonObject("target") { put("videoId", videoId) }
            })
        } catch (e: Exception) {
            CoreLog.diag("likes", "$what sent $who: failed, ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}")
            throw e
        }
        CoreLog.diag("likes", "$what sent $who: answered with ${res.keys.sorted().joinToString().ifBlank { "nothing" }}")
    }

    suspend fun dislike(videoId: String, disliked: Boolean) {
        api.post(if (disliked) "like/dislike" else "like/removelike", buildJsonObject {
            putJsonObject("target") { put("videoId", videoId) }
        })
    }

    /**
     * Adds a song to an owned playlist; false when it was already there (#159: it went in a second time; now it's
     * skipped, as YouTube Music's own "Skip duplicates" does, and the listener is told). Throws when YouTube didn't add
     * it (1.8.1: that used to count as added).
     */
    suspend fun addToPlaylist(playlistId: String, videoId: String): Boolean = addSongsToPlaylist(playlistId, listOf(videoId)).added > 0

    /**
     * What adding songs to a playlist did: how many went in, how many were there already, how many didn't go in
     * ([refused]). Of those, [unsure] are the ones YouTube never said no to: the connection dropped, it was busy (429,
     * 5xx), or its answer didn't say and the playlist couldn't be read. Trying them again may well work.
     */
    data class PlaylistAdd(val added: Int, val alreadyThere: Int, val refused: Int = 0, val unsure: List<String> = emptyList())

    /**
     * Adds songs to an owned playlist, 50 to a request; ones already in it are skipped. Only what YouTube says went in
     * counts as added (Reddit, 1.7.9: "Added" showed for songs that never got there, because an answer without its
     * per-song results, or with a failed status, was taken as success, and a whole album's add was never checked at
     * all). An answer that doesn't say is checked against the playlist itself. A batch YouTube turns down (one song it
     * won't take spoils all 50) is asked again song by song. Throws when nothing went in and nothing was there already.
     */
    suspend fun addSongsToPlaylist(playlistId: String, videoIds: List<String>): PlaylistAdd {
        val ids = videoIds.distinct()
        var added = 0
        var there = 0
        var refused = 0
        var unclear = emptyList<String>()
        val unsure = ArrayList<String>()
        var lastError: Exception? = null
        suspend fun send(chunk: List<String>) {
            val outcome = try {
                PlaylistEdits.read(postAdd(playlistId, chunk), chunk.size)
            } catch (e: InnerTubeException) {
                // A batch turned down whole: song by song, so the ones it takes still go in.
                if (e.code == 400 && chunk.size > 1) { chunk.forEach { send(listOf(it)) }; return }
                lastError = e
                // Busy or failing (429, 5xx): YouTube never said no to these songs.
                if (e.code == 429 || e.code >= 500 || e.code == 0) unsure += chunk
                PlaylistEdits.Outcome.Refused(e.message ?: "")
            } catch (e: java.io.IOException) {
                // The connection dropped on a later batch: the ones before it went in, so they still count.
                lastError = e
                unsure += chunk
                PlaylistEdits.Outcome.Refused(e.message ?: "")
            }
            when (outcome) {
                is PlaylistEdits.Outcome.Done -> { added += outcome.added; there += chunk.size - outcome.added }
                is PlaylistEdits.Outcome.Refused -> { refused += chunk.size; if (lastError == null) lastError = java.io.IOException(outcome.message) }
                PlaylistEdits.Outcome.Unclear -> unclear = unclear + chunk
            }
        }
        ids.chunked(50).forEach { send(it) }
        // YouTube's answer didn't say: whether they're in the playlist now is what counts.
        if (unclear.isNotEmpty()) {
            val inIt = runCatching { playlistSlots(playlistId).keys }.getOrNull()
            if (inIt == null) { refused += unclear.size; unsure += unclear }
            else unclear.forEach { if (it in inIt) added++ else refused++ }
        }
        if (added == 0 && there == 0) throw (lastError ?: java.io.IOException("YouTube Music didn't add it"))
        return PlaylistAdd(added, there, refused, unsure)
    }

    private suspend fun postAdd(playlistId: String, videoIds: List<String>): JsonObject =
        api.post("browse/edit_playlist", buildJsonObject {
            put("playlistId", playlistId.removePrefix("VL"))
            putJsonArray("actions") {
                videoIds.forEach { id ->
                    addJsonObject {
                        put("action", "ACTION_ADD_VIDEO")
                        put("addedVideoId", id)
                        put("dedupeOption", "DEDUPE_OPTION_SKIP")
                    }
                }
            }
        })

    /** Adds many songs to an owned playlist ([addSongsToPlaylist]); ones already in it are skipped. */
    suspend fun addAllToPlaylist(playlistId: String, videoIds: List<String>): PlaylistAdd = addSongsToPlaylist(playlistId, videoIds)

    /** Takes many songs out of an owned playlist, 50 to a request; each is (videoId, setVideoId). */
    suspend fun removeAllFromPlaylist(playlistId: String, items: List<Pair<String, String>>) {
        items.chunked(50).forEach { chunk ->
            api.post("browse/edit_playlist", buildJsonObject {
                put("playlistId", playlistId.removePrefix("VL"))
                putJsonArray("actions") {
                    chunk.forEach { (videoId, setVideoId) ->
                        addJsonObject {
                            put("action", "ACTION_REMOVE_VIDEO")
                            put("removedVideoId", videoId)
                            put("setVideoId", setVideoId)
                        }
                    }
                }
            })
        }
    }

    /** Everything in an owned playlist (or Episodes for later), video id -> setVideoId (its slot, for taking it out). */
    suspend fun playlistSlots(playlistId: String, limit: Int = 10_000): Map<String, String> {
        val first = playlist(playlistId)
        if (!first.owned && !isEpisodesForLater(playlistId)) throw java.io.IOException("Not your playlist")
        val slots = LinkedHashMap(first.setVideoIds)
        var token = first.continuation
        while (token != null && slots.size < limit) {
            val chunk = playlistPage(token)
            if (chunk.songs.isEmpty()) break
            slots.putAll(chunk.setVideoIds)
            token = chunk.next
        }
        return slots
    }

    suspend fun createPlaylist(title: String, videoIds: List<String>, description: String = "", privacy: String = "PRIVATE"): String? {
        // L2 (1.8.8.5, #605): only YouTube video ids, once each (a playlist made from Liked songs then 404'd on YouTube
        // Music itself), and what YouTube answered goes in Share diagnostics (no ids, no title).
        val ids = videoIdsFor(videoIds)
        val res = api.post("playlist/create", buildJsonObject {
            put("title", title)
            put("description", description)
            put("privacyStatus", privacy)
            putJsonArray("videoIds") { ids.forEach { add(it) } }
        })
        val id = res.str("playlistId")
        CoreLog.diag(
            "playlists",
            "made with ${ids.size} songs${if (ids.size < videoIds.size) " (${videoIds.size - ids.size} left out: not YouTube videos, or twice)" else ""}, " +
                "${if (api.brandChannel) "for the brand channel" else "for the account"}: ${if (id != null) "YouTube gave it an id" else "no id in the answer (${res.keys.sorted().joinToString()})"}",
        )
        return id
    }

    /** Renames an owned playlist, rewrites its description and/or changes who can open it ("PRIVATE", "UNLISTED", "PUBLIC"). */
    suspend fun editPlaylist(playlistId: String, title: String? = null, description: String? = null, privacy: String? = null) {
        if (title == null && description == null && privacy == null) return
        api.post("browse/edit_playlist", buildJsonObject {
            put("playlistId", playlistId.removePrefix("VL"))
            putJsonArray("actions") {
                title?.let { addJsonObject { put("action", "ACTION_SET_PLAYLIST_NAME"); put("playlistName", it) } }
                description?.let { addJsonObject { put("action", "ACTION_SET_PLAYLIST_DESCRIPTION"); put("playlistDescription", it) } }
                privacy?.let { addJsonObject { put("action", "ACTION_SET_PLAYLIST_PRIVACY"); put("playlistPrivacy", it) } }
            }
        })
    }

    /**
     * Takes one song out of an owned playlist; [setVideoId] says which copy (a playlist can hold a song twice).
     * YouTube answers "Precondition check failed" (#87) when that slot is out of date (the playlist changed since the
     * page was loaded, elsewhere or on another device): then the playlist's current slots are read and it's asked
     * again with the song's slot now, or it's done if the song isn't in the playlist any more.
     */
    suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?) {
        if (setVideoId.isNullOrBlank()) {
            removeByVideoId(playlistId, videoId)
            return
        }
        try {
            removeSlot(playlistId, videoId, setVideoId)
        } catch (e: InnerTubeException) {
            if (e.code != 400) throw e
            val fresh = runCatching { playlistSlots(playlistId)[videoId] }.getOrElse { throw e } ?: return
            if (fresh == setVideoId) throw e
            removeSlot(playlistId, videoId, fresh)
        }
    }

    private suspend fun removeByVideoId(playlistId: String, videoId: String) {
        api.post("browse/edit_playlist", buildJsonObject {
            put("playlistId", playlistId.removePrefix("VL"))
            putJsonArray("actions") {
                addJsonObject {
                    put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID")
                    put("removedVideoId", videoId)
                }
            }
        })
    }

    private suspend fun removeSlot(playlistId: String, videoId: String, setVideoId: String) {
        api.post("browse/edit_playlist", buildJsonObject {
            put("playlistId", playlistId.removePrefix("VL"))
            putJsonArray("actions") {
                addJsonObject {
                    put("action", "ACTION_REMOVE_VIDEO")
                    put("removedVideoId", videoId)
                    put("setVideoId", setVideoId)
                }
            }
        })
    }

    /**
     * Moves one song in an owned playlist (#140): the song in slot [setVideoId] goes just before the one in [beforeSetVideoId],
     * or to the end when that's null. Slots stay the same, so the page's `setVideoIds` still hold after a move.
     */
    suspend fun movePlaylistItem(playlistId: String, setVideoId: String, beforeSetVideoId: String?) {
        api.post("browse/edit_playlist", buildJsonObject {
            put("playlistId", playlistId.removePrefix("VL"))
            putJsonArray("actions") {
                addJsonObject {
                    put("action", "ACTION_MOVE_VIDEO_BEFORE")
                    put("setVideoId", setVideoId)
                    beforeSetVideoId?.let { put("movedSetVideoIdSuccessor", it) }
                }
            }
        })
    }

    /**
     * Saves an album (by its playlist id) or someone else's playlist to the library, or takes it out. An album's browse
     * id ("MPREb_…", what a card on Home or in Search carries, with no playlist id) is turned into the playlist id its
     * page's library button saves: sent as it was, YouTube refused it ("Couldn't update your library" from a long
     * press on an album's cover).
     */
    suspend fun setLibrarySaved(playlistId: String, saved: Boolean) {
        val id = if (isAlbumBrowseId(playlistId)) album(playlistId).let { it.libraryId ?: it.playlistId }
            ?: throw java.io.IOException("No playlist for album $playlistId") else playlistId
        api.post(if (saved) "like/like" else "like/removelike", buildJsonObject {
            putJsonObject("target") { put("playlistId", id.removePrefix("VL")) }
        })
    }

    private fun isAlbumBrowseId(id: String) = id.startsWith("MPRE")

    /** Subscribes to (or unsubscribes from) an artist's channel. */
    suspend fun subscribe(channelId: String, subscribed: Boolean) {
        api.post(if (subscribed) "subscription/subscribe" else "subscription/unsubscribe", buildJsonObject {
            putJsonArray("channelIds") { add(channelId) }
        })
    }

    /** Deletes a playlist the account owns. */
    suspend fun deletePlaylist(playlistId: String) {
        api.post("playlist/delete", buildJsonObject { put("playlistId", playlistId.removePrefix("VL")) })
    }

    /** Takes someone else's playlist out of the library (it isn't deleted). */
    suspend fun unsavePlaylist(playlistId: String) {
        api.post("like/removelike", buildJsonObject {
            putJsonObject("target") { put("playlistId", playlistId.removePrefix("VL")) }
        })
    }
}
