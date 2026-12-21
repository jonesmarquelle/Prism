package androidx.media3.datasource

class DataSpec private constructor(val uri: String, val position: Long) {
    class Builder { private var u = ""; private var p = 0L
        fun setUri(s: String) = apply { u = s }
        fun setPosition(v: Long) = apply { p = v }
        fun build() = DataSpec(u, p) }
}
object HttpDataSource {
    class InvalidResponseCodeException(val responseCode: Int, message: String?, cause: java.io.IOException, val headerFields: Map<String, List<String>>, val dataSpec: DataSpec, val body: ByteArray) :
        java.io.IOException("Response code: $responseCode ($message)", cause)
}
