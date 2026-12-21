package androidx.media3.common

/**
 * Desktop stand-in for Media3's C, as far as the shared visualizer's ear (playback/Visualizer.kt) reads it: the PCM
 * encodings' numbers (Media3's own values). The desktop feeds it 32-bit float samples (desktop.player.VisualizerFeed).
 */
object C {
    /** "No time" (Media3's value). */
    const val TIME_UNSET = Long.MIN_VALUE + 1
    const val ENCODING_INVALID = 0
    const val ENCODING_PCM_16BIT = 2
    const val ENCODING_PCM_8BIT = 3
    const val ENCODING_PCM_FLOAT = 4
    const val ENCODING_PCM_24BIT = 0x50000000
    const val ENCODING_PCM_32BIT = 0x60000000
    const val ENCODING_PCM_16BIT_BIG_ENDIAN = 0x10000000
    const val ENCODING_PCM_24BIT_BIG_ENDIAN = 0x50000001
    const val ENCODING_PCM_32BIT_BIG_ENDIAN = 0x60000001
    const val ENCODING_PCM_FLOAT_BIG_ENDIAN = 0x70000000
    const val ENCODING_PCM_DOUBLE = 0x70000001
    const val ENCODING_PCM_DOUBLE_BIG_ENDIAN = 0x70000002
}
