package desktop.ui.tour

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.tr
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Controls on the desktop window that a coach tour can spotlight (B46).
 * Marked in-place via [Modifier.desktopTourAnchor]; zero overhead while no tour is running.
 */
enum class DesktopTourAnchor {
    SIDEBAR_SEARCH,
    SIDEBAR_LIBRARY,
    SIDEBAR_SETTINGS,
    PLAYER_BAR,
    TITLE_THEME,
}

/** Snapshot of desktop UI state evaluated by [DesktopCoachStep.done]. */
data class DesktopTourState(
    val route: Route = Route.Home,
    val fullPlayerOpen: Boolean = false,
    val playing: Boolean = false,
)

/** Actions a step's [DesktopCoachStep.prep] may invoke when entering the step. */
class DesktopCoachActions(
    val navigate: (Route) -> Unit = {},
    val setFullPlayerOpen: (Boolean) -> Unit = {},
)

/** One step of a desktop coach tour. */
class DesktopCoachStep(
    val anchor: DesktopTourAnchor?,
    val caption: String,
    val done: (DesktopTourState) -> Boolean = { false },
    val prep: (DesktopCoachActions.(DesktopTourState) -> Unit)? = null,
)

enum class DesktopCoachEnd { FINISHED, SKIPPED }

/** Tracks anchor bounds only while [DesktopCoach.run] is active (reuses the phone's TourAnchors pattern). */
object DesktopTourAnchors {
    val running: Boolean get() = DesktopCoach.run != null

    private class Mark(val owner: Any, val bounds: Rect)
    private val marks = mutableStateMapOf<DesktopTourAnchor, Mark>()

    fun boundsOf(anchor: DesktopTourAnchor): Rect? = marks[anchor]?.bounds
    val recorded: Set<DesktopTourAnchor> get() = marks.keys.toSet()

    internal fun record(anchor: DesktopTourAnchor, owner: Any, bounds: Rect) {
        if (!running) return
        val now = marks[anchor]
        if (now != null && now.owner === owner && now.bounds == bounds) return
        marks[anchor] = Mark(owner, bounds)
    }

    internal fun forget(anchor: DesktopTourAnchor, owner: Any) {
        if (marks[anchor]?.owner === owner) marks.remove(anchor)
    }

    internal fun clear() = marks.clear()
}

fun Modifier.desktopTourAnchor(anchor: DesktopTourAnchor?): Modifier =
    if (anchor == null) this else this.then(DesktopTourAnchorElement(anchor))

private class DesktopTourAnchorElement(val anchor: DesktopTourAnchor) : ModifierNodeElement<DesktopTourAnchorNode>() {
    override fun create() = DesktopTourAnchorNode(anchor)
    override fun update(node: DesktopTourAnchorNode) = node.change(anchor)
    override fun equals(other: Any?) = other is DesktopTourAnchorElement && other.anchor == anchor
    override fun hashCode() = anchor.hashCode()
    override fun InspectorInfo.inspectableProperties() { name = "desktopTourAnchor"; value = anchor }
}

private class DesktopTourAnchorNode(var anchor: DesktopTourAnchor) : DelegatingNode(), ObserverModifierNode {
    private var follower: Follower? = null

    override fun onAttach() = watch()
    override fun onObservedReadsChanged() = watch()
    override fun onDetach() = DesktopTourAnchors.forget(anchor, this)

    fun change(to: DesktopTourAnchor) {
        if (to == anchor) return
        DesktopTourAnchors.forget(anchor, this)
        anchor = to
    }

    private fun watch() {
        var on = false
        observeReads { on = DesktopTourAnchors.running }
        val f = follower
        if (on && f == null) {
            follower = delegate(Follower())
        } else if (!on && f != null) {
            undelegate(f)
            follower = null
            DesktopTourAnchors.forget(anchor, this)
        }
    }

    private inner class Follower : Modifier.Node(), GlobalPositionAwareModifierNode {
        override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
            val b = if (coordinates.isAttached) coordinates.boundsInWindow() else Rect.Zero
            if (b.width <= 0f || b.height <= 0f) DesktopTourAnchors.forget(anchor, this@DesktopTourAnchorNode)
            else DesktopTourAnchors.record(anchor, this@DesktopTourAnchorNode, b)
        }
    }
}

class DesktopCoachRun internal constructor(
    val steps: List<DesktopCoachStep>,
    val label: String?,
    internal val onEnd: (DesktopCoachEnd) -> Unit,
) {
    var index by mutableIntStateOf(0)
        private set
    internal var forward = true
        private set
    internal var prepped = -1

    val step: DesktopCoachStep get() = steps[index]

    fun next() = goTo(index + 1, forward = true)
    fun back() {
        if (index > 0) goTo(index - 1, forward = false)
        else DesktopCoach.end(DesktopCoachEnd.SKIPPED, this)
    }

    internal fun goTo(i: Int, forward: Boolean) {
        if (DesktopCoach.run !== this) return
        if (i >= steps.size) {
            DesktopCoach.end(DesktopCoachEnd.FINISHED, this)
            return
        }
        this.forward = forward
        index = i.coerceAtLeast(0)
    }
}

