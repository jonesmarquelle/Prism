package com.prism.music.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.zIndex

/**
 * For what's drawn under the full player: a screen reader must not reach it. `hideFromAccessibility()` alone hides only
 * the node it's on, not what's inside (Home's rows could still be read behind the player), so everything inside is
 * cleared too.
 */
fun Modifier.coveredByPlayer(covered: Boolean): Modifier =
    if (covered) clearAndSetSemantics { hideFromAccessibility() } else this

/**
 * For a row whose control has a 48 dp touch area reaching past the row (a 36 dp chip 4 dp from the row's edge, a
 * title's ⓘ): what's drawn after it took the overlapping part, leaving 46 dp. Drawn above its neighbors, the row's
 * controls keep all 48 dp; nothing moves or looks different.
 */
fun Modifier.keepsTouchRoom(): Modifier = zIndex(1f)
