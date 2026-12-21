package desktop.services

import com.prism.music.data.prefs.AppSettings

/**
 * The kinds of Prism's own notifications, as the phone's channels (data/Notifications.kt) split them. Each is shown
 * only while its switch in Settings is on, the phone's switch for it ([allowedBy]).
 */
enum class NoticeKind {
    /** New music from artists you follow (Release Radar): Settings' "New releases" switch. */
    NEW_RELEASES,
    /** The year's Rewind is ready: the Rewind notification switch. */
    REWIND,
    /** The monthly recap (Replay): its own switch, off unless turned on. */
    RECAP,
    /** A listening milestone (Replay): its own switch, off unless turned on. */
    MILESTONE,
    /** Songs recognized after being offline. */
    RECOGNITION,
    /** A pairing code another device is waiting for. */
    CONNECT,
    /** "Time for a fresh download?" for history imports. */
    IMPORT_REMINDERS,
    ;

    /** Whether [s] lets this kind show: the phone's switch for it (the kinds without one always may). */
    fun allowedBy(s: AppSettings): Boolean = when (this) {
        NEW_RELEASES -> s.releaseNotifications
        REWIND -> s.rewindNotification
        RECAP -> s.behavior.recapNotify
        MILESTONE -> s.behavior.milestoneNotify
        RECOGNITION, CONNECT, IMPORT_REMINDERS -> true
    }
}

/**
 * What other features call to tell the listener something outside Prism's window: a Windows notification under
 * Prism's name and icon (through Prism's tray icon). Replay's milestones and recap, Rewind, new releases and the like
 * call [notify]; it says whether the notification was shown.
 */
fun interface Notifier {
    /**
     * Shows [title] and [text] as a [kind] notification. [link] is where Prism should open when it's clicked (the
     * phone's deep link, e.g. "prism://replay"); [DesktopNotifier.takeLink] hands it to the window. False when it
     * wasn't shown: its switch is off, there's no tray to show it from, or the same one was just shown.
     */
    fun notify(kind: NoticeKind, title: String, text: String, link: String?): Boolean

    fun notify(kind: NoticeKind, title: String, text: String): Boolean = notify(kind, title, text, null)
}

/**
 * The desktop's [Notifier]: checks the kind's switch in [settings], then hands the notification to [show] (the tray's
 * notification; set once the tray is up, null without one). The same notification again within [repeatWindowMs] is
 * left out, as the phone's notification ids replace one with the same instead of stacking them. [now]: the clock.
 */
class DesktopNotifier(
    private val settings: () -> AppSettings,
    private val now: () -> Long = System::currentTimeMillis,
    private val repeatWindowMs: Long = 10 * 60_000L,
) : Notifier {
    /** Shows one notification ([title], [text]) on Windows; the tray sets it. */
    @Volatile var show: ((title: String, text: String) -> Unit)? = null

    private val lastShown = HashMap<String, Long>()
    private var link: Pair<String, Long>? = null

    override fun notify(kind: NoticeKind, title: String, text: String, link: String?): Boolean {
        if (!kind.allowedBy(settings())) return false
        val sink = show ?: return false
        val key = "$kind|$title|$text"
        val t = now()
        synchronized(this) {
            val before = lastShown[key]
            if (before != null && t - before in 0 until repeatWindowMs) return false
            lastShown[key] = t
            if (lastShown.size > 64) lastShown.entries.removeAll { t - it.value >= repeatWindowMs }
            this.link = link?.let { it to t }
        }
        return runCatching { sink(title, text) }.isSuccess
    }

    /**
     * The link of the notification shown last, if it was shown within [withinMs] (a click on a Windows notification
     * reaches Prism as a click on its tray icon), taken once.
     */
    @Synchronized
    fun takeLink(withinMs: Long = 5 * 60_000L): String? {
        val (l, at) = link ?: return null
        link = null
        return l.takeIf { now() - at in 0 until withinMs }
    }
}

/**
 * Where the phone's deep link [link] opens in the desktop's window: Replay for the recap, milestones and Rewind, Home for
 * new releases, Accounts & sharing for imports; null for a link the desktop has no page for (Prism just comes forward).
 */
fun routeOf(link: String): desktop.ui.state.Route? = when (link.substringAfter("prism://").substringBefore('?').substringBefore('/')) {
    "replay", "rewind", "recap" -> desktop.ui.state.Route.Replay
    "releases" -> desktop.ui.state.Route.Home
    "bring" -> desktop.ui.state.Route.Settings(desktop.ui.settings.SettingsPage.ACCOUNTS_SHARING.key)
    else -> null
}

/** Which notification a Replay notice is, by where it opens: a year's Rewind, a month's recap, else a milestone. */
fun replayNoticeKind(link: String): NoticeKind = when {
    link.startsWith("prism://rewind/") -> NoticeKind.REWIND
    link.startsWith("prism://recap/") -> NoticeKind.RECAP
    else -> NoticeKind.MILESTONE
}

/** Replay's notices (desktop.replay) as Windows notifications through [notifier], each under its own switch. */
fun replayNotices(notifier: Notifier) = desktop.replay.ReplayNotices { title, text, link ->
    notifier.notify(replayNoticeKind(link), title, text, link)
}
