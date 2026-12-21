package desktop.ui.theme

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import com.prism.music.data.prefs.NavTab
import com.prism.music.ui.theme.CupertinoIcons
import com.prism.music.ui.theme.IconPack
import com.prism.music.ui.theme.IconStyle
import com.prism.music.ui.theme.PrismIcons
import desktop.ui.chrome.ChromeIcons
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Cupertino, Facet and Dots packs, drawn from the phone's drawings and its build's geometry. */
class IconPacksTest {
    @AfterTest fun reset() {
        ChromeIcons.packOverride = null
        IconStyle.load(android.content.FilePrefsContext(Files.createTempDirectory("icon-style-empty").toFile()))
    }

    private val names = File("../design/icons").listFiles { f -> f.extension == "svg" }!!.map { it.nameWithoutExtension }.sorted()

    private fun paths(v: ImageVector): List<VectorPath> {
        fun walk(g: VectorGroup): List<VectorPath> = (0 until g.size).flatMap { i ->
            when (val n = g[i]) { is VectorPath -> listOf(n); is VectorGroup -> walk(n); else -> emptyList() }
        }
        return walk(v.root)
    }

    @Test fun everyDrawingDrawsInEveryPack() {
        assertTrue(names.size > 100, "the phone's drawings: ${names.size}")
        for (pack in IconPack.entries) for (name in names) for (filled in listOf(false, true)) {
            val v = PrismIcons.named(name, filled, pack)
            assertTrue(paths(v).isNotEmpty(), "$name in $pack draws nothing")
        }
    }

    @Test fun facetCutsCurvesStraightWithSharpCorners() {
        val prism = paths(PrismIcons.named("Heart", false, IconPack.PRISM))
        val facet = paths(PrismIcons.named("Heart", false, IconPack.FACET))
        assertNotEquals(prism.map { it.pathData }, facet.map { it.pathData })
        // Only straight lines once cut (the phone's Facet: curves become segments every 45°).
        facet.flatMap { it.pathData }.forEach { node ->
            assertTrue(
                node is androidx.compose.ui.graphics.vector.PathNode.MoveTo || node is androidx.compose.ui.graphics.vector.PathNode.LineTo ||
                    node is androidx.compose.ui.graphics.vector.PathNode.Close,
                "Facet's Heart has $node",
            )
        }
        assertEquals(androidx.compose.ui.graphics.StrokeCap.Butt, facet.first().strokeLineCap)
    }

    @Test fun dotsAreOneSolidPathOfBeads() {
        val dots = paths(PrismIcons.named("Home", false, IconPack.DOTS))
        assertEquals(1, dots.size)
        assertTrue(dots[0].fill != null && dots[0].stroke == null)
        // The selected twin fills its shape with more dots.
        val filled = paths(PrismIcons.named("Home", true, IconPack.DOTS))
        assertTrue(filled[0].pathData.size > dots[0].pathData.size)
    }

    @Test fun cupertinoRedrawsItsIconsAndLeavesTheRestPrisms() {
        assertSame(CupertinoIcons.find("Home", false), PrismIcons.named("Home", false, IconPack.CUPERTINO))
        assertEquals("CupertinoHomeFilled", PrismIcons.named("Home", true, IconPack.CUPERTINO).name)
        assertEquals("CupertinoBack", PrismIcons.named("ArrowBack", false, IconPack.CUPERTINO).name)
        // Not one Cupertino redraws: Prism's own drawing.
        assertEquals("Equalizer", PrismIcons.named("Equalizer", false, IconPack.CUPERTINO).name)
    }

    @Test fun theSidebarAndPlayerBarDrawThePackPicked() {
        ChromeIcons.packOverride = IconPack.CUPERTINO
        assertEquals("CupertinoHome", ChromeIcons.tab(NavTab.HOME, selected = false).name)
        assertEquals("CupertinoHomeFilled", ChromeIcons.tab(NavTab.HOME, selected = true).name)
        assertEquals("CupertinoNext", ChromeIcons.Next.name)
        ChromeIcons.packOverride = IconPack.DOTS
        assertSame(PrismIcons.named("Play", false, IconPack.DOTS), ChromeIcons.Play)
        ChromeIcons.packOverride = IconPack.FACET
        assertSame(PrismIcons.named("Library", true, IconPack.FACET), ChromeIcons.tab(NavTab.LIBRARY, selected = true))
        ChromeIcons.packOverride = IconPack.PRISM
        assertSame(desktop.ui.theme.PrismIcons.Home, ChromeIcons.tab(NavTab.HOME, selected = false))
        assertNotSame(ChromeIcons.tab(NavTab.HOME, selected = false), PrismIcons.named("Home", false, IconPack.DOTS))
    }

    @Test fun pickingAPackSavesItAndDrawsItAtOnce() {
        val dir = Files.createTempDirectory("icon-style").toFile()
        val context = android.content.FilePrefsContext(dir)
        IconStyle.savePack(context, IconPack.DOTS)
        assertEquals(IconPack.DOTS, IconStyle.pack)
        assertEquals(IconPack.DOTS, ChromeIcons.pack)
        assertEquals(IconPack.DOTS, IconStyle.savedPack(android.content.FilePrefsContext(dir)))
        // The icons the settings pages draw follow too.
        assertSame(PrismIcons.named("Settings", false, IconPack.DOTS), PrismIcons.Settings)
    }
}
