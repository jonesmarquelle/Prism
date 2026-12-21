package com.prism.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.tr
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.components.rememberResumeCount
import com.prism.music.ui.floating.FloatingLyrics
import com.prism.music.ui.lockscreen.LockScreenGate
import com.prism.music.ui.screens.SettingEntry
import com.prism.music.ui.tv.TvDevice

/**
 * L2 floating lyrics' row (1.8.9.5, plan §1 L2, §12.1, D2): a switch for the "Where lyrics show" sheet on Lyrics & Sing,
 * beside L1's "Lyrics on music videos". Self-contained but for the setting itself: the sheet calls it as
 * `FloatingLyricsRow(s.lyrics.floating, <changed>) { prefs.setFloatingLyrics(it) }`, so the page's own file writes the key.
 *
 * Off by default. Turning it on first says what it does ([FloatingLyricsAsk]); only then is "Display over other apps"
 * asked for (Prism's lock screen may already hold it: then "Turn on" is all). Refused, it stays off and the row says why.
 * Turning it off takes the bubble away at once (the playback service's [FloatingLyrics] follows the setting). No row on a
 * TV, which never shows the bubble.
 */
@Composable
internal fun FloatingLyricsRow(on: Boolean, changed: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    if (remember { TvDevice.isTv(context) }) return
    val resumed = rememberResumeCount()
    var asking by rememberSaveable { mutableStateOf(false) }
    /** Gone to Android's page from the explanation: coming back with the permission turns it on. */
    var wentToAllow by rememberSaveable { mutableStateOf(false) }
    var refused by rememberSaveable { mutableStateOf(false) }
    // Read again on coming back from Android's page.
    val canDraw = remember(resumed, on, asking) { FloatingLyrics.canDrawOverlays(context) }
    LaunchedEffect(resumed) {
        if (!wentToAllow) return@LaunchedEffect
        wentToAllow = false
        if (FloatingLyrics.canDrawOverlays(context)) {
            refused = false
            asking = false
            onChange(true)
        } else refused = true
    }
    SwitchRow(
        tr(R.string.floating_lyrics), on,
        // What stands in its way is a state, said on the row.
        value = when {
            on && !canDraw -> tr(R.string.floating_lyrics_needs_permission)
            !on && refused -> tr(R.string.floating_lyrics_refused)
            else -> null
        },
        info = infoWords(tr(R.string.floating_lyrics_detail), tr(R.string.floating_lyrics_info)), changed = changed,
    ) { want ->
        if (want) asking = true
        else { refused = false; onChange(false) }
    }
    if (asking) RowsSheet(tr(R.string.floating_lyrics), { asking = false }) {
        FloatingLyricsAsk(
            canDraw = canDraw, restricted = LockScreenGate.mayBeRestricted, refused = refused,
            onTurnOn = { asking = false; refused = false; onChange(true) },
            onAllow = { wentToAllow = true; LockScreenGate.openPermissionPage(context) },
            onAppInfo = { LockScreenGate.openAppInfo(context) },
            onNotNow = { asking = false },
        )
    }
}

/**
 * What turning floating lyrics on says first (apart, so it's tested without a sheet's window): what the bubble is and
 * that it needs "Display over other apps", then "Turn on" when that's already allowed, else the way to allow it (from
 * Android 13, App info's restricted settings first, as for the lock screen), and "Not now".
 */
@Composable
internal fun FloatingLyricsAsk(
    canDraw: Boolean,
    restricted: Boolean,
    refused: Boolean,
    onTurnOn: () -> Unit,
    onAllow: () -> Unit,
    onAppInfo: () -> Unit,
    onNotNow: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().testTag(FLOATING_LYRICS_ASK)) {
        Text(
            tr(R.string.floating_lyrics_ask), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
        )
        if (refused && !canDraw) Text(
            tr(R.string.floating_lyrics_refused), style = MaterialTheme.typography.bodyMedium, color = scheme.error,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
        )
        when {
            canDraw -> PrismButton(onClick = onTurnOn, modifier = Modifier.padding(horizontal = 24.dp).fillMaxWidth().testTag(FLOATING_LYRICS_TURN_ON)) {
                Text(tr(R.string.turn_on))
            }
            restricted -> {
                LinkRow(tr(R.string.lock_screen_app_info), value = tr(R.string.lock_screen_app_info_detail), info = tr(R.string.lock_screen_app_info_info), external = true, onClick = onAppInfo)
                LinkRow(tr(R.string.lock_screen_allow_step), Modifier.testTag(FLOATING_LYRICS_ALLOW), value = tr(R.string.lock_screen_allow_detail), external = true, onClick = onAllow)
            }
            else -> LinkRow(tr(R.string.lock_screen_allow), Modifier.testTag(FLOATING_LYRICS_ALLOW), value = tr(R.string.lock_screen_allow_detail), external = true, onClick = onAllow)
        }
        PrismTextButton(onClick = onNotNow, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp).fillMaxWidth().testTag(FLOATING_LYRICS_NOT_NOW)) {
            Text(tr(R.string.not_now))
        }
    }
}

internal const val FLOATING_LYRICS_ASK = "floating_lyrics_ask"
internal const val FLOATING_LYRICS_TURN_ON = "floating_lyrics_turn_on"
internal const val FLOATING_LYRICS_ALLOW = "floating_lyrics_allow"
internal const val FLOATING_LYRICS_NOT_NOW = "floating_lyrics_not_now"

/**
 * The row's line in Settings' search, for Lyrics & Sing's index under [group]: the page group that holds the "Where lyrics
 * show" sheet (as `LsGroups` names it).
 */
internal fun floatingLyricsEntry(group: String): SettingEntry = SettingEntry(
    SettingsPageId.LYRICS_SING, group, tr(R.string.floating_lyrics),
    tr(R.string.floating_lyrics_keywords) + " " + tr(R.string.floating_lyrics_detail),
)
