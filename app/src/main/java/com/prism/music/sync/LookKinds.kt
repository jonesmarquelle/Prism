package com.prism.music.sync

import com.prism.music.data.looks.LookStore
import com.prism.music.data.prefs.BackupValue
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.runBlocking

/**
 * Looks and the settings that mean the same on a phone and a computer (plan-sync.md, D3), shared by both: the same
 * settings store and Look files on each. Both kinds follow "Keep look and settings the same" ([gate], on by default):
 * with it off, this device sends none of its own and takes none from the others.
 */
object LookKinds {
    /**
     * The settings that sync, by their stored name: the settings map's class A ("same on a computer",
     * desktop/src/test/resources/settings-map.tsv), less the ones that belong to one device: Performance mode, the app's
     * own volume, sound diagnostics, the equalizer (each device has its own headphones and speakers), what downloads and
     * Sing keep on this device (offline_gb, sing_cache_mb, smart_downloads, download_likes, own and lossless files), the
     * browser remote and handoff (each device's own choice to be reachable), the queue's lock and a history pause.
     * Never the sign-in (class X). The switch itself (`sync_look_settings`) never syncs.
     * SyncedSettingsTest (desktop) holds this list to the map.
     */
    val SYNCED: Set<String> = setOf(
        "theme_mode", "pure_black", "color_source", "accent", "liquid_glass", "glass_kind", "light_style",
        "accent_exact", "accent_light", "spectrum_preset", "spectrum_stops", "spectrum_bands", "surface_tint",
        "surface_tint_strength", "surface_color", "contrast_level", "artwork_swatch", "artwork_vivid", "artwork_change",
        "page_picture_accent", "frosted_glass", "backdrops", "backdrop_dim", "backdrop_motion", "reduce_motion",
        "playing_page_color", "frosted_pages", "page_slide", "screen_fades", "backdrop_fade", "glass_blur",
        "glass_frost", "glass_more", "square_video_covers", "font_choice", "text_scale", "corners", "corner_scale",
        "cover_shape_songs", "cover_shape_albums", "cover_shape_artists", "button_shape", "play_outlined",
        "type_classic", "controls_classic", "type_weight", "type_spacing", "title_font", "player_shuffle_repeat",
        "canvas_enabled", "hide_volume_bar", "show_playing_from", "show_quality", "best_part_button",
        "show_video_switch", "show_track_length", "cover_shape_player", "player_title_weight", "play_ring",
        "player_background", "player_backdrop_show", "player_art_corners", "transport_style", "cover_size",
        "scrubber_style", "art_shrink_on_pause", "player_layout", "vinyl_tonearm", "vinyl_tonearm_style", "player_deck",
        "scrubber_color", "player_title_align", "player_title_size", "player_title_scroll", "player_times",
        "mesh_speed", "mesh_intensity", "player_blur", "canvas_fills_background", "scrubber_thickness",
        "scrubber_thumb", "volume_matches_progress", "visualizer", "visualizer_color", "queue_headings",
        "queue_lengths", "queue_played_moves", "player_buttons_pill", "player_artist_links", "player_gradient_depth",
        "canvas_covers", "canvas_use_videos", "canvas_video_first", "canvas_keep_controls", "canvas_lyrics",
        "canvas_lighter", "canvas_spotify_first", "canvas_brightness", "lyrics_blur", "lyrics_progress_line",
        "lyrics_source_button", "lyrics_sing_button", "lyrics_order", "lyrics_off", "prefer_synced", "skip_censored",
        "lyrics_translate", "lyrics_translate_to", "lyrics_translate_only", "romanize_lyrics", "romanize_all",
        "sing_always_ready", "lyrics_scale", "lyrics_font", "lyrics_align", "lyrics_style", "lyrics_blur_amount",
        "lyrics_spacing", "lyrics_others_alpha", "lyrics_sung_color", "lyrics_sung_custom", "lyrics_other_color",
        "lyrics_other_custom", "lyrics_weight", "lyrics_backing_size", "lyrics_shadow", "lyrics_uppercase",
        "lyrics_ahead", "lyrics_position", "lyrics_extra_size", "lyrics_extra_color", "lyrics_extra_italic",
        "lyrics_extra_place", "lyrics_background", "lyrics_bg_color", "lyrics_bg_color2", "lyrics_gap_mark",
        "lyrics_motion", "lyrics_word_by_word", "lyrics_card", "lyrics_halo", "lyrics_bold_lines", "embedded_lyrics",
        "lyrics_offset_ms", "lyrics_on_videos", "lyrics_motion_speed", "replay_card", "home_layout",
        "auto_add_sections", "home_hide_kinds", "search_sections", "search_chips", "home_header", "home_header_height",
        "home_header_picture", "greeting_text", "greeting_show_name", "home_shortcuts", "home_recent_tiles",
        "home_playlists", "home_customize_button", "home_continue", "quick_picks_radio", "speed_dial_youtube_only",
        "home_customize_top_button", "home_podcasts_button", "merge_liked_videos", "list_rows", "recent_shows",
        "quick_picks_source", "speed_dial_yours_first", "playlist_genres", "artist_bio", "artist_you",
        "artist_essentials", "artist_liked", "replay_card_graph", "locate_playing", "speed_dial_rows", "ui_density",
        "title_size", "card_size", "start_tab", "autoplay", "autoplay_source", "radio_songs_only", "songs_everywhere",
        "video_continues", "mix", "mix_seconds", "mix_auto", "mix_beat_match", "mix_keep_albums", "mix_automix",
        "autoplay_no_repeats", "own_in_mix", "autoplay_max_minutes", "explicit_content", "keep_shuffle",
        "shuffle_button", "add_to_queue", "tap_song", "played_tap", "queue_tap_skips", "crossfade_curve", "music_speed",
        "music_pitch", "sleep_fade", "pause_fade", "skip_blend", "soft_spatial", "soft_spatial_amount", "audio_quality",
        "premium_stream", "lossless", "normalize", "skip_silence", "video_max_height", "normalize_target",
        "normalize_albums", "skip_silence_episodes", "preload", "replay_hours", "replay_theme_colors",
        "radio_tune_newness", "radio_tune_depth", "radio_tune_energy", "replay_story_font", "play_count_seconds",
        "play_count_account", "finish_lyric", "share_youtube_links", "content_country", "supported",
    )

