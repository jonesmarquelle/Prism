package com.prism.music.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.guava.future

/**
 * The media session's covers (notification, lock screen, Android Auto, the watch), loaded like every other image in
 * Prism: from the covers kept on the phone first ([com.prism.music.data.ArtworkStore]), so a downloaded song shows its
 * cover offline too. Media3's own loader only knew the network.
 */
@UnstableApi
class CoilBitmapLoader(private val context: Context, private val scope: CoroutineScope) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    /** The biggest side a session cover gets: no more than the system keeps, so it has nothing to scale (#594). */
    private val limit: Int by lazy { systemCoverLimit() }

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        BitmapFactory.decodeByteArray(data, 0, data.size)?.let { Futures.immediateFuture(fitted(it, limit)) }
            ?: Futures.immediateFailedFuture(IllegalArgumentException("Couldn't decode the cover"))

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = scope.future {
        val req = ImageRequest.Builder(context).data(uri.toString()).size(limit).allowHardware(false).build()
        val cached = (SingletonImageLoader.get(context).execute(req) as? SuccessResult)?.image?.toBitmap()
            ?: throw java.io.IOException("Couldn't load the cover")
        sessionCopy(cached, limit)
    }

    companion object {
        private const val SIZE = 544

        /** The session's loader (`PlaybackService`): every request gets a bitmap nobody has had before ([FreshCoverLoader]). */
        fun forSession(inner: BitmapLoader): BitmapLoader = FreshCoverLoader(inner)

        /**
         * The system's own limit for a media session's cover (`MediaSession.setMetadata` scales anything bigger, the
         * step that crashed on a recycled cover in #594), at most [SIZE].
         */
        fun systemCoverLimit(): Int {
            val res = android.content.res.Resources.getSystem()
            val id = res.getIdentifier("config_mediaMetadataBitmapMaxSize", "dimen", "android")
            val px = if (id != 0) runCatching { res.getDimensionPixelSize(id) }.getOrDefault(0) else 0
            return if (px > 0) minOf(SIZE, px) else SIZE
        }

        /** [bitmap] itself when it fits in [maxSide], else a scaled copy. */
        private fun fitted(bitmap: Bitmap, maxSide: Int): Bitmap {
            val side = maxOf(bitmap.width, bitmap.height)
            if (side <= maxSide) return bitmap
            val scale = maxSide.toFloat() / side
            return Bitmap.createScaledBitmap(
                bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true,
            )
        }

        /**
         * #594: the bitmap Coil returns is the one in its memory cache, shared with every other user of that cover.
         * Media3 keeps what we give it and the system scales it again at each metadata update, so a cover recycled
         * elsewhere crashed the app. The session gets a copy nobody else holds (about 1 MB at 544 px), and a cover
         * already recycled is refused, which media3 treats as "no artwork" instead of a crash.
         */
        fun sessionCopy(cached: Bitmap, maxSide: Int = Int.MAX_VALUE): Bitmap {
            if (cached.isRecycled) throw java.io.IOException("The cover was recycled")
            // Scaling down makes a new bitmap already; one that fits is copied.
            if (maxOf(cached.width, cached.height) > maxSide) return fitted(cached, maxSide)
            return cached.copy(cached.config ?: Bitmap.Config.ARGB_8888, false)
                ?: throw java.io.IOException("Couldn't copy the cover")
        }
    }
}

/**
 * #594, second report (on 1.8.8): Media3's `CacheBitmapLoader` keeps the last cover and hands the very same bitmap to
 * every metadata update of the song, without checking whether it was recycled. On one Xiaomi ROM the system recycles
 * the session's cover after using it, so the next update scaled a recycled bitmap and Prism closed at start.
 *
 * This keeps the last cover too (a song's cover is loaded once, as before), but holds it back: each request gets a fresh
 * copy. A kept cover that was recycled anyway, or a load that failed, is loaded again at the next request.
 */
@UnstableApi
class FreshCoverLoader(private val inner: BitmapLoader) : BitmapLoader {
    private var lastKey: Any? = null
    private var last: ListenableFuture<Bitmap>? = null

    override fun supportsMimeType(mimeType: String): Boolean = inner.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = fresh(Bytes(data)) { inner.decodeBitmap(data) }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = fresh(uri) { inner.loadBitmap(uri) }

    @Synchronized
    private fun fresh(key: Any, load: () -> ListenableFuture<Bitmap>): ListenableFuture<Bitmap> {
        var kept = last.takeIf { key == lastKey }
        if (kept != null && kept.isDone) {
            val bitmap = runCatching { Futures.getDone(kept) }.getOrNull()
            if (bitmap == null || bitmap.isRecycled) kept = null
        }
        val future = kept ?: load().also { lastKey = key; last = it }
        // One caller giving up (the notification, on a quick change) must not cancel the load the others wait for.
        return Futures.transform(
            Futures.nonCancellationPropagating(future), { CoilBitmapLoader.sessionCopy(it) }, MoreExecutors.directExecutor(),
        )
    }

    /** Cover bytes compared by what they hold (a new array with the same bytes is the same cover). */
    private class Bytes(val data: ByteArray) {
        private val hash = data.contentHashCode()
        override fun equals(other: Any?) = other is Bytes && other.data.contentEquals(data)
        override fun hashCode() = hash
    }
}
