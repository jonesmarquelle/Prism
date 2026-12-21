package desktop.ui.settings

import desktop.ui.settings.pages.pageSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The desktop's SettingsReachTest: **every A and B setting of settings-map.md has a control on a page of the desktop's
 * Settings**, and each is on exactly one page, the one the phone has it on.
 *
 * Nothing here is a copied list of what a page holds. The map is the test resource `settings-map.tsv` (from
 * settings-map.md); what a page writes is read from the code, as the phone's test does: the phone's `Settings.kt` says
 * which keys each setter writes, and a page writes the keys of the setters its file calls (with the shared merged
 * choices, LookChoices and HomeChoices, counted through the functions it calls, and the two setters that take the
 * setting's name). So it fails when a page drops a row, when a key moves to the wrong page, or when the map gains an
 * A or B setting no page has.
 */
class SettingsReachTest {
    // ------------------------------------------------------------------ The map

    private class Row(val page: String, val key: String, val cls: String)

    private val map: List<Row> by lazy {
        javaClass.getResourceAsStream("/settings-map.tsv")!!.bufferedReader().readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split('\t') }
            .map { Row(it[0], it[1], it[2]) }
    }

    private val reachable: Set<String> by lazy { map.filter { it.cls == "A" || it.cls == "B" }.map { it.key }.toSet() }

    /** The phone's page names (the map's first column) → the desktop's page; the root is null. */
    private val phonePages: Map<String, SettingsPage?> = mapOf(
        "Settings root" to null,
        "Looks" to SettingsPage.LOOKS,
        "Theme & colors" to SettingsPage.THEME_COLORS,
        "Text & icons" to SettingsPage.TEXT_ICONS,
        "Player" to SettingsPage.PLAYER,
        "Lyrics & Sing" to SettingsPage.LYRICS_SING,
        "Home & library" to SettingsPage.HOME_LIBRARY,
        "Tabs & mini player" to SettingsPage.SIDEBAR_PLAYER_BAR,
        "Playback" to SettingsPage.PLAYBACK,
        "Sound & quality" to SettingsPage.SOUND_QUALITY,
        "Gestures & buttons" to SettingsPage.KEYS_MOUSE,
        "Downloads & data" to SettingsPage.DOWNLOADS_DATA,
        "Recommendations & history" to SettingsPage.RECOMMENDATIONS_HISTORY,
        "Car" to SettingsPage.CAR,
        "Accounts & sharing" to SettingsPage.ACCOUNTS_SHARING,
        "Speakers, TVs & browser" to SettingsPage.SPEAKERS_TVS_BROWSER,
        "Language & region" to SettingsPage.LANGUAGE_REGION,
        "Backup & about" to SettingsPage.BACKUP_ABOUT,
    )

    /** A or B settings with no row on the desktop yet, each with why. Every line here is a follow-up or state. */
    private val allowed: Map<String, String> = mapOf(
        // State, set where it is used (the phone's allow-list has them too).
        "app_volume" to "a level, not a setting: the player bar's volume slider",
        "queue_locked" to "the queue's state: its lock button",
        "library_folders_last" to "folders first or last: Library's sort menu",
    )

    // ------------------------------------------------------------------ Reading the code

    private val app = File("../app/src/main/java/com/prism/music")
    private val desktop = File("src/main/kotlin/desktop/ui/settings")

    private fun stripComments(text: String) = text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("//[^\n]*"), " ")

    /** Every function in [text] by name, with its body (the phone test's reading). */
    private fun functions(text: String): List<Pair<String, String>> {
        val starts = Regex("""\bfun\s+(?:<[^>]+>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""").findAll(text).toList()
        return starts.mapIndexed { i, m ->
            val limit = starts.getOrNull(i + 1)?.range?.first ?: text.length
            val open = text.indexOf('{', m.range.last)
            if (open < 0 || open >= limit) return@mapIndexed m.groupValues[1] to text.substring(m.range.last, limit)
            var depth = 0
            var end = open
            while (end < text.length) {
                when (text[end]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) break } }
                end++
            }
            m.groupValues[1] to text.substring(m.range.last, minOf(end + 1, text.length))
        }
    }

    /** For each setter of `Settings.kt`, the stored names it writes. */
    private val setters: Map<String, Set<String>> by lazy {
        val text = stripComments(File(app, "data/prefs/Settings.kt").readText())
        val fields = Regex("""(?m)^\s*val (\w+) = \w*[pP]references[kK]ey(?:<[^>]*>)?\("([a-z0-9_]+)"\)""").findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
        val write = Regex("""\[K\.(\w+)]\s*=(?!=)|\.remove\(K\.(\w+)\)""")
        val out = HashMap<String, Set<String>>()
        for ((name, body) in functions(text)) {
            val keys = write.findAll(body).mapNotNull { fields[it.groupValues[1].ifEmpty { it.groupValues[2] }] }.toSet()
            if ((name.startsWith("set") || name == "resetMenu") && keys.isNotEmpty()) out[name] = out[name].orEmpty() + keys
        }
        out
    }

    private val byName = mapOf(
        "setGesture" to listOf(
            "cover_tap", "cover_swipe_left", "cover_swipe_right", "cover_swipe_up", "cover_double_tap", "cover_long_press",
            "mini_swipe_left", "mini_swipe_right", "mini_swipe_up", "mini_swipe_down",
        ).associateWith { it },
        "setCoverShape" to mapOf("songs" to "cover_shape_songs", "albums" to "cover_shape_albums", "artists" to "cover_shape_artists", "player" to "cover_shape_player"),
    )

    /** The phone's merged choices the desktop pages share. */
    private val helpers = mapOf("LookChoices" to "ui/screens/LookChoices.kt", "HomeChoices" to "ui/screens/HomeChoices.kt")

    private val word = Regex("""\b[A-Za-z_]\w*\b""")

    private fun settersIn(text: String): Set<String> = word.findAll(text).map { it.value }.filter { it in setters || it in byName }.toSet()

    private val helperFns: Map<String, Map<String, Set<String>>> by lazy {
        helpers.mapValues { (_, path) ->
            functions(stripComments(File(app, path).readText())).groupBy({ it.first }, { settersIn(it.second) }).mapValues { it.value.flatten().toSet() }
        }
    }

    /** The stored names [text] writes. */
    private fun keysWritten(text: String): Set<String> {
        val called = settersIn(text).toMutableSet()
        for ((helper, fns) in helperFns) Regex("""\b$helper\.(\w+)""").findAll(text).forEach { called += fns[it.groupValues[1]].orEmpty() }
        val keys = called.flatMap { setters[it].orEmpty() }.toMutableSet()
        for ((setter, names) in byName) if (setter in called) keys += names.filterKeys { "\"$it\"" in text }.values
        return keys
    }

    /** `SIDEBAR_PLAYER_BAR` → `pages/SidebarPlayerBarPage.kt`. */
    private fun fileOf(page: SettingsPage): File =
        File(desktop, "pages/" + page.name.lowercase().split('_').joinToString("") { it.replaceFirstChar { c -> c.uppercase() } } + "Page.kt")

    private val rootFile = File(desktop, "SettingsScreen.kt")

    /** Page (null: the root) → the A/B keys its file writes. */
    private val written: Map<SettingsPage?, Set<String>> by lazy {
        val pages = SettingsPage.entries.filter { it.shown }.associateWith { keysWritten(stripComments(fileOf(it).readText())) intersect reachable }
        pages + (null to (keysWritten(stripComments(rootFile.readText())) intersect reachable))
    }

    // ------------------------------------------------------------------ Tests

    @Test fun theMapAndTheCodeAreReadWhole() {
        // 440: main's ten new phone settings (1.8.9.6, six merged with :core and four on 13 Dec): C or D, none A or B.
        // 443: three more from 1.8.9.6 (prefer explicit, videos as songs, "Playing from <playlist>"), all D.
        // 448: 1.9.0's first five (swipe_feed, lyrics_sing_score, player_cover_sharp, canvas_edge_cover, home_youtube_only), all D.
        // 450: sync 1b's switch (playlist_mirror, A) and its one question at pairing (playlist_mirror_offered, X).
        // 451: "Skip AI-made songs" (skip_ai_songs, 1.9.0 I335), D.
        // 452: phone/desktop sync's "Keep look and settings the same" (sync_look_settings, A; plan-sync.md D3).
        assertEquals("rows in the map", 452, map.size)
        // 281: "stop when swiped away" is C on a computer (the close button has the desktop's own key, 7 Dec).
        // 284: the equalizer and Prism Spatial (eq, soft_spatial, soft_spatial_amount) are A since the desktop's own sound
        // chain runs them (milestone 4, B16 and B17).
        // 285: the Discord status (discord_presence) is B, through the Discord app on the computer (milestone 4, B5).
        // 294: Replay's nine (Replay's card and graph, hours, theme colors, the stories' type, the three notices, Finish
        // the lyric) since the desktop has Replay (milestone 4, B1-B3).
        // 304: Sing's three (B44), Prism Connect's two (B35, B38), and offline's five: smart_downloads, offline_gb (B23),
        // own_lossy_files, lossless_local (B25), embedded_lyrics (B27).
        // 317: Canvas on, its animated covers and its sheet's seven rows since the desktop plays them (desktop/picture, B29, B30),
        // and the music videos' four (Song / Video, Keep playing videos, Music video quality, Lyrics on music videos; B28).
        // 318: Spotify's canvas first, in Canvas's sheet while signed in with the Spotify session (desktop/picture, B31).
        // 326: desktop/sound's eight (B18-B21: crossfade and Automix).
        // 327: "Download liked songs automatically" (download_likes), on as on the phone (owner 2026-12-14).
        // 328: "Keep Prism's playlists in your YouTube account" (playlist_mirror), the phone's switch (sync 1b).
        // 329: phone/desktop sync's "Keep look and settings the same" (sync_look_settings), Speakers, TVs & browser → Sync.
        assertEquals("A and B settings in the map", 329, reachable.size)
        assertTrue("setters read from Settings.kt: ${setters.size}", setters.size > 300)
        // Looks holds no setting of its own (a Look is all of the look settings): the map has no rows for it.
        assertEquals("every page of the map is known", phonePages.keys - "Looks", map.map { it.page }.toSet() - "Not on a page")
        for (page in SettingsPage.entries.filter { it.shown }) assertTrue("${page.name} has its file", fileOf(page).isFile)
        for ((name, path) in helpers) assertTrue("$name is in $path", Regex("""\bobject $name\b""").containsMatchIn(File(app, path).readText()))
    }

    /** A new phone setting (a phone release merged in) must be sorted into the map (A, B, C, D or X) before it builds. */
    @Test fun everyPhoneSettingIsInTheMap() {
        val phone = Regex("""PreferencesKey(?:<[^>]*>)?\("([a-z0-9_]+)"\)""")
            .findAll(File(app, "data/prefs/Settings.kt").readText()).map { it.groupValues[1] }.toSet()
        val mapped = map.map { it.key }.toSet()
        assertTrue("phone settings not in settings-map.tsv: ${(phone - mapped).sorted()}", (phone - mapped).isEmpty())
        assertTrue("map rows the phone no longer has: ${(mapped - phone).sorted()}", (mapped - phone).isEmpty())
    }

    @Test fun everyAOrBSettingHasAControl() {
        val homed = written.values.flatten().toSet()
        val missing = reachable - homed - allowed.keys
        assertTrue("A/B settings without a control on any desktop page (${missing.size}): ${missing.sorted()}", missing.isEmpty())
        val stale = allowed.keys.filter { it in homed }
        assertTrue("allow-listed but written by a page now (take the line out): $stale", stale.isEmpty())
        val unknown = allowed.keys - reachable
        assertTrue("allow-listed but not an A/B setting of the map: $unknown", unknown.isEmpty())
    }

    @Test fun eachSettingIsOnThePhonesPageAndOnlyThere() {
        val wrong = ArrayList<String>()
        val pageOf = map.filter { it.key in reachable }.associate { it.key to phonePages[it.page] }
        for ((page, keys) in written) for (k in keys) {
            if (!pageOf.containsKey(k)) continue
            val home = pageOf[k]
            if (home != page) wrong += "$k: written on ${page?.name ?: "the root"}, but the phone has it on ${home?.name ?: "the root"}"
        }
        // Setters that write one key on two pages are a mistake unless the map puts that key on both (it never does).
        val twice = written.entries.flatMap { (p, ks) -> ks.map { it to p } }.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }
        for ((k, ps) in twice) wrong += "$k: written on ${ps.map { it?.name ?: "root" }}"
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** What a page says it holds (its Reset this page and Settings search follow it) is what its file writes. */
    @Test fun eachPagesKeysAreWhatItWrites() {
        val wrong = ArrayList<String>()
        for (page in SettingsPage.entries.filter { it.shown }) {
            val declared = pageSpec(page).keys.toSet()
            val writes = written.getValue(page)
            if (declared != writes) wrong += "${page.name}: declares but doesn't write ${(declared - writes).sorted()}; writes but doesn't declare ${(writes - declared).sorted()}"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** Pages that are all C or D are hidden; the rest show. */
    @Test fun pagesWithNothingForAComputerAreHidden() {
        for ((title, page) in phonePages) {
            if (page == null) continue
            val hasAB = map.any { it.page == title && (it.cls == "A" || it.cls == "B") }
            assertEquals("$title shown", hasAB || page == SettingsPage.LOOKS, page.shown)
        }
    }

    /** The test of the test: a page that stops calling a setter loses its key. */
    @Test fun aDroppedRowIsSeen() {
        val text = stripComments(fileOf(SettingsPage.PLAYBACK).readText())
        assertTrue("pause_fade" in keysWritten(text))
        assertTrue("pause_fade" !in keysWritten(text.replace("setPauseFade", "setNothing")))
        // A setter by name counts only the names the file holds.
        assertEquals(setOf("cover_shape_songs"), keysWritten("prefs.setCoverShape(\"songs\", it)") intersect reachable)
    }
}
