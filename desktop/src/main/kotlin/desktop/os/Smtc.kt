package desktop.os

import com.sun.jna.Pointer
import com.sun.jna.ptr.LongByReference

/**
 * Windows' System Media Transport Controls for one window, through WinRT's COM interfaces (slot numbers and IIDs read
 * from Windows' own metadata, Windows.Media.winmd). Every call here is made on the one MTA thread [WindowsMedia] owns.
 */
internal class Smtc private constructor(private val smtc: ComPtr) : MediaSessionSink {
    private val updater = smtc.getObject(SMTC_GET_DISPLAY_UPDATER, "get_DisplayUpdater")
    /** The music properties exist only while the type is Music (ClearAll resets it), so they're fetched per song. */
    private var music: ComPtr? = null
    private val smtc2: ComPtr? = runCatching { smtc.queryInterface(IID_SMTC2) }.getOrNull()
    private val streamRefs: ComPtr? = runCatching {
        WinRt.activationFactory("Windows.Storage.Streams.RandomAccessStreamReference", IID_STREAM_REF_STATICS)
    }.onFailure { WindowsMedia.logOnce("thumbnail factory", it) }.getOrNull()
    private val uris: ComPtr? = runCatching {
        WinRt.activationFactory("Windows.Foundation.Uri", IID_URI_FACTORY)
    }.onFailure { WindowsMedia.logOnce("uri factory", it) }.getOrNull()
    /** An event handler Windows holds, and how to take it back off ([close]). */
    private class Registration(val source: ComPtr, val removeSlot: Int, val what: String, val token: Long, val handler: ComEventHandler)
    private val registrations = mutableListOf<Registration>()
    private var closed = false

    init {
        smtc.invoke(SMTC_PUT_IS_ENABLED, "put_IsEnabled", 1)
        for (slot in intArrayOf(SMTC_PUT_PLAY, SMTC_PUT_PAUSE, SMTC_PUT_STOP, SMTC_PUT_NEXT, SMTC_PUT_PREVIOUS)) {
            smtc.invoke(slot, "put_Is*Enabled", 1)
        }
        setStatus(MediaStatus.STOPPED)
    }

    fun onButton(handler: (MediaButton) -> Unit) {
        if (closed) return
        val h = ComEventHandler(IID_BUTTON_HANDLER) { _, args ->
            val button = ComPtr(args ?: return@ComEventHandler).getInt(FIRST, "get_Button")
            MediaButton.fromWin(button)?.let(handler)
        }
        register(smtc, SMTC_ADD_BUTTON_PRESSED, SMTC_REMOVE_BUTTON_PRESSED, "ButtonPressed", h)
    }

    /** Seeks asked for by Windows (a timeline drag where the shell offers one). */
    fun onSeek(handler: (positionMs: Long) -> Unit) {
        val s2 = smtc2 ?: return
        if (closed) return
        val h = ComEventHandler(IID_SEEK_HANDLER) { _, args ->
            val out = LongByReference()
            ComPtr(args ?: return@ComEventHandler).invoke(FIRST, "get_RequestedPlaybackPosition", out)
            handler(out.value / TICKS_PER_MS)
        }
        register(s2, SMTC2_ADD_POSITION_CHANGE, SMTC2_REMOVE_POSITION_CHANGE, "PlaybackPositionChangeRequested", h)
    }

    private fun register(source: ComPtr, addSlot: Int, removeSlot: Int, event: String, h: ComEventHandler) {
        val token = LongByReference()
        try {
            source.invoke(addSlot, "add_$event", h.pointer, token)
        } catch (t: Throwable) {
            h.dispose() // ours goes; a reference Windows may have taken keeps it alive
            throw t
        }
        registrations += Registration(source, removeSlot, "remove_$event", token.value, h)
    }

    /**
     * Takes the handlers back off (Windows stops calling them and lets them go) and lets go of every interface. After
     * this every call is ignored. On the same thread as everything else here.
     */
    fun close() {
        if (closed) return
        closed = true
        for (r in registrations) {
            // The token (an EventRegistrationToken: one Int64) goes by value.
            runCatching { r.source.invoke(r.removeSlot, r.what, r.token) }
                .onSuccess { r.handler.dispose() }
                .onFailure { WindowsMedia.logOnce(r.what, it) } // stays alive for good: Windows may still call it
        }
        registrations.clear()
        runCatching { smtc.invoke(SMTC_PUT_IS_ENABLED, "put_IsEnabled", 0) }
        music?.let { m -> music = null; runCatching { m.release() } }
        for (p in listOfNotNull(smtc2, streamRefs, uris, updater, smtc)) runCatching { p.release() }
    }

