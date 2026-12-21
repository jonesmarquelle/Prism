package com.prism.music

import com.prism.music.data.innertube.Parser
import com.prism.music.data.model.PlaylistItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I283 (#801): library playlist cards/rows distinguish playlists owned by the signed-in account
 * (carrying delete/edit actions in their menu) from saved playlists created by others.
 */
class LibraryPlaylistOwnershipParserTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun twoRowPlaylist(id: String, title: String, subtitle: String, menuJson: String): JsonObject =
        json.parseToJsonElement(
            """
            {
              "title": { "runs": [{ "text": "$title" }] },
              "subtitle": { "runs": [{ "text": "$subtitle" }] },
              "navigationEndpoint": {
                "browseEndpoint": {
                  "browseId": "VL$id",
                  "browseEndpointContextSupportedConfigs": {
                    "browseEndpointContextMusicConfig": {
                      "pageType": "MUSIC_PAGE_TYPE_PLAYLIST"
                    }
                  }
                }
              },
              "menu": $menuJson
            }
            """.trimIndent(),
        ) as JsonObject

    private fun responsivePlaylist(id: String, title: String, subtitle: String, menuJson: String): JsonObject =
        json.parseToJsonElement(
            """
            {
              "flexColumns": [
                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "$title" }] } } },
                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "$subtitle" }] } } }
              ],
              "navigationEndpoint": {
                "browseEndpoint": {
                  "browseId": "VL$id",
                  "browseEndpointContextSupportedConfigs": {
                    "browseEndpointContextMusicConfig": {
                      "pageType": "MUSIC_PAGE_TYPE_PLAYLIST"
                    }
                  }
                }
              },
              "menu": $menuJson
            }
            """.trimIndent(),
        ) as JsonObject

    private val ownDeleteMenu = """
        {
          "menuRenderer": {
            "items": [
              {
                "menuServiceItemRenderer": {
                  "text": { "runs": [{ "text": "Delete playlist" }] },
                  "icon": { "iconType": "DELETE" },
                  "serviceEndpoint": {
                    "confirmDialogEndpoint": {
                      "content": {
                        "confirmDialogRenderer": {
                          "confirmButton": {
                            "buttonRenderer": {
                              "command": {
                                "deletePlaylistEndpoint": { "playlistId": "PLown1" }
                              }
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }
            ]
          }
        }
    """.trimIndent()

    private val ownEditMenu = """
        {
          "menuRenderer": {
            "items": [
              {
                "menuNavigationItemRenderer": {
                  "text": { "runs": [{ "text": "Edit playlist" }] },
                  "icon": { "iconType": "EDIT" },
                  "navigationEndpoint": {
                    "playlistEditorEndpoint": { "playlistId": "PLown2" }
                  }
                }
              }
            ]
          }
        }
    """.trimIndent()

    private val savedMenu = """
        {
          "menuRenderer": {
            "items": [
              {
                "toggleMenuServiceItemRenderer": {
                  "defaultText": { "runs": [{ "text": "Remove playlist from library" }] },
                  "defaultIcon": { "iconType": "LIBRARY_SAVED" },
                  "defaultServiceEndpoint": {
                    "likeEndpoint": {
                      "status": "INDIFFERENT",
                      "target": { "playlistId": "PLsaved1" }
                    }
                  }
                }
              }
            ]
          }
        }
    """.trimIndent()

    @Test fun twoRowMarksOwnPlaylistsAndLeavesSavedUnowned() {
        val ownByDelete = Parser.twoRow(twoRowPlaylist("PLown1", "Road Trip", "You • 24 songs", ownDeleteMenu)) as PlaylistItem
        val ownByEdit = Parser.twoRow(twoRowPlaylist("PLown2", "Collab Mix", "You • 12 songs", ownEditMenu)) as PlaylistItem
        val saved = Parser.twoRow(twoRowPlaylist("PLsaved1", "Top Hits", "YouTube Music • 50 songs", savedMenu)) as PlaylistItem

        assertEquals("PLown1", ownByDelete.id)
        assertTrue("Playlist with deletePlaylistEndpoint should be owned", ownByDelete.owned)
        assertTrue("Playlist with playlistEditorEndpoint should be owned", ownByEdit.owned)
        assertFalse("Saved playlist with only likeEndpoint toggle should not be owned", saved.owned)
    }

    @Test fun responsiveRowMarksOwnPlaylistsAndLeavesSavedUnowned() {
        val own = Parser.responsive(responsivePlaylist("PLown1", "Road Trip", "Playlist • You", ownDeleteMenu)) as PlaylistItem
        val saved = Parser.responsive(responsivePlaylist("PLsaved1", "Top Hits", "Playlist • YouTube Music", savedMenu)) as PlaylistItem

        assertTrue("Responsive row with deletePlaylistEndpoint should be owned", own.owned)
        assertFalse("Saved responsive row should not be owned", saved.owned)
    }
}
