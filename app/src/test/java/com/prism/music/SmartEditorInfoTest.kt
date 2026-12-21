package com.prism.music

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.prism.music.data.SmartField
import com.prism.music.ui.components.RuleHeader
import com.prism.music.ui.components.SmartEditorTitle
import com.prism.music.ui.components.smartFieldInfo
import com.prism.music.ui.components.smartFieldLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * #570: the smart playlist editor explains itself behind ⓘ marks, as Settings does: one beside its title, one beside
 * each rule's name (what it matches, with an example). Nothing is shown until the ⓘ is tapped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h2400dp")
class SmartEditorInfoTest {
    @get:Rule val compose = createComposeRule()

    @Test fun everyRuleHasItsOwnInfoWithAnExample() {
        val infos = SmartField.entries.map { smartFieldInfo(it) }
        assertEquals("each field says something of its own", infos.size, infos.toSet().size)
        // The yes-or-no rules say what "Isn't" does instead.
        val yesOrNo = setOf(SmartField.LIKED, SmartField.DOWNLOADED, SmartField.NEVER_PLAYED)
        yesOrNo.forEach { assertTrue("${it.name} says what Isn't does", tr(R.string.rule_isn_t) in smartFieldInfo(it)) }
        SmartField.entries.filter { it !in yesOrNo }.forEach {
            assertTrue("${it.name} gives an example", "Example" in smartFieldInfo(it))
        }
    }

    @Test fun eachRuleRowHasAnInfoMarkThatOpensItsText() {
        compose.setContent { Column { SmartField.entries.forEach { RuleHeader(it) {} } } }
        SmartField.entries.forEach { f ->
            val info = smartFieldInfo(f)
            compose.onAllNodesWithText(info).assertCountEquals(0)
            compose.onNodeWithContentDescription(tr(R.string.more_about, smartFieldLabel(f))).performClick()
            compose.waitForIdle()
            compose.onAllNodesWithText(info).assertCountEquals(1)
        }
    }

    @Test fun theTitleHasItsInfo() {
        val title = tr(R.string.new_smart_playlist)
        compose.setContent { SmartEditorTitle(title) }
        compose.onAllNodesWithText(tr(R.string.smart_info_editor)).assertCountEquals(0)
        compose.onNodeWithContentDescription(tr(R.string.more_about, title)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(tr(R.string.smart_info_editor)).assertCountEquals(1)
    }

    @Test fun theEditorUsesThem() {
        val source = File("src/main/java/com/prism/music/ui/components/SmartEditor.kt").readText()
        assertTrue("RuleHeader(r.field, onRemove)" in source)
        assertTrue("SmartEditorTitle(if (existing == null)" in source)
    }
}
