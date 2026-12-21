package com.prism.music.sync

import com.prism.music.R

/** Sync's failures in the listener's words (strings in all of Prism's languages), shared by the phone and the desktop. */
object SyncWords {
    /** The string for [reason]: it follows "Couldn't sync: " in Settings → Sync and the desktop's first-sync line. */
    fun reasonId(reason: SyncFailure): Int = when (reason) {
        SyncFailure.UNREACHABLE -> R.string.sync_failed_unreachable
        SyncFailure.NOT_PAIRED -> R.string.sync_failed_not_paired
        SyncFailure.NEWER_PRISM -> R.string.sync_failed_newer
        SyncFailure.OLDER_PRISM -> R.string.sync_failed_older
        SyncFailure.DATA -> R.string.sync_failed_data
        SyncFailure.OTHER -> R.string.sync_failed_other
        SyncFailure.STUCK -> R.string.sync_failed_stuck
        SyncFailure.TIMEOUT -> R.string.sync_failed_still_syncing
        SyncFailure.FULL -> R.string.sync_failed_full
        SyncFailure.MASS -> R.string.sync_held_mass
        SyncFailure.NEWER_ITEMS -> R.string.sync_held_newer
        SyncFailure.TOO_BIG -> R.string.sync_held_too_big
        SyncFailure.ACCOUNT_PENDING -> R.string.sync_failed_account_pending
    }
}
