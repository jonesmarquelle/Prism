package desktop.data

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Recent searches (the phone's RecentSearches, #477): the last [KEEP] kept, newest first and each once, in the prefs file
 * "search" under the phone's own key "q" (one search a line). Search shows the newest [SHOWN] of them when its box is
 * empty, the rest behind "Show all". While history is paused (Settings → Recommendations & history), nothing searched is
 * kept, and none of the kept ones show ([visible]), as on the phone.
 */
class RecentSearches(private val prefs: SharedPreferences) {
    private val _items = MutableStateFlow(read(prefs))
    /** The kept searches, newest first. */
    val items: StateFlow<List<String>> = _items.asStateFlow()

    /** Keeps [query] as the newest (blank, or while history is [paused]: nothing). */
    fun add(query: String, paused: Boolean = false) {
        val v = query.trim()
        if (v.isBlank() || paused) return
        save(add(_items.value, v))
    }

    /** Takes one away. */
    fun remove(query: String) = save(_items.value.filter { it != query })

    /** Takes every one away. */
    fun clear() = save(emptyList())

    /** What Search shows: none while history is [paused]. */
    fun visible(paused: Boolean): List<String> = if (paused) emptyList() else _items.value

    private fun save(list: List<String>) {
        _items.value = list
        prefs.edit().putString(KEY, list.joinToString("\n")).apply()
    }

    companion object {
        const val KEEP = 30
        const val SHOWN = 12
        /** The phone's prefs file and key (SearchScreen.kt: getSharedPreferences("search").getString("q")). */
        const val PREFS = "search"
        const val KEY = "q"

        /** [query] first, then the others without it, [KEEP] at most (the phone's RecentSearches.add). */
        fun add(list: List<String>, query: String): List<String> = (listOf(query) + list.filter { it != query }).take(KEEP)

        fun read(prefs: SharedPreferences): List<String> = prefs.getString(KEY, "").orEmpty().split("\n").filter { it.isNotBlank() }

        /** Kept in memory only (tests, and a run without a data folder). */
        fun inMemory(): RecentSearches = RecentSearches(android.content.MemoryPrefs())
    }
}
