package com.prism.music.data.local

import java.text.Normalizer

/**
 * Desktop stand-in for the phone's LocalLossless (Android's media store), so the shared OwnFiles and PlaySourceRule
 * compile as they are: only the file description ([Track], its uri a path here) and [norm], copied word for word.
 * The desktop's files are found by desktop.offline.LocalLibrary.
 */
class LocalLossless {
    data class Track(
        val uri: String,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val mime: String,
        val size: Long,
        /** The file's name ("Song.opus"); only read for your own lossy files ([OwnFiles]). */
        val name: String = "",
        /** When the file last changed (seconds); only for your own lossy files. */
        val modified: Long = 0,
        /** The bitrate read from the file, in kbps; 0 = not known. */
        val tagKbps: Int = 0,
        /** Hz; 0 = not known. */
        val sampleRate: Int = 0,
    ) {
        /** One of your own MP3/AAC/Ogg files (1.8.1, #314), not a lossless one. */
        val lossy: Boolean get() = OwnFiles.isLossyMime(mime)
        val format: String get() = when {
            mime.contains("flac") -> "FLAC"
            mime.contains("wav") -> "WAV"
            mime.contains("aif") -> "AIFF"
            mime.contains("alac") -> "ALAC"
            else -> OwnFiles.formatOf(mime, name) ?: "Lossless"
        }
        val kbps: Int get() = if (durationMs > 0) (size * 8 / durationMs).toInt() else 0
        /** The audio's own bitrate when it's known (a cover picture in the tags would add to [kbps]). */
        val bitrateKbps: Int get() = tagKbps.takeIf { it > 0 } ?: kbps
        /** Lossless sync's key for the file: its uri, or for your own files its uri and when it changed. */
        val key: String get() = if (lossy) OwnFiles.key(uri, modified) else uri
    }

    companion object {
        /** "Mr. Brightside (Remastered 2020) [feat. X]" -> "mr brightside" */
        fun norm(s: String): String = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(BRACKETS, "")
            .replace(VERSION_TAIL, "")
            .replace(FEATURING, "")
            .replace(NOT_WORD, "")
            .replace(SPACES, " ")
            .trim()

        private val BRACKETS = Regex("\\(.*?\\)|\\[.*?]")
        private val VERSION_TAIL = Regex("\\s-\\s.*(remaster|version|edit|mix|live).*")
        private val FEATURING = Regex("\\b(feat|ft|featuring)\\b.*")
        private val NOT_WORD = Regex("[^\\p{L}\\p{N} ]")
        private val SPACES = Regex("\\s+")
    }
}