    /** The class A settings kept on each device (see [SYNCED]). */
    val PER_DEVICE: Set<String> = setOf(
        "performance_mode", "app_volume", "audio_diagnostics", "eq", "offline_gb", "sing_cache_mb", "smart_downloads", "download_likes",
        "web_remote", "handoff_available", "queue_locked", "lossless_local", "own_lossy_files", "history_paused_until",
        // The switch itself: each device's own choice.
        "sync_look_settings",
        // How the library is laid out and sorted is each device's (orchestrator's decision 6, 14 Dec).
        "library_view", "library_views", "library_subtitles", "library_start_tab", "library_tiles", "library_playlists_first",
        "library_hidden_tabs", "library_folders_last",
        // Sync 1b's "Keep Prism's playlists in your YouTube account": each device keeps its own mirrors (and asks its own
        // question); both on would mirror the same lists from two devices (sync/all merge, 15 Dec).
        "playlist_mirror",
    )

    /**
     * Whether a setting's value means the same on another device: not one that points at a file here (a photo
     * background, an imported font), which another device couldn't open.
     */
    fun portable(name: String, tagged: String): Boolean = when (name) {
        "backdrops" -> "PHOTO|" !in tagged
        "font_choice", "lyrics_font" -> tagged != "s:CUSTOM"
        else -> true
    }

    /**
     * Settings ([SyncKinds.SETTING]): name → its typed value ([BackupValue]: "b:true", "i:3", ...). A removed one is back
     * to its default. A value that points at a file here ([portable]) isn't sent, and the last one that was stays, so the
     * other devices keep theirs; one like it that comes in is left out here.
     */
    class Settings(private val settings: SettingsRepository, private val gate: () -> Boolean, private val store: () -> SyncStore? = { null }) : RegisterKind {
        override val name = SyncKinds.SETTING

        override fun rows(): Map<String, String>? {
            if (!gate()) return null
            val held = LibraryKinds.Held(store(), name)
            val out = LinkedHashMap<String, String>()
            // The store as it is now, not prefsNow (it follows a write a moment later): a scan right after settings came
            // in would otherwise read them as gone, and hold "a lot went missing" or send the old values back.
            for ((k, v) in runBlocking { settings.prefsLatest() }.asMap()) {
                if (k.name !in SYNCED) continue
                val tagged = BackupValue.tag(v) ?: continue
                if (portable(k.name, tagged)) out[k.name] = tagged
                else held.value(k.name)?.let { out[k.name] = it }
            }
            return out
        }

        override fun applyIncoming(changed: Map<String, String?>) {
            if (changed.isEmpty()) return
            // Switched off, nothing is taken in and nothing counts as delivered: it waits for the switch (the runner
            // doesn't register this kind then; this is the guard if a change gets here anyway).
            check(gate()) { "Keep look and settings the same is off" }
            // A value this build can't read (or too long to keep) is refused, before anything is written (review S-1): a
            // skipped one would read as removed here at the next scan. A file-bound one ([portable]) is left out by rule.
            changed.entries.firstOrNull { (k, v) -> k in SYNCED && v != null && (v.length > 100_000 || !BackupValue.reads(v)) }
                ?.let { LibraryKinds.unreadable(name, it.key) }
            val wanted = changed.filter { (k, v) -> k in SYNCED && (v == null || (v.length <= 100_000 && portable(k, v))) }
            if (wanted.isEmpty()) return
            runBlocking {
                settings.editNow { p ->
                    for ((name, v) in wanted) {
                        if (v == null) p.asMap().keys.filter { it.name == name }.forEach { p.remove(it) }
                        else BackupValue.put(p, name, v)
                    }
                }
            }
        }
    }

    /** The listener's own Looks ([SyncKinds.LOOK]): id → the Look as saved. */
    class Looks(private val looks: () -> LookStore?, private val gate: () -> Boolean) : RegisterKind {
        override val name = SyncKinds.LOOK
        override fun rows(): Map<String, String>? = if (!gate()) null else looks()?.syncedLooks()
        override fun applyIncoming(changed: Map<String, String?>) {
            if (changed.isEmpty()) return
            check(gate()) { "Keep look and settings the same is off" }
            (looks() ?: throw IllegalStateException("Looks aren't open yet")).applySynced(changed)
        }
    }
}
