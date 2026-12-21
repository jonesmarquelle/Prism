package com.prism.music.ui.tv

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.prism.music.AppLanguage
import com.prism.music.BuildConfig
import com.prism.music.R
import com.prism.music.data.prefs.AudioQuality
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.launch

/** One setting's action on the TV: a switch flips, a choice opens its list. */
internal sealed interface TvSettingAction {
    data class Flip(val set: (Boolean) -> Unit, val now: Boolean) : TvSettingAction
    data class Choose(val options: List<Pair<String, () -> Unit>>) : TvSettingAction
    data class Run(val run: () -> Unit) : TvSettingAction
}

/** A setting with what OK does on it. */
internal class TvSettingRow(val setting: TvSetting, val action: TvSettingAction)

/**
 * I278 (1.8.9.6): "Delete all downloads" on the TV, in Storage beside Clear cache (the phone's own words). It shows how
 * many songs and how much room they take, and OK opens the one choice that does it. [removeAll] is `Downloads.removeAll`.
 */
internal fun tvDeleteDownloadsRow(count: Int, bytes: Long, removeAll: () -> Unit): TvSettingRow = TvSettingRow(
    TvSetting(
        tr(R.string.delete_all_downloads),
        if (count > 0) tr(R.string.using, com.prism.music.data.AppCaches.size(bytes)) + " \u00B7 " + com.prism.music.data.model.songCount(count) else null,
    ),
    TvSettingAction.Choose(listOf(tr(R.string.delete_all_downloads) to removeAll)),
)

/**
 * I10 (1.8.8.5, #611): "Translate into" on the TV, as the phone's Lyrics settings have it (Off, or a language). The TV
 * already drew a translation under each line, but only a phone could turn it on.
 */
internal fun tvTranslateRow(s: com.prism.music.data.prefs.AppSettings, prefs: com.prism.music.data.prefs.SettingsRepository): TvSettingRow {
    val off = com.prism.music.ui.screens.settings.LS_TRANSLATE_OFF
    val now = com.prism.music.ui.screens.settings.translateToMerged(s.lyrics.translate, s.lyrics.translateTo)
    val codes = listOf(off) + com.prism.music.ui.screens.settings.LS_TRANSLATE_LANGUAGES.map { it.first }
    return TvSettingRow(
        TvSetting(tr(R.string.translate_into), com.prism.music.ui.screens.settings.translateLabel(now), info = tr(R.string.for_songs_in_another_language_machine)),
        TvSettingAction.Choose(codes.map { code ->
            com.prism.music.ui.screens.settings.translateLabel(code) to {
                if (code == off) prefs.setLyricsTranslate(false) else { prefs.setLyricsTranslateTo(code); prefs.setLyricsTranslate(true) }
            }
        }),
    )
}

/** The crossfade lengths offered on the TV (the phone's slider goes 1 to [com.prism.music.data.prefs.MAX_CROSSFADE_SECONDS] s). */
internal val TV_CROSSFADE_SECONDS = listOf(2, 4, 6, 8, 10, 12, 15, 20, 25, com.prism.music.data.prefs.MAX_CROSSFADE_SECONDS)

/**
 * #617 (1.8.8.5): Crossfade on the TV, under Sound. The phone's four faces (Off, Automatic, Fixed length, Automix) on
 * the same stored settings ([com.prism.music.ui.screens.SoundChoices.setCrossfade]); with a fixed length, its Length row
 * follows (a list of lengths, the TV having no slider; a length set on the phone that isn't listed is offered too).
 */
