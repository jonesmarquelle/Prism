package desktop.data.backup

import desktop.data.DesktopDatabase
import desktop.data.DesktopPaths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Where bringing a phone's library over is. */
sealed interface BringState {
    data object Idle : BringState
    data object Working : BringState

    /** This computer has plays or likes of its own: bringing the phone's library replaces them (a copy is kept). */
    data class AskReplace(val file: File) : BringState

    data class Done(val songs: Int, val plays: Int, val keptCopy: File) : BringState

    /** The backup was made without "Listening history & Replay", so it has no library in it. */
    data object NoLibrary : BringState

    data class Failed(val reason: String) : BringState
}

/**
 * Brings the library (plays, likes, Prism's own playlists and the rest of the phone's database) from a phone backup
 * into [database] with [importLibrary], off the UI thread, one at a time. When this computer already has a library of
 * its own it asks first ([BringState.AskReplace]); the replaced file is kept in [keepIn].
 */
class LibraryImporter(
    private val database: DesktopDatabase,
    private val scope: CoroutineScope,
    private val workRoot: File = DesktopPaths.workDir,
    private val keepIn: File = DesktopPaths.keptDir,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow<BringState>(BringState.Idle)
    val state: StateFlow<BringState> = _state.asStateFlow()
    private var job: Job? = null

    /** Brings [file]'s library over; ignored while one is already on its way. */
    fun start(file: File, replace: Boolean = false) {
        if (job?.isActive == true) return
        _state.value = BringState.Working
        job = scope.launch {
            _state.value = try {
                withContext(io) {
                    PhoneBackup.read(file, workRoot).use { backup -> importLibrary(backup, database, replace, keepIn) }
                }.let { r ->
                    when (r) {
                        is LibraryImport.Imported -> BringState.Done(r.songs, r.plays, r.keptCopy)
                        LibraryImport.DesktopHasLibrary -> BringState.AskReplace(file)
                        LibraryImport.NoLibraryInBackup -> BringState.NoLibrary
                    }
                }
            } catch (e: PhoneBackupException) {
                BringState.Failed(e.message ?: BringLibraryStrings.FAILED)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                System.err.println("bringing the library failed: $e")
                BringState.Failed(BringLibraryStrings.FAILED)
            }
        }
    }

    /** The answer to [BringState.AskReplace]: yes replaces this computer's library, no leaves it as it is. */
    fun answerReplace(yes: Boolean) {
        val ask = _state.value as? BringState.AskReplace ?: return
        if (yes) start(ask.file, replace = true) else _state.value = BringState.Idle
    }

    /** Back to the start once a result has been read. */
    fun dismiss() {
        if (_state.value != BringState.Working) _state.value = BringState.Idle
    }
}

/** The words for bringing a library over (resolved from `desktop_strings.xml` / phone `strings.xml`). */
object BringLibraryStrings {
    val TITLE: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_title)
    val HOW: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_how)
    val CHOOSE: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_choose)
    val WORKING: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_working)
    /** "Done: 120 songs and 3,400 plays are here now.", each count in its plural (the phone's n_songs and n_plays). */
    fun done(songs: Int, plays: Int): String = com.prism.music.tr(
        com.prism.music.R.string.d_bring_done,
        com.prism.music.trp(com.prism.music.R.plurals.n_songs, songs),
        com.prism.music.trp(com.prism.music.R.plurals.n_plays, plays),
    )
    val KEPT: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_kept)
    val ASK_TITLE: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_ask_title)
    val ASK_TEXT: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_ask_text)
    val REPLACE: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_replace)
    val CANCEL: String get() = com.prism.music.tr(com.prism.music.R.string.cancel)
    val NO_LIBRARY: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_no_library)
    val FAILED: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_failed)
    val OK: String get() = com.prism.music.tr(com.prism.music.R.string.d_ok)
    val NO_DATABASE: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_no_database)

    /** Shown at the top when the library on this computer is from a newer Prism. */
    val TOO_NEW: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_too_new)
    val UNREADABLE: String get() = com.prism.music.tr(com.prism.music.R.string.d_bring_unreadable)
    val DISMISS: String get() = com.prism.music.tr(com.prism.music.R.string.dismiss)
}
