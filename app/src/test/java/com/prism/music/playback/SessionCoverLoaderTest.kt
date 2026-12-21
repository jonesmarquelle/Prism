package com.prism.music.playback

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #594, second report (Xiaomi, Android 15, on 1.8.8): Prism closed at start, three times in four minutes, with the same
 * "cannot use a recycled source in createBitmap" from MediaSession.setMetadata. 1.8.8 gave the session its own copy of
 * each cover, but Media3's CacheBitmapLoader handed that one copy to every metadata update of the song. Once the
 * phone's system recycled it after the first update, the next update scaled a recycled bitmap and the app died.
 * The session's loader now hands out a bitmap nobody has had before, every time it is asked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SessionCoverLoaderTest {
    private fun cover(size: Int = 40) =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF336699.toInt()) }

    /** Stands in for Prism's Coil loader: counts its loads; [shared] makes it hand out one bitmap it also keeps. */
    private class FakeInner(val shared: Bitmap? = null, val failFirst: Boolean = false) : BitmapLoader {
        var uriLoads = 0
        var decodes = 0
        override fun supportsMimeType(mimeType: String) = true
        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
            decodes++
            return Futures.immediateFuture(shared ?: Bitmap.createBitmap(30, 30, Bitmap.Config.ARGB_8888))
        }
        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            uriLoads++
            if (failFirst && uriLoads == 1) return Futures.immediateFailedFuture(java.io.IOException("offline"))
            return Futures.immediateFuture(shared ?: Bitmap.createBitmap(30, 30, Bitmap.Config.ARGB_8888))
        }
    }

    private val uri = Uri.parse("https://lh3.googleusercontent.com/cover=w544")

    @Test fun theSameCoverAskedTwiceComesAsTwoBitmaps() {
        val loader = CoilBitmapLoader.forSession(FakeInner())
        val first = loader.loadBitmap(uri).get()
        first.recycle() // what the phone's system did with it after the first metadata update
        val second = loader.loadBitmap(uri).get()
        assertNotSame(first, second)
        assertFalse(second.isRecycled)
        // What MediaSession.setMetadata does with a cover bigger than its limit: a recycled source throws here.
        Bitmap.createScaledBitmap(second, 10, 10, true)
    }

    @Test fun theSameBytesDecodedTwiceComeAsTwoBitmaps() {
        val loader = CoilBitmapLoader.forSession(FakeInner())
        val first = loader.decodeBitmap(byteArrayOf(1, 2, 3)).get()
        first.recycle()
        val second = loader.decodeBitmap(byteArrayOf(1, 2, 3)).get()
        assertNotSame(first, second)
        assertFalse(second.isRecycled)
    }

    @Test fun aSongsCoverIsStillLoadedOnlyOnce() {
        val inner = FakeInner()
        val loader = CoilBitmapLoader.forSession(inner)
        repeat(5) { loader.loadBitmap(uri).get() }
        repeat(5) { loader.decodeBitmap(byteArrayOf(4, 5)).get() }
        assertEquals(1, inner.uriLoads)
        assertEquals(1, inner.decodes)
    }

    @Test fun aKeptCoverRecycledElsewhereIsLoadedAgain() {
        val shared = cover()
        val inner = FakeInner(shared = shared)
        val loader = CoilBitmapLoader.forSession(inner)
        loader.loadBitmap(uri).get()
        shared.recycle()
        val again = runCatching { loader.loadBitmap(uri).get() }
        // Either a whole cover or "no cover" (Media3 shows none), never a recycled bitmap passed on.
        again.getOrNull()?.let { assertFalse(it.isRecycled) }
        assertEquals(2, inner.uriLoads)
    }

    @Test fun aFailedLoadIsTriedAgain() {
        val inner = FakeInner(failFirst = true)
        val loader = CoilBitmapLoader.forSession(inner)
        assertTrue(runCatching { loader.loadBitmap(uri).get() }.isFailure)
        assertFalse(loader.loadBitmap(uri).get().isRecycled)
        assertEquals(2, inner.uriLoads)
    }

    @Test fun oneCallerCancellingLeavesTheOthersCover() {
        val pending = com.google.common.util.concurrent.SettableFuture.create<Bitmap>()
        val inner = object : BitmapLoader {
            override fun supportsMimeType(mimeType: String) = true
            override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = pending
            override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = pending
        }
        val loader = CoilBitmapLoader.forSession(inner)
        val notification = loader.loadBitmap(uri) // e.g. the notification, which gives up on a quick change
        val session = loader.loadBitmap(uri)      // the session's metadata, waiting for the same cover
        notification.cancel(false)
        pending.set(cover())
        assertFalse(session.get().isRecycled)
    }

    @Test fun aCoverIsNoBiggerThanTheSystemKeeps() {
        val given = CoilBitmapLoader.sessionCopy(cover(1000), maxSide = 300)
        assertTrue(given.width <= 300 && given.height <= 300)
        assertEquals(300, given.width)
    }
}
