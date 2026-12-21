package desktop.ui.about

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import desktop.app.BuildInfo
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** About Prism: the version, Prism's own license and source, then every library the app ships with its license. */
@Composable
fun AboutScreen(modifier: Modifier = Modifier) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val uri = LocalUriHandler.current

    Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("screen_about")) {
        Column(
            Modifier.widthIn(max = 760.dp).padding(horizontal = spacing.xl, vertical = spacing.lg),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(AboutStrings.ABOUT_PRISM, style = MaterialTheme.typography.headlineLarge, color = colors.material.onSurface)
                Text(
                    versionLine(BuildInfo.VERSION, BuildInfo.PREVIEW),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.material.onSurfaceVariant,
                )
            }
            Group(AboutStrings.APP_NAME) {
                Note(AboutStrings.FREE_SOFTWARE)
                Item(
                    AboutStrings.SOURCE_CODE,
                    Licenses.SOURCE_URL.removePrefix("https://"),
                    tag = "about_source",
                    onClick = { runCatching { uri.openUri(Licenses.SOURCE_URL) } },
                ) { TrailingIcon(PrismIcons.OpenInNew) }
                LicenseRow(AboutStrings.GPL_3, AboutStrings.PRISMS_LICENSE, listOf(Licenses.PRISM_TEXT))
            }
            Group(AboutStrings.BUILT_WITH) {
                Note(AboutStrings.TAP_ONE)
                Licenses.libraries.forEach { LicenseRow(it.name, "${it.license} · ${it.by}", it.texts, it.url) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface)
        Column(Modifier.fillMaxWidth().clip(shapes.card).background(colors.tileSurface).padding(vertical = 6.dp)) {
            content()
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = PrismDesktopTheme.colors.material.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
    )
}

@Composable
private fun Item(title: String, subtitle: String, tag: String, onClick: () -> Unit, trailing: @Composable () -> Unit) {
    val colors = PrismDesktopTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurface)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.material.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}

@Composable
private fun TrailingIcon(icon: ImageVector, modifier: Modifier = Modifier) {
    Icon(icon, null, tint = PrismDesktopTheme.colors.material.onSurfaceVariant, modifier = modifier.size(18.dp))
}

/** A library or license that opens in place to show its project link and full license text. */
@Composable
private fun LicenseRow(title: String, subtitle: String, texts: List<String>, url: String? = null) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    Item(title, subtitle, tag = "license_row_$title", onClick = { open = !open }) {
        TrailingIcon(PrismIcons.ChevronDown, Modifier.rotate(if (open) 180f else 0f))
    }
    AnimatedVisibility(open) {
        Column {
            if (url != null) {
                Item(AboutStrings.PROJECT_PAGE, url.removePrefix("https://"), tag = "license_link_$title", onClick = {
                    runCatching { uri.openUri(url) }
                }) { TrailingIcon(PrismIcons.OpenInNew) }
            }
            LicenseText(texts, tag = "license_text_$title", Modifier.padding(start = 18.dp, end = 18.dp, bottom = 12.dp))
        }
    }
}

@Composable
private fun LicenseText(names: List<String>, tag: String, modifier: Modifier) {
    val text by produceState<String?>(null, names) {
        value = withContext(Dispatchers.IO) {
            names.mapNotNull { Licenses.readText(it)?.let(Licenses::reflow) }.joinToString("\n\n\n")
        }
    }
    SelectionContainer(modifier) {
        Text(
            text ?: "",
            style = MaterialTheme.typography.bodySmall,
            color = PrismDesktopTheme.colors.material.onSurfaceVariant,
            modifier = Modifier.testTag(tag),
        )
    }
}

/** About's version line: "Version 1.8.9.6", or "Version 1.8.9.6 (preview)" while the desktop is a preview. */
internal fun versionLine(version: String, preview: Boolean): String =
    (if (preview) AboutStrings.VERSION_PREVIEW else AboutStrings.VERSION).format(version)
