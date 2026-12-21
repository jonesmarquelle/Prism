package com.prism.music

import com.prism.music.data.looks.Backgrounds
import com.prism.music.data.looks.BuiltInLooks
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookCode
import com.prism.music.data.looks.LookIcons
import com.prism.music.data.looks.LookLabels
import com.prism.music.data.looks.SunClock
import com.prism.music.data.looks.ZonePlaces
import com.prism.music.data.prefs.LookValue
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/** Looks (1.7.3): what a Look holds, switching in one edit, share codes, the labels and the day / night clock. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class LookTest {
    private val context get() = org.robolectric.RuntimeEnvironment.getApplication()
    private fun repo() = SettingsRepository(context, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    @Test
    fun everySettingIsInALookOrSaidNotToBe() {
        val r = repo()
        val inLook = r.lookKinds.keys
        val unsorted = r.allKeyNames - inLook - r.notLookNames
        assertTrue("Settings in neither a Look nor SettingsRepository.notLook: $unsorted", unsorted.isEmpty())
        assertTrue("In both: ${inLook.intersect(r.notLookNames)}", inLook.intersect(r.notLookNames).isEmpty())
        // What Reset look and Reset colors put back is all in a Look.
        assertTrue("Reset keys missing from Looks: ${r.resetNames - inLook}", (r.resetNames - inLook).isEmpty())
        // And each reads in words in the undo bar and History.
        assertTrue("Look settings without a label: ${inLook.filterNot(LookLabels::named)}", inLook.all(LookLabels::named))
    }

    /**
     * 1.8.9.6 (I274): a scheduled Day and night turn over settings changed on top of the old Look changes only
     * [LookColors.names] and keeps the rest. Every Look setting is in exactly one of the two sets, so a new one is
     * decided on when it's added (colors and backdrop: add it to LookColors; anything else: list it in [kept] below).
     */
    @Test
    fun everyLookSettingIsEitherColorsAndBackdropOrKeptByTheSchedule() {
        val inLook = repo().lookKinds.keys
        val colors = com.prism.music.data.looks.LookColors.names
        assertTrue("LookColors names that are no Look setting: ${colors - inLook}", (colors - inLook).isEmpty())
        val kept = KEPT_BY_SCHEDULE
        assertTrue("In both sets: ${colors.intersect(kept)}", colors.intersect(kept).isEmpty())
        assertTrue("Kept names that are no Look setting: ${kept - inLook}", (kept - inLook).isEmpty())
        val undecided = inLook - colors - kept
        assertTrue("Look settings in neither LookColors nor KEPT_BY_SCHEDULE (decide which): $undecided", undecided.isEmpty())
    }

    @Test
    fun aLookGoesInAndComesBackWhole(): Unit = runBlocking {
        val r = repo()
        val values = r.lookKinds.mapValues { (_, kind) ->
            when (kind) { 'b' -> "b:1"; 'i' -> "i:7"; 'f' -> "f:0.5"; 'l' -> "l:7"; else -> "s:X" }
        }
        r.applyLook(values)
        val back = withTimeout(5_000) { r.lookValues.first { it == values } }
        assertEquals(values, back)
        // A preview of a Look is what the settings become with it.
        val preview = r.previewLook(values)
        withTimeout(5_000) { r.flow.first { it == preview } }
        // Applying an empty Look puts every look setting back to Prism's default.
        r.applyLook(emptyMap())
        withTimeout(5_000) { r.lookValues.first { it.isEmpty() } }
    }

    @Test
    fun aLookCanOnlySetLookSettingsWithTheRightKind(): Unit = runBlocking {
        val r = repo()
        // The store is one per process: a Look an earlier test class left (LookStoreTest's Neon) goes first.
        r.applyLook(emptyMap())
        withTimeout(5_000) { r.lookValues.first { it.isEmpty() } }
        r.applyLook(mapOf("cookie" to "s:SAPISID=stolen", "pure_black" to "s:yes", "corners" to "s:SHARP"))
        val now = withTimeout(5_000) { r.lookValues.first { it.isNotEmpty() } }
        assertEquals(mapOf("corners" to "s:SHARP"), now)
        assertEquals("", r.current.cookie)
        assertEquals(false, r.current.pureBlack)
    }

    @Test
    fun valuesKeepTheirKind() {
        assertEquals(true, LookValue.untag("b:1", 'b'))
        assertEquals(0.35f, LookValue.untag(LookValue.tag(0.35f)!!, 'f'))
        assertEquals(-12345, LookValue.untag(LookValue.tag(-12345)!!, 'i'))
        assertNull(LookValue.untag("i:7", 'b'))
        assertNull(LookValue.untag("f:NaN", 'f'))
        assertNull(LookValue.untag("nonsense", 's'))
    }

    /** I215: Reddit's Markdown puts a backslash before each "_" and "-" of a pasted code; it decodes to the same Look. */
    @Test
    fun aCodeCopiedFromRedditDecodesTheSame() {
        val kinds = repo().lookKinds
        val look = Look(
            "x", "Reddit Look",
            values = mapOf(
                "corners" to "s:SHARP", "accent" to "i:-13000000", "player_title_weight" to "s:BOLD", "nav_style" to "s:FLOATING",
                "lyrics_position" to "s:THIRD", "spectrum_stops" to "s:FFD8B020,FFD88220,FF904840",
            ),
        )
        val code = LookCode.encode(look)
        val body = code.removePrefix(LookCode.PREFIX)
        assertTrue("the fixture has to hold a _ or -", body.any { it == '_' || it == '-' })
        val bs = 92.toChar()
        val reddit = LookCode.PREFIX + body.map { if (it == '_' || it == '-') "$bs$it" else "$it" }.joinToString("")
        assertEquals(code, LookCode.findIn("Try this one: $reddit\nenjoy"))
        assertEquals(LookCode.decode(code, kinds)!!.values, LookCode.decode("Try this one: $reddit\nenjoy", kinds)!!.values)
        // A backslash that isn't before _ or - still ends the code.
        assertEquals(code, LookCode.findIn("$code${bs}n"))
    }

    @Test
    fun codesTravelAndAreChecked() {
        val kinds = repo().lookKinds
        val look = Look(
            "x", "  My  Look  ",
            values = mapOf(
                "corners" to "s:SHARP", "accent" to "i:-13000000", "cookie" to "s:secret",
                Look.BACKDROPS to Backgrounds.tag(mapOf("HOME" to "AURORA", "SEARCH" to "PHOTO|/data/user/0/x/secret.jpg")),
            ),
        )
        val code = LookCode.encode(look)
        assertTrue(code.startsWith(LookCode.PREFIX))
        val back = LookCode.decode("Here you go:\n$code\nenjoy", kinds)
        assertNotNull(back)
        assertEquals("My  Look", back!!.name)
        assertEquals("s:SHARP", back.values["corners"])
        assertNull("Only look settings", back.values["cookie"])
        assertEquals("No paths from someone's phone", mapOf("HOME" to "AURORA"), Backgrounds.parse(back.values[Look.BACKDROPS]))
        assertNull(LookCode.decode("PRISMLOOK1:notreally", kinds))
        assertNull(LookCode.decode("nothing here", kinds))
        // Every icon pack and fill style travels (1.7.7's Facet and Dots were once turned back into Prism's).
        for (pack in listOf("FACET", "DOTS", "CUPERTINO")) {
            val icons = LookCode.decode(LookCode.encode(look.copy(icons = LookIcons(pack = pack, fill = "DUOTONE"))), kinds)!!.icons
            assertEquals(pack, icons.pack)
            assertEquals("DUOTONE", icons.fill)
        }
        assertEquals("PRISM", LookCode.decode(LookCode.encode(look.copy(icons = LookIcons(pack = "NOPE", fill = "NOPE"))), kinds)!!.icons.pack)
        // Prism's own Looks are valid Looks, and each fits a QR code.
        BuiltInLooks.all.forEach { l ->
            assertEquals(l.id, l.values, LookCode.sanitized(l, kinds).values)
            assertTrue(l.id, LookCode.encode(l).length <= LookCode.MAX_QR_CHARS)
        }
    }

    /** 1.8.6: the Minimal Look (the launch film's) is black and white, with no colour of Prism's own anywhere. */
    @Test
    fun theMinimalLookHasNoColourOfItsOwn() {
        val look = BuiltInLooks.of("minimal")!!
        assertEquals("s:DARK", look.values["theme_mode"])
        assertEquals("b:1", look.values["pure_black"])
        assertEquals("White light, not the spectrum", "s:WHITE", look.values["light_style"])
        assertEquals("A white accent", "i:${0xFFFFFFFF.toInt()}", look.values["accent"])
        assertEquals("s:CUSTOM", look.values["color_source"])
        assertEquals("Pages carry no tint", "s:NEUTRAL", look.values["surface_tint"])
        assertEquals("No ring of light on Play", "b:0", look.values["play_ring"])
        assertEquals("A black player, no colour mesh", "s:BLACK", look.values["player_background"])
        assertEquals("It survives the check every shared Look gets", look.values, LookCode.sanitized(look, repo().lookKinds).values)
        assertTrue("It is offered all year", BuiltInLooks.shown(LocalDate.of(2026, 3, 1)).any { it.id == "minimal" })
    }

    @Test
    fun changesReadInWords() {
        assertEquals("Corners → Sharp", LookLabels.change(emptyMap(), mapOf("corners" to "s:SHARP"), emptyList()))
        assertEquals("Pure black → On", LookLabels.change(mapOf("pure_black" to "b:0"), mapOf("pure_black" to "b:1"), emptyList()))
        assertEquals("Text size → 110%", LookLabels.change(emptyMap(), mapOf("text_scale" to "f:1.1"), emptyList()))
        assertEquals(
            "Liquid glass → On and 1 more",
            LookLabels.change(emptyMap(), mapOf("liquid_glass" to "b:1", "frosted_glass" to "b:0"), listOf("liquid_glass", "frosted_glass")),
        )
        assertNull(LookLabels.change(mapOf("a" to "b:1"), mapOf("a" to "b:1"), emptyList()))
    }

    @Test
    fun sunriseAndSunsetAreRoughlyRight() {
        // New York, midsummer: about 5:25 and 20:31 local (09:25 and 00:31 UTC).
        val (rise, set) = SunClock.sunriseSunset(LocalDate.of(2026, 6, 21), 40.71, -74.01)
        assertTrue("sunrise $rise", abs(rise!!.epochSecond - Instant.parse("2026-06-21T09:25:00Z").epochSecond) < 10 * 60)
        assertTrue("sunset $set", abs(set!!.epochSecond - Instant.parse("2026-06-22T00:31:00Z").epochSecond) < 10 * 60)
        // Tromsø in June: the sun doesn't set, so it's day all day.
        val zone = ZoneId.of("Europe/Oslo")
        val noon = LocalDate.of(2026, 6, 21).atTime(23, 30).atZone(zone).toInstant()
        assertEquals(SunClock.Part.DAY, SunClock.around(noon, zone, true, 0, 0, 69.65 to 18.96).first.to)
        // Set times: 07:00 and 20:00.
        val evening = LocalDate.of(2026, 10, 22).atTime(21, 0).atZone(zone).toInstant()
        val (last, next) = SunClock.around(evening, zone, false, 7 * 60, 20 * 60, 0.0 to 0.0)
        assertEquals(SunClock.Part.NIGHT, last.to)
        assertEquals(SunClock.Part.DAY, next.to)
        assertEquals(LocalDate.of(2026, 10, 23).atTime(7, 0).atZone(zone).toInstant(), next.at)
    }

    @Test
    fun timeZonesFindTheirPlace() {
        val table = File("src/main/assets/looks/zones.txt").useLines { ZonePlaces.load(it) }
        val ny = ZonePlaces.of(table, ZoneId.of("America/New_York"))
        assertEquals(40.71, ny.first, 0.01)
        // Old names lead to the zone they're kept for.
        assertEquals(ny, ZonePlaces.of(table, ZoneId.of("US/Eastern")))
        assertEquals(22.53, ZonePlaces.of(table, ZoneId.of("Asia/Calcutta")).first, 0.01)
        // A zone with no place: its offset's longitude.
        assertEquals(-45.0, ZonePlaces.of(table, ZoneId.of("GMT-03:00")).second, 0.01)
    }

    private companion object {
        /** Look settings a scheduled turn keeps as the listener has them (everything but [com.prism.music.data.looks.LookColors]). */
        val KEPT_BY_SCHEDULE: Set<String> = setOf(
        "reduce_motion", "font_choice", "app_font_name", "lyrics_font", "text_scale", "corners", "ui_density",
        "title_size", "card_size", "nav_style", "nav_labels", "nav_hide_on_scroll", "nav_tabs", "start_tab",
        "tab_names", "nav_bar_size", "backdrop_motion", "mesh_speed", "mini_player_joined", "mini_player_style", "mini_skip_buttons",
        "mini_prev_button", "mini_play_button", "mini_progress", "mini_large_cover",
        "play_ring", "player_art_corners", "transport_style", "cover_size", "scrubber_style", "art_shrink_on_pause",
        "show_output_device", "full_bleed_artwork", "video_full_bleed", "hide_volume_bar", "show_playing_from", "show_playing_from_playlist",
        "player_shuffle_repeat", "immersive_art", "immersive_lyrics", "immersive_controls", "player_layout",
        "vinyl_tonearm", "vinyl_tonearm_style", "player_deck", "player_buttons", "player_title_align",
        "player_title_size", "player_title_scroll", "player_times", "canvas_fills_background", "scrubber_thickness",
        "scrubber_thumb", "visualizer", "volume_matches_progress", "player_handle", "hide_status_bar_player",
        "player_nav_band", "lyrics_align", "lyrics_blur", "lyrics_progress_line", "lyrics_source_button",
        "lyrics_scale", "library_view", "library_views", "library_columns", "library_subtitles",
        "playlist_hero_cover", "home_header", "home_header_height", "replay_card", "hide_status_bar", "corner_scale",
        "cover_shape_songs", "cover_shape_albums", "cover_shape_artists", "cover_shape_player", "button_shape",
        "play_outlined", "type_weight", "type_spacing", "title_font", "tab_line_hidden", "player_title_weight",
        "type_classic", "controls_classic", "panel_player", "queue_headings", "queue_dj_chip", "cast_mark",
        "immersive_video", "bleed_fit", "cover_flight", "video_controls_hide", "crossfade_mark", "blend_covers",
        "player_buttons_pill", "player_hidden_parts", "crossfade_shape", "cover_flight_back", "video_buttons_hide",
        "bleed_roomy", "queue_lengths", "queue_played_moves", "queue_tidy", "downloads_albums",
        "player_artist_links", "replay_card_graph", "replay_story_font", "lock_screen_player_look",
        "album_hero_cover", "list_rows", "canvas_brightness", "lyrics_on_videos", "lyrics_style",
        "lyrics_blur_amount", "lyrics_spacing", "lyrics_others_alpha", "lyrics_weight", "lyrics_backing_size",
        "lyrics_shadow", "lyrics_uppercase", "lyrics_ahead", "lyrics_position", "lyrics_extra_size",
        "lyrics_extra_italic", "lyrics_extra_place", "lyrics_everywhere", "lyrics_strip_align",
        "lyrics_strip_two_lines", "lyrics_gap_mark", "lyrics_motion_speed", "lyrics_motion", "lyrics_word_by_word",
        "lyrics_card", "lyrics_halo", "lyrics_bold_lines",
        )
    }
}
