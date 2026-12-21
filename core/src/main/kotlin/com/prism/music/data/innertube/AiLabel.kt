package com.prism.music.data.innertube

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * I335: YouTube's own "AI" label on a song. Found by the 13 Dec probe: only youtube.com's WEB `next` answer carries it
 * (Prism's WEB_REMIX and VISIONOS answers, search and browse don't), as a badge in `videoPrimaryInfoRenderer.badges`
 * with the label "AI" and, with it, a `howThisWasMadeSectionViewModel` ("How this was made"). YouTube labels only some
 * AI songs, so this is a backstop beside the artist list ([AiArtistList]), never the whole answer.
 */
object AiLabel {
    /** True when this WEB `next` answer carries YouTube's AI label for the video. */
    fun isLabelled(next: JsonObject): Boolean {
        val primary = next.findFirst("videoPrimaryInfoRenderer") as? JsonObject
        val badges = (primary?.get("badges") as? JsonArray).orEmpty()
        val badge = badges.any { b ->
            val m = (b as? JsonObject)?.get("metadataBadgeRenderer") as? JsonObject
            val label = m.str("label") ?: m.str("accessibilityData", "accessibilityData", "label")
            label?.trim().equals("AI", ignoreCase = true)
        }
        return badge || next.findFirst("howThisWasMadeSectionViewModel") != null
    }

    /** Asks youtube.com once about [videoId]: true/false from its answer, null when it couldn't be asked (offline, blocked). */
    suspend fun check(api: InnerTube, videoId: String): Boolean? =
        runCatching { isLabelled(api.webPost("next", buildJsonObject { put("videoId", videoId) })) }.getOrNull()
}
