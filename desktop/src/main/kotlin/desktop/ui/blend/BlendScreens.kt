package desktop.ui.blend

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.blend.BlendCode
import com.prism.music.data.blend.BlendSong
import com.prism.music.data.blend.TasteCode
import com.prism.music.data.db.BlendEntity
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.blend.DesktopBlends
import desktop.signin.connect.QrModules
import desktop.ui.components.CoverArt
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.launch

object BlendTags {
    const val SCREEN = "blend_screen"
    const val QR = "blend_qr"
    const val NAME_INPUT = "blend_name_input"
    const val COPY_CODE = "blend_copy_code"
    const val PASTE_INPUT = "blend_paste_input"
    const val PASTE_CLIPBOARD = "blend_paste_clipboard"
    const val MAKE_BLEND = "blend_make"
    const val FEEDBACK = "blend_feedback"
    const val SHARE_TOGGLE = "blend_share_toggle"
    const val SHARE_PREVIEW = "blend_share_preview"
    const val LIST_ITEM = "blend_item_"
    const val DETAIL = "blend_detail"
    const val DETAIL_MATCH = "blend_detail_match"
    const val DETAIL_PLAY = "blend_detail_play"
    const val DETAIL_SHUFFLE = "blend_detail_shuffle"
    const val DETAIL_REMOVE = "blend_detail_remove"
    const val DETAIL_SONG = "blend_detail_song_"
}

/**
 * Blend hub (B42): shows this computer's taste code as a scannable QR code (for a phone) and copyable text,
 * lets the listener paste a friend's code to make a Blend, and lists saved Blends.
 */