/** Singleton active coach tour for the desktop window (same pattern as the phone's `ui/tour/Coach.kt`). */
object DesktopCoach {
    var run by mutableStateOf<DesktopCoachRun?>(null)
        private set

    fun start(
        steps: List<DesktopCoachStep>,
        label: String? = null,
        onEnd: (DesktopCoachEnd) -> Unit = {},
    ): DesktopCoachRun? {
        run?.let { end(DesktopCoachEnd.SKIPPED, it) }
        if (steps.isEmpty()) return null
        return DesktopCoachRun(steps, label, onEnd).also { run = it }
    }

    fun skip() {
        run?.let { end(DesktopCoachEnd.SKIPPED, it) }
    }

    internal fun end(how: DesktopCoachEnd, which: DesktopCoachRun) {
        if (run !== which) return
        run = null
        DesktopTourAnchors.clear()
        which.onEnd(how)
    }
}

object DesktopCoachTags {
    const val LAYER = "desktop_coach"
    const val CAPTION = "desktop_coach_caption"
    const val NEXT = "desktop_coach_next"
    const val BACK = "desktop_coach_back"
    const val SKIP = "desktop_coach_skip"
}

private val SCRIM = Color(0xAD09080E)
private const val FEATHER_STEPS = 8
private const val DONE_PAUSE_MS = 350L

/**
 * Full-window coach overlay: dims the window except for a feathered spotlight hole over [DesktopCoachStep.anchor],
 * shows a short caption card beside it with Back, Next/Done, and Skip (plus Esc skips via the shell).
 */
