package org.fossify.commons.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 試用1205-4 問題 6：按「編輯」每次都跳系統的「打開方式」 */
class AzuEditorTargetTest {
    @Test
    fun edit_opensOwnEditorDirectly() {
        assertTrue(AzuEditorTarget.useOwnEditor(forceChooser = false, preferOwn = true, ownEditorResolves = true))
    }

    @Test
    fun editWithOtherApp_stillShowsChooser() {
        assertFalse(AzuEditorTarget.useOwnEditor(forceChooser = true, preferOwn = true, ownEditorResolves = true))
    }

    @Test
    fun ownEditorCannotOpenIt_fallsBackToSystem() {
        assertFalse(AzuEditorTarget.useOwnEditor(forceChooser = false, preferOwn = true, ownEditorResolves = false))
    }

    @Test
    fun otherFossifyAppsKeepOldBehaviour() {
        assertFalse(AzuEditorTarget.useOwnEditor(forceChooser = false, preferOwn = false, ownEditorResolves = true))
    }
}
