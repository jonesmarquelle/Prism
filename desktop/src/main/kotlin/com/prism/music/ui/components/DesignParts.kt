package com.prism.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

// Desktop stand-in for the pieces of the phone's ui/components/Design.kt that the shared settings kit reaches
// (SettingsKit.kt, SettingsRows.kt): the chip, the segmented capsule, wrapping choices and the eyebrow label. The
// drawing is the phone's, unchanged. The rest of that file (page headers, sub-pages) reads the phone's navigator.
// For the `:core-ui` move: Design.kt's kit half can move as is once its page headers are split off.

/** A choice: a glass pill, lifted and ringed in split light when picked ([idle] fills an unpicked one, where asked). */
@Composable
fun PrismChip(
    selected: Boolean, onClick: () -> Unit, label: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
    idle: Color = Color.Unspecified,
) {
    val scheme = MaterialTheme.colorScheme
    val quiet = glassFill(1.2f)
    val lifted = glassFill(2.6f)
    val bg by animateColorAsState(if (selected) lifted else if (idle != Color.Unspecified) idle else quiet, tween(180), label = "chipBg")
    val fg by animateColorAsState(if (selected) scheme.onSurface else scheme.onSurfaceVariant, tween(180), label = "chipFg")
    Row(
        modifier.height(36.dp).clip(CircleShape).background(bg)
            .then(if (selected) Modifier.spectrumRing(CircleShape) else Modifier.border(1.dp, glassEdge(), CircleShape))
            .semantics { this.selected = selected }
            .clickable(onClick = onClick).padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp), tint = fg); Spacer(Modifier.width(6.dp)) }
        Text(label, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Two to four options side by side in one glass capsule; the picked one is lifted out and ringed in split light. */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val lifted = glassFill(3f)
    Row(
        modifier.fillMaxWidth().height(48.dp).clip(CircleShape).background(glassFill(1.2f)).border(1.dp, glassEdge(), CircleShape).padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { o ->
            val on = o == selected
            val bg by animateColorAsState(if (on) lifted else Color.Transparent, tween(180), label = "seg")
            val fg by animateColorAsState(if (on) scheme.onSurface else scheme.onSurfaceVariant, tween(180), label = "segInk")
            Box(
                Modifier.weight(1f).fillMaxHeight().clip(CircleShape).background(bg)
                    .then(if (on) Modifier.spectrumRing(CircleShape, 1.2.dp) else Modifier)
                    .semantics { this.selected = on }.clickable { onSelect(o) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(o), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = fg, modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
        }
    }
}

/** Choices that wrap onto more lines when there are many. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceFlow(options: List<T>, selected: (T) -> Boolean, label: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> PrismChip(selected(o), { onSelect(o) }, label(o)) }
    }
}

/** A small uppercase label over a group: the overline style, widely spaced, quiet. */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text.uppercase(), modifier, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.1.em),
        color = color, maxLines = 1,
    )
}

/**
 * The phone's Artwork (Components.kt), as the shared Replay cards call it: a cover in [shape] over a quiet tile with
 * [placeholderIcon] until it loads, through the desktop's own cover loader (desktop.ui.components.CoverArt).
 */
@Composable
fun Artwork(
    url: String?,
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    @Suppress("UNUSED_PARAMETER") size: Int = 544,
    placeholderIcon: androidx.compose.ui.graphics.vector.ImageVector = com.prism.music.ui.theme.PrismIcons.Song,
) {
    val scheme = MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Box(
        modifier.clip(shape).background(scheme.surfaceContainerHigh),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        androidx.compose.material3.Icon(placeholderIcon, null, tint = scheme.onSurface.copy(alpha = 0.28f), modifier = Modifier.fillMaxSize(0.36f))
        if (url != null) desktop.ui.components.CoverArt(url, seedKey = url, shape = shape, modifier = Modifier.fillMaxSize())
    }
}
