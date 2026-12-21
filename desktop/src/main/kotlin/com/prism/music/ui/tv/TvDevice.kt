package com.prism.music.ui.tv

import android.content.Context

/** Desktop stand-in for the phone's TV check (the shared support asks never ask on a TV): a computer is never one. */
object TvDevice {
    @Suppress("UNUSED_PARAMETER")
    fun isTv(context: Context): Boolean = false
}
