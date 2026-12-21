package com.prism.music

import com.prism.music.data.innertube.Parser
import com.prism.music.data.model.SongItem
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** I262(4) (#791): an artist's Songs shelf keeps its "See all" browse id (the whole list, which Android Auto lists). */
class ArtistSeeAllParserTest {
    private fun songRow(id: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},
        "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Song $id"}]}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}]}}"""

    private fun albumCard(id: String) = """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Album $id"}]},
        "subtitle":{"runs":[{"text":"Album"},{"text":" • "},{"text":"2020"}]},
        "navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}}"""

    @Test fun theSongsShelfKeepsItsSeeAllBrowseId() {
        val page = Json.parseToJsonElement(
            """{"contents":{"sectionListRenderer":{"contents":[
              {"musicShelfRenderer":{"title":{"runs":[{"text":"Songs"}]},
                "contents":[${songRow("a")},${songRow("b")}],
                "bottomEndpoint":{"browseEndpoint":{"browseId":"VLOLAKtop","params":"p1"}}}},
              {"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Albums"}]},
                "moreContentButton":{"buttonRenderer":{"navigationEndpoint":{"browseEndpoint":{"browseId":"MPAD1","params":"alb"}}}}}},
                "contents":[${albumCard("MPREb_1")}]}}]}}}"""
        )
        val shelves = Parser.shelves(page)
        val songs = shelves.first { it.title == "Songs" }
        assertEquals("VLOLAKtop", songs.moreBrowseId)
        assertEquals(listOf("a", "b"), songs.items.filterIsInstance<SongItem>().map { it.song.id })
        assertEquals("MPAD1", shelves.first { it.title == "Albums" }.moreBrowseId)
    }
}
