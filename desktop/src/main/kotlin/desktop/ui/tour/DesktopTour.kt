package desktop.ui.tour

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.tr
import desktop.app.BuildInfo
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme

object DesktopTourTags {
    const val CLOSING = "tour_closing"
    const val CLOSING_GUIDE = "tour_closing_guide"
    const val CLOSING_DONE = "tour_closing_done"
    const val GUIDE_SCREEN = "guide_screen"
    const val GUIDE_SEARCH = "guide_search"
    const val GUIDE_FIRST_STEPS = "guide_first_steps"
    const val GUIDE_WHATS_NEW = "guide_whats_new"
    const val GUIDE_TOPIC = "guide_topic_"
    const val GUIDE_SHOW_ME = "guide_show_me_"
    const val GUIDE_NOTHING = "guide_nothing"
    const val WHATS_NEW_DIALOG = "whats_new_dialog"
    const val WHATS_NEW_NEXT = "whats_new_next"
    const val WHATS_NEW_BACK = "whats_new_back"
    const val WHATS_NEW_DONE = "whats_new_done"
}

/**
 * Tracks whether First steps and What's new have been seen on this computer (stored in `<data>/prefs/tour.json`).
 * First steps runs once on a fresh install; What's new runs once when a returning user upgrades to a new version.
 */
class DesktopTourStore(
    private val prefs: SharedPreferences,
    private val currentVersion: String = BuildInfo.VERSION,
) {
    var firstStepsDone: Boolean
        get() = prefs.getBoolean(KEY_FIRST_STEPS_DONE, false)
        set(value) { prefs.edit().putBoolean(KEY_FIRST_STEPS_DONE, value).apply() }

    var seenVersion: String
        get() = prefs.getString(KEY_SEEN_VERSION, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_SEEN_VERSION, value).apply() }

    /** True once on a brand-new install (before First steps has been finished or skipped). */
    fun shouldShowFirstSteps(): Boolean = !firstStepsDone

    /** True once when a returning user upgrades to a newer version (never on a fresh install). */
    fun shouldShowWhatsNew(): Boolean = firstStepsDone && seenVersion != currentVersion

    fun markFirstStepsDone() {
        firstStepsDone = true
        if (seenVersion.isEmpty()) seenVersion = currentVersion
    }

    fun markWhatsNewSeen() {
        seenVersion = currentVersion
    }

    companion object {
        const val PREFS = "tour"
        private const val KEY_FIRST_STEPS_DONE = "first_steps_done"
        private const val KEY_SEEN_VERSION = "seen_version"
    }
}

/** Desktop's short, plain-worded First steps coach tour (4 steps). */
object DesktopFirstSteps {
    fun steps(): List<DesktopCoachStep> = listOf(
        DesktopCoachStep(
            anchor = DesktopTourAnchor.SIDEBAR_SEARCH,
            caption = tr(R.string.d_tour_step_search),
            done = { it.route is Route.Search },
            prep = { setFullPlayerOpen(false) },
        ),
        DesktopCoachStep(
            anchor = DesktopTourAnchor.PLAYER_BAR,
            caption = tr(R.string.d_tour_step_player),
            done = { it.fullPlayerOpen },
            prep = { setFullPlayerOpen(false) },
        ),
        DesktopCoachStep(
            anchor = DesktopTourAnchor.SIDEBAR_LIBRARY,
            caption = tr(R.string.d_tour_step_library),
            done = { it.route == Route.Library },
            prep = { setFullPlayerOpen(false) },
        ),
        DesktopCoachStep(
            anchor = DesktopTourAnchor.SIDEBAR_SETTINGS,
            caption = tr(R.string.d_tour_step_settings),
            done = { it.route is Route.Settings },
            prep = { setFullPlayerOpen(false) },
        ),
    )

    fun start(onEnd: (DesktopCoachEnd) -> Unit): DesktopCoachRun? =
        DesktopCoach.start(steps(), label = tr(R.string.guide_first_steps), onEnd = onEnd)
}

/** Closing card shown once after finishing First steps (skipped tours close cleanly without it). */
@Composable
fun DesktopFirstStepsClosingDialog(
    onOpenGuide: () -> Unit,
    onDone: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDone,
        modifier = Modifier.testTag(DesktopTourTags.CLOSING),
        title = { Text(tr(R.string.guide_first_steps)) },
        text = { Text(tr(R.string.first_steps_closing)) },
        confirmButton = {
            Button(onClick = onDone, modifier = Modifier.testTag(DesktopTourTags.CLOSING_DONE)) {
                Text(tr(R.string.done))
            }
        },
        dismissButton = {
            TextButton(onClick = onOpenGuide, modifier = Modifier.testTag(DesktopTourTags.CLOSING_GUIDE)) {
                Text(tr(R.string.first_steps_open_guide))
            }
        },
    )
}

/** One topic in the desktop Guide. */
data class DesktopGuideTopic(
    val id: String,
    val title: String,
    val body: String,
    val showMeStep: (() -> DesktopCoachStep)? = null,
)

