package desktop.ui.signin

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import desktop.signin.Account
import desktop.signin.SignInController
import desktop.signin.SignInResult
import desktop.signin.SignInStrings
import desktop.signin.connect.ConnectNote
import desktop.signin.connect.PendingSwitch
import desktop.signin.connect.QrModules
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sign in (plan D5): bring the YouTube Music sign-in from the phone over Prism Connect (a QR code and its link, a
 * short code), or from a phone backup file. Signed in, it shows the account and Sign out instead.
 */
@Composable
fun SignInScreen(
    controller: SignInController,
    modifier: Modifier = Modifier,
    /** More of the account page below sign-in (bringing a phone's library over). */
    extra: @Composable () -> Unit = {},
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val account by controller.account.collectAsState()

    Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("screen_signin")) {
        Column(
            Modifier.widthIn(max = 820.dp).padding(horizontal = spacing.xl, vertical = spacing.lg),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            val a = account
            val phones by controller.phones.collectAsState()
            val switch by controller.switch.collectAsState()
            val signOutProblem by controller.signOutProblem.collectAsState()
            switch?.let { SwitchAsk(it, onAnswer = controller::answerSwitch) }
            if (a != null) {
                SignedIn(
                    a, hasPhones = phones.isNotEmpty(),
                    onSignOut = { forget -> controller.signOut(forgetPhones = forget) },
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(SignInStrings.TITLE, style = MaterialTheme.typography.headlineLarge, color = colors.material.onSurface)
                    Text(SignInStrings.INTRO, style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant)
                    signOutProblem?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.material.error, modifier = Modifier.testTag("signin_sign_out_problem"))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    FromPhone(controller, Modifier.weight(1f))
                    FromBackup(controller, Modifier.weight(1f))
                }
            }
            if (phones.isNotEmpty()) PairedPhones(phones, onForget = { controller.forget(it) })
            extra()
        }
    }
}

@Composable
private fun Card(tag: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = PrismDesktopTheme.colors
    Column(
        modifier.clip(PrismDesktopTheme.shapes.card).background(colors.tileSurface).padding(22.dp).testTag(tag),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@Composable
private fun FromPhone(controller: SignInController, modifier: Modifier) {
    val colors = PrismDesktopTheme.colors
    // Listening only while this panel shows.
    DisposableEffect(controller) {
        controller.openPhone()
        onDispose { controller.closePhone() }
    }
    val code by controller.code.collectAsState()
    val problem by controller.problem.collectAsState()
    val note by controller.note.collectAsState()
    val link = remember(code, problem) { if (problem == null) controller.link() else null }
    var copied by remember(link) { mutableStateOf(false) }

    Card("signin_phone", modifier) {
        Text(SignInStrings.FROM_PHONE, style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface)
        val p = problem
        if (p != null) {
            Body(p, Modifier.testTag("signin_phone_problem"))
        } else {
            Body(SignInStrings.FROM_PHONE_HOW)
            if (link != null) {
                Qr(link, Modifier.align(Alignment.CenterHorizontally).padding(vertical = 6.dp))
                code?.let { c ->
                    Text(
                        SignInStrings.OR_ENTER.format(c.chunked(3).joinToString(" ")),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.material.onSurface,
                        modifier = Modifier.align(Alignment.CenterHorizontally).testTag("signin_code"),
                    )
                }
                Small(SignInStrings.LINK)
                SelectionContainer {
                    Text(
                        link, style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant,
                        maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("signin_link"),
                    )
                }
                OutlinedButton(onClick = { copied = copyText(link) }, modifier = Modifier.testTag("signin_copy_link")) {
                    Text(if (copied) SignInStrings.COPIED else SignInStrings.COPY_LINK)
                }
            } else {
                Body(SignInStrings.WAITING)
            }
            when (val n = note) {
                is ConnectNote.Paired -> Body(pairedNote(n), Modifier.testTag("signin_note"))
                is ConnectNote.Refused -> Body(n.reason, Modifier.testTag("signin_note"))
                is ConnectNote.PhoneTooOld -> Body(SignInStrings.PHONE_TOO_OLD, Modifier.testTag("signin_note"))
                is ConnectNote.SignedIn, null -> Unit
            }
        }
        Small(SignInStrings.PHONE_VERSION, Modifier.testTag("signin_phone_version"))
        // Windows asks once whether Prism may use the network, and a Public network hides the phone (with the QR only).
        if (problem == null && link != null) Small(com.prism.music.tr(com.prism.music.R.string.d_sync_firewall), Modifier.testTag("signin_firewall"))
    }
}

@Composable
private fun FromBackup(controller: SignInController, modifier: Modifier) {
    val colors = PrismDesktopTheme.colors
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Card("signin_backup", modifier) {
        Text(SignInStrings.FROM_BACKUP, style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface)
        Body(SignInStrings.FROM_BACKUP_HOW)
        Button(
            enabled = !busy,
            onClick = {
                val file = controller.pickBackup() ?: return@Button
                busy = true
                scope.launch {
                    val r = withContext(Dispatchers.IO) { controller.signInFromBackup(file) }
                    message = (r as? SignInResult.Refused)?.reason
                    busy = false
                }
            },
            modifier = Modifier.testTag("signin_choose_file"),
        ) { Text(SignInStrings.CHOOSE_FILE) }
        message?.let { Body(it, Modifier.testTag("signin_backup_message")) }
    }
}

@Composable
private fun SignedIn(account: Account, hasPhones: Boolean, onSignOut: (forgetPhones: Boolean) -> Unit) {
    val colors = PrismDesktopTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(SignInStrings.ACCOUNT, style = MaterialTheme.typography.headlineLarge, color = colors.material.onSurface)
    }
    Card("signin_account") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Avatar(account, Modifier.size(56.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    account.name.ifBlank { SignInStrings.SIGNED_IN },
                    style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface,
                    modifier = Modifier.testTag("signin_account_name"),
                )
                if (account.email.isNotBlank()) {
                    Text(account.email, style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant, modifier = Modifier.testTag("signin_account_email"))
                }
            }
        }
        Small(SignInStrings.SIGN_OUT_NOTE)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { onSignOut(false) }, modifier = Modifier.testTag("signin_sign_out")) { Text(SignInStrings.SIGN_OUT) }
            if (hasPhones) {
                OutlinedButton(onClick = { onSignOut(true) }, modifier = Modifier.testTag("signin_sign_out_forget")) {
                    Text(SignInStrings.SIGN_OUT_AND_FORGET)
                }
            }
        }
    }
}

