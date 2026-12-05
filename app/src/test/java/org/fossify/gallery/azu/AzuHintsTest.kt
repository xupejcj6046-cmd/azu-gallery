package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 試用1205-4 問題 7：勾了「下次不再提醒」之後設定裡沒地方改回來 */
class AzuHintsTest {
    @Test
    fun resetCoversEditorToolOffHint() {
        assertTrue(AzuHints.NEVER_AGAIN.contains("azu_editor" to "tool_off_hint_off"))
        assertEquals(listOf("tool_off_hint_off"), AzuHints.keysByFile()["azu_editor"])
    }

    @Test
    fun keysAreNotListedTwice() {
        assertEquals(AzuHints.NEVER_AGAIN.size, AzuHints.NEVER_AGAIN.toSet().size)
    }
}
