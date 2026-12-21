package com.prism.music.data.innertube

/**
 * I335: the bundled community list of AI artists' YouTube channel ids (app/src/main/assets/ai_artists.txt, made by
 * `.claude/tools/ai-artists-list.py` from Soul Over AI, CC BY 4.0). One `UC…` id per line; lines starting with `#` are
 * the credit and date. Matches an artist's channel id (the id Prism already holds for an artist), never a name.
 */
class AiArtistList(private val ids: Set<String>) {
    val size: Int get() = ids.size
    operator fun contains(channelId: String?): Boolean = channelId != null && channelId in ids

    companion object {
        val EMPTY = AiArtistList(emptySet())

        fun parse(text: String): AiArtistList = AiArtistList(
            text.lineSequence().map { it.trim() }.filter { it.startsWith("UC") && it.length == 24 }.toSet(),
        )
    }
}
