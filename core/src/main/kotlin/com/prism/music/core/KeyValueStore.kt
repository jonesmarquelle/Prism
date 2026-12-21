package com.prism.music.core

import java.util.concurrent.ConcurrentHashMap

/**
 * A small store of string values kept between runs (the phone app's SharedPreferences, `asStore()` there; a file on the
 * desktop). :core keeps what it learns in these: the way that works on each network, lyric choices and word timings,
 * Premium seen on this sign-in. Writes may be saved in the background, as SharedPreferences' apply() does.
 */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    /** Several values, saved together (one write rather than one per value). */
    fun putAll(values: Map<String, String>) = values.forEach { (k, v) -> putString(k, v) }
    fun remove(key: String)
    /** Every key with a string value. */
    fun all(): Map<String, String>
}

/** A [KeyValueStore] in memory only: for tests, and for what needn't outlast a run. */
class MemoryStore(initial: Map<String, String> = emptyMap()) : KeyValueStore {
    private val map = ConcurrentHashMap(initial)
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) { map[key] = value }
    override fun putAll(values: Map<String, String>) { map.putAll(values) }
    override fun remove(key: String) { map.remove(key) }
    override fun all(): Map<String, String> = HashMap(map)
}
