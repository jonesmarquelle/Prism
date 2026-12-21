package com.prism.music.data.mirror

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * A Prism playlist and its mirror, with what both had at the last sync (the base each side's edits are found against).
 * [baseKnown] false: linked to a mirror another device made, before the first merge.
 */
@Serializable
data class MirrorLink(
    val prismId: String,
    val mirrorId: String,
    val title: String,
    val description: String,
    val songs: List<String>,
    val linkedAt: Long = 0,
    val baseKnown: Boolean = true,
    /**
     * Prism's songs YouTube wouldn't take into the mirror, and when: they stay in Prism, out of the comparison, and are
     * sent again after a wait that grows with each refusal ([Refusal.due]), so none is refused for good.
     */
    val refusals: Map<String, Refusal> = emptyMap(),
)

/** A song YouTube wouldn't take into a mirror: the last time ([at]) and how many times in a row. */
@Serializable
data class Refusal(val at: Long, val times: Int = 1) {
    /** When it's sent again: an hour after the first refusal, twice as long after each next one, at most a week. */
    fun due(): Long = at + minOf(PlaylistMirror.MAKE_BACKOFF_MS shl (times - 1).coerceIn(0, 8), REFUSAL_MAX_MS)

    companion object {
        const val REFUSAL_MAX_MS = 7L * 24 * 60 * 60_000
    }
}

/** One account's mirrors. */
@Serializable
data class AccountMirrors(
    val links: List<MirrorLink> = emptyList(),
    /** Prism playlists whose mirror went (deleted on YouTube, or its marker taken out): never mirrored again. */
    val released: Set<String> = emptySet(),
    /** Mirrors whose Prism playlist was deleted here, mirror id -> Prism playlist id: deleted at the next sync. */
    val deleting: Map<String, String> = emptyMap(),
    /** When each mirror in [deleting] was made (or linked): one YouTube doesn't show yet isn't taken for gone. */
    val deletingMade: Map<String, Long> = emptyMap(),
    /** Prism playlists whose mirror couldn't be made, and when: tried again after a while, not at every sync. */
    val backoff: Map<String, Long> = emptyMap(),
)

@Serializable
private data class MirrorFile(val accounts: Map<String, AccountMirrors> = emptyMap())

/**
 * The links, per account (`playlist-mirrors.json` in the library folder), written whole through a temporary file. An
 * account is known only by a hash of its ids ([accountKeyOf]): nothing in the file names it.
 */
class MirrorStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private var data: MirrorFile = read()

    @Synchronized fun get(account: String): AccountMirrors = data.accounts[account] ?: AccountMirrors()

    @Synchronized fun update(account: String, f: (AccountMirrors) -> AccountMirrors) {
        val next = f(get(account))
        data = data.copy(accounts = data.accounts + (account to next))
        write()
    }

    /** Changes every account's mirrors at once (a Prism playlist deleted: its mirror goes in each). */
    @Synchronized fun updateAll(f: (AccountMirrors) -> AccountMirrors) {
        val next = data.accounts.mapValues { (_, a) -> f(a) }
        if (next == data.accounts) return
        data = data.copy(accounts = next)
        write()
    }

    private fun read(): MirrorFile = runCatching {
        if (file.isFile) json.decodeFromString(MirrorFile.serializer(), file.readText()) else MirrorFile()
    }.getOrElse { MirrorFile() }

    private fun write() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(MirrorFile.serializer(), data))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    companion object {
        const val FILE = "playlist-mirrors.json"

        /**
         * The account's key: a hash of its channel (data sync id), else its email; null when neither is known (nothing is
         * mirrored then). The same account gives the same key on the phone and the desktop.
         */
        fun accountKeyOf(dataSyncId: String, email: String): String? {
            val id = dataSyncId.trim().takeUnless { it.isBlank() || it == "||" } ?: email.trim().lowercase().ifBlank { return null }
            val hash = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            return hash.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
