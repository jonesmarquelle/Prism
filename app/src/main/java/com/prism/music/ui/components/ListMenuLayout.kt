package com.prism.music.ui.components

import com.prism.music.data.prefs.MenuAction
import com.prism.music.data.prefs.PlayerParts

/** One row or tile of a list's song menu; [action] is the player's menu action it is the same as, null when only lists have it. */
internal class ListMenuSlot<T>(val action: MenuAction?, val item: T)

/** The song menu in a list, laid out: the tile row, the two groups, and what "Edit this menu" folded under "More". */
internal class ListMenu<T>(val tiles: List<T>, val go: List<T>, val more: List<T>, val folded: List<T>)

/** The player's menu was edited (1.8.0): a fold, or other quick tiles. Until then a list's menu is exactly as it always was. */
internal fun PlayerParts.menuEdited(): Boolean = menuHidden.isNotEmpty() || menuTiles != MenuAction.DEFAULT_TILES

/**
 * I166 (#710): the player's "Edit this menu" also shapes the song menu in lists.
 *  - Not edited: [quick], [go] and [more] come back as they are.
 *  - The quick tiles, when picked: the shared actions the player's tiles name, in that order, then the actions only
 *    lists have (Play next, Add to queue) up to four. A shared one that was a tile and isn't any more (Radio, Download)
 *    becomes the first rows of [go], so nothing is lost; so does a list-only tile pushed out by the four.
 *  - Folded actions (the player's own "More") leave their group and wait, in the player's order, behind one "More" row.
 *  - Actions only lists have, and every shared action's place within its group, stay where they were: they come after
 *    the shared ones that moved up.
 * Actions only the player has (Sleep, Speed...) aren't in a list, so they're simply not found here.
 */
internal fun <T> PlayerParts.listMenu(quick: List<ListMenuSlot<T>>, go: List<ListMenuSlot<T>>, more: List<ListMenuSlot<T>>): ListMenu<T> {
    if (!menuEdited()) return ListMenu(quick.map { it.item }, go.map { it.item }, more.map { it.item }, emptyList())
    val all = quick + go + more
    val here = all.mapNotNull { it.action }.toSet()
    // Tiles: unchanged while the player's are the default (Radio and Download are tiles in both).
    val tileActions: Set<MenuAction>
    val tiles: List<ListMenuSlot<T>>
    if (menuTiles == MenuAction.DEFAULT_TILES) {
        tiles = quick
        tileActions = quick.mapNotNull { it.action }.toSet()
    } else {
        val picked = menuTiles.filter { it in here }.distinct().take(MenuAction.MAX_TILES)
        val shared = picked.mapNotNull { a -> all.firstOrNull { it.action == a } }
        tileActions = picked.toSet()
        tiles = (shared + quick.filter { it.action == null }).take(MenuAction.MAX_TILES)
    }
    val inTiles = tiles.toSet()
    fun folds(s: ListMenuSlot<T>) = s.action != null && s.action in menuHidden && s.action !in tileActions
    val order = MenuAction.entries.withIndex().associate { it.value to it.index }
    // What lost its tile goes first among the rows, the player's own actions in the player's order.
    val displaced = (quick.filter { it !in inTiles }).sortedBy { s -> s.action?.let { order[it] } ?: Int.MAX_VALUE }
    val rest = (displaced + go + more).filter { it !in inTiles }
    // The groups as they were; displaced rows lead the first one.
    val goRows = (displaced + go).filter { it !in inTiles && !folds(it) }
    val moreRows = more.filter { it !in inTiles && !folds(it) }
    val folded = rest.filter(::folds).sortedBy { s -> order[s.action] ?: Int.MAX_VALUE }
    return ListMenu(tiles.map { it.item }, goRows.map { it.item }, moreRows.map { it.item }, folded.map { it.item })
}
