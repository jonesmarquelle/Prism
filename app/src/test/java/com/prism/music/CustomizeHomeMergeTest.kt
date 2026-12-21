package com.prism.music

import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.ui.screens.HomeHiddenKind
import com.prism.music.ui.screens.hideKindsToMerged
import com.prism.music.ui.screens.hideKindsToStored
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.8.4, plan §2.11: Customize Home's "Hide from Home" chips (Videos · Podcasts) stand in for the two "leave off"
 * switches over the one stored set (`home_hide_kinds`). Every combination that could be stored is read into the chips
 * and written back unchanged.
 */
class CustomizeHomeMergeTest {
    @Test fun hideFromHomeKeepsEveryCombination() {
        val both = listOf(false, true)
        val seen = HashSet<Set<HomeHiddenKind>>()
        for (videos in both) for (podcasts in both) {
            val stored = setOfNotNull(HomeSections.KIND_VIDEOS.takeIf { videos }, HomeSections.KIND_PODCASTS.takeIf { podcasts })
            val merged = hideKindsToMerged(stored)
            assertEquals("$stored", videos, HomeHiddenKind.VIDEOS in merged)
            assertEquals("$stored", podcasts, HomeHiddenKind.PODCASTS in merged)
            assertEquals("$stored", stored, hideKindsToStored(merged))
            assertEquals("$stored", stored, hideKindsToStored(merged, before = stored))
            seen += merged
        }
        assertEquals(4, seen.size)
    }

    /** The chips are stored under the names the switches used, and a kind they don't know stays in the set. */
    @Test fun theStoredNamesAreTheSwitches() {
        assertEquals(listOf(HomeSections.KIND_VIDEOS, HomeSections.KIND_PODCASTS), HomeHiddenKind.entries.map { it.key })
        assertEquals(setOf("LATER", HomeSections.KIND_PODCASTS), hideKindsToStored(setOf(HomeHiddenKind.PODCASTS), before = setOf("LATER", HomeSections.KIND_VIDEOS)))
        assertEquals(emptySet<HomeHiddenKind>(), hideKindsToMerged(setOf("LATER")))
    }

    /** 1.8.9.6 3.8 (#791): Local files and Search are offered in Customize Home, never added to new or existing Homes. */
    @Test fun localFilesAndSearchAreOfferedWithoutChangingDefaultOrSavedHomes() {
        val added = listOf(HomeSections.LOCAL_FILES, HomeSections.SEARCH)
        val defaultKeys = HomeSections.defaults.map { it.key }
        assertTrue("offered in Customize Home: $defaultKeys", defaultKeys.containsAll(added))
        val initialKeys = HomeSections.initial.map { it.key }
        assertTrue("not on a fresh install's Home", initialKeys.none { it in added })

        val saved = listOf(
            HomeSectionConfig(HomeSections.REPLAY, "Replay teaser"),
            HomeSectionConfig(HomeSections.QUICK_PICKS, "Quick picks"),
            HomeSectionConfig(HomeSections.MADE_FOR_YOU, "Made for you"),
            HomeSectionConfig(HomeSections.NEW_RELEASES, HomeSections.NEW_RELEASES_TITLE),
            HomeSectionConfig(HomeSections.ON_REPEAT, "On repeat"),
            HomeSectionConfig(HomeSections.SEASONAL, "Holiday music"),
        )
        val merged = HomeSections.withNewSections(saved)
        assertEquals("existing saved Home is unchanged", saved, merged)
        assertFalse(merged.any { it.key in added })
    }
}
