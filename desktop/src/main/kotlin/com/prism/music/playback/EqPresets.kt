package com.prism.music.playback

/**
 * The equalizer's bands and Prism's own presets, as the phone has them (its `EqPresets`, which lives in AudioEffects.kt
 * beside Android's effects and so can't be shared as a file). `EqPresetsTest` reads the phone's file and fails when
 * the two differ, so a preset changed on the phone shows up here the same day.
 */
object EqPresets {
    val frequencies = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    val labels = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    val presets: Map<String, List<Float>> = linkedMapOf(
        "Flat" to List(10) { 0f },
        "Bass Boost" to listOf(6f, 5f, 4f, 2.5f, 1f, 0f, 0f, 0f, 0f, 0f),
        "Bass Reducer" to listOf(-6f, -5f, -4f, -2.5f, -1f, 0f, 0f, 0f, 0f, 0f),
        "Treble Boost" to listOf(0f, 0f, 0f, 0f, 0f, 1f, 2.5f, 4f, 5f, 6f),
        "Vocal" to listOf(-2f, -2f, -1f, 1f, 3f, 4f, 3.5f, 2f, 0f, -1f),
        "Pop" to listOf(-1f, 1f, 3f, 4f, 3f, 0f, -1f, -1f, 1f, 2f),
        "Rock" to listOf(4.5f, 3.5f, 2f, 0f, -1f, -1f, 1f, 2.5f, 3.5f, 4f),
        "Hip-Hop" to listOf(5f, 4.5f, 2f, 3f, -1f, -1f, 1f, -0.5f, 1.5f, 2.5f),
        "Electronic" to listOf(4f, 3.5f, 1f, 0f, -2f, 2f, 0.5f, 1f, 4f, 4.5f),
        "Jazz" to listOf(3f, 2f, 1f, 2f, -1.5f, -1.5f, 0f, 1f, 2f, 3f),
        "Classical" to listOf(4f, 3f, 2.5f, 2f, -1f, -1f, 0f, 2f, 3f, 3.5f),
        "Acoustic" to listOf(4f, 3.5f, 2.5f, 1f, 2f, 1.5f, 3f, 3.5f, 3f, 2f),
        "Late Night" to listOf(-3f, -2f, -1f, 0f, 1f, 2f, 1f, 0f, -2f, -4f),
        "Loudness" to listOf(5f, 3f, 0f, 0f, -2f, 0f, -1f, -4f, 4f, 1f),
    )

    /**
     * A preset's name in the listener's language (1.7.9). The stored name stays English, it's the choice itself; the
     * listener's own presets keep the names they gave them.
     */
    fun label(name: String): String = when (name) {
        "Flat" -> com.prism.music.R.string.eq_flat
        "Bass Boost" -> com.prism.music.R.string.eq_bass_boost
        "Bass Reducer" -> com.prism.music.R.string.eq_bass_reducer
        "Treble Boost" -> com.prism.music.R.string.eq_treble_boost
        "Vocal" -> com.prism.music.R.string.eq_vocal
        "Pop" -> com.prism.music.R.string.eq_pop
        "Rock" -> com.prism.music.R.string.eq_rock
        "Hip-Hop" -> com.prism.music.R.string.eq_hip_hop
        "Electronic" -> com.prism.music.R.string.eq_electronic
        "Jazz" -> com.prism.music.R.string.eq_jazz
        "Classical" -> com.prism.music.R.string.eq_classical
        "Acoustic" -> com.prism.music.R.string.eq_acoustic
        "Late Night" -> com.prism.music.R.string.eq_late_night
        "Loudness" -> com.prism.music.R.string.eq_loudness
        "Custom" -> com.prism.music.R.string.eq_custom
        else -> null
    }?.let { com.prism.music.tr(it) } ?: name
}
