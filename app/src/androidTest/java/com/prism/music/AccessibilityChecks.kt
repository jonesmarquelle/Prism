package com.prism.music

import android.graphics.Rect
import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityViewCheckResult
import com.google.android.apps.common.testing.accessibility.framework.checks.SpeakableTextPresentCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.TouchTargetSizeCheck
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import org.hamcrest.Description
import org.hamcrest.TypeSafeMatcher

/**
 * Shared opt-in for automatic accessibility checks in Compose in-app tests (I93).
 *
 * Uses Compose's `ui-test-junit4-accessibility` (`enableAccessibilityChecks`, backed by Google's Accessibility Test
 * Framework [AccessibilityValidator], the same engine Espresso's `AccessibilityChecks` uses). Compose requires API 34+
 * for live accessibility checks, so calls on API 33 and below are a no-op rather than skipping the whole test.
 *
 * Opt in with one line: `compose.enablePrismAccessibilityChecks()`.
 * Once enabled, Compose runs the checks automatically on UI actions (`performClick`, `performTouchInput`, etc.); tests
 * that only inspect the screen can also call [checkPrismAccessibility] once the screen has settled.
 */
fun ComposeTestRule.enablePrismAccessibilityChecks(
    configure: (AccessibilityValidator) -> Unit = {},
) {
    if (Build.VERSION.SDK_INT < 34) return
    val validator = AccessibilityValidator().apply {
        setRunChecksFromRootView(true)
        setThrowExceptionFor(AccessibilityCheckResult.AccessibilityCheckResultType.ERROR)
        setSuppressingResultMatcher(partlyOutOfView)
        configure(this)
    }
    enableAccessibilityChecks(validator)
}

/** Runs the enabled accessibility checks once against the current root (no-op below API 34). */
fun ComposeTestRule.checkPrismAccessibility() {
    if (Build.VERSION.SDK_INT < 34) return
    onRoot().tryPerformAccessibilityChecks()
}

/**
 * The only suppression, for these two checks: an item of something that scrolls that is partly out of view as the check
 * looks. Either some of its drawing doesn't show (under the page's header or pinned preview, or past the screen's edge,
 * as the next column of Quick picks is), or its touch area runs under something pinned outside the list (the floating
 * tab bar). A false positive: the control isn't that small and its words aren't missing, and a screen reader scrolls it
 * clear as it focuses it. A control crowded by its own neighbors in the list still fails (46 dp, as the chips and an ⓘ
 * were). So is one drawn whole whose wider touch area is cut where the page's header ends ([cutByAPinnedEdge]).
 */
