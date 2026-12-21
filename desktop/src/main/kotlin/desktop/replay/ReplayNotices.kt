package desktop.replay

import android.content.SharedPreferences
import com.prism.music.R
import com.prism.music.data.RecapCalendar
import com.prism.music.data.Recaps
import com.prism.music.data.RewindCalendar
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.YearMonth
import java.time.ZoneId

/**
 * Where Replay's three notices go (Rewind is ready, last month's recap, a new milestone): a Windows notification once
 * the desktop has them (F5, built in parallel). [None] shows nothing. [link] is the phone's deep link ("prism://replay",
 * "prism://rewind/2026", "prism://recap/2026-11"), for opening Replay at the right place when the notice is clicked
 * ([ReplayLinks.periodOf]).
 */
fun interface ReplayNotices {
    fun post(title: String, text: String, link: String)

    companion object {
        val None = ReplayNotices { _, _, _ -> }
    }
}

/** What a notice's link opens on Replay: a year's Rewind, a month's recap story, or Replay itself (null). */
object ReplayLinks {
    fun rewind(year: Int) = "prism://rewind/$year"
    const val REPLAY = "prism://replay"

    /** The period ([com.prism.music.ui.screens.Period.key]) [link] opens with its story, or null for Replay's own page. */
    fun periodOf(link: String): String? = when {
        link.startsWith("prism://rewind/") -> link.removePrefix("prism://rewind/").toIntOrNull()?.let { "y$it" }
        link.startsWith("prism://recap/") -> runCatching { YearMonth.parse(link.removePrefix("prism://recap/")) }.getOrNull()
            ?.let { "m${it.year}-${it.monthValue - 1}" }
        else -> null
    }
}

/**
 * Replay's notices on the desktop, the phone's rules on its own clock while Prism runs (the phone lines them up with
 * WorkManager; a computer only tells while Prism is open, in the window or the tray):
 * - "Your Rewind is ready": from 1 December 10:00, once a year, only with the setting on and a year worth a story
 *   ([Replay.tellsRewind]);
 * - last month's recap: from the 1st at 10:00 (the 2nd in December) while that month's recap is still on Home (its first
 *   week), only with the setting on and a month worth a recap ([Recaps.tells]);
 * - milestones: after a play is saved ([onPlaySaved]), through the phone's MilestoneWatch, which decides and words them.
 * What has been told is kept in [prefs], so a restart doesn't tell it twice.
 */
class ReplayNoticeClock(
    private val replay: Replay,
    private val settings: () -> AppSettings,
    private val notices: ReplayNotices,
    private val prefs: SharedPreferences,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** Looks now: tells whatever is due. Returns what it told (tests). */
    suspend fun check(now: Long = replay.now()): List<String> {
        val told = ArrayList<String>()
        val z = zone()
        val s = settings()
        // Rewind: from 1 December 10:00 of this year.
        val year = RewindCalendar.yearOf(now, z)
        if (now >= RewindCalendar.noticeAt(year, z)) {
            val toldYear = prefs.getLong(TOLD_REWIND, 0L).toInt()
            if (s.rewindNotification && toldYear < year) {
                val (from, to) = RewindCalendar.bounds(year, z)
                val ms = runCatching { replay.stats.totalMs(from, minOf(to, now)) }.getOrDefault(0L)
                if (Replay.tellsRewind(year, true, toldYear, ms)) {
                    prefs.edit().putLong(TOLD_REWIND, year.toLong()).apply()
                    notices.post(tr(R.string.your_rewind_is_ready_2, year), tr(R.string.d_rewind_ready_text), ReplayLinks.rewind(year))
                    told += ReplayLinks.rewind(year)
                }
            }
        }
        // Last month's recap, while its card is on Home.
        val month = RecapCalendar.cardMonth(now, z)
        if (month != null && now >= RecapCalendar.noticeAt(month, z)) {
            val toldMonth = prefs.getString(TOLD_RECAP, null)?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
            if (s.behavior.recapNotify && (toldMonth == null || month > toldMonth)) {
                val has = runCatching { replay.container.recaps.of(month, z) }.getOrNull() != null
                if (Recaps.tells(month, on = true, toldMonth = toldMonth, hasRecap = has)) {
                    prefs.edit().putString(TOLD_RECAP, month.toString()).apply()
                    notices.post(tr(R.string.recap_ready_title, RecapCalendar.name(month)), tr(R.string.recap_ready_text), Recaps.link(month))
                    told += Recaps.link(month)
                }
            }
        }
        return told
    }

    /** A play was saved: the milestone notice looks (at most every half hour, only while it is on: MilestoneWatch's rules). */
    fun onPlaySaved(now: Long = replay.now()) {
        replay.milestones?.afterPlay(now)
    }

    /** Looks at start and then each minute, until [scope] ends. */
    fun start(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        while (isActive) {
            runCatching { check() }.onFailure { System.err.println("replay: notices: $it") }
            delay(60_000)
        }
    }

    companion object {
        private const val TOLD_REWIND = "told_rewind_year"
        private const val TOLD_RECAP = "told_recap_month"
    }
}
