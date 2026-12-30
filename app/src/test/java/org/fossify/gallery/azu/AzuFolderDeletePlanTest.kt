package org.fossify.gallery.azu

import org.fossify.gallery.azu.AzuFolderDeletePlan.Kind.FAVORITES
import org.fossify.gallery.azu.AzuFolderDeletePlan.Kind.FOLDER
import org.fossify.gallery.azu.AzuFolderDeletePlan.Kind.RECYCLE_BIN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/31 Codex 審查 A 項：主畫面同時選「回收桶」和「我的最愛」按刪除，確認框問的是一般刪除句，
 * 卻會直接清空回收桶（救不回來）。規則：只有單獨選回收桶才清空（那條路有「清空回收桶嗎」的確認），
 * 回收桶跟任何別的項目一起選，這次都不清空、跳提示。
 */
class AzuFolderDeletePlanTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private fun code(rel: String) = File(main, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private fun check(selected: List<AzuFolderDeletePlan.Kind>, empties: Boolean, skips: Boolean) {
        // 選的順序不影響結果
        for (order in listOf(selected, selected.reversed())) {
            assertEquals("清空回收桶？選取=$order", empties, AzuFolderDeletePlan.emptiesRecycleBin(order))
            assertEquals("跳過回收桶並提示？選取=$order", skips, AzuFolderDeletePlan.skipsRecycleBin(order))
        }
    }

    @Test
    fun onlyRecycleBin_emptiesIt() = check(listOf(RECYCLE_BIN), empties = true, skips = false)

    @Test
    fun binWithFavorites_doesNotEmptyTheBin() = check(listOf(RECYCLE_BIN, FAVORITES), empties = false, skips = true)

    @Test
    fun binWithAFolder_doesNotEmptyTheBin() = check(listOf(RECYCLE_BIN, FOLDER), empties = false, skips = true)

    @Test
    fun binWithFavoritesAndFolders_doesNotEmptyTheBin() {
        check(listOf(RECYCLE_BIN, FAVORITES, FOLDER), empties = false, skips = true)
        check(listOf(FAVORITES, RECYCLE_BIN, FOLDER, FOLDER), empties = false, skips = true)
    }

    @Test
    fun withoutTheBin_neverTouchesIt() {
        check(listOf(FAVORITES), empties = false, skips = false)
        check(listOf(FOLDER), empties = false, skips = false)
        check(listOf(FAVORITES, FOLDER), empties = false, skips = false)
        check(emptyList(), empties = false, skips = false)
    }

    @Test
    fun directoryAdapter_followsThePlan_andFavoritesStillOnlyClearMarks() {
        val adapter = code("adapters/DirectoryAdapter.kt")
        val delete = adapter.substringAfter("private fun deleteFolders()").substringBefore("private fun handleLockedFolderOpeningForFolders(")
        assertTrue(delete.contains("val azuSkipBin = org.fossify.gallery.azu.AzuFolderDeletePlan.skipsRecycleBin(azuDeletePlan)"))
        assertTrue(delete.contains("if (azuSkipBin) {\n                                activity.toast(R.string.azu_bin_not_emptied, android.widget.Toast.LENGTH_LONG)\n                            } else {\n                                tryEmptyRecycleBin(false)"))
        // 我的最愛：照原本只清最愛標記、不刪檔
        assertTrue(delete.contains("activity.mediaDB.clearFavorites()\n                                activity.favoritesDB.clearFavorites()"))
        // 單獨選回收桶：先問「清空回收桶嗎」才進 deleteFolders
        val ask = adapter.substringAfter("private fun askConfirmDelete()").substringBefore("private fun deleteFolders()")
        assertTrue(ask.contains("if (itemsCnt == 1 && getSelectedItems().first().isRecycleBin()) {\n                    ConfirmationDialog(\n                        activity,\n                        \"\",\n                        org.fossify.commons.R.string.empty_recycle_bin_confirmation,"))
    }
}
