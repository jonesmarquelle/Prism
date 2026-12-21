// Prism Desktop spike (1.9.0): a standalone build, kept apart from the Android app's build on purpose while 1.8.9.5 is
// being released. It compiles some of the app's own engine files straight from ../app/src (read only).
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
        maven("https://jitpack.io")
    }
}
rootProject.name = "prism-desktop"

// The phone's engine as plain Kotlin/JVM (:core, the repo root's core/): innertube, models, lyrics and streams, shared
// with the phone app instead of copied. Its plugins take this build's versions (build.gradle.kts).
include(":core")
project(":core").projectDir = file("../core")
