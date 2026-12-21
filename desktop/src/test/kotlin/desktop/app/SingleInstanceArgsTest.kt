package desktop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** B49: a second launch hands its arguments to the running Prism, and only a bounded number of them. */
class SingleInstanceArgsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aSecondLaunchHandsItsLinkOver() {
        val dir = tmp.newFolder("data")
        val got = CountDownLatch(1)
        var received: List<String> = emptyList()
        val primary = SingleInstance.acquire(dir, emptyList(), onActivate = {}, onArgs = { received = it; got.countDown() })
        primary as SingleInstance.AcquireResult.Primary
        primary.use {
            val second = SingleInstance.acquire(dir, listOf("prism://watch?v=abcDEF12345"), onActivate = {}, onArgs = {})
            assertTrue(second is SingleInstance.AcquireResult.Secondary)
            assertTrue(got.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("prism://watch?v=abcDEF12345"), received)
        }
    }

    @Test fun aFloodOfArgumentsIsCut() {
        val dir = tmp.newFolder("data2")
        val got = CountDownLatch(1)
        var received: List<String> = emptyList()
        val primary = SingleInstance.acquire(dir, emptyList(), onActivate = {}, onArgs = { received = it; got.countDown() })
        primary as SingleInstance.AcquireResult.Primary
        primary.use {
            SingleInstance.acquire(dir, (1..500).map { "arg$it" }, onActivate = {}, onArgs = {})
            assertTrue(got.await(5, TimeUnit.SECONDS))
            assertEquals(SingleInstance.MAX_LINES - 1, received.size)
        }
    }
}
