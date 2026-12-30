package org.fossify.gallery.azu

import org.fossify.gallery.models.Medium
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * 12/30 走查第 2 項：統計「每年幾張」會因為資料夾的排序、分組設定漏算。
 * App 資料庫裡的拍攝、修改時間只在排序或分組用得到時才讀，用不到就存 0；照修改時間排時拍攝時間存的是修改時間。
 * 年份改成照系統媒體庫的拍攝日期 → 檔案時間 → 資料庫的值（AzuMediaYear），三種設定算出來要一樣。
 */
class AzuMediaYearTest {
    private val zone = TimeZone.getTimeZone("Asia/Taipei")

    private fun at(year: Int, month: Int, day: Int): Long = Calendar.getInstance(zone).apply {
        clear()
        set(year, month - 1, day, 9, 0, 0)
    }.timeInMillis

    private fun medium(name: String, taken: Long, modified: Long) = "/sdcard/Pictures/t/$name".let {
        Medium(null, name, it, it.substringBeforeLast('/'), modified, taken, 0L, 1, 0, false, 0L, 0L)
    }

    // 同一批照片：系統媒體庫的拍攝日期、檔案時間
    private val shot2020 = at(2020, 7, 8)
    private val shot2024 = at(2024, 5, 6)
    private val fileTime = at(2026, 12, 30)
    private val dateTakens = mapOf(
        "/sdcard/Pictures/t/real2020.jpg" to shot2020,
        "/sdcard/Pictures/t/2020_name.jpg" to shot2024,
    )
    private val files = mapOf(
        "/sdcard/Pictures/t/real2020.jpg" to fileTime,
        "/sdcard/Pictures/t/2020_name.jpg" to fileTime,
        "/sdcard/Pictures/t/noexif.png" to at(2022, 1, 2),
    )

    private fun timeOf(m: Medium) = AzuMediaYear.timeOf(m.path, m.taken, m.modified, dateTakens) { files[it] ?: 0L }

    /** 三種資料夾設定下，資料庫裡存的樣子 */
    private fun cached(sort: String): List<Medium> = listOf("real2020.jpg", "2020_name.jpg", "noexif.png").map { name ->
        val path = "/sdcard/Pictures/t/$name"
        val file = files[path] ?: 0L
        when (sort) {
            // 名稱排序＋不分組：兩個時間都沒讀，存 0
            "name" -> medium(name, 0L, 0L)
            // 修改日期排序：拍攝時間存的也是修改時間
            "modified" -> medium(name, file, file)
            // 拍攝日期排序：拍攝時間＝媒體庫的拍攝日期，沒有就用檔案時間；修改時間沒讀
            else -> medium(name, dateTakens[path] ?: file, 0L)
        }
    }

    @Test
    fun yearsDoNotDependOnFolderSortingOrGrouping() {
        val expected = mapOf(2020 to 1, 2024 to 1, 2022 to 1)
        listOf("name", "modified", "taken").forEach { sort ->
            assertEquals("排序：$sort", expected, AzuMediaYear.countYears(cached(sort), ::timeOf, zone))
        }
    }

    @Test
    fun timeOf_prefersTakenThenFileThenCached() {
        // 有拍攝日期：用它（檔案時間、資料庫的值都不看）
        assertEquals(shot2020, AzuMediaYear.timeOf("/sdcard/Pictures/t/real2020.jpg", 5L, 6L, dateTakens) { fileTime })
        // 沒有拍攝日期：用檔案時間
        assertEquals(fileTime, AzuMediaYear.timeOf("/x/a.jpg", 5L, 6L, dateTakens) { fileTime })
        // 檔案讀不到（0 或丟例外）：才用資料庫的值，拍攝優先
        assertEquals(5L, AzuMediaYear.timeOf("/x/a.jpg", 5L, 6L, dateTakens) { 0L })
        assertEquals(6L, AzuMediaYear.timeOf("/x/a.jpg", 0L, 6L, dateTakens) { throw SecurityException() })
        assertEquals(0L, AzuMediaYear.timeOf("/x/a.jpg", 0L, -1L, dateTakens) { 0L })
        // 媒體庫的值是 0 當成沒有
        assertEquals(fileTime, AzuMediaYear.timeOf("/x/a.jpg", 0L, 0L, mapOf("/x/a.jpg" to 0L)) { fileTime })
    }

    @Test
    fun noTime_isNotCountedInAnyYear() {
        assertNull(AzuMediaYear.yearOf(0L, zone))
        assertNull(AzuMediaYear.yearOf(-5L, zone))
        val media = listOf(medium("gone.jpg", 0L, 0L))
        assertEquals(emptyMap<Int, Int>(), AzuMediaYear.countYears(media, { 0L }, zone))
    }

    @Test
    fun yearBoundary_usesLocalTime() {
        // 台北 2021-01-01 00:30＝UTC 2020-12-31 16:30：算 2021
        val newYear = Calendar.getInstance(zone).apply { clear(); set(2021, 0, 1, 0, 30, 0) }.timeInMillis
        assertEquals(2021, AzuMediaYear.yearOf(newYear, zone))
        assertEquals(2020, AzuMediaYear.yearOf(newYear - 31 * 60 * 1000L, zone))
    }

    @Test
    fun manyItems_countedOnceEach() {
        // 接近真實的量：2 萬張，每年 1 千張
        val media = (0 until 20_000).map { i -> medium("p$i.jpg", at(2006 + i % 20, 1 + i % 12, 1 + i % 28), 0L) }
        val years = AzuMediaYear.countYears(media, { it.taken }, zone)
        assertEquals(20, years.size)
        years.values.forEach { assertEquals(1000, it) }
    }

    /** 統計頁要用這一套算年份，不能再直接拿資料庫裡的拍攝、修改時間 */
    @Test
    fun statsPage_usesTheSharedResolver() {
        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val code = File(root, "kotlin/org/fossify/gallery/azu/AzuStatsActivity.kt").readText().replace("\r\n", "\n")
        val compute = code.substringAfter("private fun compute(").substringBefore("\n    /** 影片長度")
        assertEquals(1, Regex(Regex.escape("val timeOf = AzuMediaYear.resolver(app)")).findAll(compute).count())
        assertEquals(1, Regex(Regex.escape("val time = timeOf(m)")).findAll(compute).count())
        assertEquals(0, Regex("m\\.taken|m\\.modified").findAll(compute).count())
    }
}