internal fun tvCrossfadeRows(s: com.prism.music.data.prefs.AppSettings, prefs: com.prism.music.data.prefs.SettingsRepository): List<TvSettingRow> {
    val choices = com.prism.music.ui.screens.SoundChoices
    val now = choices.crossfade(s)
    val seconds: (Int) -> String = { com.prism.music.ui.screens.settings.ListeningResets.seconds(it) }
    return buildList {
        add(
            TvSettingRow(
                TvSetting(tr(R.string.crossfade), now.label, info = com.prism.music.ui.screens.settings.crossfadeInfo(null)),
                TvSettingAction.Choose(com.prism.music.ui.screens.Crossfade.entries.map { x -> x.label to { choices.setCrossfade(prefs, x) } }),
            ),
        )
        // As on the phone: hidden with Off, Automatic and Automix (the last two work the length out for each pair).
        if (now == com.prism.music.ui.screens.Crossfade.FIXED) add(
            TvSettingRow(
                TvSetting(tr(R.string.length), seconds(s.mix.seconds)),
                TvSettingAction.Choose((TV_CROSSFADE_SECONDS + s.mix.seconds).distinct().sorted().map { n -> seconds(n) to { prefs.setMixSeconds(n) } }),
            ),
        )
    }
}

/** The TV's Sound group (its nearest to the phone's Playback): quality, same loudness, then Crossfade and its length. */
internal fun tvSoundRows(s: com.prism.music.data.prefs.AppSettings, prefs: com.prism.music.data.prefs.SettingsRepository): List<TvSettingRow> = listOf(
    TvSettingRow(
        TvSetting(tr(R.string.tv_sound_quality), s.audioQuality.label),
        TvSettingAction.Choose(AudioQuality.entries.map { q -> q.label to { prefs.setAudioQuality(q) } }),
    ),
    TvSettingRow(TvSetting(tr(R.string.tv_same_loudness), on = s.normalize, info = tr(R.string.tv_same_loudness_info)), TvSettingAction.Flip({ prefs.setNormalize(it) }, s.normalize)),
) + tvCrossfadeRows(s, prefs)

/** Choices offered for the lyrics' size and Prism's text size (as on the phone's Text size). */
private val SIZES = listOf(0.85f, 1f, 1.15f, 1.3f)
private val LYRICS_SIZES = listOf(0.75f, 1f, 1.25f, 1.5f)
private val AMBIENT_MINUTES = listOf(1, 3, 5, 10)

/** The TV's Ambient screen row: after N min without the remote, Never, or Keep the player on ([AMBIENT_KEEP_PLAYER]). */
internal fun tvAmbientRow(s: com.prism.music.data.prefs.AppSettings, prefs: com.prism.music.data.prefs.SettingsRepository): TvSettingRow {
    val value = when (s.tv.ambientMinutes) {
        AMBIENT_KEEP_PLAYER -> tr(R.string.tv_ambient_keep_player)
        0 -> tr(R.string.never)
        else -> tr(R.string.tv_ambient_after, s.tv.ambientMinutes)
    }
    return TvSettingRow(
        TvSetting(
            tr(R.string.tv_ambient_screen),
            value,
            info = "${tr(R.string.tv_ambient_info)}\n\n${tr(R.string.tv_ambient_keep_info)}",
        ),
        TvSettingAction.Choose(
            AMBIENT_MINUTES.map { m -> tr(R.string.tv_ambient_after, m) to { prefs.setTvAmbientMinutes(m) } } +
                (tr(R.string.never) to { prefs.setTvAmbientMinutes(0) }) +
                (tr(R.string.tv_ambient_keep_player) to { prefs.setTvAmbientMinutes(AMBIENT_KEEP_PLAYER) }),
        ),
    )
}
/** The background's steps, lighter to darkest ([com.prism.music.data.prefs.TvPrefs.backdropDim]). */
internal val TV_BACKDROP_DIMS = (com.prism.music.data.prefs.TvPrefs.DIM_LIGHTER..com.prism.music.data.prefs.TvPrefs.DIM_DARKEST).toList()

internal fun tvBackdropLabel(dim: Int): String = tr(
    when (dim) {
        -1 -> R.string.tv_backdrop_lighter
        1 -> R.string.tv_backdrop_darker
        2 -> R.string.tv_backdrop_much_darker
        3 -> R.string.tv_backdrop_darkest
        else -> R.string.tv_backdrop_as_it_comes
    },
)

