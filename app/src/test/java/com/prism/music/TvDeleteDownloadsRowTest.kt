package com.prism.music

import com.prism.music.ui.tv.TvSettingAction
import com.prism.music.ui.tv.tvDeleteDownloadsRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** I278 (1.8.9.6): the TV's Storage group can delete every download, confirmed by a choice like Clear cache. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TvDeleteDownloadsRowTest {
    @Test fun theRowShowsTheCountAndTheSizeAndOneChoiceDeletesEverything() {
        var removed = 0
        val row = tvDeleteDownloadsRow(3, 5L * 1_048_576) { removed++ }
        assertEquals("Delete all downloads", row.setting.title)
        assertTrue(row.setting.value!!.contains("5 MB"))
        assertTrue(row.setting.value!!.contains("3"))
        val choose = row.action as TvSettingAction.Choose
        assertEquals(listOf("Delete all downloads"), choose.options.map { it.first })
        assertEquals("nothing is deleted until OK on the choice", 0, removed)
        choose.options.single().second()
        assertEquals(1, removed)
    }

    @Test fun withNoDownloadsThereIsNoValue() {
        assertNull(tvDeleteDownloadsRow(0, 0) {}.setting.value)
    }
}
