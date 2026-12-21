package desktop.data

import com.prism.music.data.prefs.EqPresetStore
import com.prism.music.data.prefs.EqSettings
import com.prism.music.data.prefs.SavedEq

/**
 * Your equalizer presets on the desktop: the phone's own store (com.prism.music.data.prefs.EqPresetStore: saved under a
 * name, shared as a code, one picked for a sound device), the preset playing now, and renaming one.
 */
object EqPresetsOnDesktop {
    /** The equalizer the player uses: [eq] as set, or the preset picked for [output], the device Prism plays to. */
    fun effective(eq: EqSettings, output: HeadphoneCorrections.Output?, store: EqPresetStore?): EqSettings =
        if (store == null) eq else EqPresetStore.effective(eq, output?.key, store.outputs.value, store.saved.value)

    /**
     * Renames your preset [from] to [to] (trimmed, at most the phone's length); the devices that played through it keep
     * it. False, changing nothing, when there's no such preset, the name is blank, or another of yours has it.
     */
    fun rename(store: EqPresetStore, from: String, to: String): Boolean {
        val name = to.trim().take(SavedEq.MAX_NAME)
        val preset = store.saved.value.firstOrNull { it.name == from } ?: return false
        if (name.isBlank()) return false
        if (name == from) return true
        if (store.saved.value.any { it.name.equals(name, ignoreCase = true) && it.name != from }) return false
        val bound = store.outputs.value.filterValues { it == from }.keys
        store.delete(from)
        store.add(preset.copy(name = name))
        bound.forEach { store.bind(it, name) }
        return true
    }
}
