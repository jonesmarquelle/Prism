package com.prism.music.data.looks

/**
 * 1.8.9.6 (I274): the Look settings a scheduled Day and night turn still changes when the listener has made changes of
 * their own on top of the old Look: theme mode, accent and colors, glass, backgrounds and the mesh. Every other Look
 * setting is kept as it is (player buttons, tabs, cover size, Home's header, fonts, shapes...). When the settings still
 * equal the old Look exactly, the turn applies the new Look in full.
 *
 * `LookTest` fails when a Look setting is in neither this set nor the test's list of the rest.
 */
object LookColors {
    val names: Set<String> = setOf(
        // Theme and colors.
        "theme_mode", "pure_black", "color_source", "accent", "light_style", "accent_exact", "accent_light",
        "spectrum_preset", "spectrum_stops", "spectrum_bands", "surface_tint", "surface_tint_strength", "surface_color",
        "contrast_level", "artwork_swatch", "artwork_vivid", "artwork_change", "page_picture_accent",
        "mini_progress_color", "mini_cover_color", "playing_page_color", "scrubber_color", "visualizer_color",
        "tab_icon_tint", "nav_bar_tint", "replay_theme_colors",
        // Glass.
        "liquid_glass", "glass_kind", "frosted_glass", "frosted_pages", "glass_blur", "glass_frost", "glass_more", "nav_bar_fill", "mini_fill_strength",
        // Backgrounds and the mesh.
        "backdrops", "backdrop_dim", "backdrop_fade", "player_background", "player_backdrop_show",
        "player_blur", "player_gradient_depth", "mesh_intensity",
        // Lyrics colors and backgrounds.
        "lyrics_sung_color", "lyrics_sung_custom", "lyrics_other_color", "lyrics_other_custom", "lyrics_extra_color",
        "lyrics_background", "immersive_background", "lyrics_bg_color", "lyrics_bg_color2",
    )
}
