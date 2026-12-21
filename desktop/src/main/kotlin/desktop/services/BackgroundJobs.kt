package desktop.services

import desktop.data.writeWhole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Properties

/**
 * The jobs the phone runs with WorkManager (a daily recap check, a few-hourly sync and the like), run on the desktop
 * while Prism is open, in its window or the tray: a job whose time has come runs soon after Prism starts, then again
 * each time its interval has passed. When each last ran is kept in [store], so a daily job runs once a day however
 * often Prism is opened. A job that fails is tried again after [retryMs] (or its interval, if shorter); one runs at a
 * time, in the order they were added.
 *
 * Other features add theirs with [daily] or [every] before [start], e.g. `jobs.daily("recap") { recap.check() }`.
 */
class BackgroundJobs(
    private val store: File?,
    /** The wall clock, in ms. */
    private val now: () -> Long = System::currentTimeMillis,
    /** How often it looks for jobs that are due. */
    private val checkEveryMs: Long = 15 * 60_000L,
    /** How long after [start] the first look waits (Prism's start comes first). */
    private val firstDelayMs: Long = 60_000L,
    private val retryMs: Long = 60 * 60_000L,
) {
    private class Entry(val name: String, val intervalMs: Long, val job: suspend () -> Unit)

    private val jobs = mutableListOf<Entry>()
    private val lastRun = HashMap<String, Long>()
    private val lastTry = HashMap<String, Long>()
    private var loop: Job? = null

    init { load() }

    /** Adds [job] to run once a day. */
    fun daily(name: String, job: suspend () -> Unit) = every(name, DAY_MS, job)

    /** Adds [job] to run every [intervalMs] (at the soonest; only while Prism is open). [name] keys when it last ran. */
    @Synchronized
    fun every(name: String, intervalMs: Long, job: suspend () -> Unit) {
        require(intervalMs > 0) { "interval" }
        require(jobs.none { it.name == name }) { "job $name added twice" }
        jobs += Entry(name, intervalMs, job)
    }

    /** The jobs' names, in order. */
    @get:Synchronized
    val names: List<String> get() = jobs.map { it.name }

    /** Runs the jobs that are due now, in order; returns the names of those that ran and finished. */
    suspend fun runDue(): List<String> {
        val due = synchronized(this) {
            val t = now()
            jobs.filter { e ->
                val ran = lastRun[e.name]
                val tried = lastTry[e.name]
                val dueByRun = ran == null || t - ran >= e.intervalMs || t < ran
                val waitAfterFail = minOf(retryMs, e.intervalMs)
                dueByRun && (tried == null || t - tried >= waitAfterFail || t < tried)
            }
        }
        val done = mutableListOf<String>()
        for (e in due) {
            val started = now()
            val ok = try {
                e.job(); true
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                System.err.println("jobs: ${e.name} failed: ${t.javaClass.simpleName}")
                false
            }
            synchronized(this) {
                if (ok) { lastRun[e.name] = started; lastTry.remove(e.name); done += e.name } else lastTry[e.name] = started
                save()
            }
        }
        return done
    }

    /** Starts looking for due jobs in [scope] (until it ends or [stop]). */
    @Synchronized
    fun start(scope: CoroutineScope): Job {
        loop?.let { if (it.isActive) return it }
        return scope.launch {
            delay(firstDelayMs)
            while (isActive) {
                runDue()
                delay(checkEveryMs)
            }
        }.also { loop = it }
    }

    @Synchronized
    fun stop() { loop?.cancel(); loop = null }

    /** When [name] last ran and finished (wall clock, ms), or null. */
    @Synchronized
    fun lastRunOf(name: String): Long? = lastRun[name]

    private fun load() {
        val f = store ?: return
        if (!f.isFile) return
        runCatching {
            val p = Properties().apply { f.reader().use { load(it) } }
            p.stringPropertyNames().forEach { k -> p.getProperty(k).toLongOrNull()?.let { lastRun[k] = it } }
        }.onFailure { System.err.println("jobs: couldn't read ${f.name}: ${it.javaClass.simpleName}") }
    }

    private fun save() {
        val f = store ?: return
        val text = lastRun.entries.sortedBy { it.key }.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" }
        runCatching { writeWhole(f, text) }.onFailure { System.err.println("jobs: couldn't save ${f.name}: ${it.javaClass.simpleName}") }
    }

    companion object {
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
