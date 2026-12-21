package desktop.canvas

import com.prism.music.data.canvas.ClipRefine
import com.prism.music.data.canvas.ClipRefiner
import com.prism.music.data.canvas.ClipRepository
import com.prism.music.data.canvas.VideoClip
import desktop.video.VideoSource
import desktop.video.VideoStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The second look at a kept loop's real frames on the desktop (B30), in place of the phone's ClipDecode: FFmpeg reads
 * the loop small (64 x 36 at most, FFmpeg's own decoder: no picture is shown), each frame becomes [ClipRefine]'s
 * brightness grid, and the phone's own [ClipRefine.judge] says where the loop really ends, whether it flashes and where
 * its cuts are. With a time limit; a file it can't read gives null and the loop plays as the finder guessed it.
 *
 * No faces: the phone asks Android's own face finder, which a computer doesn't have (and no library for it ships with
 * Prism). The crop then stays where the finder put it, as on a phone whose finder sees no one.
 */
object ClipReader : ClipRefiner {
    /** At most this long on one loop (the phone's). */
    private const val BUDGET_MS = 12_000L
    /** Fewer frames than this can't be judged (the phone's). */
    private const val MIN_FRAMES = 30

    /** How long the last loop took and what it said, for diagnostics and the tests. */
    @Volatile var last: String? = null; private set

    override suspend fun refine(file: File, loop: VideoClip): ClipRefine.Refined? = withContext(Dispatchers.Default) {
        val began = System.currentTimeMillis()
        // The file's own clock starts at 0 where the kept part starts.
        val start = (loop.startMs - loop.fileStartMs).coerceAtLeast(0)
        val job = coroutineContext[kotlinx.coroutines.Job]
        val frames = runCatching { frames(file, start, start + ClipRepository.MAX_LOOP_MS + 200, began + BUDGET_MS) { job?.isActive != false } }
            .onFailure { last = "couldn't read ${file.name}: $it" }.getOrNull() ?: return@withContext null
        if (frames.size < MIN_FRAMES) { last = "only ${frames.size} frames from ${file.name}"; return@withContext null }
        val r = ClipRefine.judge(frames, emptyList(), start, loop.bars)
        last = "${frames.size} frames, ${r.cutsMs.size} cuts, ${if (r.flashing) "flashing" else "calm"}, ends ${r.endMs - start} ms in, " +
            "${System.currentTimeMillis() - began} ms"
        // Back on the video's clock.
        r.copy(endMs = r.endMs + loop.fileStartMs, cutsMs = r.cutsMs.map { it + loop.fileStartMs }, crops = r.crops.map { it.copy(fromMs = it.fromMs + loop.fileStartMs) })
    }

    /** The frames from [fromMs] to [toMs] of [file] as grids, read as fast as FFmpeg goes, until [deadline]. */
    internal fun frames(file: File, fromMs: Long, toMs: Long, deadline: Long, active: () -> Boolean = { true }): List<ClipRefine.Frame> {
        val out = ArrayList<ClipRefine.Frame>(300)
        VideoStream(VideoSource.Link(file.absolutePath, name = "clip"), hardware = false, startMs = fromMs).use { v ->
            v.setMaxSize(ClipRefine.GRID_W * 2, ClipRefine.GRID_H * 2)
            while (System.currentTimeMillis() < deadline) {
                // Cancelled (the song moved on, Prism closing): stop now, not at the budget's end.
                if (!active()) throw kotlinx.coroutines.CancellationException("clip reading cancelled")
                v.failure?.let { throw it }
                val f = v.take(0)
                if (f == null) { if (v.ended) break; Thread.sleep(2); continue }
                try {
                    if (f.timeMs > toMs) break
                    if (f.timeMs >= fromMs) out += ClipRefine.Frame(f.timeMs, grid(f.pixels, f.width, f.height))
                } finally { v.recycle(f) }
            }
        }
        return out
    }

    /** A BGRA picture's brightness on the grid: four points to a cell, as the phone samples its decoder's Y plane. */
    internal fun grid(bgra: ByteArray, w: Int, h: Int): ByteArray {
        val out = ByteArray(ClipRefine.GRID_W * ClipRefine.GRID_H)
        for (gy in 0 until ClipRefine.GRID_H) for (gx in 0 until ClipRefine.GRID_W) {
            var sum = 0
            for (sy in 0..1) for (sx in 0..1) {
                val x = ((gx + 0.25f + 0.5f * sx) * w / ClipRefine.GRID_W).toInt().coerceIn(0, w - 1)
                val y = ((gy + 0.25f + 0.5f * sy) * h / ClipRefine.GRID_H).toInt().coerceIn(0, h - 1)
                val i = (y * w + x) * 4
                val b = bgra[i].toInt() and 0xff; val g = bgra[i + 1].toInt() and 0xff; val r = bgra[i + 2].toInt() and 0xff
                // BT.601 luma, as a video's Y plane holds it.
                sum += (r * 299 + g * 587 + b * 114) / 1000
            }
            out[gy * ClipRefine.GRID_W + gx] = (sum / 4).toByte()
        }
        return out
    }
}
