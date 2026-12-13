package org.fossify.gallery.azu

import org.fossify.commons.helpers.SORT_BY_DATE_MODIFIED
import org.fossify.commons.helpers.SORT_BY_DATE_TAKEN
import org.fossify.commons.helpers.SORT_BY_NAME
import org.fossify.commons.helpers.SORT_BY_RANDOM
import org.fossify.commons.helpers.SORT_BY_SIZE
import org.fossify.commons.helpers.SORT_DESCENDING
import org.fossify.commons.helpers.SORT_USE_NUMERIC_VALUE
import org.fossify.gallery.helpers.GROUP_BY_DATE_TAKEN_DAILY
import org.fossify.gallery.helpers.GROUP_BY_FILE_TYPE
import org.fossify.gallery.helpers.GROUP_BY_FOLDER
import org.fossify.gallery.helpers.GROUP_BY_LAST_MODIFIED_MONTHLY
import org.fossify.gallery.helpers.GROUP_BY_NONE
import org.fossify.gallery.helpers.GROUP_DESCENDING
import org.fossify.gallery.helpers.GROUP_SHOW_FILE_COUNT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * azu24 測試者回饋「換排序好像沒反應」：照日期分組時，組的先後只看分組設定，
 * 排序只在同一組裡面排（Fossify 原本的做法，「全部照片」預設就是照拍照日期每日分組、新的在上）。
 */
class AzuSortGroupingTest {
    private val showAllDefault = GROUP_BY_DATE_TAKEN_DAILY or GROUP_DESCENDING

    @Test
    fun dateSortAscendingFlipsDateGroupsToo() {
        // 「全部照片」改成拍照日期遞增：原本組還是新的在上，看起來沒反應
        val r = AzuSortGrouping.plan(SORT_BY_DATE_TAKEN, showAllDefault, null)
        assertEquals(GROUP_BY_DATE_TAKEN_DAILY, r.grouping)
        assertEquals(AzuSortGrouping.Change.DIRECTION, r.change)
        assertNull(r.saved)
    }

    @Test
    fun dateSortDescendingKeepsGroupsDescending() {
        val r = AzuSortGrouping.plan(SORT_BY_DATE_MODIFIED or SORT_DESCENDING, showAllDefault, null)
        assertEquals(showAllDefault, r.grouping)
        assertEquals(AzuSortGrouping.Change.NONE, r.change)
    }

    @Test
    fun otherFlagsSurviveDirectionChange() {
        val g = GROUP_BY_LAST_MODIFIED_MONTHLY or GROUP_SHOW_FILE_COUNT
        val r = AzuSortGrouping.plan(SORT_BY_DATE_TAKEN or SORT_DESCENDING, g, null)
        assertEquals(GROUP_BY_LAST_MODIFIED_MONTHLY or GROUP_SHOW_FILE_COUNT or GROUP_DESCENDING, r.grouping)
    }

    @Test
    fun nonDateSortTurnsDateGroupingOffAndRemembersIt() {
        // 照名稱、大小、隨機排時，日期分組會把結果蓋掉（每天只有幾張，看起來都沒變）
        for (sort in listOf(SORT_BY_NAME or SORT_USE_NUMERIC_VALUE, SORT_BY_SIZE or SORT_DESCENDING, SORT_BY_RANDOM)) {
            val r = AzuSortGrouping.plan(sort, showAllDefault, null)
            assertEquals(GROUP_BY_NONE, r.grouping and (GROUP_BY_NONE or GROUP_BY_DATE_TAKEN_DAILY))
            assertEquals(AzuSortGrouping.Change.TURNED_OFF, r.change)
            assertEquals(showAllDefault, r.saved)
        }
    }

    @Test
    fun backToDateSortRestoresRememberedGroupingInTheNewDirection() {
        val off = AzuSortGrouping.plan(SORT_BY_NAME, showAllDefault, null)
        val back = AzuSortGrouping.plan(SORT_BY_DATE_TAKEN, off.grouping, off.saved)
        assertEquals(GROUP_BY_DATE_TAKEN_DAILY, back.grouping) // 遞增：組也遞增
        assertEquals(AzuSortGrouping.Change.RESTORED, back.change)
        assertNull(back.saved)

        val backDesc = AzuSortGrouping.plan(SORT_BY_DATE_TAKEN or SORT_DESCENDING, off.grouping, off.saved)
        assertEquals(showAllDefault, backDesc.grouping)
    }

    @Test
    fun anotherNonDateSortKeepsTheMemory() {
        val off = AzuSortGrouping.plan(SORT_BY_NAME, showAllDefault, null)
        val size = AzuSortGrouping.plan(SORT_BY_SIZE, off.grouping, off.saved)
        assertEquals(off.grouping, size.grouping)
        assertEquals(AzuSortGrouping.Change.NONE, size.change)
        assertEquals(showAllDefault, size.saved)
    }

    @Test
    fun nonDateGroupingIsLeftAlone() {
        // 照檔案類型、資料夾分組時，名稱／大小排序在組裡看得出來，不動
        for (g in listOf(GROUP_BY_FILE_TYPE, GROUP_BY_FOLDER or GROUP_DESCENDING)) {
            val r = AzuSortGrouping.plan(SORT_BY_NAME, g, null)
            assertEquals(g, r.grouping)
            assertEquals(AzuSortGrouping.Change.NONE, r.change)
        }
    }

    @Test
    fun staleMemoryIsDroppedWhenGroupingIsOnAgain() {
        // 使用者自己到「分組方式」改成照類型分組：之前記的日期分組不要再跑回來
        val r = AzuSortGrouping.plan(SORT_BY_DATE_TAKEN, GROUP_BY_FILE_TYPE, showAllDefault)
        assertEquals(GROUP_BY_FILE_TYPE, r.grouping)
        assertNull(r.saved)
    }

    @Test
    fun recentEditsHasNoSortButton() {
        // 「最近編輯」一律照編輯時間排，排序對話框選什麼都不會變，還會改到全部資料夾的排序
        assertFalse(AzuSortGrouping.canSort(AzuVirtualFolders.RECENT_EDITS))
        assertTrue(AzuSortGrouping.canSort(AzuVirtualFolders.ON_THIS_DAY))
        assertTrue(AzuSortGrouping.canSort("/storage/emulated/0/DCIM/Camera"))
        assertTrue(AzuSortGrouping.canSort(""))
    }

    // Codex 審查：排序改成「套用到全部」時，分組也要改全部的；這個資料夾自己有分組的話一起改（畫面看的是它）
    @Test
    fun scopeFollowsSortingWhenUsedForThisFolder() {
        assertEquals(listOf("/p/a"), AzuSortGrouping.scopes(useForThisFolder = true, hasCustomGrouping = false, path = "/p/a"))
        assertEquals(listOf("/p/a"), AzuSortGrouping.scopes(useForThisFolder = true, hasCustomGrouping = true, path = "/p/a"))
    }

    @Test
    fun globalSortingChangesGlobalGroupingAndFolderOverride() {
        assertEquals(listOf(""), AzuSortGrouping.scopes(useForThisFolder = false, hasCustomGrouping = false, path = "/p/a"))
        assertEquals(listOf("", "/p/a"), AzuSortGrouping.scopes(useForThisFolder = false, hasCustomGrouping = true, path = "/p/a"))
    }
}