/**
 * Settings on the TV (1.8.0, plan §2): the short TV set, on the same settings as the phone (one Prism). Groups on the
 * left, a group's settings on the right; OK flips a switch or opens a choice's list (a panel at the right); a
 * setting's explanation is behind its ⓘ, never shown as a note.
 */
@Composable
fun TvSettingsPlace(nav: TvNav) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by c.settings.flow.collectAsState()
    val sing by TvSing.state.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { TvSing.load(context) }
    var group by rememberSaveable { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf<Pair<String, List<Pair<String, () -> Unit>>>?>(null) }
    var info by remember { mutableStateOf<TvSetting?>(null) }
    var pickingLight by remember { mutableStateOf(false) }
    var pickingLyricsStyle by remember { mutableStateOf(false) }
    val say: (String) -> Unit = { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    // For an answer that may come after Settings has closed.
    val app = context.applicationContext
    val sayLater: (String) -> Unit = { Toast.makeText(app, it, Toast.LENGTH_LONG).show() }
    fun percent(v: Float) = tr(R.string.tv_percent, (v * 100).toInt())
    // #535: what the caches hold, read off the main thread (again after a clear).
    var cacheVersion by remember { mutableIntStateOf(0) }
    val cacheBytes by androidx.compose.runtime.produceState<Long?>(null, cacheVersion) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { c.caches.bytes() }
    }

    val downloadsNow by c.downloads.downloads.collectAsState()
    val groups: List<Pair<TvSettingGroup, List<TvSettingRow>>> = listOf(
        TvSettingGroup(tr(R.string.account), PrismIcons.Person, emptyList()) to buildList {
            if (settings.isLoggedIn) add(TvSettingRow(TvSetting(tr(R.string.tv_signed_in_as, settings.accountName.ifBlank { settings.accountEmail }), settings.accountEmail.takeIf { it.isNotBlank() }), TvSettingAction.Run {}))
            // Not signed in: OK signs in with the phone (it isn't a row that does nothing).
            else add(TvSettingRow(TvSetting(tr(R.string.tv_not_signed_in), tr(R.string.tv_sign_in_with_phone)), TvSettingAction.Run { nav.go(TvRoute.Pair(signIn = true)) }))
            add(TvSettingRow(TvSetting(tr(R.string.tv_sign_in_with_phone)), TvSettingAction.Run { nav.go(TvRoute.Pair(signIn = true)) }))
            add(TvSettingRow(TvSetting(tr(R.string.tv_phone_as_remote)), TvSettingAction.Run { nav.go(TvRoute.Pair(signIn = false)) }))
            if (settings.isLoggedIn) add(TvSettingRow(TvSetting(tr(R.string.sign_out)), TvSettingAction.Choose(listOf(tr(R.string.sign_out) to { tvSignOut(c) }))))
        },
        TvSettingGroup(tr(R.string.language), PrismIcons.Translate, emptyList()) to listOf(
            TvSettingRow(
                TvSetting(tr(R.string.language), AppLanguage.picked(context).takeIf { it.isNotBlank() }?.let(AppLanguage::nativeName) ?: tr(R.string.tv_language_tv)),
                TvSettingAction.Choose(listOf(tr(R.string.tv_language_tv) to { AppLanguage.pick(context, AppLanguage.PHONE) }) + AppLanguage.available.map { tag -> AppLanguage.nativeName(tag) to { AppLanguage.pick(context, tag) } }),
            ),
        ),
        TvSettingGroup(tr(R.string.sound), PrismIcons.Equalizer, emptyList()) to tvSoundRows(settings, c.settings),
        TvSettingGroup(tr(R.string.lyrics), PrismIcons.Lyrics, emptyList()) to listOf(
            TvSettingRow(
                TvSetting(tr(R.string.tv_lyrics_size), percent(settings.tv.lyricsScale)),
                TvSettingAction.Choose(LYRICS_SIZES.map { v -> percent(v) to { c.settings.setTvLyricsScale(v) } }),
            ),
            // The phone's own lyrics style, with a live example of each (TvLyricsStyleChoice).
            TvSettingRow(TvSetting(tr(R.string.lyrics_style), settings.lyricsLook.style.label), TvSettingAction.Run { pickingLyricsStyle = true }),
            // How dark the background is behind the player and lyrics (1.8.1, Reddit); as it comes unless picked.
            TvSettingRow(
                TvSetting(tr(R.string.tv_backdrop), tvBackdropLabel(settings.tv.backdropDim), info = tr(R.string.tv_backdrop_info)),
                TvSettingAction.Choose(TV_BACKDROP_DIMS.map { d -> tvBackdropLabel(d) to { c.settings.setTvBackdropDim(d) } }),
            ),
            // I293 (#807): the color mesh as it comes, or the blurred cover itself.
            TvSettingRow(
                TvSetting(tr(R.string.tv_backdrop_style), settings.tv.backdropStyle.label),
                TvSettingAction.Choose(com.prism.music.data.prefs.TvBackdropStyle.entries.map { st -> st.label to { c.settings.setTvBackdropStyle(st) } }),
            ),
            TvSettingRow(
                TvSetting(tr(R.string.lyrics_source), settings.lyricsSources.firstOrNull()?.label),
                TvSettingAction.Choose(settings.lyricsSources.map { s -> s.label to { c.settings.setLyricsOrder(listOf(s) + settings.lyrics.order.filter { it != s }) } }),
            ),
            tvTranslateRow(settings, c.settings),
        ),
        TvSettingGroup(tr(R.string.sing), PrismIcons.Mic, emptyList()) to listOf(
            TvSettingRow(
                TvSetting(tr(R.string.tv_sing_on_tv), sing.label(), info = tr(R.string.tv_sing_info)),
                // On the app's scope: leaving Settings doesn't cut the check short (it switches Sing back off itself).
                TvSettingAction.Run { c.scope.launch(kotlinx.coroutines.Dispatchers.Main) { sayLater(TvSing.check(c)) } },
            ),
        ),
        TvSettingGroup(tr(R.string.tv_ambient_screen), PrismIcons.Moon, emptyList()) to listOf(
            tvAmbientRow(settings, c.settings),
            TvSettingRow(
                TvSetting(
                    tr(R.string.tv_ambient_style),
                    if (settings.tv.ambientBlack) tr(R.string.tv_ambient_black) else tr(R.string.tv_ambient_cover),
                    info = tr(R.string.tv_ambient_black_info),
                ),
                TvSettingAction.Choose(listOf(
                    tr(R.string.tv_ambient_cover) to { c.settings.setTvAmbientBlack(false) },
                    tr(R.string.tv_ambient_black) to { c.settings.setTvAmbientBlack(true) },
                )),
            ),
        ),
        // Home's rows: shown or hidden, in what order (also from the end of Home itself); the editor is TvHomeEditor.
        TvSettingGroup(tr(R.string.home), PrismIcons.Home, emptyList()) to listOf(
            TvSettingRow(
                TvSetting(tr(R.string.customize_home), TvHomeLayout.hiddenCount(settings.tv.homeLayout, settings.home.layout).takeIf { it > 0 }?.let { tr(R.string.tv_home_hidden_count, it) }),
                TvSettingAction.Run { nav.go(TvRoute.HomeEditor) },
            ),
        ),
        TvSettingGroup(tr(R.string.text_size), PrismIcons.Visible, emptyList()) to listOf(
            TvSettingRow(TvSetting(tr(R.string.text_size), percent(settings.textScale)), TvSettingAction.Choose(SIZES.map { v -> percent(v) to { c.settings.setTextScale(v) } })),
        ),
        // The highlights' light: Spectrum or White light (monochrome), the phone's own Color setting.
        TvSettingGroup(tr(R.string.colors), PrismIcons.Palette, emptyList()) to listOf(
            TvSettingRow(TvSetting(tr(R.string.colors), settings.lightStyle.label), TvSettingAction.Run { pickingLight = true }),
        ),
        // #535: TV boxes have little room (8 GB); the caches can be emptied here, with OK on a confirmation.
        TvSettingGroup(tr(R.string.tv_storage), PrismIcons.Delete, emptyList()) to listOf(
            TvSettingRow(
                TvSetting(tr(R.string.clear_cache), cacheBytes?.let { tr(R.string.using, com.prism.music.data.AppCaches.size(it)) }, info = tr(R.string.clear_cache_info)),
                TvSettingAction.Choose(
                    listOf(
                        tr(R.string.clear_cache) to {
                            c.scope.launch {
                                val freed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { c.caches.clear() }
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    sayLater(tr(R.string.cache_cleared, com.prism.music.data.AppCaches.size(freed)))
                                    cacheVersion++
                                }
                            }
                        },
                    ),
                ),
            ),
            tvDeleteDownloadsRow(downloadsNow.size, c.downloads.totalBytes) {
                val n = downloadsNow.size
                c.downloads.removeAll()
                say(trp(R.plurals.removed_n_downloads, n))
            },
        ),
        TvSettingGroup(tr(R.string.about_3), PrismIcons.Info, emptyList()) to listOf(
            TvSettingRow(TvSetting(tr(R.string.tv_version, BuildConfig.VERSION_NAME)), TvSettingAction.Run {}),
            TvSettingRow(TvSetting(tr(R.string.check_for_updates)), TvSettingAction.Run { scope.launch { say(runCatching { c.updates.checkNow()?.let { tr(R.string.tv_update_ready, it) } ?: tr(R.string.you_re_up_to_date) }.getOrElse { it.message ?: tr(R.string.you_re_up_to_date) }) } }),
        ),
    )
    val rows = groups.getOrNull(group)?.second.orEmpty()
    Box(Modifier.fillMaxSize()) {
        TvSettingsScreen(
            groups.map { (g, r) -> g.copy(settings = r.map { it.setting }) },
            group, { group = it },
            onSetting = { i ->
                when (val a = rows.getOrNull(i)?.action) {
                    is TvSettingAction.Flip -> a.set(!a.now)
                    is TvSettingAction.Choose -> choosing = rows[i].setting.title to a.options
                    is TvSettingAction.Run -> a.run()
                    null -> Unit
                }
            },
            onInfo = { i -> info = rows.getOrNull(i)?.setting },
        )
        choosing?.let { (title, options) ->
            BackHandler { choosing = null }
            TvPanelBox(LocalTvScreen.current + "/choice") {
                TvActionPanel(title, options.map { (label, pick) -> TvAction(label, PrismIcons.Check) { pick(); choosing = null } })
            }
        }
        if (pickingLight) {
            BackHandler { pickingLight = false }
            TvPanelBox(LocalTvScreen.current + "/light") { TvLightChoice(settings.lightStyle) { c.settings.setLightStyle(it); pickingLight = false } }
        }
        if (pickingLyricsStyle) {
            BackHandler { pickingLyricsStyle = false }
            // As the phone's "Start from": the style with its own parts (motion, glow, weight).
            TvPanelBox(LocalTvScreen.current + "/lyricsstyle") {
                TvLyricsStyleChoice(settings.lyricsLook.style) { c.settings.setLyricsStartFrom(it); pickingLyricsStyle = false }
            }
        }
        info?.let { s ->
            BackHandler { info = null }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                TvPanelBox(LocalTvScreen.current + "/info") {
                    TvInfoCard(s.title, s.info.orEmpty(), Modifier.align(Alignment.Center).tvItem("$TAG_SETTINGS/infoclose", entry = true).clickable { info = null })
                }
            }
        }
    }
}

/** A panel's own focus memory (a screen key of its own). */
@Composable
private fun TvPanelBox(screen: String, content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
    val memory = LocalTvFocusMemory.current
    remember(screen) { memory.opening(screen); true }
    // Focus stays in the panel (Settings' rows behind it can't be reached and pressed unseen).
    androidx.compose.runtime.CompositionLocalProvider(LocalTvScreen provides screen) { Box(Modifier.fillMaxSize().tvHoldsFocus(), content = content) }
}

