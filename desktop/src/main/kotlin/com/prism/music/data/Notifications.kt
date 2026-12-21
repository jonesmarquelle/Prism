package com.prism.music.data

import android.content.Context

/**
 * Desktop stand-in for the phone's Notifications, as far as the shared Replay code names it (MilestoneWatch's and the
 * monthly recap's notices). The desktop builds those two with its own notice hook instead (desktop.replay.ReplayNotices),
 * so nothing reaches [post] on the desktop; it hands what it gets to [sink] all the same, quiet unless one is set.
 */
object Notifications {
    const val REPLAY_NEWS = "replay_news"

    /** Where a notice goes: (title, text, link). Quiet by default. */
    @Volatile var sink: (String, String, String?) -> Unit = { _, _, _ -> }

    @Suppress("UNUSED_PARAMETER")
    fun post(context: Context, channel: String, id: Int, title: String, text: String, link: String?) = sink(title, text, link)
}
