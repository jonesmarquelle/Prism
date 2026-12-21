package com.prism.music.data

import com.prism.music.data.innertube.arr
import com.prism.music.data.innertube.findAll
import com.prism.music.data.innertube.str
import kotlinx.serialization.json.JsonObject

/** YouTube's "Most replayed" curve for a video: how much each stretch of [segmentMs] is replayed, 0..1. */
data class Heatmap(val segmentMs: Long, val intensity: List<Float>) {
    val durationMs: Long get() = segmentMs * intensity.size

    fun encode(): String = intensity.joinToString(",") { "%.3f".format(java.util.Locale.ROOT, it) }

    companion object {
        /** The heat markers in a youtube.com `next` answer, or null when YouTube has none for the video (too few views). */
        fun parse(res: JsonObject): Heatmap? {
            val entity = res.findAll("macroMarkersListEntity").firstOrNull { it.str("markersList", "markerType") == "MARKER_TYPE_HEATMAP" }
                ?: return null
            val markers = entity.arr("markersList", "markers")?.mapNotNull { m ->
                val start = m.str("startMillis")?.toLongOrNull() ?: return@mapNotNull null
                val length = m.str("durationMillis")?.toLongOrNull() ?: return@mapNotNull null
                val heat = m.str("intensityScoreNormalized")?.toFloatOrNull() ?: return@mapNotNull null
                Triple(start, length, heat.coerceIn(0f, 1f))
            }?.sortedBy { it.first } ?: return null
            if (markers.size < 10) return null
            // YouTube's segments are equal (the length / 100); the median is used in case one is cut short at the end.
            val segment = markers.map { it.second }.sorted()[markers.size / 2]
            if (segment <= 0) return null
            return Heatmap(segment, markers.map { it.third })
        }

        fun decode(segmentMs: Long, s: String): Heatmap? =
            s.split(',').mapNotNull { it.toFloatOrNull() }.takeIf { it.size >= 10 }?.let { Heatmap(segmentMs, it) }
    }
}
