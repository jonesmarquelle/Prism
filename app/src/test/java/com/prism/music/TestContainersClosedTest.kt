package com.prism.music

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every unit test that makes an [AppContainer] of its own closes it ([closeAfterTest]). One left running keeps working
 * through the tests after it, on the settings store they all share (one per run): its Looks saw the next tests' changes
 * too, and when one of them took a "Reset this page" count first, ResetUndoCountTest's Undo bar said "and 2 more" (full
 * runs of 1.8.8 and 1.8.8.5, after GuidePageTest, NotificationAskWaitsTest, then ArtistOwnPhotoTest left theirs; 1.8.8.5 C1).
 */
class TestContainersClosedTest {
    @Test fun everyTestThatMakesAContainerClosesIt() {
        val root = listOf(File("src/test/java"), File("app/src/test/java")).first { it.isDirectory }
        val open = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "TestContainers.kt" }
            .filter { f -> f.readText().let { "AppContainer(" in it && "closeAfterTest" !in it } }
            .map { it.name }.toList()
        assertTrue("makes an AppContainer and never closes it: $open", open.isEmpty())
    }
}
