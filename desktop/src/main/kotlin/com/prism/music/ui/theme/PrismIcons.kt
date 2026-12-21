package com.prism.music.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop stand-in for the phone's ui/theme/PrismIcons.kt, as far as the shared settings kit and the settings pages
 * reach for it: Prism's own icons, read from the phone's drawings (the SVG files in design/icons, packed under `icons/prism/` by
 * desktop/build.gradle.kts) the way the phone's GeneratePrismIcons reads them: path, circle and rect, class "f" filled,
 * class "o" a line the selected twin fills, 1.5-unit lines with round ends on a 24-unit grid. Drawn in the icon pack
 * picked (Settings → Text & icons → Pack, [IconStyle.pack]) as the phone's `drawn` draws it: Classic from Prism 1.6's
 * drawings, Cupertino's redrawn icons (the phone's own, generated into [CupertinoIcons]), Facet with every curve cut
 * where it turns 45° and Dots as beads along the lines (the phone build's [IconGeometry], run here when an icon is
 * first asked for). Regular weight and outline fill (the fill style and weight are the phone's for now).
 */
object PrismIcons {
    private val cache = ConcurrentHashMap<String, ImageVector>()

    /** The drawing [name] (`design/icons/<name>.svg`) in the pack in use; a missing drawing is a build mistake and fails loudly. */
    fun named(name: String): ImageVector = named(name, filled = false)

    /**
     * [name] in [pack] ([filled]: its selected twin, where the drawing has one). An icon a pack doesn't redraw (Cupertino's
     * few, Classic's) is Prism's own.
     */
    fun named(name: String, filled: Boolean, pack: IconPack = IconStyle.pack): ImageVector {
        if (pack == IconPack.CLASSIC && name != "Lyrics") ClassicIcons.find(if (filled) "${name}Filled" else name)?.let { return it }
        if (pack == IconPack.CUPERTINO) CupertinoIcons.find(name, filled)?.let { return it }
        val drawnAs = if (pack == IconPack.FACET || pack == IconPack.DOTS) pack else IconPack.PRISM
        return cache.getOrPut("$name|$filled|$drawnAs") { load(name, filled, drawnAs) }
    }

    val ArrowBack get() = named("ArrowBack")
    val Check get() = named("Check")
    val CheckCircle get() = named("CheckCircle")
    val ChevronDown get() = named("ChevronDown")
    val ChevronRight get() = named("ChevronRight")
    val Close get() = named("Close")
    val Copy get() = named("Copy")
    val Delete get() = named("Delete")
    val Edit get() = named("Edit")
    val Info get() = named("Info")
    val OpenInNew get() = named("OpenInNew")
    val Refresh get() = named("Refresh")
    val Search get() = named("Search")
    val Share get() = named("Share")
    val Undo get() = named("Undo")

    // The settings pages' marks (the phone's SettingsMap).
    val Looks get() = named("Looks")
    val Palette get() = named("Palette")
    val Signature get() = named("Signature")
    val PlayCircle get() = named("PlayCircle")
    val Lyrics get() = named("Lyrics")
    val Home get() = named("Home")
    val Customize get() = named("Customize")
    val PlaylistPlay get() = named("PlaylistPlay")
    val Equalizer get() = named("Equalizer")
    val Touch get() = named("Touch")
    val DownloadCircle get() = named("DownloadCircle")
    val History get() = named("History")
    val Car get() = named("Car")
    val Cast get() = named("Cast")
    val Groups get() = named("Groups")
    val Globe get() = named("Globe")
    val Settings get() = named("Settings")
    // The shared lyrics' strip and source sheet.
    val Song get() = named("Song")
    // Replay (the shared Replay cards, the desktop's Replay page and its story). The phone's filled Replay mark is its
    // outline here (the desktop draws Prism's outline pack only).
    val Replay get() = named("Replay")
    val ReplayFilled get() = named("Replay")
    val Person get() = named("Person")
    val Calendar get() = named("Calendar")
    val Play get() = named("Play")
    val Shuffle get() = named("Shuffle")
    val Download get() = named("Download")
    val PlaylistAdd get() = named("PlaylistAdd")

    private fun num(v: Double): String = java.math.BigDecimal(v).setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    /** One drawn shape of a drawing: its path data, kind (0 a line, 1 filled, 2 a line the selected twin fills) and line width. */
    internal class Part(val d: String, val kind: Int, val width: Double)

    /** A drawing as the phone's generator reads it: flipped right to left or not, its twin (0 none, 1 tinted, 2 solid), its parts. */
    internal class Drawing(val mirror: Boolean, val twin: Int, val parts: List<Part>)

    internal fun drawing(name: String): Drawing {
        val stream = PrismIcons::class.java.getResourceAsStream("/icons/prism/$name.svg") ?: error("No drawing for icon $name in design/icons")
        val root = stream.use { javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }.documentElement
        val baseWidth = root.getAttribute("stroke-width").toDoubleOrNull() ?: 1.5
        val twin = when (root.getAttribute("data-filled")) { "tint" -> 1; "solid" -> 2; else -> 0 }
        val parts = mutableListOf<Part>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val el = children.item(i) as? org.w3c.dom.Element ?: continue
            fun a(n: String) = el.getAttribute(n).toDoubleOrNull() ?: 0.0
            val d = when (el.tagName) {
                "path" -> normalize(el.getAttribute("d"))
                "circle" -> {
                    val (cx, cy, r) = Triple(a("cx"), a("cy"), a("r"))
                    "M ${num(cx + r)} ${num(cy)} A ${num(r)} ${num(r)} 0 1 1 ${num(cx - r)} ${num(cy)} A ${num(r)} ${num(r)} 0 1 1 ${num(cx + r)} ${num(cy)} Z"
                }
                "rect" -> {
                    val (x, y) = a("x") to a("y")
                    val (w, h) = a("width") to a("height")
                    val r = minOf(a("rx"), w / 2, h / 2)
                    if (r <= 0.0) "M ${num(x)} ${num(y)} H ${num(x + w)} V ${num(y + h)} H ${num(x)} Z"
                    else "M ${num(x + r)} ${num(y)} H ${num(x + w - r)} A ${num(r)} ${num(r)} 0 0 1 ${num(x + w)} ${num(y + r)} " +
                        "V ${num(y + h - r)} A ${num(r)} ${num(r)} 0 0 1 ${num(x + w - r)} ${num(y + h)} " +
                        "H ${num(x + r)} A ${num(r)} ${num(r)} 0 0 1 ${num(x)} ${num(y + h - r)} " +
                        "V ${num(y + r)} A ${num(r)} ${num(r)} 0 0 1 ${num(x + r)} ${num(y)} Z"
                }
                else -> continue
            }
            val kind = when (el.getAttribute("class")) { "f" -> 1; "o" -> 2; else -> 0 }
            parts += Part(d, kind, el.getAttribute("stroke-width").toDoubleOrNull() ?: baseWidth)
        }
        return Drawing(root.getAttribute("data-mirror") == "true", twin, parts)
    }

    /** Path data with every command and number apart, numbers as the phone's generator writes them. */
    private fun normalize(d: String): String =
        Regex("[MmLlHhVvCcSsQqTtAaZz]|[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?").findAll(d).map { it.value }
            .joinToString(" ") { t -> t.toDoubleOrNull()?.let(::num) ?: t }

    /** How strongly a selected twin's tinted shapes are filled (the phone's TINT). */
    private const val TINT = 0.18f

    private fun load(name: String, filled: Boolean, pack: IconPack): ImageVector {
        val s = drawing(name)
        val twin = filled && s.twin != 0
        val b = ImageVector.Builder(if (filled) "${name}Filled" else name, 24.dp, 24.dp, 24f, 24f, autoMirror = s.mirror)
        if (pack == IconPack.DOTS) {
            // The Dots pack (the phone's dotted): the drawing's dots, one path of circles.
            val fine = s.parts.map { Triple(IconGeometry.polylines(it.d, false), it.kind, it.width) }
            val dots = IconGeometry.dots(fine, fillTwin = twin)
            val r = IconGeometry.DOT_SPACING.toFloat() * 0.36f
            val path = androidx.compose.ui.graphics.vector.PathBuilder().apply {
                for (k in 0 until dots.length / 4) {
                    val x = dots.substring(k * 4, k * 4 + 2).toInt(16) / 4f
                    val y = dots.substring(k * 4 + 2, k * 4 + 4).toInt(16) / 4f
                    moveTo(x + r, y); arcTo(r, r, 0f, true, true, x - r, y); arcTo(r, r, 0f, true, true, x + r, y); close()
                }
            }
            b.addPath(path.nodes, fill = SolidColor(Color.Black))
            return b.build()
        }
        // Facet: the same drawing with its curves cut straight, sharp corners and square ends.
        val facet = pack == IconPack.FACET
        for (p in s.parts) {
            val d = if (facet) IconGeometry.pathData(IconGeometry.polylines(p.d, true), ::num) else p.d
            val nodes = addPathNodes(d)
            if (p.kind == 1) { b.addPath(nodes, fill = SolidColor(Color.Black)); continue }
            val fill = twin && p.kind == 2
            b.addPath(
                nodes, fill = if (fill) SolidColor(Color.Black) else null, fillAlpha = if (fill && s.twin == 1) TINT else 1f,
                stroke = SolidColor(Color.Black), strokeLineWidth = p.width.toFloat(),
                strokeLineCap = if (facet) StrokeCap.Butt else StrokeCap.Round, strokeLineJoin = if (facet) StrokeJoin.Miter else StrokeJoin.Round,
            )
        }
        return b.build()
    }
}
