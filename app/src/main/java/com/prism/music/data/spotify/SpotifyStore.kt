package com.prism.music.data.spotify

import android.content.SharedPreferences
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 1.8.7.6: whether Prism is signed in to Spotify with the web-player session now ([SpotifyStore.sessionIn]), for what
 * shows only then ("Spotify's canvas first" in Canvas's sheet, its search line). Kept by the app container from the
 * connection's own file ([watch]), so nothing is built or unsealed for it. Holds a yes or no, nothing about the account.
 */
object SpotifySessionNow {
    private val _on = kotlinx.coroutines.flow.MutableStateFlow(false)
    val on: kotlinx.coroutines.flow.StateFlow<Boolean> = _on
    /** Held here: SharedPreferences keeps its listeners weakly. */
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    @Synchronized
    fun watch(auth: SharedPreferences) {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { p, _ -> _on.value = SpotifyStore.sessionIn(p) }
        listener = l
        auth.registerOnSharedPreferenceChangeListener(l)
        _on.value = SpotifyStore.sessionIn(auth)
    }
}

/** Seals text before it's written to the phone and opens it again ([KeystoreBox]; the tests use a plain one). */
interface TokenBox {
    fun seal(plain: String): String
    /** Null when it can't be opened (the key is gone: Android's backup restored the file onto another phone). */
    fun open(sealed: String): String?
}

/**
 * AES-GCM under a key that lives in the Android Keystore ([ALIAS]): the key never leaves the phone's secure hardware (or
 * its keystore daemon), so the sealed tokens in shared_prefs are useless anywhere else, a copied file included.
 */
class KeystoreBox(
    /** The key's name: Spotify's tokens by default; Discord's sign-in has its own ([DISCORD_ALIAS]), so one forgets alone. */
    private val alias: String = ALIAS,
) : TokenBox {
    // One at a time: making a key under a name that exists replaces it, so two first seals at once could leave a token
    // sealed with a key that's gone (review of I368).
    private fun key(): SecretKey = synchronized(KEY_LOCK) { keyLocked() }

    private fun keyLocked(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                alias, android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
            ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build(),
        )
        return gen.generateKey()
    }

    override fun seal(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return java.util.Base64.getEncoder().encodeToString(out)
    }

    override fun open(sealed: String): String? = runCatching {
        val all = java.util.Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, IV)) }
        String(cipher.doFinal(all, IV, all.size - IV), Charsets.UTF_8)
    }.getOrNull()

    /** The key goes with the tokens (Disconnect). */
    fun forget() = runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias) }

    companion object {
        const val ALIAS = "prism_spotify_tokens"
        private val KEY_LOCK = Any()

        /** 1.9.0 (I368): the Discord sign-in, sealed the same way under a key of its own. */
        const val DISCORD_ALIAS = "prism_discord_token"
        private const val IV = 12
    }
}

/**
 * The Spotify connection kept on the phone. Two files:
 * - [AUTH_PREFS] ("spotify_auth"): the tokens, sealed by [box], and the account's id and name. Never in Prism's
 *   backups (Backup's PREFS_PARTS: null), never in Android's.
 * - [PREFS] ("spotify"): the Client ID the listener pasted, the features' switches and their sync state. No secret in
 *   it: a Client ID is public in PKCE. In backups with "Accounts", so a restored phone only needs Reconnect.
 */
class SpotifyStore(private val auth: SharedPreferences, val prefs: SharedPreferences, private val box: TokenBox) {
    var clientId: String
        get() = prefs.getString(CLIENT_ID, "").orEmpty()
        set(v) { prefs.edit().putString(CLIENT_ID, v.trim()).apply() }

    fun tokens(): SpotifyTokens? {
        val access = auth.getString(ACCESS, null)?.let(box::open) ?: return null
        val refresh = auth.getString(REFRESH, null)?.let(box::open)
        return SpotifyTokens(access, refresh, auth.getLong(EXPIRES, 0), auth.getString(SCOPE, "").orEmpty())
    }

