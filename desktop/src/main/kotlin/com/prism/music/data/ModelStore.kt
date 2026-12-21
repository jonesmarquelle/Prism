package com.prism.music.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Desktop stand-in for the phone's ModelStore as far as the lyrics page reads it (the Japanese reading data's state).
 * The desktop romanizes with its own dictionary (desktop.ui.lyrics.DesktopRomanizer), so nothing is downloaded here:
 * every model reads as missing and the lyrics page never offers the download ([AppContainer.Romanizing.needsJapanese]
 * stays false).
 */
class ModelStore {
    enum class Model { JAPANESE, SING_MODEL }

    sealed interface State {
        data object Missing : State
        data class Downloading(val fraction: Float) : State
        data object Ready : State
        data class Failed(val message: String) : State
    }

    val states: StateFlow<Map<Model, State>> = MutableStateFlow(Model.entries.associateWith { State.Missing })

    @Suppress("UNUSED_PARAMETER", "RedundantSuspendModifier")
    suspend fun download(m: Model): Boolean = false
}
