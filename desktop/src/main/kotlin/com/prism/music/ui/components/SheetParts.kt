package com.prism.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.prism.music.R
import com.prism.music.tr
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalIsDark
import com.prism.music.ui.theme.PrismIcons

// Desktop stand-in for the pieces of the phone's ui/components/Components.kt and ActionSheet.kt that the shared pick
// sheets reach (settings/PickSheet.kt): the sheet itself, its search field and the scroll rule. On a phone a sheet
// slides up from the bottom; in a window it opens as a dialog in the middle (the same content, a window's frame): a
// click outside it or Esc closes it, as a swipe down or Back does on the phone.

/** The tag of a settings sheet's dialog frame (its content carries the kit's own tags). */
const val SHEET_DIALOG_TAG = "desktop:sheet"

/** A phone's upward-fling rule for sheets; a window's dialog doesn't move, so nothing is held back. */
internal val KeepUpwardScroll = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = Offset.Zero
    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = Velocity.Zero
}

/**
 * Prism's sheet, in a window: a dialog [content] fills, at most 520 dp wide. `close(then)` closes it and runs `then`
 * after [onDismiss] (on the phone, once the sheet has slid away). [dragHandle] is the phone's grab handle; a dialog
 * has none, so the kit's own handle is drawn small and quiet.
 */
@Composable
fun PrismSheet(
    onDismiss: () -> Unit,
    containerColor: Color = if (LocalIsDark.current && LocalAppSettings.current.pureBlack) Color.Black else MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color = contentColorFor(containerColor),
    dragHandle: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.(close: (then: () -> Unit) -> Unit) -> Unit,
) {
    val dismiss by rememberUpdatedState(onDismiss)
    val done = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val close: (() -> Unit) -> Unit = remember {
        { then ->
            if (done.compareAndSet(false, true)) {
                dismiss()
                then()
            }
        }
    }
    Dialog(onDismissRequest = { close {} }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.widthIn(min = 360.dp, max = 520.dp).padding(24.dp).testTag(SHEET_DIALOG_TAG),
            shape = RoundedCornerShape(24.dp),
            color = containerColor,
            contentColor = contentColor,
            shadowElevation = 12.dp,
        ) {
            Box {
                Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    if (dragHandle != null) dragHandle()
                    content(close)
                }
                // A window's way out besides Esc and a click outside: a close button in the corner.
                IconButton(onClick = { close {} }, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(36.dp).testTag("desktop:sheet:close")) {
                    Icon(PrismIcons.Close, tr(R.string.close), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The phone's search field (Components.kt): a glass pill with the magnifier, and a clear button once typed in. */
@Composable
fun SearchField(query: String, hint: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, container: Color = Color.Unspecified) {
    val scheme = MaterialTheme.colorScheme
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    Row(
        modifier.fillMaxWidth().height(44.dp).clip(CircleShape)
            .background(if (container != Color.Unspecified) container else glassFill(1.4f)).border(1.dp, glassEdge(), CircleShape)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PrismIcons.Search, null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            androidx.compose.foundation.text.BasicTextField(
                query, onChange, singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(scheme.primary),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) IconButton(onClick = { onChange(""); focus.clearFocus() }) {
            Icon(PrismIcons.Close, tr(R.string.clear_search), Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
        }
    }
}
