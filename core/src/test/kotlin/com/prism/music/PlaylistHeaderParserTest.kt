package com.prism.music

import com.prism.music.data.innertube.YouTubeMusic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * I87 (#659): playlist header parsing keeps the full duration (days, hours, minutes) and doesn't repeat the privacy
 * label ("Unlisted", "Private", "Public") on both header lines.
 */
class PlaylistHeaderParserTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun browseResponse(
        title: String = "Big Mix",
        subtitleRuns: List<String> = listOf("Playlist", " • ", "2026"),
        strapline: String? = null,
        secondSubtitleRuns: List<String>,
        privacy: String? = null,
    ): JsonObject {
        fun runs(list: List<String>) = list.joinToString(",") { """{"text":"$it"}""" }
        val strap = strapline?.let { ""","straplineTextOne":{"runs":[{"text":"$it"}]}""" }.orEmpty()
        val headerBody = """
            "musicResponsiveHeaderRenderer": {
              "title": {"runs": [{"text": "$title"}]},
              "subtitle": {"runs": [${runs(subtitleRuns)}]},
              "secondSubtitle": {"runs": [${runs(secondSubtitleRuns)}]}
              $strap
            }
        """.trimIndent()
        val wrapped = if (privacy != null) {
            """
            {
              "contents": {
                "musicEditablePlaylistDetailHeaderRenderer": {
                  "header": { $headerBody },
                  "editHeader": { "musicPlaylistEditHeaderRenderer": { "privacy": "$privacy" } }
                }
              }
            }
            """.trimIndent()
        } else {
            """{"contents": { $headerBody }}"""
        }
        return json.parseToJsonElement(wrapped) as JsonObject
    }

    @Test fun keepsDaysAndMinutesInSecondSubtitle() {
        val page = YouTubeMusic.parsePlaylistHeader(
            browseResponse(secondSubtitleRuns = listOf("1 view", " • ", "1,294 tracks", " • ", "3 days, 57 minutes")),
            "VLPLdays",
        )
        assertEquals("1 view • 1,294 tracks • 3 days, 57 minutes", page.secondSubtitle)
    }

    @Test fun keepsOneDayAndHoursInSecondSubtitle() {
        val page = YouTubeMusic.parsePlaylistHeader(
            browseResponse(secondSubtitleRuns = listOf("412 tracks", " • ", "1 day, 2 hours")),
            "VLPLoneday",
        )
        assertEquals("412 tracks • 1 day, 2 hours", page.secondSubtitle)
    }

    @Test fun keepsHoursAndMinutesAlone() {
        val hours = YouTubeMusic.parsePlaylistHeader(
            browseResponse(secondSubtitleRuns = listOf("40 tracks", " • ", "2 hours, 15 minutes")),
            "VLPLhours",
        )
        assertEquals("40 tracks • 2 hours, 15 minutes", hours.secondSubtitle)

        val minutes = YouTubeMusic.parsePlaylistHeader(
            browseResponse(secondSubtitleRuns = listOf("12 tracks", " • ", "45 minutes")),
            "VLPLmins",
        )
        assertEquals("12 tracks • 45 minutes", minutes.secondSubtitle)
    }

    @Test fun ownedUnlistedPlaylistDoesNotRepeatUnlistedInSubtitle() {
        val page = YouTubeMusic.parsePlaylistHeader(
            browseResponse(
                subtitleRuns = listOf("Unlisted", " • ", "2026"),
                secondSubtitleRuns = listOf("1 view", " • ", "1,294 tracks", " • ", "3 days, 57 minutes"),
                privacy = "UNLISTED",
            ),
            "VLPLunlisted",
            signedIn = true,
        )
        assertEquals("UNLISTED", page.privacy)
        assertEquals("2026", page.subtitle)
        assertFalse(page.subtitle.contains("Unlisted", ignoreCase = true))
        assertEquals("1 view • 1,294 tracks • 3 days, 57 minutes", page.secondSubtitle)
    }

    @Test fun straplineAuthorIsPreservedForOwnedPlaylist() {
        val page = YouTubeMusic.parsePlaylistHeader(
            browseResponse(
                subtitleRuns = listOf("Unlisted", " • ", "2026"),
                strapline = "Alex",
                secondSubtitleRuns = listOf("10 tracks", " • ", "35 minutes"),
                privacy = "UNLISTED",
            ),
            "VLPLauthor",
            signedIn = true,
        )
        assertEquals("Alex", page.subtitle)
        assertEquals("UNLISTED", page.privacy)
    }
}
