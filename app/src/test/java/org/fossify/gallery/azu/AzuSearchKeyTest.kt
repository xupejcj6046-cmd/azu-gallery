package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Test

/** 試用1205-4 問題 2：「在主畫面搜尋所有檔案」開著時看不到新的主畫面搜尋 */
class AzuSearchKeyTest {
    @Test
    fun settingOn_searchKeyWithText_opensFullSearch() {
        assertEquals(AzuSearchKey.Action.OPEN_FULL_SEARCH, AzuSearchKey.onSearchKey(true, "2023"))
    }

    @Test
    fun settingOn_blankText_staysOnMainScreen() {
        assertEquals(AzuSearchKey.Action.HIDE_KEYBOARD, AzuSearchKey.onSearchKey(true, "  "))
    }

    @Test
    fun settingOff_searchKey_staysOnMainScreen() {
        assertEquals(AzuSearchKey.Action.HIDE_KEYBOARD, AzuSearchKey.onSearchKey(false, "2023"))
    }
}
