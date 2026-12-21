plugins {
    kotlin("jvm") version "2.4.20"
    application
}

kotlin { jvmToolchain(17) }

val ffmpegVersion = "8.1.2-1.5.14"
val javacppVersion = "1.5.14"

dependencies {
    // Candidate A: pure JVM (no natives). Own WebM/MP4 demuxers in src/, decoders below.
    implementation("io.github.jaredmdobson:concentus:1.0.2")      // Opus decoder, pure Java (BSD-3)
    implementation("com.tianscar.javasound:jaad:0.9.4")           // AAC decoder, pure Java

    // Candidate B: FFmpeg through bytedeco's JavaCPP presets, Windows x64 natives only (LGPL build).
    implementation("org.bytedeco:javacpp:$javacppVersion")
    implementation("org.bytedeco:javacpp:$javacppVersion:windows-x86_64")
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion")
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion:windows-x86_64")

    // Candidate C: lavaplayer (for comparison only; see README for its native/FDK-AAC licence problem).
    implementation("dev.arbjerg:lavaplayer:2.2.7")
    implementation("org.slf4j:slf4j-nop:2.0.17")
}

application {
    mainClass.set("spike.MainKt")
    applicationDefaultJvmArgs = listOf("-Xmx256m", "-XX:+UseSerialGC")
}

tasks.register<Sync>("libs") {
    description = "Copies the runtime classpath into build/libs-all (to measure sizes, and to run without Gradle)."
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("libs-all"))
}
