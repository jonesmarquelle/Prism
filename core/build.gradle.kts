// :core (1.9.0 desktop plan, §2 and D1 option A): Prism's engine as plain Kotlin/JVM, shared by the phone app (:app)
// and the desktop app. YouTube Music (innertube), the models, lyrics and stream resolving live here under their old
// package names, so nothing that imports them changed. No Android in here: what the engine needs from the platform
// (strings, logs, small key-value stores, the lyric cache, the network, the JavaScript sandbox) comes in through the
// seams in com.prism.music.core and the interfaces beside the code that uses them, which :app fills in.
//
// Plugin versions come from the including build (the root build.gradle.kts here; desktop/settings.gradle.kts there), so
// this file names none.
plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // The same libraries, at the same versions, as app/build.gradle.kts: nothing new.
    api("com.squareup.okhttp3:okhttp:5.5.0")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    api("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
    implementation("org.jsoup:jsoup:1.23.2")
    // Japanese romanization (lyrics/roman/Japanese.kt); its dictionary is downloaded on first use, never bundled.
    implementation("com.atilika.kuromoji:kuromoji-ipadic:0.9.0")

    testImplementation("junit:junit:4.13.2")
    // NewPipe's own JavaScript engine (shipped with it already), for testing the stream solver's scripts.
    testImplementation("org.mozilla:rhino:1.8.1")
}

tasks.withType<Test>().configureEach {
    // Unit tests that reach real services are @Category(LiveNetwork::class) (core/src/test/.../LiveNetwork.kt): left out
    // of normal runs; -Plive runs everything, -PliveOnly only them. -PnoNetwork sends the test JVM's HTTP(S) through a
    // dead proxy, which shows any test that reaches the network without the mark. The same switches as :app's.
    useJUnit {
        when {
            project.hasProperty("liveOnly") -> includeCategories("com.prism.music.LiveNetwork")
            !project.hasProperty("live") -> excludeCategories("com.prism.music.LiveNetwork")
        }
    }
    if (project.hasProperty("noNetwork")) {
        listOf("http", "https").forEach {
            systemProperty("$it.proxyHost", "127.0.0.1")
            systemProperty("$it.proxyPort", "9")
        }
    }
    testLogging {
        showStandardStreams = true
        events("passed", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
