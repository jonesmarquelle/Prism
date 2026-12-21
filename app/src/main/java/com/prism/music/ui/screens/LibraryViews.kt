package com.prism.music.ui.screens

/** Library's Playlists views (Hidden, Folders, Downloaded): the rules the screen follows, kept apart to be tested. */
internal object LibraryViews {
    /**
     * Playlists can be rearranged only in the full list: the Hidden, Folders and Downloaded views show a part of it, so
     * an order saved there would drop the rest, and they have no Done chip to end it. The Rearrange chip and the ⋯ menu's
     * "Rearrange playlists" both follow this (1.8.8.5 check: the menu offered it in Folders and Downloaded).
     */
    fun mayRearrange(
        playlists: Int,
        onlyHidden: Boolean,
        onlyFolders: Boolean,
        onlyDownloaded: Boolean,
        filtered: Boolean = false,
    ): Boolean = playlists > 1 && !onlyHidden && !onlyFolders && !onlyDownloaded && !filtered

    /**
     * A view's chip ends when what it shows runs out ([before] items, now [now]): the last hidden playlist shown again,
     * the last folder gone, the last download deleted. Otherwise the chip's flag stays on and the view comes back by
     * itself the next time there's something to show (1.8.8.5 check). Only a change to none counts, not a list that
     * hasn't been read yet.
     */
    fun emptied(before: Int, now: Int): Boolean = before > 0 && now == 0
}
