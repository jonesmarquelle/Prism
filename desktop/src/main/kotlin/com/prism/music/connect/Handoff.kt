package com.prism.music.connect

/**
 * Desktop stand-in for the phone's `Handoff` (connect/Handoff.kt, Android only): just the constants the shared link
 * code (HandoffPeer, HandoffProtocol) reads. Kept equal to the phone's; `HandoffConstantsTest` checks them against
 * app/src/main/java/com/prism/music/connect/Handoff.kt.
 */
class Handoff private constructor() {
    companion object {
        /** 2 (1.8.0): X25519 + AES-GCM. */
        const val VERSION = 2
        const val PORT = 47321
        /** The sign-in's own settings (as the backup's "Accounts" part): all a phone sends. */
        val SIGN_IN_KEYS = setOf("cookie", "visitor_data", "data_sync_id", "auth_user", "account_name", "account_email", "account_avatar")
    }
}
