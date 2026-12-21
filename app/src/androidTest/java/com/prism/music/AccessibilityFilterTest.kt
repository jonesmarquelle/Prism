package com.prism.music

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [cutByAPinnedEdge], with the rectangles Test Lab's Pixel 10 Pro XL logged for "Calmer lyrics" (1.8.9, C34): 48 dp is
 * 117 px there, the header ends at 498 and the pinned preview's card 6 dp above that.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityFilterTest {
    private val drawn = Rect(78, 505, 355, 593)
    private val reach = Rect(78, 490, 355, 608)
    private val card = Rect(39, 308, 1041, 483)

    private fun cut(shown: Rect, drawn: Rect = this.drawn, reach: Rect = this.reach, pinned: List<Rect> = listOf(card)) =
        cutByAPinnedEdge(shown, drawn, reach, pinned, slack = 24)

    @Test fun aTouchAreaCutWhereTheHeaderEndsIsLeftOut() {
        assertTrue(cut(Rect(78, 498, 355, 608)))
        // The same at the foot, over something pinned there.
        assertTrue(cut(Rect(78, 490, 355, 600), pinned = listOf(Rect(0, 615, 1080, 800))))
    }

    @Test fun realSmallTargetsStillFail() {
        // Nothing pinned ends there: crowded by its neighbor in the list.
        assertFalse(cut(Rect(78, 498, 355, 608), pinned = emptyList()))
        assertFalse(cut(Rect(78, 498, 355, 608), pinned = listOf(Rect(39, 200, 1041, 400))))
        // Small by itself, just under the header: nothing wider than its drawing.
        assertFalse(cut(Rect(drawn)))
        // Cut top and bottom.
        assertFalse(cut(Rect(78, 498, 355, 600)))
        // Under the header, and narrow at a side too.
        val small = Rect(500, 505, 590, 593)
        assertFalse(cut(Rect(500, 498, 590, 608), small, Rect(486, 490, 604, 608)))
    }
}
