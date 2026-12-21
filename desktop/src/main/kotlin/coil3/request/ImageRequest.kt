package coil3.request

/**
 * Desktop stand-in for Coil's ImageRequest, as the shared player and backgrounds build it: what to load ([data]: a web
 * address or a file) and at about what size. Loaded by the desktop's own picture loader (see [coil3.DesktopImages]).
 */
class ImageRequest private constructor(val data: Any?, val sizePx: Int?) {
    class Builder(@Suppress("UNUSED_PARAMETER") context: android.content.Context) {
        private var data: Any? = null
        private var size: Int? = null
        fun data(data: Any?): Builder = apply { this.data = data }
        fun size(px: Int): Builder = apply { size = px }
        fun crossfade(@Suppress("UNUSED_PARAMETER") on: Boolean): Builder = this
        fun build(): ImageRequest = ImageRequest(data, size)
    }

    override fun equals(other: Any?): Boolean = other is ImageRequest && other.data == data && other.sizePx == sizePx
    override fun hashCode(): Int = (data?.hashCode() ?: 0) * 31 + (sizePx ?: 0)
}

/** Coil's switch for pictures kept on the graphics chip (Android only); nothing to switch on the desktop. */
fun ImageRequest.Builder.allowHardware(@Suppress("UNUSED_PARAMETER") allow: Boolean): ImageRequest.Builder = this

/** What a load gave. */
sealed interface ImageResult
class SuccessResult(val image: coil3.Image) : ImageResult
class ErrorResult(val throwable: Throwable?) : ImageResult
