package org.fossify.gallery.azu

import org.fossify.gallery.models.Medium
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * 12/30 走查第 3 項：統計 → 點 2020，原本開的是文字搜尋「2020」，檔名有 2020、2024 年拍的也混進來
 * （文字搜尋本來就是「檔名、資料夾名稱、日期」任何一個符合都算）。
 * 改成帶年份打開搜尋頁，只列那一年拍的；年份的算法跟統計頁同一套，數字才對得起來。
 */
class AzuStatsYearClickTest {
    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")
    private val zone = TimeZone.getTimeZone("Asia/Taipei")

    private fun at(year: Int) = Calendar.getInstance(zone).apply { clear(); set(year, 4, 6, 10, 0, 0) }.timeInMillis

    private fun medium(path: String, taken: Long) =
        Medium(null, path.substringAfterLast('/'), path, path.substringBeforeLast('/'), 0L, taken, 0L, 1, 0, false, 0L, 0L)

    @Test
    fun inYear_ignoresFileAndFolderNames() {
        val media = listOf(
            medium("/sdcard/Pictures/a/fx_2020_name_2024shot.jpg", at(2024)),
            medium("/sdcard/Pictures/2020旅行/b.jpg", at(2023)),
            medium("/sdcard/Pictures/a/fx_real2020.jpg", at(2020)),
            medium("/sdcard/Pictures/a/other.jpg", at(2020)),
            medium("/sdcard/Pictures/a/nodate.jpg", 0L),
        )
        val picked = AzuMediaYear.inYear(media, 2020, { it.taken }, zone).map { it.name }
        assertEquals(listOf("fx_real2020.jpg", "other.jpg"), picked)
    }

    @Test
    fun statsPage_opensSearchWithTheYear_notATextQuery() {
        val show = code("azu/AzuStatsActivity.kt").substringAfter("// 每年幾張").substringBefore("// 檔案格式")
        assertTrue(show.contains("putExtra(SearchActivity.AZU_EXTRA_YEAR, year)"))
        assertFalse(show.contains("EXTRA_QUERY"))
    }

    @Test
    fun searchPage_filtersByYearWithTheSharedResolver() {
        val search = code("activities/SearchActivity.kt")
        assertTrue(search.contains("const val AZU_EXTRA_YEAR = \"azu_search_year\""))
        assertTrue(search.contains("azuYear = intent.getIntExtra(AZU_EXTRA_YEAR, 0)"))
        assertTrue(search.contains("private val azuTimeOf by lazy { org.fossify.gallery.azu.AzuMediaYear.resolver(applicationContext) }"))
        // 搜尋的結果只從那一年的照片裡挑
        val changed = search.substringAfter("private fun textChanged(").substringBefore("val grouped =")
        assertTrue(changed.contains("if (azuYear > 0) org.fossify.gallery.azu.AzuMediaYear.inYear(it, azuYear, azuTimeOf) else it"))
        assertTrue(changed.contains("pool.filter { org.fossify.gallery.azu.AzuSearch.matches(query, it, includeFolder = true) }"))
        assertFalse(changed.contains("mAllMedia.filterIsInstance<Medium>().filter {"))
        // 沒打字也要篩（一般搜尋沒打字是顯示全部）
        val adapter = search.substringAfter("private fun setupAdapter()").substringBefore("private fun handleGridSpacing(")
        assertTrue(adapter.contains("if (mLastSearchedText.isNotEmpty() || azuYear > 0) textChanged(mLastSearchedText)"))
        assertTrue(adapter.contains("} else if (mLastSearchedText.isEmpty() && azuYear == 0) {"))
        assertTrue(adapter.contains("MediaAdapter(this, if (azuYear > 0) ArrayList() else mAllMedia,"))
    }
}
