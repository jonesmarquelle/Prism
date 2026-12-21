package com.prism.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalIsDark

/**
 * Desktop stand-in for the phone's ActionSheet (ActionSheet.kt: the menus behind ⋯, in the frosted look), for the shared
 * lyrics' source sheet. The same sheet body over the desktop's [PrismSheet] (a window's dialog); the phone's file also
 * holds its menu rows, which clash with the desktop's sheet parts, so it isn't shared whole yet. For `:core-ui`: split
 * ActionSheet from ActionItem/SheetItem.
 */
@Composable
fun ActionSheet(
    art: String?,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(close: (then: () -> Unit) -> Unit) -> Unit,
) {
    val settings = LocalAppSettings.current
    val dark = LocalIsDark.current
    val black = dark && settings.pureBlack
    val frosted = settings.frostedPages && !black
    val palette = rememberArtPalette(art)
    val frost = rememberFrost(art)
    val scheme = MaterialTheme.colorScheme
    ArtworkAccent(palette) {
        PrismSheet(
            onDismiss,
            containerColor = when {
                black -> Color.Black
                frosted -> palette?.settle(dark) ?: scheme.surfaceContainerLow
                else -> scheme.surfaceContainerLow
            },
            contentColor = scheme.onSurface,
            dragHandle = null,
        ) { close ->
            Box {
                if (frosted) FrostedBackdrop(frost, palette, 200.dp, { 0f }, Modifier.matchParentSize(), parallax = 0f)
                CompositionLocalProvider(LocalFrosted provides frosted) {
                    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.86f
                    Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState())) {
                        Spacer(Modifier.height(14.dp))
                        content(close)
                        Spacer(Modifier.height(22.dp))
                    }
                }
            }
        }
    }
}