private val partlyOutOfView = object : TypeSafeMatcher<AccessibilityViewCheckResult>() {
    override fun matchesSafely(result: AccessibilityViewCheckResult): Boolean {
        if (result.sourceCheckClass != SpeakableTextPresentCheck::class.java && result.sourceCheckClass != TouchTargetSizeCheck::class.java) return false
        val element = result.element ?: return false
        if (generateSequence(element.parentView) { it.parentView }.none { it.isScrollable == true }) return false
        val shown = element.boundsInScreen.let { Rect(it.left, it.top, it.right, it.bottom) }
        val nodes = semanticsNodes()
        // The control these bounds are a part of: the clickable one whose touch area (48 dp at least, as its drawing may
        // be all out of view) shares the most with them.
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        val touch = (48 * density).toInt()
        fun reach(r: Rect) = Rect(r).apply { inset(-maxOf(0, (touch - r.width() + 1) / 2), -maxOf(0, (touch - r.height() + 1) / 2)) }
        val control = nodes.filter { SemanticsActions.OnClick in it.config }
            .maxByOrNull { overlap(reach(it.drawn()), shown) }?.takeIf { overlap(reach(it.drawn()), shown) > 0 } ?: return false
        val drawn = control.drawn()
        val drawingCut = !Rect(shown).apply { inset(-1, -1) }.contains(drawn)
        val list = generateSequence(control.parent) { it.parent }.firstOrNull { SemanticsActions.ScrollBy in it.config }
        val pinned = if (list == null) emptyList() else nodes.filter { other ->
            (SemanticsActions.OnClick in other.config || SemanticsProperties.TestTag in other.config) &&
                generateSequence(other) { it.parent }.none { it.id == list.id } &&
                generateSequence(list) { it.parent }.none { it.id == other.id }
        }.map { it.drawn() }
        val underAPinnedBar = pinned.any { overlap(it, reach(drawn)) > 0 }
        val underTheHeader = cutByAPinnedEdge(shown, drawn, reach(drawn), pinned, slack = (10 * density).toInt())
        // 1.8.9 (Test Lab, Pixel 10 Pro XL): the drawing shows whole but its 48 dp touch area runs past the list's own
        // edge (under the page header): the check sees 45 dp. Only the list's edge counts here, so a control crowded by
        // its neighbors inside the list still fails, and so does a small control with no wider touch area of its own
        // (what the check sees is then no bigger than its drawing).
        val widerTouch = shown.height() > drawn.height() + 1 || shown.width() > drawn.width() + 1
        val touchPastTheList = list != null && widerTouch && !list.drawn().apply { inset(-1, -1) }.contains(reach(drawn))
        val out = drawingCut || underAPinnedBar || underTheHeader || touchPastTheList
        if (result.type == AccessibilityCheckResult.AccessibilityCheckResultType.ERROR) {
            // The control's words and its list's edges, so a kept result names what to fix (1.8.9: I93 wasn't findable).
            val words = (control.config.getOrElseNullable(SemanticsProperties.Text) { null }?.joinToString()
                ?: control.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.joinToString()
                ?: control.children.firstNotNullOfOrNull { ch -> ch.config.getOrElseNullable(SemanticsProperties.Text) { null }?.joinToString() })
            android.util.Log.d("PrismA11y", "${if (out) "left out" else "kept"}: ${result.sourceCheckClass.simpleName} showing $shown of $drawn \"${words ?: "?"}\" list ${list?.drawn()}")
        }
        return out
    }

    override fun describeTo(description: Description) {
        description.appendText("a scrolling list's item that is partly out of view")
    }
}

/**
 * 1.8.9.5 (Test Lab, Pixel 10 Pro XL, "Calmer lyrics"): [drawn] shows whole in [shown], and its wider touch area
 * ([reach]) is cut on one side only, top or bottom, where something pinned outside the list ends. The header takes more
 * room than what it holds (the pinned preview has 6 dp under its card, the bar 9 dp under its buttons), so nothing of
 * [pinned] overlaps the touch area: it ends within [slack] short of the cut. A control that is small by itself (nothing
 * wider than its drawing), cut at a side too, or cut with nothing pinned there, is not this case.
 */
internal fun cutByAPinnedEdge(shown: Rect, drawn: Rect, reach: Rect, pinned: List<Rect>, slack: Int): Boolean {
    if (!Rect(shown).apply { inset(-1, -1) }.contains(drawn)) return false
    if (shown.left > reach.left + 1 || shown.right < reach.right - 1) return false
    val top = shown.top > reach.top + 1
    val bottom = shown.bottom < reach.bottom - 1
    if (top == bottom) return false
    return pinned.any {
        it.left < reach.right && it.right > reach.left &&
            if (top) it.bottom in shown.top - slack..shown.top + 1 else it.top in shown.bottom - 1..shown.bottom + slack
    }
}

private fun overlap(a: Rect, b: Rect): Long {
    val r = Rect()
    return if (r.setIntersect(a, b)) r.width().toLong() * r.height() else 0L
}

/** A node's whole drawn rectangle on screen, however much of it shows. */
private fun SemanticsNode.drawn(): Rect {
    val at = positionOnScreen
    // A scaled control is drawn smaller than its layout size.
    val c = layoutInfo.coordinates
    val unit = c.localToRoot(Offset(100f, 100f)) - c.localToRoot(Offset.Zero)
    return Rect(at.x.toInt(), at.y.toInt(), (at.x + size.width * unit.x / 100f).toInt(), (at.y + size.height * unit.y / 100f).toInt())
}

/** Every window's semantics nodes (the checks run on the main thread, on API 34+). */
private fun semanticsNodes(): List<SemanticsNode> = android.view.inspector.WindowInspector.getGlobalWindowViews().flatMap { window ->
    generateSequence(listOf(window)) { views ->
        views.flatMap { v -> if (v is android.view.ViewGroup) (0 until v.childCount).map(v::getChildAt) else emptyList() }.ifEmpty { null }
    }.flatten().filterIsInstance<RootForTest>().flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
}
