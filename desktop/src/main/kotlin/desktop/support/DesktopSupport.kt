package desktop.support

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.support.SupportAsks
import com.prism.music.ui.support.SupportMarks
import com.prism.music.ui.support.Supporters
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Supporting Prism on the desktop (milestone 4, B48), with the phone's own rules ([SupportAsks], shared as it is): every
 * ask shows once, has a clear no and never comes back; none in the first week after Prism first ran here
 * ([android.content.pm.PackageManager]), none on a day another one showed, none with "I've supported Prism" on, and
 * the Home card only once this computer's own listening passes [SupportAsks.HOURS] hours. Nothing is paid for: a tap
 * opens Ko-fi in the browser ([openKofi]); Prism never contacts it. The marks are the phone's ([SupportMarks], the
 * "support" prefs file in the data folder's prefs).
 *
 * The phone's third ask, a line on a release's last What's new card, waits for the desktop's What's new.
 */
class DesktopSupport(
    val marks: SupportMarks,
    /** This computer's own listening, all time (its plays; histories brought in aren't counted, as on the phone). */
    private val listenedMs: suspend () -> Long,
    /** Opens Ko-fi in the browser (only on a click). */
    val openKofi: () -> Unit = { openInBrowser(SupportAsks.KOFI_URL) },
) {
    /** The listening behind the Home card (asked off the screen's thread). */
    suspend fun listened(): Long = withContext(Dispatchers.IO) { runCatching { listenedMs() }.getOrDefault(0L) }

    /** Whether [ask] may show now for [s] (the shared [SupportAsks.due] with this computer's marks and clock). */
    fun due(ask: SupportAsks.Ask, s: AppSettings, listened: Long = 0L): Boolean =
        SupportAsks.due(ask, marks.state(s.onboarded, s.behavior.supported, listened, otherHomeOffer = false))

    /** Whether the Home card is over for good or still in the quiet days: then nothing is asked of the database. */
    fun homeQuiet(s: AppSettings): Boolean =
        s.behavior.supported || !s.onboarded || SupportAsks.HOME.key in marks.shown() ||
            marks.now() - marks.installedAt() < SupportAsks.QUIET_DAYS * DAY_MS

    companion object {
        private const val DAY_MS = 86_400_000L

        /** The list shipped with this build (the phone's `assets/supporters.json`, packed read only). */
        fun supporters(): Supporters = Supporters.read(android.content.Context())

        fun openInBrowser(url: String) {
            runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }
        }
    }
}

/** The support asks for the screens below (null: none are shown, as in tests that don't set one). */
val LocalSupport = staticCompositionLocalOf<DesktopSupport?> { null }

/** Test tags of the asks (the phone's names). */
object SupportTags {
    const val HOME_CARD = "support:home"
    const val HOME_KOFI = "support:home:kofi"
    const val HOME_NO = "support:home:no"
    const val STORY_LINE = "support:story"
}

/**
 * The 100-hour card on Home (the phone's SupportHomeCard): once this computer's listening passes [SupportAsks.HOURS]
 * hours and the rules say so. "Support on Ko-fi" and "Don't show again" each end it for good; seen and not answered, it
 * stays, and is the only ask on the days it shows.
 */
@Composable
fun SupportHomeCard(s: AppSettings, modifier: Modifier = Modifier) {
    val support = LocalSupport.current ?: return
    var ended by remember { mutableStateOf(false) }
    val quiet = ended || remember(s.behavior.supported, s.onboarded) { support.homeQuiet(s) }
    val listened by produceState<Long?>(null, quiet) { value = if (quiet) null else support.listened() }
    val ms = listened ?: return
    if (quiet) return
    val due = remember(ms, s.behavior.supported) { support.due(SupportAsks.HOME, s, ms) }
    if (!due) return
    LaunchedEffect(Unit) { support.marks.stamp(SupportAsks.HOME) }
    val end = { support.marks.end(SupportAsks.HOME); ended = true }
    Column(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .testTag(SupportTags.HOME_CARD).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(PrismIcons.named("Heart"), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(tr(R.string.support_hours_title), style = MaterialTheme.typography.titleSmall)
                Text(tr(R.string.support_hours_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = end, modifier = Modifier.testTag(SupportTags.HOME_NO)) { Text(tr(R.string.don_t_show_again)) }
            TextButton(onClick = { end(); support.openKofi() }, modifier = Modifier.testTag(SupportTags.HOME_KOFI)) { Text(tr(R.string.support_on_kofi)) }
        }
    }
}

/**
 * The quiet line under the last slide of a Replay ([rewind] false) or the year's Rewind (the phone's SupportStoryLine):
 * once for each, marked as shown when the slide is reached (this is drawn only then).
 */
@Composable
fun SupportStoryLine(rewind: Boolean, s: AppSettings, modifier: Modifier = Modifier) {
    val support = LocalSupport.current ?: return
    val ask = if (rewind) SupportAsks.REWIND else SupportAsks.REPLAY
    val due = remember { support.due(ask, s) }
    if (!due) return
    LaunchedEffect(Unit) { support.marks.end(ask) }
    Column(modifier.fillMaxWidth().testTag(SupportTags.STORY_LINE), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(tr(R.string.support_made_by_one_person), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        TextButton(onClick = support.openKofi) { Text(tr(R.string.support_prism), color = Color.White) }
    }
}
