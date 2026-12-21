package com.prism.music

import com.prism.music.data.LibraryRepository
import com.prism.music.data.PlaylistFolder
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * L4 (1.8.8.5, #415, #475): a folder can be pinned to the top of Library's Playlists, above its tiles whatever the sort,
 * as a playlist can; the newest pin leads. Pins of playlists with the same id as a folder don't count for it.
 */
class FolderPinTest {
    private fun folder(id: String) = PlaylistFolder(id, "Folder $id", createdAt = 0)
    private val folders = listOf(folder("a"), folder("b"), folder("c"))

    @Test fun aPinnedFolderLeads() {
        val (top, rest) = LibraryRepository.pinnedFolders(folders, listOf(LibraryRepository.folderPin("c")))
        assertEquals(listOf("c"), top.map { it.id })
        assertEquals(listOf("a", "b"), rest.map { it.id })
    }

    @Test fun theNewestPinFirst() {
        val pins = listOf(LibraryRepository.folderPin("b"), "PLsomething", LibraryRepository.folderPin("c"))
        assertEquals(listOf("b", "c"), LibraryRepository.pinnedFolders(folders, pins).first.map { it.id })
    }

    @Test fun aPlaylistPinIsntAFolderPin() {
        assertEquals(emptyList<PlaylistFolder>(), LibraryRepository.pinnedFolders(folders, listOf("a", "VLb")).first)
    }
}
