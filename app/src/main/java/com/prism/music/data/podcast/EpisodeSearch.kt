package com.prism.music.data.podcast

import com.prism.music.data.model.Episode
import java.text.Normalizer

/**
 * #536: a show's page finds its own episodes by their title and description. Every word typed has to be there, in
 * any order, with case and accents ignored ("interview" finds "Interview with…", "cafe" finds "Café").
 */
object EpisodeSearch {
    /** Matches found before the page stops loading more by itself; "More episodes" asks for this many more. */
    const val AT_ONCE = 20

    private val marks = Regex("\\p{M}+")

    private fun fold(s: String) = marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()

    private fun words(query: String) = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }

    fun matches(e: Episode, query: String): Boolean {
        val words = words(query)
        if (words.isEmpty()) return true
        val text = fold(e.song.title + "\n" + e.description.orEmpty())
        return words.all { it in text }
    }

    fun filter(episodes: List<Episode>, query: String): List<Episode> =
        if (words(query).isEmpty()) episodes else episodes.filter { matches(it, query) }

    /**
     * Loads the show's next pages (from [next], through [page]) until [want] episodes match [query] or there are none
     * left; each page goes to [onPage] as it comes, with the token after it (null at the end). [have]: those loaded.
     */
    suspend fun loadUntilFound(
        have: List<Episode>,
        next: String?,
        query: String,
        want: Int,
        page: suspend (String) -> Pair<List<Episode>, String?>,
        onPage: (List<Episode>, String?) -> Unit,
    ) {
        if (words(query).isEmpty()) return
        var found = have.count { matches(it, query) }
        var token = next
        while (token != null && found < want) {
            val (eps, after) = page(token)
            // A page with nothing on it is the end, whatever token it gave.
            token = after?.takeIf { eps.isNotEmpty() }
            found += eps.count { matches(it, query) }
            onPage(eps, token)
        }
    }
}
