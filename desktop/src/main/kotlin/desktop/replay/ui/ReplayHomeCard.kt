package desktop.replay.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.data.RewindCalendar
import com.prism.music.data.db.mergeUploads
import com.prism.music.data.prefs.ReplayGraph
import com.prism.music.ui.screens.RecapHomeCard
import com.prism.music.ui.screens.ReplayCard
import com.prism.music.ui.screens.ReplayCardData
import com.prism.music.ui.screens.ReplayCardStyle
import com.prism.music.ui.screens.listenTotal
import com.prism.music.ui.screens.rememberRecapCard
import com.prism.music.ui.screens.replayCardBars
import com.prism.music.ui.screens.yearFraction
import com.prism.music.ui.theme.LocalContainer
import desktop.replay.Replay
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.YearMonth

/** The year so far, as Home's Replay card reads it (the phone's loadYearSoFar). */
internal class YearSoFar(val year: Int, val ms: Long, val bars: List<Long>, val song: String?, val songArtist: String?, val artist: String?, val cover: String?)

internal suspend fun loadYearSoFar(replay: Replay, graph: ReplayGraph): YearSoFar = withContext(Dispatchers.IO) {
    val now = replay.now()
    val year = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).year
    val start = RewindCalendar.bounds(year).first
    val s = replay.stats
    val song = s.topSongs(start, now, 20).mergeUploads().firstOrNull()
    val artist = s.topArtists(start, now, 1).firstOrNull()
    YearSoFar(year, s.totalMs(start, now), replayCardBars(s, graph, now), song?.title, song?.artistName, artist?.artistName, song?.thumbnail)
}

/** Tags for tests. */
object ReplayHomeTags {
    const val CARD = "home_replay"
    const val YEAR = "home_replay_year"
}

/**
 * Home's Replay section (Customize Home's "Replay teaser"): the phone's Replay card in the look picked under Home &
 * library → Replay card, the year so far with its graph; in December, once this year's Rewind is open, worded for
 * Rewind and opening its story. Below it, last month's recap for a month's first week (the phone's own card). Nothing
 * until a minute has been listened this year, as on the phone. A click opens Replay.
 */
@Composable
fun ReplayHomeSection(replay: Replay, onNavigate: (Route) -> Unit, modifier: Modifier = Modifier) {
    val settings = PrismDesktopTheme.settings
    val graph = settings.view.replayGraph
    val soFar by produceState<YearSoFar?>(null, replay, graph) { value = runCatching { loadYearSoFar(replay, graph) }.getOrNull() }
    CompositionLocalProvider(LocalContainer provides replay.container) {
        Column(modifier.widthIn(max = 920.dp).testTag(ReplayHomeTags.CARD)) {
            val y = soFar
            if (y != null && y.ms >= 60_000) {
                val now = replay.now()
                val rewind = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).monthValue == 12 && replay.isOpen(y.year, now)
                val look = ReplayCardStyle.entries.firstOrNull { it.name == settings.replayCard } ?: ReplayCardStyle.WASH
                val art = y.cover?.takeIf { look == ReplayCardStyle.COVER }?.let { coil3.compose.rememberAsyncImagePainter(it) }
                ReplayCard(
                    look,
                    ReplayCardData(y.year, listenTotal(y.ms).full, y.bars, y.song, y.songArtist, y.artist, yearFraction(now), 0, graph, rewind = rewind),
                    art,
                    Modifier.testTag(ReplayHomeTags.YEAR),
                ) {
                    if (rewind) replay.storyRequests.value = "y${y.year}"
                    onNavigate(Route.Replay)
                }
            }
            // Last month's recap, for a month's first week (closed for its month with ×).
            val recap = rememberRecapCard(wanted = true, now = replay::now)
            recap.card?.let { card ->
                RecapHomeCard(card, onOpen = {
                    replay.storyRequests.value = recapKey(card.month)
                    onNavigate(Route.Replay)
                }, onDismiss = { recap.dismiss() })
            }
        }
    }
}

/** A month's stretch key ("m2026-10" for November: months count from 0, as Period keeps them). */
internal fun recapKey(month: YearMonth) = "m${month.year}-${month.monthValue - 1}"
