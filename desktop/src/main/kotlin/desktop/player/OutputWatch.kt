package desktop.player

import javax.sound.sampled.AudioSystem

/**
 * Watches the sound output while the player runs, on a thread of its own, and has the engine open the device again
 * (on the system's current default) when:
 * - it **stalls**: a write has waited more than [stallMs] and the device's position hasn't moved (unplugged headphones,
 *   a USB or Bluetooth device gone, a driver that stopped);
 * - the computer **slept**: the wall clock jumped more than [sleepJumpMs] past one [periodMs] (devices are often reset on
 *   wake; links may have expired too, which the reader handles by itself on its next 403);
 * - the **devices changed**: the list of sound devices Java sees is different (a device plugged in or out), so a new
 *   default is picked up.
 * The engine then carries on from the position that was being heard ([EngineListener.onOutputReopened]).
 */
class OutputWatch(
    private val engine: AudioEngine,
    private val log: (String) -> Unit,
    private val periodMs: Long = 500,
    private val stallMs: Long = 3_000,
    private val sleepJumpMs: Long = 10_000,
    private val devices: () -> String = { AudioSystem.getMixerInfo().joinToString("|") { it.name } },
    private val devicesEveryMs: Long = 2_000,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    @Volatile private var running = true
    @Volatile var stalls = 0; private set
    @Volatile var sleeps = 0; private set
    @Volatile var deviceChanges = 0; private set

    private val thread = Thread({ run() }, "prism-output-watch").apply { isDaemon = true; start() }

    private fun run() {
        var lastWall = wallClock()
        var lastPlayed = -1L
        var lastDevices = runCatching(devices).getOrDefault("")
        var lastDeviceCheck = 0L
        while (running) {
            try { Thread.sleep(periodMs) } catch (_: InterruptedException) { if (!running) return }
            val wall = wallClock()
            val jump = wall - lastWall - periodMs
            lastWall = wall
            if (jump > sleepJumpMs) {
                sleeps++
                log("the computer was asleep (or stopped) for ${jump / 1000} s: opening the sound output again")
                engine.dropOutput()
                lastPlayed = -1
                continue
            }
            val played = engine.output.framesPlayed()
            if (engine.isPlaying && engine.inWrite && (System.nanoTime() - engine.lastWriteStartNs) / 1_000_000 > stallMs && played == lastPlayed) {
                stalls++
                log("the sound output stopped taking sound for ${stallMs / 1000} s (${engine.output.deviceName}): opening it again")
                engine.dropOutput()
                lastPlayed = -1
                continue
            }
            lastPlayed = played
            if (wall - lastDeviceCheck >= devicesEveryMs) {
                lastDeviceCheck = wall
                val now = runCatching(devices).getOrNull()
                if (now != null && now != lastDevices) {
                    deviceChanges++
                    log("the sound devices changed: opening the sound output again on the default")
                    lastDevices = now
                    if (engine.output.isOpen) engine.dropOutput()
                }
            }
        }
    }

    override fun close() { running = false; thread.interrupt() }
}