/** Phones paired with this computer, each with Forget (a phone sold or lent can't send a sign-in here any more). */
@Composable
private fun PairedPhones(phones: Map<String, String>, onForget: (String) -> Unit) {
    val colors = PrismDesktopTheme.colors
    Card("signin_paired") {
        Text(SignInStrings.PAIRED_PHONES, style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface)
        Body(SignInStrings.PAIRED_PHONES_NOTE)
        phones.entries.sortedBy { it.value.lowercase() }.forEach { (id, phone) ->
            Row(
                Modifier.fillMaxWidth().testTag("signin_paired_phone"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    phone, style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = { onForget(id) }, modifier = Modifier.testTag("signin_forget_$id")) { Text(SignInStrings.FORGET) }
            }
        }
    }
}

/** A paired phone's sign-in to another account: nothing changes here until this is answered. */
@Composable
private fun SwitchAsk(ask: PendingSwitch, onAnswer: (Boolean) -> Unit) {
    val colors = PrismDesktopTheme.colors
    fun who(a: Account) = a.email.ifBlank { a.name }.ifBlank { SignInStrings.ANOTHER_ACCOUNT }
    Card("signin_switch") {
        Text(SignInStrings.SWITCH_TITLE, style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface)
        Body(SignInStrings.SWITCH_ASK.format(ask.from, who(ask.incoming), who(ask.current)))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { onAnswer(true) }, modifier = Modifier.testTag("signin_switch_yes")) { Text(SignInStrings.SWITCH_YES) }
            OutlinedButton(onClick = { onAnswer(false) }, modifier = Modifier.testTag("signin_switch_no")) { Text(SignInStrings.SWITCH_NO) }
        }
    }
}

/** The account's picture, or its first letter on a colored circle while it loads (or when there's none). */
@Composable
internal fun Avatar(account: Account, modifier: Modifier) {
    val colors = PrismDesktopTheme.colors
    val loader = LocalDesktopImageLoader.current
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, account.avatar, loader) {
        value = if (account.avatar.isNotBlank() && loader != null) runCatching { loader.load(account.avatar) }.getOrNull() else null
    }
    Box(modifier.clip(CircleShape).background(colors.material.primary), contentAlignment = Alignment.Center) {
        val img = image
        if (img != null) {
            Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(
                (account.name.ifBlank { account.email }.firstOrNull { it.isLetterOrDigit() } ?: '?').uppercase(),
                style = MaterialTheme.typography.titleMedium, color = colors.material.onPrimary,
            )
        }
    }
}

/**
 * Paired: a sign-in is still to come, unless it was a pairing for sync alone (a signed-out phone scanned the QR, or one
 * typed the code), which says so and how to sign in too.
 */
internal fun pairedNote(n: ConnectNote.Paired): String = (if (n.sync) SignInStrings.PAIRED_FOR_SYNC else SignInStrings.PAIRED_WITH).format(n.from)

/** The pairing link as a QR code: dark modules on white with a quiet margin, so any phone camera reads it. */
@Composable
internal fun Qr(link: String, modifier: Modifier) {
    val qr = remember(link) { runCatching { QrModules.of(link) }.getOrNull() } ?: return
    Box(
        modifier.size(184.dp).clip(PrismDesktopTheme.shapes.tile).background(Color.White)
            .border(1.dp, Color.Black.copy(alpha = 0.08f), PrismDesktopTheme.shapes.tile).padding(12.dp)
            .semantics { contentDescription = "QR code" }.testTag("signin_qr"),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cell = size.minDimension / qr.size
            for (y in 0 until qr.size) for (x in 0 until qr.size) {
                if (qr.dark(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

@Composable
private fun Body(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = PrismDesktopTheme.colors.material.onSurfaceVariant, modifier = modifier)
}

@Composable
private fun Small(text: String, modifier: Modifier = Modifier) {
    Spacer(Modifier.height(2.dp))
    Text(text, style = MaterialTheme.typography.bodySmall, color = PrismDesktopTheme.colors.material.onSurfaceVariant, modifier = modifier)
}

private fun copyText(text: String): Boolean = runCatching {
    java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null)
    true
}.getOrDefault(false)