fun desktopGuideTopics(): List<DesktopGuideTopic> = listOf(
    DesktopGuideTopic(
        id = "playing",
        title = tr(R.string.guide_topic_playing),
        body = tr(R.string.d_guide_playing_body),
        showMeStep = {
            DesktopCoachStep(
                anchor = DesktopTourAnchor.PLAYER_BAR,
                caption = tr(R.string.d_tour_step_player),
                done = { it.fullPlayerOpen },
                prep = { setFullPlayerOpen(false) },
            )
        },
    ),
    DesktopGuideTopic(
        id = "lyrics",
        title = tr(R.string.guide_topic_lyrics),
        body = tr(R.string.d_guide_lyrics_body),
    ),
    DesktopGuideTopic(
        id = "library",
        title = tr(R.string.guide_topic_library),
        body = tr(R.string.d_guide_library_body),
        showMeStep = {
            DesktopCoachStep(
                anchor = DesktopTourAnchor.SIDEBAR_LIBRARY,
                caption = tr(R.string.d_tour_step_library),
                done = { it.route == Route.Library },
                prep = { setFullPlayerOpen(false) },
            )
        },
    ),
    DesktopGuideTopic(
        id = "looks",
        title = tr(R.string.looks),
        body = tr(R.string.d_guide_looks_body),
        showMeStep = {
            DesktopCoachStep(
                anchor = DesktopTourAnchor.TITLE_THEME,
                caption = tr(R.string.d_tour_step_settings),
                done = { it.route is Route.Settings },
                prep = { setFullPlayerOpen(false) },
            )
        },
    ),
    DesktopGuideTopic(
        id = "sync",
        title = tr(R.string.device_sync),
        body = tr(R.string.d_whats_new_sync_2, desktop.ui.sync.syncPath()),
    ),
    DesktopGuideTopic(
        id = "links",
        title = tr(R.string.d_guide_links_title),
        body = tr(R.string.d_guide_links_body),
    ),
)

fun filterGuideTopics(query: String, topics: List<DesktopGuideTopic> = desktopGuideTopics()): List<DesktopGuideTopic> {
    val q = query.trim()
    if (q.isEmpty()) return topics
    return topics.filter { it.title.contains(q, ignoreCase = true) || it.body.contains(q, ignoreCase = true) }
}

/**
 * Desktop Guide page (B46): searchable topics, "Take First steps again", "What's new",
 * and "Show me how" single-step coach tours.
 */
@Composable
fun DesktopGuideScreen(
    onTakeFirstSteps: () -> Unit,
    onOpenWhatsNew: () -> Unit,
    onShowMe: (DesktopGuideTopic) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shapes = PrismDesktopTheme.shapes
    var query by remember { mutableStateOf("") }
    val allTopics = remember { desktopGuideTopics() }
    val shown = remember(query, allTopics) { filterGuideTopics(query, allTopics) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 22.dp)
            .testTag(DesktopTourTags.GUIDE_SCREEN),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "guide_header") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = tr(R.string.guide),
                    style = MaterialTheme.typography.headlineMedium,
                    color = scheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = tr(R.string.guide_info),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = onTakeFirstSteps,
                        modifier = Modifier.testTag(DesktopTourTags.GUIDE_FIRST_STEPS),
                    ) { Text(tr(R.string.guide_first_steps_again)) }
                    OutlinedButton(
                        onClick = onOpenWhatsNew,
                        modifier = Modifier.testTag(DesktopTourTags.GUIDE_WHATS_NEW),
                    ) { Text(tr(R.string.whats_new)) }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(tr(R.string.guide_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag(DesktopTourTags.GUIDE_SEARCH),
                )
            }
        }

        if (shown.isEmpty()) {
            item(key = "guide_empty") {
                Text(
                    text = tr(R.string.guide_nothing_found),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.testTag(DesktopTourTags.GUIDE_NOTHING),
                )
            }
        } else {
            items(shown, key = { it.id }) { topic ->
                Surface(
                    shape = shapes.card,
                    color = scheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, scheme.outlineVariant, shapes.card)
                        .testTag("${DesktopTourTags.GUIDE_TOPIC}${topic.id}"),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = topic.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = scheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = topic.body,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        if (topic.showMeStep != null) {
                            TextButton(
                                onClick = { onShowMe(topic) },
                                modifier = Modifier.testTag("${DesktopTourTags.GUIDE_SHOW_ME}${topic.id}"),
                            ) {
                                Text(tr(R.string.guide_show_me_how))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Short, plain-worded What's new dialog for Prism Desktop (B46). */
@Composable
fun DesktopWhatsNewDialog(
    version: String = BuildInfo.VERSION,
    onDismiss: () -> Unit,
) {
    val pages = remember(version) {
        listOf(
            tr(R.string.whats_new) to tr(R.string.d_whats_new_intro, version),
            tr(R.string.tv_ambient_screen) to tr(R.string.d_whats_new_ambient),
            tr(R.string.d_guide_links_title) to tr(R.string.d_whats_new_links),
            tr(R.string.blend) to tr(R.string.d_whats_new_blend),
            // Phone/desktop sync (plan-sync.md section Q).
            tr(R.string.tour_sync_title) to tr(R.string.d_whats_new_sync_2, desktop.ui.sync.syncPath()),
        )
    }
    var page by remember { mutableIntStateOf(0) }
    val (title, body) = pages[page]
    val isLast = page == pages.lastIndex

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(DesktopTourTags.WHATS_NEW_DIALOG),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = tr(R.string.of_2, page + 1, pages.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(title)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(body, style = MaterialTheme.typography.bodyMedium)
                if (isLast) {
                    Text(
                        text = tr(R.string.whats_new_in_the_guide),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            if (isLast) {
                Button(onClick = onDismiss, modifier = Modifier.testTag(DesktopTourTags.WHATS_NEW_DONE)) {
                    Text(tr(R.string.done))
                }
            } else {
                Button(onClick = { page++ }, modifier = Modifier.testTag(DesktopTourTags.WHATS_NEW_NEXT)) {
                    Text(tr(R.string.widget_next))
                }
            }
        },
        dismissButton = {
            if (page > 0) {
                TextButton(onClick = { page-- }, modifier = Modifier.testTag(DesktopTourTags.WHATS_NEW_BACK)) {
                    Text(tr(R.string.back))
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(tr(R.string.coach_exit))
                }
            }
        },
    )
}
