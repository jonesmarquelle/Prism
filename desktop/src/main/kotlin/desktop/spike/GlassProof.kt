package desktop.spike

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.use
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Renders Prism's two glass kinds (the recipe in app/.../ui/theme/Glass.kt) over a busy backdrop, off screen, to PNG. */
fun main() {
    val out = File("build/shots").apply { mkdirs() }
    val t0 = System.nanoTime()
    ImageComposeScene(1000, 520, Density(1f), content = { Proof() }).use { scene ->
        scene.render(0) // first frame lays out
        val img = scene.render(100_000_000)
        val file = File(out, "glass-proof.png")
        file.writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        println("wrote ${file.absolutePath} in ${(System.nanoTime() - t0) / 1_000_000} ms")
        // Timing: 60 more frames.
        val t1 = System.nanoTime()
        repeat(60) { scene.render(200_000_000L + it * 16_666_666L) }
        println("60 frames: ${(System.nanoTime() - t1) / 1_000_000} ms")
    }
    System.exit(0)
}

@Composable
private fun Proof() {
    val haze = rememberHazeState()
    Box(Modifier.fillMaxSize()) {
        // The backdrop: stripes, circles and text, so blur and refraction both show.
        Box(Modifier.fillMaxSize().hazeSource(haze).background(Brush.linearGradient(listOf(Color(0xFF7B4BD6), Color(0xFFB65A7D), Color(0xFFA49A33))))) {
            Column(Modifier.padding(24.dp)) {
                repeat(9) { i ->
                    Text("Prism glass check line $i: the quick brown fox", color = if (i % 2 == 0) Color.White else Color.Black, fontSize = 30.sp)
                }
            }
            Row(Modifier.align(Alignment.BottomEnd).padding(30.dp)) {
                listOf(Color(0xFFFF5F6D), Color(0xFF47E891), Color(0xFF3FA7FF)).forEach { Box(Modifier.size(90.dp).clip(RoundedCornerShape(45.dp)).background(it)) }
            }
        }
        // Liquid Glass (Prism's regular style, on the shape it uses).
        val shape = RoundedCornerShape(28.dp)
        Box(Modifier.offset(60.dp, 70.dp).size(400.dp, 150.dp).hazeGlass(input = HazeInput.Backdrop(haze), style = GlassStyle.regular.then { shape(shape) }).clip(shape)) {
            Text("Liquid Glass", Modifier.align(Alignment.Center), color = Color.White, fontSize = 28.sp)
        }
        // Frosted Glass (Prism's blur + tint wash).
        Box(Modifier.offset(520.dp, 70.dp).size(400.dp, 150.dp).clip(shape).hazeBlur(input = HazeInput.Backdrop(haze), style = HazeBlurStyle {
            blurRadius(28.dp); noiseFactor(0.12f); colorEffects(listOf(HazeColorEffect.tint(Color.White.copy(alpha = 0.25f))))
        })) {
            Text("Frosted Glass", Modifier.align(Alignment.Center), color = Color.Black, fontSize = 28.sp)
        }
        Box(Modifier.offset(60.dp, 300.dp).size(400.dp, 150.dp).hazeGlass(input = HazeInput.Backdrop(haze), style = GlassStyle.clear.then { shape(shape) }).clip(shape)) {
            Text("Liquid Glass, clear", Modifier.align(Alignment.Center), color = Color.White, fontSize = 28.sp)
        }
    }
}
