package androidx.datastore.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.properties.ReadOnlyProperty

/**
 * Desktop stand-in for Android's `preferencesDataStore(name)` delegate (datastore-preferences, Android only), so the
 * phone's Settings.kt compiles and runs unchanged. The store is DataStore's own Preferences store on the JVM
 * (datastore-preferences-core), in the Context's data folder at `datastore/<name>.preferences_pb`, where Android keeps
 * it too. DataStore allows one store per file per process: every Context with the same folder gets the same one.
 *
 * One difference from the phone: the YouTube sign-in ([SecretKeys.NAMES], the cookie above all) is never written to
 * this file. The desktop keeps it sealed with Windows' protection (desktop.signin.SignInStore, `sign-in.bin`) and puts it
 * into the settings at start, where it is held in memory only ([MemoryKeysStore]).
 */
fun preferencesDataStore(name: String): ReadOnlyProperty<Context, DataStore<Preferences>> =
    ReadOnlyProperty { context, _ -> DesktopDataStores.forFile(DesktopDataStores.fileOf(context.dataDir, name)) }

/** The settings that are held in memory only, never in the store's file. */
object SecretKeys {
    /** The phone's sign-in keys (its backup's "Accounts" part: SettingsRepository.accountKeys). */
    val NAMES: Set<String> = setOf(
        "cookie", "visitor_data", "data_sync_id", "auth_user", "account_name", "account_email", "account_avatar", "account_saved_at",
    )
}

/** The stores open in this process, one per file. */
object DesktopDataStores {
    private val open = ConcurrentHashMap<String, DataStore<Preferences>>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** Where the store called [name] lives under [dataDir]. */
    fun fileOf(dataDir: File, name: String): File = File(File(dataDir, "datastore"), "$name.preferences_pb")

    /** The one store for [file] in this process. */
    fun forFile(file: File): DataStore<Preferences> = open.getOrPut(file.canonicalPath) {
        file.parentFile?.mkdirs()
        MemoryKeysStore(PreferenceDataStoreFactory.create(scope = scope) { file.canonicalFile }, SecretKeys.NAMES)
    }
}

/**
 * A Preferences store whose keys named in [memoryOnly] are kept in memory: reads see them as if stored, writes keep them
 * out of [file]'s bytes. One that is in the file already (written before this store kept them apart) is left out when
 * read and gone from the file at the next write.
 */
internal class MemoryKeysStore(private val file: DataStore<Preferences>, private val memoryOnly: Set<String>) : DataStore<Preferences> {
    private val memory = MutableStateFlow(emptyPreferences())
    private val lock = Mutex()

    override val data: Flow<Preferences> = combine(file.data, memory) { f, m -> merged(f, m) }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = lock.withLock {
        var kept = memory.value
        val out = file.updateData { f ->
            val next = transform(merged(f, memory.value))
            kept = only(next, keep = true)
            only(next, keep = false)
        }
        memory.value = kept
        merged(out, kept)
    }

    private fun merged(f: Preferences, m: Preferences): Preferences {
        val p = only(f, keep = false).toMutablePreferences()
        @Suppress("UNCHECKED_CAST")
        m.asMap().forEach { (k, v) -> p[k as Preferences.Key<Any>] = v }
        return p.toPreferences()
    }

    /** [p]'s memory-only keys ([keep]) or everything else. */
    private fun only(p: Preferences, keep: Boolean): Preferences {
        val out: MutablePreferences = p.toMutablePreferences()
        out.asMap().keys.filter { (it.name in memoryOnly) != keep }.forEach {
            @Suppress("UNCHECKED_CAST") out.remove(it as Preferences.Key<Any>)
        }
        return out.toPreferences()
    }
}
