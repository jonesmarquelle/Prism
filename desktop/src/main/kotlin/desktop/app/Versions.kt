package desktop.app

/** The desktop's version numbers, which follow the phone's (plan-desktop.md §6). */
object Versions {
    /**
     * [version] (the phone's, up to four numbers) as Windows Installer takes it, three numbers with the last up to 65535:
     * 1.8.9.6 -> 1.8.906, 1.9.0 -> 1.9.0, 1.9.1 -> 1.9.100. The same rule as desktop/build.gradle.kts's msiVersionOf.
     */
    fun msiVersionOf(version: String): String {
        val p = version.substringBefore('-').split('.').map { it.toInt() }
        require(p.size in 2..4 && p.getOrElse(3) { 0 } < 100) { "version $version" }
        return "${p[0]}.${p[1]}.${p.getOrElse(2) { 0 } * 100 + p.getOrElse(3) { 0 }}"
    }
}
