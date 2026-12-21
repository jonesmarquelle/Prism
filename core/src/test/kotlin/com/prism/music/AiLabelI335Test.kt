package com.prism.music

import com.prism.music.data.innertube.AiArtistList
import com.prism.music.data.innertube.AiLabel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I335: YouTube's WEB `next` AI label and the bundled artist list. The two answers in resources/i335 are trimmed to the
 * shape the 13 Dec probe found (a "AI" metadataBadgeRenderer on videoPrimaryInfoRenderer plus howThisWasMadeSectionViewModel;
 * a verified-artist badge only on a human song); no live network here.
 */
class AiLabelI335Test {
    private fun answer(name: String) = Json.parseToJsonElement(javaClass.getResource("/i335/$name")!!.readText()).jsonObject

    @Test fun anAiLabelledSongIsRecognized() = assertTrue(AiLabel.isLabelled(answer("next-web-ai-labelled.json")))

    @Test fun aSongWithOnlyAVerifiedBadgeIsNot() = assertFalse(AiLabel.isLabelled(answer("next-web-plain.json")))

    @Test fun theLabelAloneIsEnoughAndSoIsTheHowItWasMadeSection() {
        val badgeOnly = Json.parseToJsonElement("""{"a":{"videoPrimaryInfoRenderer":{"badges":[{"metadataBadgeRenderer":{"label":" ai "}}]}}}""").jsonObject
        val sectionOnly = Json.parseToJsonElement("""{"a":{"howThisWasMadeSectionViewModel":{}}}""").jsonObject
        assertTrue(AiLabel.isLabelled(badgeOnly))
        assertTrue(AiLabel.isLabelled(sectionOnly))
        assertFalse(AiLabel.isLabelled(Json.parseToJsonElement("{}").jsonObject))
    }

    @Test fun theListReadsChannelIdsAndSkipsCommentsAndJunk() {
        val id1 = "UC" + "a".repeat(22)
        val id2 = "UC" + "B".repeat(22)
        val list = AiArtistList.parse("# Soul Over AI, CC BY 4.0\n$id1\n\n  $id2  \nnot-an-id\nUCshort\n$id1\n")
        assertEquals(2, list.size)
        assertTrue(id1 in list)
        assertTrue(id2 in list)
        assertFalse(null in list)
        assertFalse("UC" + "c".repeat(22) in list)
    }
}