@Composable
fun BlendScreen(
    blends: DesktopBlends,
    onNavigate: (Route) -> Unit,
    onCopy: (String) -> Unit = desktop.ui.settings.DesktopClipboard::copy,
    onPaste: () -> String? = desktop.ui.settings.DesktopClipboard::paste,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shapes = PrismDesktopTheme.shapes
    val scope = rememberCoroutineScope()
    val saved by blends.blends.collectAsState(initial = emptyList())

    var displayName by remember { mutableStateOf(blends.myName) }
    var codeVersion by remember { mutableStateOf(0) }
    val myTaste by produceState<TasteCode?>(null, blends, codeVersion) {
        value = blends.myCode()
    }
    val myCodeText = remember(myTaste) { myTaste?.let(BlendCode::encode).orEmpty() }
    val qr = remember(myCodeText) {
        if (myCodeText.isNotEmpty()) runCatching { QrModules.of(myCodeText) }.getOrNull() else null
    }

    var copied by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }
    var pasteInput by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }

    fun submitCode(raw: String) {
        scope.launch {
            when (val res = blends.importCode(raw, mineEncoded = myCodeText.ifBlank { null })) {
                is DesktopBlends.ImportResult.Added -> {
                    pasteInput = ""
                    feedback = if (res.updated) tr(R.string.s_blend_is_up_to_date, res.name)
                    else tr(R.string.blend_with_made, res.name)
                }
                DesktopBlends.ImportResult.Yours -> feedback = tr(R.string.that_s_your_own_code)
                DesktopBlends.ImportResult.NotACode -> feedback = tr(R.string.that_isn_t_a_prism_blend)
            }
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 22.dp)
            .testTag(BlendTags.SCREEN),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = tr(R.string.blend),
                    style = MaterialTheme.typography.headlineMedium,
                    color = scheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = tr(R.string.d_blend_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
        }

        item(key = "cards") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.Top,
            ) {
                // Left card: Your QR code + name + copy.
                Surface(
                    shape = shapes.card,
                    color = scheme.surfaceContainer,
                    modifier = Modifier
                        .weight(1f)
                        .border(1.dp, scheme.outlineVariant, shapes.card),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = tr(R.string.your_code_let_a_friend_scan),
                            style = MaterialTheme.typography.titleMedium,
                            color = scheme.onSurface,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (qr != null) {
                                BlendQrCode(qr, Modifier.size(168.dp).testTag(BlendTags.QR))
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedTextField(
                                    value = displayName,
                                    onValueChange = {
                                        displayName = it
                                        blends.myName = it
                                        codeVersion++
                                    },
                                    label = { Text(tr(R.string.your_name_in_blends)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag(BlendTags.NAME_INPUT),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            if (myCodeText.isNotEmpty()) {
                                                onCopy(myCodeText)
                                                copied = true
                                            }
                                        },
                                        enabled = myCodeText.isNotEmpty(),
                                        modifier = Modifier.testTag(BlendTags.COPY_CODE),
                                    ) {
                                        Text(if (copied) tr(R.string.copied) else tr(R.string.d_blend_copy_code))
                                    }
                                    TextButton(
                                        onClick = { showPreview = !showPreview },
                                        modifier = Modifier.testTag(BlendTags.SHARE_TOGGLE),
                                    ) {
                                        Text(if (showPreview) tr(R.string.hide_what_you_share) else tr(R.string.what_you_share))
                                    }
                                }
                            }
                        }
                        if (showPreview && myTaste != null) {
                            val t = myTaste!!
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(shapes.rounded(10.dp))
                                    .background(scheme.surfaceContainerHigh)
                                    .padding(12.dp)
                                    .testTag(BlendTags.SHARE_PREVIEW),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val topArtists = t.artists.take(5).joinToString(", ") { it.name }
                                if (topArtists.isNotEmpty()) {
                                    Text(topArtists, style = MaterialTheme.typography.bodySmall, color = scheme.onSurface)
                                }
                                Text(
                                    "${t.artists.size} · ${t.songs.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                // Right card: Paste a friend's code.
                Surface(
                    shape = shapes.card,
                    color = scheme.surfaceContainer,
                    modifier = Modifier
                        .weight(1f)
                        .border(1.dp, scheme.outlineVariant, shapes.card),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = tr(R.string.paste_a_code),
                            style = MaterialTheme.typography.titleMedium,
                            color = scheme.onSurface,
                        )
                        OutlinedTextField(
                            value = pasteInput,
                            onValueChange = { pasteInput = it; feedback = null },
                            placeholder = { Text(tr(R.string.d_blend_paste_hint)) },
                            minLines = 3,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth().testTag(BlendTags.PASTE_INPUT),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val clip = onPaste().orEmpty()
                                    if (clip.isBlank()) {
                                        feedback = tr(R.string.copy_a_friend_s_code_first)
                                    } else {
                                        pasteInput = clip
                                        submitCode(clip)
                                    }
                                },
                                modifier = Modifier.testTag(BlendTags.PASTE_CLIPBOARD),
                            ) {
                                Text(tr(R.string.paste_a_code))
                            }
                            Button(
                                onClick = { submitCode(pasteInput) },
                                enabled = pasteInput.isNotBlank(),
                                modifier = Modifier.testTag(BlendTags.MAKE_BLEND),
                            ) {
                                Text(tr(R.string.make_the_blend))
                            }
                        }
                        feedback?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.primary,
                                modifier = Modifier.testTag(BlendTags.FEEDBACK),
                            )
                        }
                    }
                }
            }
        }

        if (saved.isNotEmpty()) {
            item(key = "your_blends_heading") {
                Text(
                    text = tr(R.string.your_blends),
                    style = MaterialTheme.typography.titleLarge,
                    color = scheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
            itemsIndexed(saved, key = { _, e -> e.friendWho }) { _, entity ->
                val computed = remember(entity) { blends.blendOf(entity) }
                Surface(
                    shape = shapes.card,
                    color = scheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shapes.card)
                        .border(1.dp, scheme.outlineVariant, shapes.card)
                        .clickable { onNavigate(Route.BlendDetail(entity.friendWho)) }
                        .testTag("${BlendTags.LIST_ITEM}${entity.friendWho}"),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = tr(R.string.blend_2, entity.friendName),
                                style = MaterialTheme.typography.titleMedium,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            computed?.let { b ->
                                Text(
                                    text = tr(R.string.taste_match, b.match.toString()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.primary,
                                )
                                if (b.sharedArtists.isNotEmpty()) {
                                    Text(
                                        text = tr(R.string.you_both_play, b.sharedArtists.take(3).joinToString(", ")),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Detail view for one saved Blend (B42): taste match score, shared artists & genres, Play / Shuffle / Remove,
 * and the blended song list with who-contributed labels.
 */
@Composable
fun BlendDetailScreen(
    who: String,
    blends: DesktopBlends,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onShuffleSongs: (List<Song>) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shapes = PrismDesktopTheme.shapes
    val scope = rememberCoroutineScope()

    var entity by remember(who) { mutableStateOf<BlendEntity?>(null) }
    LaunchedEffect(who, blends) {
        entity = blends.get(who)
    }

    val current = entity
    val computed = remember(current) { current?.let(blends::blendOf) }
    val songs = remember(computed) { computed?.songs?.map { blends.songOf(it.song) }.orEmpty() }

    if (current == null || computed == null) {
        Box(modifier.fillMaxSize().testTag(BlendTags.DETAIL), contentAlignment = Alignment.Center) {
            Text(tr(R.string.blend), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
        }
        return
    }

    val myWho = blends.myWho
    val firstIsMe = computed.people.first.who == myWho

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 22.dp)
            .testTag(BlendTags.DETAIL),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "detail_header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = tr(R.string.blend_2, current.friendName),
                    style = MaterialTheme.typography.headlineMedium,
                    color = scheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = tr(R.string.taste_match, computed.match.toString()),
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.primary,
                    modifier = Modifier.testTag(BlendTags.DETAIL_MATCH),
                )
                if (computed.sharedArtists.isNotEmpty()) {
                    Text(
                        text = tr(R.string.you_both_play, computed.sharedArtists.take(5).joinToString(", ")),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (computed.sharedGenres.isNotEmpty()) {
                    Text(
                        text = tr(R.string.shared_genres, computed.sharedGenres.take(4).joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { if (songs.isNotEmpty()) onPlaySongs(songs, 0) },
                        enabled = songs.isNotEmpty(),
                        modifier = Modifier.testTag(BlendTags.DETAIL_PLAY),
                    ) { Text(tr(R.string.play)) }
                    OutlinedButton(
                        onClick = { if (songs.isNotEmpty()) onShuffleSongs(songs) },
                        enabled = songs.isNotEmpty(),
                        modifier = Modifier.testTag(BlendTags.DETAIL_SHUFFLE),
                    ) { Text(tr(R.string.shuffle)) }
                    TextButton(
                        onClick = {
                            scope.launch {
                                blends.remove(who)
                                onBack()
                            }
                        },
                        modifier = Modifier.testTag(BlendTags.DETAIL_REMOVE),
                    ) { Text(tr(R.string.remove_this_blend), color = MaterialTheme.colorScheme.error) }
                }
            }
        }

        itemsIndexed(computed.songs, key = { _, bs -> bs.song.id }) { idx, bs ->
            val song = songs[idx]
            val fromLabel = when (bs.from) {
                BlendSong.BOTH -> tr(R.string.both_of_you)
                BlendSong.FIRST -> if (firstIsMe) tr(R.string.you) else current.friendName
                else -> if (firstIsMe) current.friendName else tr(R.string.you)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.rounded(10.dp))
                    .clickable { onPlaySongs(songs, idx) }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .testTag("${BlendTags.DETAIL_SONG}$idx"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CoverArt(
                    thumbnail = song.thumbnail,
                    seedKey = song.id,
                    modifier = Modifier.size(44.dp),
                    contentDescription = song.title,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = song.artistText,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = fromLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Crisp ZXing QR code drawn on a white rounded card so a phone camera can scan it cleanly. */
@Composable
private fun BlendQrCode(qr: QrModules, modifier: Modifier = Modifier) {
    val desc = tr(R.string.your_code_let_a_friend_scan)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .padding(10.dp)
            .semantics { contentDescription = desc },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cell = minOf(size.width, size.height) / qr.size
            for (y in 0 until qr.size) {
                for (x in 0 until qr.size) {
                    if (qr.dark(x, y)) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset(x * cell, y * cell),
                            size = Size(cell + 0.5f, cell + 0.5f),
                        )
                    }
                }
            }
        }
    }
}
