package org.fossify.gallery.azu

import org.fossify.gallery.models.Medium
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/30 兩台實機走查 第 7 項：搜尋頁（點標籤）日期標題「未知的」
 * 畫面上的東西這裡跑不起來（沒有 Android 畫面），能抽成純規則的測規則，其他釘住接法；實機結果寫在決策紀錄。
 */
class AzuSearchTimesTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(main, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private fun medium(name: String, taken: Long, modified: Long) =
        Medium(null, name, "/p/$name", "/p", modified, taken, 0L, 1, 0, false, 0L, 0L)

    @Test
    fun item7_fixTimes_fillsZerosFromTheSameRulesAsStats() {
        val a = medium("a.jpg", 0L, 0L)          // 名稱排序的資料夾存進資料庫的樣子
        val b = medium("b.jpg", 500L, 500L)      // 修改日期排序：拍攝時間存成修改時間
        val c = medium("gone.jpg", 0L, 0L)       // 檔案讀不到、媒體庫也沒有
        val taken = mapOf("/p/a.jpg" to 100L, "/p/b.jpg" to 200L)
        val files = mapOf("/p/a.jpg" to 900L, "/p/b.jpg" to 500L)
        val timeOf = { m: Medium -> AzuMediaYear.timeOf(m.path, m.taken, m.modified, taken) { files[it] ?: 0L } }
        AzuMediaYear.fixTimes(listOf(a, b, c), timeOf) { files[it] ?: 0L }
        assertEquals(100L, a.taken)
        assertEquals(900L, a.modified)
        assertEquals(200L, b.taken)
        assertEquals(500L, b.modified)
        // 什麼都查不到的維持原樣（不會變成負的或亂填）
        assertEquals(0L, c.taken)
        assertEquals(0L, c.modified)
    }

    @Test
    fun item7_searchPage_fixesTimesBeforeFilteringAndGrouping() {
        val search = code("activities/SearchActivity.kt")
        val changed = search.substringAfter("private fun textChanged(").substringBefore("val grouped =")
        // 12/30 審查後補時間搬到 AzuSearchPool（行為測試在 AzuSearchPoolTest），這裡釘住搜尋頁有用它
        assertTrue(changed.contains("val pool = azuPool.media(mAllMedia, azuYear)"))
        assertFalse(changed.contains("mAllMedia.filterIsInstance<Medium>()"))
        assertTrue(search.contains("private val azuPool = org.fossify.gallery.azu.AzuSearchPool("))
        assertTrue(search.contains("fileModified = { File(it).lastModified() },"))
        val pool = File(main, "kotlin/org/fossify/gallery/azu/AzuSearchPool.kt").readText().replace("\r\n", "\n")
        assertTrue(pool.contains("val changed = AzuMediaYear.fixTimes(media, { m -> AzuMediaYear.timeOf(m.path, m.taken, m.modified, takens, file) }, file)"))
    }
}
