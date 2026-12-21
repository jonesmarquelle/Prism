package android.security.keystore

// Desktop stand-ins for the names the shared SpotifyStore's KeystoreBox (the phone's Android Keystore seal) mentions, so
// that file compiles as it is. The desktop never makes a KeystoreBox: its Spotify tokens are sealed for this Windows user
// with the whole prefs file (desktop.services.SealedPrefs, DPAPI) and a plain box (desktop.spotify.DesktopSpotify).

object KeyProperties {
    const val KEY_ALGORITHM_AES = "AES"
    const val PURPOSE_ENCRYPT = 1
    const val PURPOSE_DECRYPT = 2
    const val BLOCK_MODE_GCM = "GCM"
    const val ENCRYPTION_PADDING_NONE = "NoPadding"
}

class KeyGenParameterSpec private constructor() : java.security.spec.AlgorithmParameterSpec {
    class Builder(@Suppress("UNUSED_PARAMETER") alias: String, @Suppress("UNUSED_PARAMETER") purposes: Int) {
        @Suppress("UNUSED_PARAMETER") fun setBlockModes(vararg modes: String) = this
        @Suppress("UNUSED_PARAMETER") fun setEncryptionPaddings(vararg paddings: String) = this
        @Suppress("UNUSED_PARAMETER") fun setKeySize(bits: Int) = this
        fun build(): KeyGenParameterSpec = throw UnsupportedOperationException("no Android Keystore on the desktop")
    }
}
