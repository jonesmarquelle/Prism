package com.prism.music

import com.prism.music.data.model.Episode
import com.prism.music.data.model.Song
import com.prism.music.data.podcast.EpisodeSearch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #536: a show's page finds its own episodes by title and description, loading the show's next pages as it needs
 * them. A made-up show of 1000 episodes, 20 to a page as YouTube sends them; every 50th is an interview.
 */
class EpisodeSearchTest {
    private fun episode(n: Int) = Episode(
        Song(id = "ep$n", title = if (n % 50 == 0) "Episode $n: an Interview with a guest" else "Episode $n", artists = emptyList()),
        date = null,
        description = if (n == 333) "We talk about the café on the corner" else "Notes for episode $n",
    )

    private val show = (1..1000).map { episode(it) }

    /** Page k (from "page:k") and the token after it. */
    private suspend fun page(token: String): Pair<List<Episode>, String?> {
        val k = token.removePrefix("page:").toInt()
        val eps = show.drop(k * 20).take(20)
        return eps to (if ((k + 1) * 20 < show.size) "page:${k + 1}" else null)
    }

    @Test fun findsByTitleWhateverTheCase() {
        val found = EpisodeSearch.filter(show, "interview")
        assertEquals(20, found.size)
        assertTrue(found.all { it.song.title.contains("Interview") })
    }

    @Test fun findsByDescriptionAndIgnoresAccents() {
        assertEquals(listOf("ep333"), EpisodeSearch.filter(show, "cafe corner").map { it.song.id })
    }

    @Test fun everyWordHasToBeThere() {
        assertEquals(listOf("ep100"), EpisodeSearch.filter(show, "interview episode 100:").map { it.song.id })
        assertTrue(EpisodeSearch.filter(show, "interview banana").isEmpty())
    }

    @Test fun anEmptySearchShowsThemAll() {
        assertEquals(1000, EpisodeSearch.filter(show, "  ").size)
    }

    @Test fun loadsMorePagesUntilEnoughAreFound() = runBlocking {
        val loaded = show.take(20).toMutableList()
        var next: String? = "page:1"
        var asked = 0
        EpisodeSearch.loadUntilFound(loaded.toList(), next, "interview", want = 5, page = { asked++; page(it) }) { eps, nxt ->
            loaded += eps; next = nxt
        }
        // Interviews at 50, 100, 150, 200, 250: page 12 (episodes 241-260) brings the fifth.
        assertEquals(5, EpisodeSearch.filter(loaded, "interview").size)
        assertEquals(12, asked)
        assertEquals("page:13", next)
    }

    @Test fun loadsToTheEndWhenThereAreFewer() = runBlocking {
        val loaded = show.take(20).toMutableList()
        var next: String? = "page:1"
        EpisodeSearch.loadUntilFound(loaded.toList(), next, "interview", want = EpisodeSearch.AT_ONCE + 5, page = { page(it) }) { eps, nxt ->
            loaded += eps; next = nxt
        }
        assertEquals(1000, loaded.size)
        assertEquals(null, next)
        assertEquals(20, EpisodeSearch.filter(loaded, "interview").size)
    }

    @Test fun noSearchLoadsNothing() = runBlocking {
        var asked = 0
        EpisodeSearch.loadUntilFound(show.take(20), "page:1", "", want = 20, page = { asked++; page(it) }) { _, _ -> }
        assertEquals(0, asked)
    }

    @Test fun bothKindsOfShowPageHaveTheField() {
        val source = File("src/main/java/com/prism/music/ui/screens/PodcastsScreen.kt").readText()
        assertEquals(2, Regex("tr\\(R\\.string\\.search_this_show_s_episodes\\)").findAll(source).count())
        assertEquals(2, Regex("EpisodeSearch\\.filter\\(episodes, query\\)").findAll(source).count())
    }
}
