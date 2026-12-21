package com.prism.music.download

import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.model.Song
import java.util.Calendar
import kotlin.math.exp
import kotlin.math.ln

/*
 * Desktop stand-in: the phone's PlayLikelihood, word for word (app/.../download/SmartDownloads.kt, lines 24-80). On the
 * phone it sits beside the WorkManager worker for Smart downloads, which can't come to the desktop, so the class is
 * copied here rather than shared. Keep it the same as the phone's until the :core move gives it a file of its own.
 */

/**
 * Predicts how likely you are to play a song soon, from your own listening:
 * a small logistic model over recency-weighted plays, how often you finish
 * it (vs skip), whether you liked it, how much you play the artist, whether
 * you tend to play it at this time of day, and — for recommendations — how
 * strongly the songs it was recommended from are favourites.
 * Everything runs on the phone; nothing about your listening leaves it.
 */
class PlayLikelihood(events: List<PlayEventEntity>, songs: Map<String, Song>, private val liked: Set<String>, now: Long = System.currentTimeMillis()) {
    private class Stats(var decayed: Double = 0.0, var completionSum: Double = 0.0, var n: Int = 0, var last: Long = 0, var atThisHour: Int = 0)

    private val bySong = HashMap<String, Stats>()
    private val artistWeight = HashMap<String, Double>()
    private val maxArtist: Double
    private val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    init {
        val cal = Calendar.getInstance()
        for (e in events) {
            val ageDays = (now - e.timestamp) / 86_400_000.0
            val dur = (songs[e.songId]?.durationSec ?: 0) * 1000.0
            val completion = if (dur > 0) (e.playedMs / dur).coerceIn(0.0, 1.0) else 0.7
            // A play only counts as much as it was listened to: a skip barely counts at all.
            val w = exp(-ageDays / 14.0) * ((completion - 0.15) / 0.55).coerceIn(0.05, 1.0)
            val st = bySong.getOrPut(e.songId) { Stats() }
            st.decayed += w
            st.completionSum += completion
            st.n++
            if (e.timestamp > st.last) st.last = e.timestamp
            cal.timeInMillis = e.timestamp
            val h = cal.get(Calendar.HOUR_OF_DAY)
            if (kotlin.math.abs(h - hour).let { minOf(it, 24 - it) } <= 2) st.atThisHour++
            songs[e.songId]?.primaryArtist?.takeIf { it.isNotBlank() }?.let { artistWeight.merge(it.lowercase(), w, Double::plus) }
        }
        maxArtist = artistWeight.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
    }

    /** How much the songs you play most are by this artist, 0..1. */
    fun artistAffinity(song: Song) = (artistWeight[song.primaryArtist.lowercase()] ?: 0.0) / maxArtist

    /** Probability-like score in 0..1. [recommendedFrom] is the seed song's score, for radio picks. */
    fun score(song: Song, recommendedFrom: Double = 0.0, rank: Int = 0): Double {
        val st = bySong[song.id]
        var z = -2.6
        if (st != null) {
            z += 1.5 * ln(1 + st.decayed)
            z += 2.2 * ((st.completionSum / st.n) - 0.55) // finishing it vs skipping it
            z += 0.6 * (st.atThisHour.toDouble() / st.n)
            val idleDays = (System.currentTimeMillis() - st.last) / 86_400_000.0
            if (idleDays > 60) z -= 0.8
        }
        if (song.id in liked) z += 1.1
        z += 1.7 * artistAffinity(song)
        if (recommendedFrom > 0) z += 1.4 * recommendedFrom * (1.0 - (rank / 60.0).coerceAtMost(0.8))
        return 1 / (1 + exp(-z))
    }
}
