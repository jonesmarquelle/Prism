package com.prism.music.ui.screens.settings

import androidx.lifecycle.compose.currentStateAsState
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.looks.GalleryLook
import com.prism.music.data.looks.LookGallery
import com.prism.music.tr
import com.prism.music.ui.components.PrismSpinner
import com.prism.music.ui.components.PrismTextField
import com.prism.music.ui.screens.LookGrid
import com.prism.music.ui.screens.PendingLookDialog
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** For tests: the search box, and the line that says a download is under way. */
internal const val COMMUNITY_SEARCH_TAG = "settings:community:search"
internal const val COMMUNITY_STATE_TAG = "settings:community:state"

/** The search box shows once the list is longer than this. */
internal const val COMMUNITY_SEARCH_FROM = 8

/** What the community gallery is showing: nothing asked yet, loading, its Looks, or why it couldn't load. */
internal sealed interface Gallery {
    data object Closed : Gallery
    data object Loading : Gallery
    data class Shown(val looks: List<GalleryLook>) : Gallery
    data class Failed(val why: String) : Gallery
}

/** Kept while Prism runs, so the list doesn't reload every time the screen is opened. */
internal val gallery = mutableStateOf<Gallery>(Gallery.Closed)

/**
 * What the screen lists: newest first (the index adds a Look at its end, so the end is the newest), and, when [query]
 * isn't blank, only the Looks whose name, author or note holds each word of it.
 */
internal fun communityLooksShown(looks: List<GalleryLook>, query: String): List<GalleryLook> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return looks.asReversed().filter { g ->
        val hay = (g.look.name + " " + g.entry.by + " " + g.entry.note).lowercase()
        words.all { it in hay }
    }
}

/**
 * Community Looks (1.8.9.5, I239): the gallery on a screen of its own, opened from Settings → Looks. Newest first, a
 * search box once there are more than [COMMUNITY_SEARCH_FROM] Looks, Refresh, and "Add your Look" at the bottom. A tap
 * downloads the Look's photos (if it has a file) and shows it as a preview before it's applied.
 */
@Composable
fun CommunityLooksScreen(bottomPadding: Dp) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val current by c.looks.currentId.collectAsState()
    val pending by c.looks.pending.collectAsState()
    var shown by gallery
    var opening by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }

    var loadJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // One load at a time: Refresh during a load replaces it, so an older answer can't land over a newer one.
    fun load(refresh: Boolean) {
        loadJob?.cancel()
        loadJob = scope.launch {
            shown = Gallery.Loading
            val result = runCatching { c.lookGallery.looks(refresh) }
            // Leaving the screen (or a newer load) cancels this: don't write a late answer over what is showing.
            ensureActive()
            shown = result.fold(
                { Gallery.Shown(it) },
                { Gallery.Failed(if (it is java.net.UnknownHostException) tr(R.string.you_re_offline) else it.message ?: tr(R.string.couldn_t_reach_github)) },
            )
        }
    }
    // Opening the screen is asking for the list: the first time it's downloaded (or read from the copy kept).
    // A visit that left while loading (or failed) tries again; a list already shown is kept.
    LaunchedEffect(Unit) { if (shown !is Gallery.Shown) load(false) }

    SettingsPageScaffold(tr(R.string.community_looks), bottomPadding) {
        item("gallery") {
            when (val g = shown) {
                Gallery.Closed, Gallery.Loading -> Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) { PrismSpinner(Modifier.size(28.dp)) }
                is Gallery.Failed -> SettingsGroup(null) {
                    LinkRow(tr(R.string.couldn_t_load_the_gallery), value = tr(R.string.tap_to_try_again, g.why), icon = PrismIcons.Globe, action = true) { load(true) }
                }
                is Gallery.Shown -> {
                    if (g.looks.isEmpty()) SettingsGroup(null) { CommunityState(tr(R.string.no_community_looks_yet_yours_could)) }
                    else {
                        val list = communityLooksShown(g.looks, query)
                        androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (g.looks.size > COMMUNITY_SEARCH_FROM) PrismTextField(
                                query, { query = it.take(60) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(COMMUNITY_SEARCH_TAG),
                                singleLine = true, label = { Text(tr(R.string.search_community_looks)) },
                            )
                            if (list.isEmpty()) CommunityState(tr(R.string.no_matches))
                            else LookGrid(
                                list.map { it.look }, current,
                                onPick = { look ->
                                    val picked = g.looks.first { it.look.id == look.id }
                                    // Marked before the launch, so a second tap in the same frame doesn't start a second download.
                                    if (opening == null) {
                                        opening = picked.entry.id
                                        scope.launch {
                                            try {
                                                val look = c.lookGallery.fetch(picked, c.looks)
                                                ensureActive()
                                                c.looks.pending.value = look
                                            } catch (e: kotlinx.coroutines.CancellationException) {
                                                throw e // left the screen: no toast about it
                                            } catch (e: Exception) {
                                                Toast.makeText(context, e.message ?: tr(R.string.couldn_t_download_that_look), Toast.LENGTH_SHORT).show()
                                            } finally {
                                                opening = null
                                            }
                                        }
                                    }
                                },
                                onMore = null,
                            )
                            if (opening != null) CommunityState(tr(R.string.downloading_its_photos))
                        }
                    }
                }
            }
        }
        group(null) {
            LinkRow(tr(R.string.refresh_the_list), value = tr(R.string.from_github), icon = PrismIcons.Refresh, action = true) { load(true) }
            LinkRow(
                tr(R.string.add_your_look), value = tr(R.string.by_pull_request_on_github), icon = PrismIcons.Add,
                info = tr(R.string.save_your_look_share_it_as), external = true,
            ) { runCatching { uri.openUri(LookGallery.ADD_YOURS) } }
        }
    }
    // The preview a tap leads to: shown here, before the Look is applied. Only while this screen is the one in front, so
    // it isn't drawn twice while the Looks page is also composed during a screen change.
    val inFront = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    if (inFront) pending?.let { look -> PendingLookDialog(look) }
}

/** A line of state (nothing to list, a download under way): not a row, it sets nothing. */
@Composable
private fun CommunityState(text: String) {
    Text(
        text, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp).testTag(COMMUNITY_STATE_TAG),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
    )
}