    override fun setInfo(info: MediaInfo?) {
        if (closed) return
        if (info == null) {
            music?.release()
            music = null
            updater.invoke(UPDATER_CLEAR_ALL, "ClearAll")
            updater.invoke(UPDATER_UPDATE, "Update")
            return
        }
        updater.invoke(UPDATER_PUT_TYPE, "put_Type", MEDIA_TYPE_MUSIC)
        // Let go and forgotten at once: if the getter below fails, a later call mustn't release it a second time.
        music?.release()
        music = null
        val music = updater.getObject(UPDATER_GET_MUSIC, "get_MusicProperties").also { music = it }
        music.putString(MUSIC_PUT_TITLE, "put_Title", info.title)
        music.putString(MUSIC_PUT_ARTIST, "put_Artist", info.artist)
        music.putString(MUSIC_PUT_ALBUM_ARTIST, "put_AlbumArtist", info.artist)
        runCatching { music.queryInterface(IID_MUSIC2) }.getOrNull()?.let { m2 ->
            try { m2.putString(MUSIC2_PUT_ALBUM_TITLE, "put_AlbumTitle", info.album) } finally { m2.release() }
        }
        runCatching { setThumbnail(info.thumbnail) }.onFailure { WindowsMedia.logOnce("thumbnail", it) }
        updater.invoke(UPDATER_UPDATE, "Update")
    }

    private fun setThumbnail(url: String?) {
        val refs = streamRefs ?: return
        val factory = uris ?: return
        if (url == null) {
            updater.invoke(UPDATER_PUT_THUMBNAIL, "put_Thumbnail", Pointer.NULL)
            return
        }
        val uri = WinRt.withString(url) { h ->
            val out = com.sun.jna.ptr.PointerByReference()
            factory.invoke(FIRST, "CreateUri", h, out)
            ComPtr(out.value)
        }
        try {
            val out = com.sun.jna.ptr.PointerByReference()
            refs.invoke(STREAM_REF_CREATE_FROM_URI, "CreateFromUri", uri.ptr, out)
            val ref = ComPtr(out.value)
            try { updater.invoke(UPDATER_PUT_THUMBNAIL, "put_Thumbnail", ref.ptr) } finally { ref.release() }
        } finally {
            uri.release()
        }
    }

    override fun setStatus(status: MediaStatus) {
        if (closed) return
        smtc.invoke(SMTC_PUT_PLAYBACK_STATUS, "put_PlaybackStatus", status.winValue)
    }

    override fun setTimeline(positionMs: Long, durationMs: Long) {
        val s2 = smtc2 ?: return
        if (closed) return
        val tl = WinRt.activateInstance("Windows.Media.SystemMediaTransportControlsTimelineProperties")
        try {
            val props = tl.queryInterface(IID_TIMELINE)
            try {
                val end = durationMs.coerceAtLeast(0) * TICKS_PER_MS
                props.invoke(TL_PUT_START, "put_StartTime", 0L)
                props.invoke(TL_PUT_END, "put_EndTime", end)
                props.invoke(TL_PUT_MIN_SEEK, "put_MinSeekTime", 0L)
                props.invoke(TL_PUT_MAX_SEEK, "put_MaxSeekTime", end)
                props.invoke(TL_PUT_POSITION, "put_Position", positionMs.coerceAtLeast(0) * TICKS_PER_MS)
                s2.invoke(SMTC2_UPDATE_TIMELINE, "UpdateTimelineProperties", props.ptr)
            } finally { props.release() }
        } finally { tl.release() }
    }

    /** Read back through the same interfaces (the Windows check uses it). */
    fun readTitle(): String = if (closed) "" else music?.getString(FIRST, "get_Title").orEmpty()
    fun readArtist(): String = if (closed) "" else music?.getString(MUSIC_PUT_ARTIST - 1, "get_Artist").orEmpty()
    fun readStatus(): Int = if (closed) -1 else smtc.getInt(FIRST, "get_PlaybackStatus")

