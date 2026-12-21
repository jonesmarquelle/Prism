package desktop.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Draws a visible high-contrast 2dp keyboard focus ring whenever this composable has focus (B51).
 * Keeps keyboard Tab/Shift+Tab navigation clearly visible across chrome and custom controls.
 */
fun Modifier.desktopFocusRing(
    shape: Shape = RoundedCornerShape(8.dp),
    color: Color? = null,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val ringColor = color ?: MaterialTheme.colorScheme.primary
    this
        .onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(2.dp, ringColor, shape) else Modifier)
}

/**
 * Attaches button role and screen-reader [label] to a custom clickable icon container so Windows
 * screen readers (via Java Access Bridge) announce the button's name and role cleanly (B51).
 */
fun Modifier.accessibleButtonSemantics(label: String): Modifier = semantics(mergeDescendants = true) {
    role = Role.Button
    contentDescription = label
}
