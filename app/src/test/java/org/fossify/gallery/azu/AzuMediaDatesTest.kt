package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 試用1205-4 問題 1：批次改名後 App 的快取把拍攝日期存成今天 */
class AzuMediaDatesTest {
    private val july2023 = 1688356800000L        // 2023-07-03 12:00（+08:00 是 2023-07-03 中午）
    private val may2023 = 1682899200000L         // 2023-05-01
    private val fileTime2023 = 1688356800000L

    @Test
    fun renamedPhoto_keepsMediaStoreDateTaken_notNow() {
        // 改名後媒體庫通知：App 沒自己記拍攝日期，媒體庫有 → 用媒體庫的
        val (modified, taken) = AzuMediaDates.forCache(fileModified = fileTime2023, savedTaken = 0L, storeTaken = july2023)
        assertEquals(fileTime2023, modified)
        assertEquals(july2023, taken)
    }

    @Test
    fun appSavedDateTaken_winsOverMediaStore() {
        val (_, taken) = AzuMediaDates.forCache(fileModified = fileTime2023, savedTaken = may2023, storeTaken = july2023)
        assertEquals(may2023, taken)
    }

    @Test
    fun noDateTakenAnywhere_fallsBackToFileTime_notNow() {
        // 用 adb 放進去的圖，媒體庫的拍攝日期是 0：用檔案時間（原版這裡會用「現在」）
        val (modified, taken) = AzuMediaDates.forCache(fileModified = fileTime2023, savedTaken = 0L, storeTaken = 0L)
        assertEquals(fileTime2023, modified)
        assertEquals(fileTime2023, taken)
    }

    @Test
    fun neverReturnsCurrentTime() {
        val before = System.currentTimeMillis() - 60_000L
        listOf(
            Triple(fileTime2023, 0L, 0L),
            Triple(fileTime2023, 0L, july2023),
            Triple(fileTime2023, may2023, 0L),
            Triple(0L, 0L, 0L),
        ).forEach { (file, saved, store) ->
            val (modified, taken) = AzuMediaDates.forCache(file, saved, store)
            assertTrue("modified 不應該是現在", modified < before)
            assertTrue("taken 不應該是現在", taken < before)
        }
    }

    // ---- 從回收桶還原（Android 8～10 檔案時間改不回去，只能改媒體庫） ----
    private val today = 1796956000000L

    @Test
    fun restore_fileTimeStuckAtToday_noExif_fixesBothColumns() {
        // 沒有 EXIF 的圖：掃描用檔案時間（今天）當拍攝日期，兩個都改回原本的
        val (modified, taken) = AzuMediaDates.afterRestore(wanted = fileTime2023, fileModified = today, storeTaken = today)
        assertEquals(fileTime2023, modified)
        assertEquals(fileTime2023, taken)
    }

    @Test
    fun restore_fileTimeStuck_exifDateKept() {
        // 有 EXIF 拍攝日期的：拍攝日期是對的，不動；只改修改時間
        val (modified, taken) = AzuMediaDates.afterRestore(wanted = fileTime2023, fileModified = today, storeTaken = may2023)
        assertEquals(fileTime2023, modified)
        assertEquals(null, taken)
    }

    @Test
    fun restore_fileTimeOk_nothingToFix() {
        val (modified, taken) = AzuMediaDates.afterRestore(wanted = fileTime2023, fileModified = fileTime2023 + 1000, storeTaken = fileTime2023)
        assertEquals(null, modified)
        assertEquals(null, taken)
    }

    @Test
    fun restore_unknownOriginal_nothingToFix() {
        val (modified, taken) = AzuMediaDates.afterRestore(wanted = 0L, fileModified = today, storeTaken = today)
        assertEquals(null, modified)
        assertEquals(null, taken)
    }
}
