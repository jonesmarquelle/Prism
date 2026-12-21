package desktop.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Tray
import desktop.player.PlayerState
import desktop.ui.about.AboutStrings
import java.awt.SystemTray

@Composable
fun ApplicationScope.DesktopTray(
    state: PlayerState,
    /** Prism's notifications are shown from the tray icon (Windows shows them under Prism's name); null: none. */
    notifier: desktop.services.DesktopNotifier? = null,
    liked: Boolean = false,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit = {},
    onOpenMain: () -> Unit,
    onToggleMiniPlayer: () -> Unit,
    onOpenAbout: () -> Unit,
    onQuit: () -> Unit,
) {
    if (!runCatching { SystemTray.isSupported() }.getOrDefault(false)) return
    val icon = AppIcon.painter
    val header = state.current?.let { "${it.title} · ${it.artistText}" } ?: "Prism"
    val hasTrack = state.current != null
    val likeLabel = when {
        liked -> com.prism.music.tr(com.prism.music.R.string.unlike)
        else -> com.prism.music.tr(com.prism.music.R.string.widget_like)
    }

    val trayState = androidx.compose.ui.window.rememberTrayState()
    if (notifier != null) androidx.compose.runtime.DisposableEffect(notifier, trayState) {
        notifier.show = { title, text -> trayState.sendNotification(androidx.compose.ui.window.Notification(title, text, androidx.compose.ui.window.Notification.Type.None)) }
        onDispose { notifier.show = null }
    }
    Tray(
        state = trayState,
        icon = icon,
        tooltip = header,
        onAction = onOpenMain,
        menu = {
            Item(header, enabled = false, onClick = {})
            Separator()
            Item(if (state.playing) com.prism.music.tr(com.prism.music.R.string.widget_pause) else com.prism.music.tr(com.prism.music.R.string.widget_play), onClick = onTogglePlay)
            Item(com.prism.music.tr(com.prism.music.R.string.widget_next), onClick = onNext)
            Item(likeLabel, enabled = hasTrack, onClick = onToggleLike)
            Separator()
            Item(com.prism.music.tr(com.prism.music.R.string.d_open_prism), onClick = onOpenMain)
            Item(com.prism.music.tr(com.prism.music.R.string.d_mini_player), onClick = onToggleMiniPlayer)
            Item(AboutStrings.ABOUT_PRISM, onClick = onOpenAbout)
            Separator()
            Item(com.prism.music.tr(com.prism.music.R.string.d_quit), onClick = onQuit)
        },
    )
}
