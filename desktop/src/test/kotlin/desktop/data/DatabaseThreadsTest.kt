package desktop.data

import com.prism.music.data.db.GenreEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * W2 (1.9.0 check): opening a 100-song playlist asks for the genre of every artist at once. [DesktopDatabase.read] blocks
 * its thread while Room answers; with Room on the same [Dispatchers.IO] all 64 threads waited for an answer that had no
 * thread left to run on, and nothing in Prism loaded again until it was restarted.
 */
class DatabaseThreadsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun manyQueriesAtOnceAllGetTheirAnswer() {
        val db = DesktopDatabase.open(File(folder.root, "prism.db"))
        db.write { it.meta().putGenre(GenreEntity("artist:a", "Rock", 1L)) }
        // Every IO thread is in its own query before any of them may go on: the worst a page full of lookups can do.
        val threads = 64
        val inside = AtomicInteger()
        val everyone = CompletableDeferred<Unit>()
        val answered = CountDownLatch(200)
        // A scope of its own: queries that never end are left behind, so the test fails instead of hanging with them.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        repeat(200) {
            scope.launch {
                val genre = db.read { d ->
                    if (inside.incrementAndGet() >= threads) everyone.complete(Unit)
                    everyone.await()
                    d.meta().genre("artist:a")?.genre
                }
                if (genre == "Rock") answered.countDown()
            }
        }
        val all = answered.await(20, TimeUnit.SECONDS)
        assertTrue("${answered.count} of 200 queries never got an answer", all)
        db.close()
    }
}