    companion object {
        private const val FIRST = ComPtr.FIRST
        const val TICKS_PER_MS = 10_000L

        val IID_INTEROP = Guid("ddb0472d-c911-4a1f-86d9-dc3d71a95f5a")
        val IID_SMTC = Guid("99fa3ff4-1742-42a6-902e-087d41f965ec")
        val IID_SMTC2 = Guid("ea98d2f6-7f3c-4af2-a586-72889808efb1")
        val IID_MUSIC2 = Guid("00368462-97d3-44b9-b00f-008afcefaf18")
        val IID_TIMELINE = Guid("5125316a-c3a2-475b-8507-93534dc88f15")
        val IID_STREAM_REF_STATICS = Guid("857309dc-3fbf-4e7d-986f-ef3b1a07a964")
        val IID_URI_FACTORY = Guid("44a9796f-723e-4fdf-a218-033e75b0c084")

        private const val TYPED_EVENT_HANDLER = "{9de1c534-6ae1-11e0-84e1-18a905bcc53f}"
        private const val RC_SMTC = "rc(Windows.Media.SystemMediaTransportControls;{99fa3ff4-1742-42a6-902e-087d41f965ec})"
        /** TypedEventHandler<SystemMediaTransportControls, SystemMediaTransportControlsButtonPressedEventArgs>. */
        val IID_BUTTON_HANDLER = Guid.parameterized(
            "pinterface($TYPED_EVENT_HANDLER;$RC_SMTC;" +
                "rc(Windows.Media.SystemMediaTransportControlsButtonPressedEventArgs;{b7f47116-a56f-4dc8-9e11-92031f4a87c2}))",
        )
        /** TypedEventHandler<SystemMediaTransportControls, PlaybackPositionChangeRequestedEventArgs>. */
        val IID_SEEK_HANDLER = Guid.parameterized(
            "pinterface($TYPED_EVENT_HANDLER;$RC_SMTC;" +
                "rc(Windows.Media.PlaybackPositionChangeRequestedEventArgs;{b4493f88-eb28-4961-9c14-335e44f3e125}))",
        )

        // ISystemMediaTransportControls
        private const val SMTC_PUT_PLAYBACK_STATUS = 7
        private const val SMTC_GET_DISPLAY_UPDATER = 8
        private const val SMTC_PUT_IS_ENABLED = 11
        private const val SMTC_PUT_PLAY = 13
        private const val SMTC_PUT_STOP = 15
        private const val SMTC_PUT_PAUSE = 17
        private const val SMTC_PUT_PREVIOUS = 25
        private const val SMTC_PUT_NEXT = 27
        private const val SMTC_ADD_BUTTON_PRESSED = 32
        private const val SMTC_REMOVE_BUTTON_PRESSED = 33
        // ISystemMediaTransportControls2
        private const val SMTC2_UPDATE_TIMELINE = 12
        private const val SMTC2_ADD_POSITION_CHANGE = 13
        private const val SMTC2_REMOVE_POSITION_CHANGE = 14
        // ISystemMediaTransportControlsDisplayUpdater
        private const val UPDATER_PUT_TYPE = 7
        private const val UPDATER_PUT_THUMBNAIL = 11
        private const val UPDATER_GET_MUSIC = 12
        private const val UPDATER_CLEAR_ALL = 16
        private const val UPDATER_UPDATE = 17
        private const val MEDIA_TYPE_MUSIC = 1
        // IMusicDisplayProperties / 2
        private const val MUSIC_PUT_TITLE = 7
        private const val MUSIC_PUT_ALBUM_ARTIST = 9
        private const val MUSIC_PUT_ARTIST = 11
        private const val MUSIC2_PUT_ALBUM_TITLE = 7
        // ISystemMediaTransportControlsTimelineProperties
        private const val TL_PUT_START = 7
        private const val TL_PUT_END = 9
        private const val TL_PUT_MIN_SEEK = 11
        private const val TL_PUT_MAX_SEEK = 13
        private const val TL_PUT_POSITION = 15
        // IRandomAccessStreamReferenceStatics
        private const val STREAM_REF_CREATE_FROM_URI = 7

        /** The SMTC of top-level window [hwnd]; call RoInitialize on this thread first. */
        fun forWindow(hwnd: Pointer): Smtc {
            val interop = WinRt.activationFactory("Windows.Media.SystemMediaTransportControls", IID_INTEROP)
            try {
                val out = com.sun.jna.ptr.PointerByReference()
                interop.invoke(FIRST, "GetForWindow", hwnd, IID_SMTC.memory(), out)
                return Smtc(ComPtr(out.value))
            } finally {
                interop.release()
            }
        }
    }
}
