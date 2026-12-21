package android.net

/** Desktop stand-ins (spike only). A computer's network is treated as unmetered. */
class ConnectivityManager {
    val isActiveNetworkMetered: Boolean get() = false
    val activeNetwork: Any? get() = "desktop"
}

class Uri private constructor(private val u: java.net.URI) {
    fun getQueryParameter(key: String): String? = u.rawQuery?.split('&')?.firstNotNullOfOrNull { p ->
        val i = p.indexOf('='); val k = if (i < 0) p else p.substring(0, i)
        if (java.net.URLDecoder.decode(k, "UTF-8") == key) java.net.URLDecoder.decode(if (i < 0) "" else p.substring(i + 1), "UTF-8") else null
    }
    val host: String? get() = u.host
    val path: String? get() = u.path
    override fun toString() = u.toString()
    companion object {
        @JvmStatic fun parse(s: String) = Uri(java.net.URI(s))
        @JvmStatic fun fromFile(f: java.io.File) = Uri(f.toURI())
    }
}
