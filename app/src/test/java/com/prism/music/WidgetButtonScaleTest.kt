package com.prism.music

import android.content.Context
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import com.prism.music.widget.WidgetStyle
import com.prism.music.widget.Widgets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #645 (1.8.9): widget buttons stay at their base size at default widget dimensions and grow proportionally when the
 * widget is resized larger.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WidgetButtonScaleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun scaleStaysOneAtBaseSizeAndGrowsWhenLarger() {
        assertEquals(1f, Widgets.buttonScale(WidgetStyle.PRISM, 0, 0), 0.001f)
        assertEquals(1f, Widgets.buttonScale(WidgetStyle.PRISM, 250, 110), 0.001f)
        // #828: Prism's default 4×2 widget never scales past its design size on any cell size.
        assertEquals(1f, Widgets.buttonScale(WidgetStyle.PRISM, 250, 180), 0.001f)
        assertEquals(1f, Widgets.buttonScale(WidgetStyle.PRISM, 360, 200), 0.001f)
        assertEquals(1f, Widgets.buttonScale(WidgetStyle.PRISM, 800, 800), 0.001f)
        assertTrue(Widgets.buttonScale(WidgetStyle.SPOTIFY, 250, 120) > 1.4f)
        assertEquals(1f, Widgets.buttonScale(WidgetStyle.COVER, 110, 110), 0.001f)
        assertTrue(Widgets.buttonScale(WidgetStyle.COVER, 220, 220) > 1.4f)
        assertTrue(Widgets.buttonScale(WidgetStyle.DISC, 220, 220) > 1.4f)
        assertTrue(Widgets.buttonScale(WidgetStyle.SPOTIFY, 800, 800) <= 1.65f)
    }

    @Test fun applyButtonScaleGrowsPlayButtonInRemoteViews() {
        val base = RemoteViews(context.packageName, WidgetStyle.SPOTIFY.layout).apply(context, FrameLayout(context))
        val basePlay = base.findViewById<ImageView>(R.id.widget_play).layoutParams.width

        val scaledRv = RemoteViews(context.packageName, WidgetStyle.SPOTIFY.layout)
        Widgets.applyButtonScale(context, scaledRv, WidgetStyle.SPOTIFY, 1.4f)
        val scaled = scaledRv.apply(context, FrameLayout(context))
        val scaledPlay = scaled.findViewById<ImageView>(R.id.widget_play).layoutParams.width

        assertTrue("scaled play button ($scaledPlay) should exceed base ($basePlay)", scaledPlay > basePlay)
    }

    @Test fun prismPlayButtonNeverExceedsDesignSize() {
        val base = RemoteViews(context.packageName, WidgetStyle.PRISM.layout).apply(context, FrameLayout(context))
        val basePlay = base.findViewById<ImageView>(R.id.widget_play).layoutParams.width

        val scaledRv = RemoteViews(context.packageName, WidgetStyle.PRISM.layout)
        Widgets.applyButtonScale(context, scaledRv, WidgetStyle.PRISM, 1.4f)
        val scaled = scaledRv.apply(context, FrameLayout(context))
        val scaledPlay = scaled.findViewById<ImageView>(R.id.widget_play).layoutParams.width

        assertEquals("Prism play button stays at design size", basePlay, scaledPlay)
    }
}