    fun saveTokens(t: SpotifyTokens) {
        auth.edit().putString(ACCESS, box.seal(t.access)).apply {
            if (t.refresh != null) putString(REFRESH, box.seal(t.refresh))
        }.putLong(EXPIRES, t.expiresAt).putString(SCOPE, t.scope).putBoolean(REVOKED, false).commit()
    }

    var userId: String?
        get() = auth.getString(USER_ID, null)
        set(v) { auth.edit().putString(USER_ID, v).apply() }
    var userName: String?
        get() = auth.getString(USER_NAME, null)
        set(v) { auth.edit().putString(USER_NAME, v).apply() }

    /** Spotify took the access back (the refresh token was refused): the page offers Reconnect. */
    var revoked: Boolean
        get() = auth.getBoolean(REVOKED, false)
        set(v) { auth.edit().putBoolean(REVOKED, v).apply() }

    val connected: Boolean get() = connectedIn(auth)

    // The web-player sign-in (1.8.7.5). Kept beside the own-key tokens, in the same file that no backup carries.

    /** The listener signed in on Spotify's page and a token came for them. False again after [wipe] or [clearSession]. */
    val sessionOn: Boolean get() = auth.getBoolean(S_ON, false)

    /** Spotify answered for nobody (signed out there, or the password changed): the card offers "Sign in again". */
    var sessionEnded: Boolean
        get() = auth.getBoolean(S_ENDED, false)
        set(v) { auth.edit().putBoolean(S_ENDED, v).apply() }

    fun sessionToken(): SessionToken? {
        val access = auth.getString(S_ACCESS, null)?.let(box::open) ?: return null
        return SessionToken(access, auth.getLong(S_EXPIRES, 0))
    }

    fun saveSession(t: SessionToken) {
        auth.edit().putString(S_ACCESS, box.seal(t.access)).putLong(S_EXPIRES, t.expiresAt)
            .putBoolean(S_ON, true).putBoolean(S_ENDED, false).commit()
    }

    /** The session's token and marks go; the own-key tokens, if any, stay. */
    fun clearSession() { auth.edit().remove(S_ACCESS).remove(S_EXPIRES).remove(S_ON).remove(S_ENDED).commit() }

    /** Only the tokens and the account go (a sign-in that didn't finish): the switches and the Client ID stay. */
    fun clearTokens() { auth.edit().clear().commit() }

    /** Everything about the connection goes; the Client ID only when [clientIdToo]. */
    fun wipe(clientIdToo: Boolean) {
        auth.edit().clear().commit()
        val keep = if (clientIdToo) null else clientId
        prefs.edit().clear().apply { keep?.takeIf { it.isNotBlank() }?.let { putString(CLIENT_ID, it) } }.commit()
        (box as? KeystoreBox)?.forget()
    }

    companion object {
        const val AUTH_PREFS = "spotify_auth"
        const val PREFS = "spotify"
        private const val CLIENT_ID = "client_id"
        private const val ACCESS = "access"
        private const val REFRESH = "refresh"
        private const val EXPIRES = "expires_at"
        private const val SCOPE = "scope"
        private const val USER_ID = "user_id"
        private const val USER_NAME = "user_name"
        private const val REVOKED = "revoked"
        private const val S_ACCESS = "session_access"
        private const val S_EXPIRES = "session_expires_at"
        private const val S_ON = "session_on"
        private const val S_ENDED = "session_ended"

        /** Connected, read from [auth] ([AUTH_PREFS]) alone: nothing is unsealed, no keystore is touched. */
        fun connectedIn(auth: SharedPreferences): Boolean =
            (auth.contains(ACCESS) && !auth.getBoolean(REVOKED, false)) || (auth.getBoolean(S_ON, false) && !auth.getBoolean(S_ENDED, false))

        /**
         * Signed in with the web-player session, and Spotify hasn't ended it, read from [auth] alone (1.8.7.6: what
         * "Spotify's canvas first" needs; the listener's own developer app can't ask for a canvas).
         */
        fun sessionIn(auth: SharedPreferences): Boolean = auth.getBoolean(S_ON, false) && !auth.getBoolean(S_ENDED, false)
    }
}
