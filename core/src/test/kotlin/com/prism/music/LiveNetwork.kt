package com.prism.music

/**
 * JUnit category for :core's unit tests that reach real services (YouTube, lyric sites...), as :app's own
 * (app/src/test/.../LiveNetwork.kt, the same name, so a test moves between the two unchanged). Their answers change
 * without Prism changing, so normal runs leave them out and a red normal run is always a real problem.
 *
 * Mark the class with `@Category(LiveNetwork::class)`. Gradle (core/build.gradle.kts):
 * - `:core:test` leaves them out,
 * - `-Plive` runs everything, `-PliveOnly` runs only them,
 * - `-PnoNetwork` points the test JVM at a dead proxy, so a test that reaches the network without this mark fails.
 */
interface LiveNetwork
