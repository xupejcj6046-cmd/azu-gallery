package org.fossify.gallery.azu

import org.fossify.gallery.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/31：刪資料夾（DirectoryAdapter）的確認句。回收桶關閉、或暫時略過回收桶時，資料夾裡的照片是永久刪除
 * （MainActivity.deleteFolders：有開回收桶、沒有略過才丟回收桶），問句原本只說「你確定要刪除 … 嗎？」，看不出救不回來。
 */
class AzuDeleteFolderWordingTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private fun code(rel: String) = File(main, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")
    private fun res(rel: String) = File(main, "res/$rel").readText().replace("\r\n", "\n")
    private fun str(xml: String, name: String) = Regex("<string name=\"$name\">(.*?)</string>").find(xml)!!.groupValues[1]

    @Test
    fun folderDelete_thatSkipsTheBin_saysPermanentAndUnrecoverable() {
        for (useBin in listOf(true, false)) for (tempSkip in listOf(true, false)) {
            // 跟實際刪除一樣的條件
            val goesToBin = useBin && !tempSkip
            val res = AzuDeleteWording.folderQuestionRes(useBin, tempSkip, onlyFavorites = false)
            val expected = if (goesToBin) org.fossify.commons.R.string.move_to_recycle_bin_confirmation else R.string.azu_delete_permanently_confirmation
            assertEquals("useBin=$useBin tempSkip=$tempSkip", expected, res)
        }
    }

    @Test
    fun onlyFavorites_staysTheUpstreamQuestion() {
        // 「我的最愛」那一格刪掉只是清掉最愛標記（不刪檔），不能說永久刪除、救不回來
        for (useBin in listOf(true, false)) for (tempSkip in listOf(true, false)) {
            assertEquals(org.fossify.commons.R.string.deletion_confirmation, AzuDeleteWording.folderQuestionRes(useBin, tempSkip, onlyFavorites = true))
        }
    }

    @Test
    fun theQuestionShownForOneFolder_readsRight() {
        // 兩種語言（App 的阿梓字串只有英文、繁中）套進資料夾名稱後的整句
        val zh = String.format(str(res("values-zh-rTW/azu_strings.xml"), "azu_delete_permanently_confirmation"), "\"azu修正1231\"")
        assertTrue(zh, zh.startsWith("你確定要永久刪除 \"azu修正1231\" 嗎？") && zh.contains("不會放進回收桶，刪了就救不回來。"))
        val en = String.format(str(res("values/azu_strings.xml"), "azu_delete_permanently_confirmation"), "\"azu1231\"")
        assertTrue(en, en.startsWith("Permanently delete \"azu1231\"?") && en.contains("can\\'t be recovered"))
    }

    @Test
    fun directoryAdapterAndTheRealDelete_useTheSameRule() {
        val adapter = code("adapters/DirectoryAdapter.kt").substringAfter("private fun askConfirmDelete()").substringBefore("private fun deleteFolders()")
        assertTrue(adapter.contains("AzuDeleteWording.folderQuestionRes(config.useRecycleBin, config.tempSkipRecycleBin, isOneItemSelected() && fileDirItem.areFavorites())"))
        val delete = code("activities/MainActivity.kt").substringAfter("override fun deleteFolders(").substringBefore("private fun deleteFilteredFileDirItems(")
        assertTrue(delete.contains("if (config.useRecycleBin && !config.tempSkipRecycleBin) {\n            val pathsToDelete"))
    }
}
