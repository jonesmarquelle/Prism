package com.prism.music.sync

/** The shared clock of a test: every device reads it, plus its own offset (a clock hours off). */
class World(var t: Long = START) {
    fun advance(ms: Long) { t += ms }

    companion object {
        const val START = 1_800_000_000_000L
        const val SECOND = 1_000L
        const val MINUTE = 60_000L
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
    }
}

/** An app's register store, in memory. */
class FakeRegisters(override val name: String, private val scanned: Boolean = true) : RegisterKind {
    val rows = LinkedHashMap<String, String>()
    var deliveries = 0
    var failNext = false
    var failAlways = false
    /** Items this app refuses (a value a newer Prism allows that this build can't read). */
    val rejects = HashSet<String>()

    override fun rows(): Map<String, String>? = if (scanned) LinkedHashMap(rows) else null

    override fun applyIncoming(changed: Map<String, String?>) {
        if (failAlways) throw IllegalStateException("disk full")
        changed.keys.firstOrNull { it in rejects }?.let { throw IllegalArgumentException("can't read $it") }
        if (failNext) { failNext = false; throw IllegalStateException("disk full") }
        deliveries++
        for ((id, v) in changed) if (v == null) rows.remove(id) else rows[id] = v
    }
}

/** An app's ordered lists (a playlist's songs), in memory. Like PrismLibrary, it refuses songs for a playlist it doesn't have. */
class FakeLists(override val name: String, override val parent: String?, private val owners: FakeRegisters? = null) : ListKind {
    val lists = LinkedHashMap<String, MutableList<Member>>()
    var deliveries = 0
    var failAlways = false

    override fun lists(): Map<String, List<Member>> = lists.mapValues { it.value.toList() }

    override fun applyIncoming(changed: Map<String, List<Member>>) {
        if (failAlways) throw IllegalStateException("disk full")
        deliveries++
        for ((id, m) in changed) {
            if (owners != null && id !in owners.rows) throw IllegalStateException("no playlist $id")
            lists[id] = m.toMutableList()
        }
    }

    fun ids(list: String) = lists[list].orEmpty().map { it.id }
}

/** One of the listener's devices: a sync store on [storage] and the app's stores, with its clock [offset] from the world's. */
class Device(
    val name: String,
    val world: World,
    var offset: Long = 0,
    val storage: SyncStorage = MemorySyncStorage(),
    val limits: SyncLimits = SyncLimits(),
) {
    val playlists = FakeRegisters(SyncKinds.PLAYLIST)
    val songs = FakeLists(SyncKinds.PLAYLIST_SONG, SyncKinds.PLAYLIST, playlists)
    private var ids = 0
    val plays = FakeRegisters(SyncKinds.PLAY, scanned = false)
    lateinit var store: SyncStore
    lateinit var engine: SyncEngine

    init { reopen() }

    fun now() = world.t + offset

    /** The storage, when it's the in-memory one (most tests). */
    val mem: MemorySyncStorage get() = storage as MemorySyncStorage

    /** Opens the store again from its storage (an app restart). The app's own stores stay. */
    fun reopen() {
        store = SyncStore.open(storage, { if (ids++ == 0) name else "$name-$ids" }, ::now, limits = limits)
        engine = SyncEngine(store, listOf(playlists, songs, plays))
    }

    /** Edits the app's data, then scans it into changes (as the app does about 5 s after an edit). */
    fun edit(block: Device.() -> Unit): List<Change> { block(); return engine.scan() }

    fun addSong(list: String, song: String) { songs.lists.getOrPut(list) { mutableListOf() } += Member(song, "{\"title\":\"$song\"}") }
    fun removeSong(list: String, song: String) { songs.lists[list]?.removeAll { it.id == song } }

    /** A play of [song] at [at] on this device, written straight to the store (as the app does for plays). */
    fun play(song: String, at: Long) {
        plays.rows[Plays.id(song, at)] = "{\"ms\":180000}"
        Plays.record(store, song, at, "{\"ms\":180000}")
    }

    override fun toString() = name
}

/** One whole exchange between [a] and [b], as the transport runs it: each side pulls page by page. */
fun sync(a: Device, b: Device, maxChanges: Int = SyncStore.PAGE_CHANGES, maxBytes: Int = SyncStore.PAGE_BYTES) {
    a.engine.scan(); b.engine.scan()
    pull(a, b, maxChanges, maxBytes)
    pull(b, a, maxChanges, maxBytes)
}

/** [into] asks [from] for what it's missing until no page says more; how many pages it took. */
fun pull(into: Device, from: Device, maxChanges: Int = SyncStore.PAGE_CHANGES, maxBytes: Int = SyncStore.PAGE_BYTES): Int {
    var pages = 0
    do {
        val batch = from.engine.answer(into.engine.hello(peerKey = from.name), into.name, maxChanges, maxBytes)
        into.engine.receive(batch, peerKey = from.name)
        pages++
    } while (batch.more && pages < 10_000)
    return pages
}

/** Every device's items (deletion markers included) as one comparable picture. */
fun picture(d: Device): Map<ItemKey, String?> =
    listOf(SyncKinds.PLAYLIST, SyncKinds.PLAYLIST_SONG, OrderedLists.valueKind(SyncKinds.PLAYLIST_SONG),
        OrderedLists.orderKind(SyncKinds.PLAYLIST_SONG), SyncKinds.PLAY)
        .flatMap { k -> d.store.scan(k) }.associate { it.key to it.value }
