package android.graphics

// Desktop stand-ins for the few of Android's drawing types the shared lyrics use directly (PlayerLyrics.kt: a lit
// gradient that fades out past the sung word). The shaders are Skia's own, which Compose's Shader is on the desktop.

/** Android's Rect, as far as a text box goes. */
class Rect(@JvmField var left: Int = 0, @JvmField var top: Int = 0, @JvmField var right: Int = 0, @JvmField var bottom: Int = 0) {
    fun setEmpty() { left = 0; top = 0; right = 0; bottom = 0 }
    val isEmpty: Boolean get() = left >= right || top >= bottom
}

/** Android's Color constants (ARGB ints). */
object Color {
    const val BLACK: Int = 0xFF000000.toInt()
    const val TRANSPARENT: Int = 0
    const val WHITE: Int = 0xFFFFFFFF.toInt()
}

object Shader {
    enum class TileMode { CLAMP, REPEAT, MIRROR }
}

object PorterDuff {
    enum class Mode { DST_IN, SRC_IN, SRC_OVER, DST_OUT, MULTIPLY }
}

/** Android's LinearGradient (two colors), as Compose's shader. */
@Suppress("FunctionName", "UNUSED_PARAMETER")
fun LinearGradient(x0: Float, y0: Float, x1: Float, y1: Float, color0: Int, color1: Int, tile: Shader.TileMode): androidx.compose.ui.graphics.Shader =
    androidx.compose.ui.graphics.LinearGradientShader(
        androidx.compose.ui.geometry.Offset(x0, y0), androidx.compose.ui.geometry.Offset(x1, y1),
        listOf(androidx.compose.ui.graphics.Color(color0), androidx.compose.ui.graphics.Color(color1)), null,
        androidx.compose.ui.graphics.TileMode.Clamp,
    )

/** Android's LinearGradient through several [colors] at [positions] (the shared cover gradient's), as Compose's shader. */
@Suppress("FunctionName", "UNUSED_PARAMETER")
fun LinearGradient(x0: Float, y0: Float, x1: Float, y1: Float, colors: IntArray, positions: FloatArray?, tile: Shader.TileMode): androidx.compose.ui.graphics.Shader =
    androidx.compose.ui.graphics.LinearGradientShader(
        androidx.compose.ui.geometry.Offset(x0, y0), androidx.compose.ui.geometry.Offset(x1, y1),
        colors.map { androidx.compose.ui.graphics.Color(it) }, positions?.toList(),
        androidx.compose.ui.graphics.TileMode.Clamp,
    )

/** Android's ComposeShader: [dst] and [src] blended by [mode], as Compose's shader. */
@Suppress("FunctionName")
fun ComposeShader(dst: androidx.compose.ui.graphics.Shader, src: androidx.compose.ui.graphics.Shader, mode: PorterDuff.Mode): androidx.compose.ui.graphics.Shader =
    androidx.compose.ui.graphics.CompositeShader(
        dst, src,
        when (mode) {
            PorterDuff.Mode.DST_IN -> androidx.compose.ui.graphics.BlendMode.DstIn
            PorterDuff.Mode.SRC_IN -> androidx.compose.ui.graphics.BlendMode.SrcIn
            PorterDuff.Mode.SRC_OVER -> androidx.compose.ui.graphics.BlendMode.SrcOver
            PorterDuff.Mode.DST_OUT -> androidx.compose.ui.graphics.BlendMode.DstOut
            PorterDuff.Mode.MULTIPLY -> androidx.compose.ui.graphics.BlendMode.Multiply
        },
    )
