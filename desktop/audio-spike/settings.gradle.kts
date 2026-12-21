// Audio playback spike for Prism Desktop: a standalone build (not part of the app or the desktop spike build).
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://maven.lavalink.dev/releases") // lavaplayer-natives (only for the lavaplayer comparison)
    }
}
rootProject.name = "prism-audio-spike"
