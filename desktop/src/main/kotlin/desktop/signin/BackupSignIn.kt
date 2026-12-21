package desktop.signin

import desktop.data.backup.BackupPart
import desktop.data.backup.PhoneBackup
import java.io.File
import java.io.IOException

/** The sign-in in a phone backup, read with [PhoneBackup] (its manifest and settings only; the database stays packed). */
internal object BackupSignIn {
    /**
     * The sign-in in [file] for [SignInStore.signInFrom], as plain text values; or why not: not a backup, or a backup
     * without the Accounts part (or without a cookie in it).
     */
    fun signInValues(file: File): Result<Map<String, String>> {
        val backup = try {
            PhoneBackup.read(file, withDatabase = false)
        } catch (e: IOException) {
            return Result.failure(IllegalArgumentException(SignInStrings.NOT_A_BACKUP, e))
        }
        backup.use { b ->
            if (BackupPart.ACCOUNTS !in b.parts) return Result.failure(IllegalArgumentException(SignInStrings.NO_SIGN_IN))
            val values = b.settings.mapNotNull { (k, v) ->
                when (v) {
                    is String -> k to v
                    is Int, is Long -> k to v.toString()
                    else -> null
                }
            }.toMap()
            if (values["cookie"].isNullOrBlank()) return Result.failure(IllegalArgumentException(SignInStrings.NO_SIGN_IN))
            return Result.success(values)
        }
    }
}
