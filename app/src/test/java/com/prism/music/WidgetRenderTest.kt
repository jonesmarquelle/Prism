package com.prism.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Inflates Prism's own home-screen widgets (as the launcher would, without RemoteViews) over a wallpaper-like
 * gradient, part-way through a song, onto one sheet: app/build/widget-previews/widgets.png. Look at it after
 * changing a widget layout or its drawables.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "xxhdpi")
class WidgetRenderTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val density get() = context.resources.displayMetrics.density

    private fun render(layout: Int, wDp: Int, hDp: Int, white: Boolean = false): Bitmap {
        val w = (wDp * density).toInt()
        val h = (hDp * density).toInt()
        val host = FrameLayout(context)
        val v = LayoutInflater.from(context).inflate(layout, host, false)
        v.findViewById<TextView?>(R.id.widget_title)?.text = "Blinding Lights"
        v.findViewById<TextView?>(R.id.widget_artist)?.text = "The Weeknd"
        v.findViewById<ProgressBar?>(R.id.widget_progress)?.progress = 420
        v.findViewById<ProgressBar?>(R.id.widget_progress_white)?.progress = 420
        if (white) {
            // What Widgets.views does in White light.
            v.findViewById<View?>(R.id.widget_progress_white)?.let { white ->
                white.visibility = View.VISIBLE
                v.findViewById<View>(R.id.widget_progress).visibility = View.GONE
            }
            v.findViewById<View?>(R.id.widget_play)?.takeIf { layout != R.layout.widget_disc }?.setBackgroundResource(R.drawable.widget_circle)
            v.findViewById<View?>(R.id.rw_listen)?.takeIf { layout == R.layout.widget_recognize }?.setBackgroundResource(R.drawable.widget_circle)
            v.findViewById<View?>(R.id.rw_disc)?.setBackgroundResource(R.drawable.widget_circle)
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return bmp
    }

    @Test
    fun prismWidgets() = sheet("widgets.png", white = false)

    /** The same widgets in White light (Appearance → Color → Style). */
    @Test
    fun whiteLightWidgets() = sheet("widgets-white.png", white = true)

    /**
     * #262 (1.8.8.5): "Wallpaper colors", through the widgets' own views (as the launcher gets them), on
     * widget-previews/widgets-wallpaper.png; the words read on the panel; offered only from Android 12.
     */
    @Test
    fun wallpaperColorWidgets() = wallpaperSheet("widgets-wallpaper.png")

    /** The same in dark theme, where the panel is the wallpaper's quieter, deeper tone. */
    @Test
    @Config(sdk = [34], qualifiers = "night-xxhdpi")
    fun wallpaperColorWidgetsDark() = wallpaperSheet("widgets-wallpaper-dark.png")

    @Test
    fun wallpaperColorsOnlyFromAndroid12() {
        val w = com.prism.music.widget.WidgetBackground.WALLPAPER
        org.junit.Assert.assertFalse(w in com.prism.music.widget.WidgetBackground.shown(30))
        org.junit.Assert.assertTrue(w in com.prism.music.widget.WidgetBackground.shown(31))
        org.junit.Assert.assertEquals("as it comes", com.prism.music.widget.WidgetBackground.DESIGN, com.prism.music.widget.WidgetOptions().background)
    }

    /**
     * #828 (I312): on POCO X8 Pro (HyperOS 3/4), a 4×2 widget's cell is tall (~360×200 dp). The default Prism widget's
     * play button must stay at its 52 dp design size and never grow past it or clip against its 1/5th column.
     */
    @Test
    fun prismWidgetPlayButtonStaysAtDesignSizeOnTallLauncherCells() {
        val wDp = 360
        val hDp = 200
        val scale = com.prism.music.widget.Widgets.buttonScale(com.prism.music.widget.WidgetStyle.PRISM, wDp, hDp)
        val rv = android.widget.RemoteViews(context.packageName, R.layout.widget_prism)
        rv.setTextViewText(R.id.widget_title, "FIRESTARTER (feat. Sophie Powers)")
        rv.setTextViewText(R.id.widget_artist, "K/DA, League of Legends")
        rv.setProgressBar(R.id.widget_progress, 1000, 150, false)
        rv.setImageViewResource(R.id.widget_play, R.drawable.ic_w_pause)
        com.prism.music.widget.Widgets.applyButtonScale(context, rv, com.prism.music.widget.WidgetStyle.PRISM, scale)

        val host = FrameLayout(context)
        val v = rv.apply(context, host)
        val w = (wDp * density).toInt()
        val h = (hDp * density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        drawSheet("widget-prism-hyperos.png", listOf(bmp))

        val play = v.findViewById<View>(R.id.widget_play)
        val maxPx = (52 * density).toInt() + 1
        org.junit.Assert.assertTrue("play button width ${play.width}px exceeds 52dp (${maxPx}px)", play.width <= maxPx)
        org.junit.Assert.assertTrue("play button height ${play.height}px exceeds 52dp (${maxPx}px)", play.height <= maxPx)
        org.junit.Assert.assertEquals("play button should stay square", play.width, play.height)
    }

    private fun wallpaperSheet(name: String) {
        val o = com.prism.music.widget.WidgetOptions(background = com.prism.music.widget.WidgetBackground.WALLPAPER)
        val panel = context.getColor(R.color.widget_wallpaper_panel)
        val styles = listOf(
            com.prism.music.widget.WidgetStyle.PRISM to (320 to 150), com.prism.music.widget.WidgetStyle.STRIP to (320 to 64),
            com.prism.music.widget.WidgetStyle.SPOTIFY to (320 to 64), com.prism.music.widget.WidgetStyle.APPLE to (320 to 150),
            com.prism.music.widget.WidgetStyle.DISC to (150 to 150),
        )
        val shots = styles.map { (style, size) ->
            val rv = kotlinx.coroutines.runBlocking { com.prism.music.widget.Widgets.preview(context, style, o) }
            val host = FrameLayout(context)
            val v = rv.apply(context, host)
            val root = if (style == com.prism.music.widget.WidgetStyle.DISC) v.findViewById<View>(R.id.widget_open) else v.findViewById<View>(android.R.id.background) ?: v
            org.junit.Assert.assertEquals("$style: the panel takes the wallpaper's tone", panel, root.backgroundTintList?.defaultColor)
            // White words on it, as on every Prism widget: readable (WCAG AA for large text and more).
            v.findViewById<TextView?>(R.id.widget_title)?.takeIf { it.visibility == View.VISIBLE }?.let { t ->
                val contrast = androidx.core.graphics.ColorUtils.calculateContrast(t.currentTextColor or 0xFF000000.toInt(), panel or 0xFF000000.toInt())
                check(contrast >= 4.5) { "$style: title contrast $contrast on the wallpaper's panel" }
            }
            val w = (size.first * density).toInt()
            val h = (size.second * density).toInt()
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
        }
        drawSheet(name, shots)
    }

    private fun sheet(name: String, white: Boolean) {
        val shots = listOf(
            render(R.layout.widget_prism, 320, 150, white),
            render(R.layout.widget_strip, 320, 64, white),
            render(R.layout.widget_cover, 150, 150, white),
            render(R.layout.widget_disc, 150, 150, white),
            render(R.layout.widget_recognize, 320, 110, white),
            render(R.layout.widget_recognize_small, 80, 80, white),
        )
        drawSheet(name, shots)
    }

    private fun drawSheet(name: String, shots: List<Bitmap>) {
        val gap = (16 * density).toInt()
        val width = shots.maxOf { it.width } + gap * 2
        val height = shots.sumOf { it.height + gap } + gap
        val sheet = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), intArrayOf(0xFF2B3A55.toInt(), 0xFF4E3B5C.toInt(), 0xFF1E2A30.toInt()), null, Shader.TileMode.CLAMP)
        })
        var y = gap
        for (s in shots) {
            c.drawBitmap(s, gap.toFloat(), y.toFloat(), null)
            y += s.height + gap
        }
        val out = File("build/widget-previews").apply { mkdirs() }
        File(out, name).outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        check(shots.all { it.getPixel(it.width / 2, it.height / 2) != Color.TRANSPARENT }) { "a widget drew nothing" }
    }
}