@Composable
fun DesktopCoachLayer(
    run: DesktopCoachRun,
    state: DesktopTourState,
    actions: DesktopCoachActions = DesktopCoachActions(),
) {
    val i = run.index
    val step = run.steps.getOrNull(i) ?: return
    val current by rememberUpdatedState(state)
    val settings = PrismDesktopTheme.settings
    val still = settings.reduceMotion || settings.performanceMode

    LaunchedEffect(run, i) {
        if (run.prepped != i) {
            run.prepped = i
            step.prep?.invoke(actions, current)
        }
        var armed = run.forward
        snapshotFlow { step.done(current) }
            .first { done ->
                if (!done) armed = true
                done && armed
            }
        delay(DONE_PAUSE_MS)
        run.next()
    }

    var layer by remember { mutableStateOf<Rect?>(null) }
    val density = LocalDensity.current
    val pad = with(density) { 8.dp.toPx() }
    val margin = with(density) { 4.dp.toPx() }
    val target = step.anchor?.let { DesktopTourAnchors.boundsOf(it) }
    val hole = desktopHoleFor(target, layer, pad, margin)

    val scheme = MaterialTheme.colorScheme
    val glow = lerp(scheme.primary, Color.White, 0.4f)
    val pulse = if (still) null else rememberInfiniteTransition(label = "desktopCoachPulse").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_800, easing = LinearEasing), RepeatMode.Restart),
        label = "desktopCoachPulse",
    )

    Box(Modifier.fillMaxSize().testTag(DesktopCoachTags.LAYER)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { layer = it.boundsInWindow() }
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            drawRect(SCRIM)
            hole?.let { drawDesktopHole(it, glow, pulse?.value) }
        }

        DesktopCaptionPlacement(hole) {
            DesktopCaptionCard(run, step, i)
        }

        TextButton(
            onClick = { DesktopCoach.skip() },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 14.dp, end = 18.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.16f))
                .testTag(DesktopCoachTags.SKIP),
            shape = CircleShape,
        ) {
            Text(tr(R.string.coach_exit), color = Color.White, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun DesktopCaptionCard(run: DesktopCoachRun, step: DesktopCoachStep, i: Int) {
    val scheme = MaterialTheme.colorScheme
    val n = run.steps.size
    val count = if (n > 1) tr(R.string.of_2, i + 1, n) else run.label
    val shape = RoundedCornerShape(18.dp)
    val isLast = i == n - 1
    Column(
        Modifier
            .fillMaxWidth()
            .shadow(16.dp, shape)
            .clip(shape)
            .background(scheme.surfaceContainerHigh)
            .padding(start = 18.dp, end = 14.dp, top = 14.dp, bottom = 10.dp)
            .testTag(DesktopCoachTags.CAPTION)
            .semantics { paneTitle = step.caption },
    ) {
        if (!count.isNullOrEmpty()) {
            Text(count, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        }
        Text(
            text = step.caption,
            style = MaterialTheme.typography.titleMedium,
            color = scheme.onSurface,
            modifier = Modifier
                .padding(top = 4.dp, bottom = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (i > 0) {
                TextButton(onClick = run::back, modifier = Modifier.testTag(DesktopCoachTags.BACK)) {
                    Text(tr(R.string.back), color = scheme.onSurfaceVariant)
                }
            } else {
                Spacer(Modifier)
            }
            Button(onClick = run::next, modifier = Modifier.testTag(DesktopCoachTags.NEXT)) {
                Text(if (isLast) tr(R.string.done) else tr(R.string.widget_next))
            }
        }
    }
}

@Composable
private fun DesktopCaptionPlacement(hole: Rect?, content: @Composable () -> Unit) {
    Layout(content, Modifier.fillMaxSize()) { measurables, constraints ->
        val side = 20.dp.roundToPx()
        val width = minOf(constraints.maxWidth - 2 * side, 400.dp.roundToPx()).coerceAtLeast(0)
        val caption = measurables.first().measure(Constraints(minWidth = width, maxWidth = width))
        val height = constraints.maxHeight
        val top = 56.dp.roundToPx()
        val bottom = height - 16.dp.roundToPx()
        val y = desktopCaptionTop(hole, caption.height, top, bottom, 16.dp.roundToPx(), height)
        layout(constraints.maxWidth, height) {
            caption.place((constraints.maxWidth - caption.width) / 2, y)
        }
    }
}

internal fun desktopHoleFor(target: Rect?, layer: Rect?, pad: Float, margin: Float): Rect? {
    if (target == null || layer == null) return null
    val seen = target.intersect(layer)
    if (seen.width <= 0f || seen.height <= 0f) return null
    val r = seen.translate(-layer.left, -layer.top).inflate(pad)
    return Rect(
        r.left.coerceAtLeast(margin),
        r.top.coerceAtLeast(margin),
        r.right.coerceAtMost(layer.width - margin),
        r.bottom.coerceAtMost(layer.height - margin),
    ).takeIf { it.width > 0f && it.height > 0f }
}

internal fun desktopCaptionTop(hole: Rect?, captionHeight: Int, top: Int, bottom: Int, gap: Int, height: Int): Int {
    val y = if (hole == null) {
        (height * 0.4f - captionHeight / 2f).toInt()
    } else {
        val below = hole.bottom.toInt() + gap
        val above = hole.top.toInt() - gap - captionHeight
        val fitsBelow = below + captionHeight <= bottom
        val fitsAbove = above >= top
        val preferBelow = hole.center.y < height / 2f
        when {
            preferBelow && fitsBelow -> below
            !preferBelow && fitsAbove -> above
            fitsBelow -> below
            fitsAbove -> above
            bottom - hole.bottom > hole.top - top -> bottom - captionHeight
            else -> top
        }
    }
    val lo = top.coerceAtMost(height - captionHeight).coerceAtLeast(0)
    val hi = (bottom - captionHeight).coerceAtLeast(lo)
    return y.coerceIn(lo, hi).coerceAtMost((height - captionHeight).coerceAtLeast(0))
}

private fun DrawScope.drawDesktopHole(hole: Rect, glow: Color, pulse: Float?) {
    val feather = 10.dp.toPx()
    val radius = minOf(hole.height / 2f, 20.dp.toPx())
    for (m in 1..FEATHER_STEPS) {
        val grow = feather / 2f - feather * (m - 1) / (FEATHER_STEPS - 1)
        val r = hole.inflate(grow)
        drawRoundRect(
            Color.Black.copy(alpha = 1f / (FEATHER_STEPS - m + 1)),
            Offset(r.left, r.top),
            Size(r.width, r.height),
            CornerRadius((radius + grow).coerceAtLeast(0f)),
            blendMode = BlendMode.DstOut,
        )
    }
    val stroke = 2.dp.toPx()
    drawRoundRect(
        glow.copy(alpha = 0.28f),
        Offset(hole.left - 3.dp.toPx(), hole.top - 3.dp.toPx()),
        Size(hole.width + 6.dp.toPx(), hole.height + 6.dp.toPx()),
        CornerRadius(radius + 3.dp.toPx()),
        style = Stroke(6.dp.toPx()),
    )
    drawRoundRect(
        glow,
        Offset(hole.left, hole.top),
        Size(hole.width, hole.height),
        CornerRadius(radius),
        style = Stroke(stroke),
    )
    if (pulse != null) {
        val grow = 14.dp.toPx() * pulse
        drawRoundRect(
            glow.copy(alpha = 0.55f * (1f - pulse)),
            Offset(hole.left - grow, hole.top - grow),
            Size(hole.width + 2 * grow, hole.height + 2 * grow),
            CornerRadius(radius + grow),
            style = Stroke(stroke),
        )
    }
}
