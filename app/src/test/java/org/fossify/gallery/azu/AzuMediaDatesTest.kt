package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 試用1205-4 問題 1：批次改名後 App 的快取把拍攝日期存成今天 */
class AzuMediaDatesTest {
    private val root = listOf(java.io.File("src/main/kotlin/org/fossify/gallery"), java.io.File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }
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
    fun restore_fileTimeStuckAtToday_fixesOnlyModified() {
        // azu27 審查（Codex 第 1 項）：檔案時間卡在今天 → 只把修改時間改回原本的；
        // 拍攝時間一律不推算、不寫（原本沒有 EXIF 的會拿修改時間當拍攝時間寫進去，原本 NULL 的就變成有值了）
        assertEquals(fileTime2023, AzuMediaDates.afterRestore(wanted = fileTime2023, fileModified = today))
    }

    @Test
    fun restore_neverReturnsATakenValue() {
        // 回傳型別只有修改時間：沒有任何輸入能讓它給出要寫進媒體庫的拍攝時間
        val r: Long? = AzuMediaDates.afterRestore(wanted = fileTime2023, fileModified = today)
        assertEquals(fileTime2023, r)
        val src = java.io.File(root, "azu/AzuKeepDates.kt").readText().replace("\r\n", "\n")
        val fn = src.substringAfter("fun afterRestoreRescan(").substringBefore("\n    fun ")
        assertTrue(fn.contains("DATE_MODIFIED"))
        assertFalse("還原後不准寫媒體庫的拍攝時間", fn.contains("DATE_TAKEN"))
        assertFalse("還原後不准改 App 快取的拍攝時間", fn.contains("m.taken"))
    }

    @Test
    fun restore_fileTimeOk_nothingToFix() {
        assertEquals(null, AzuMediaDates.afterRestore(wanted = fileTime2023, fileModified = fileTime2023 + 999))
        // azu27 第五輪（Codex 第 10 項）：差 1 秒以上就不算對（原本差不到 2 秒都算對）
        assertEquals(fileTime2023, AzuMediaDates.afterRestore(wanted = fileTime2023, fileModified = fileTime2023 + 1000))
        assertEquals(fileTime2023, AzuMediaDates.afterRestore(wanted = fileTime2023, fileModified = fileTime2023 - 1000))
    }

    @Test
    fun restore_unknownOriginal_nothingToFix() {
        assertEquals(null, AzuMediaDates.afterRestore(wanted = 0L, fileModified = today))
    }

    // ---- 內容換過（覆蓋、旋轉、縮小、復原）：修改時間加 1 秒，Google 相簿才會換新圖（12/22 realme 實測） ----

    @Test
    fun contentChange_addsExactlyOneSecond() {
        assertEquals(fileTime2023 + 1000L, AzuMediaDates.afterContentChange(fileTime2023))
    }

    @Test
    fun contentChange_repeatedEditsKeepMovingForward() {
        // 連續覆蓋三次：每次都跟上一次不一樣，不會回到用過的時間（用過的時間 Google 相簿會拿出舊快取）
        val seen = mutableSetOf(fileTime2023)
        var t = fileTime2023
        repeat(3) {
            t = AzuMediaDates.afterContentChange(t)
            assertTrue("時間不能跟以前用過的一樣", seen.add(t))
        }
        assertEquals(fileTime2023 + 3000L, t)
    }

    @Test
    fun revert_neverGoesBackToAnEarlierTime() {
        // 覆蓋過一次（原圖 + 1 秒）再復原：不回到原圖的時間，而是復原前的時間 + 1 秒（= 原圖 + 2 秒）；之後再覆蓋是 + 3 秒
        val edited = AzuMediaDates.afterContentChange(fileTime2023)
        val reverted = AzuMediaDates.afterContentChange(edited)
        assertEquals(fileTime2023 + 2000L, reverted)
        assertEquals(fileTime2023 + 3000L, AzuMediaDates.afterContentChange(reverted))
    }

    @Test
    fun contentChange_alwaysTargetPlusOneSecond() {
        // azu27 審查（Codex 第 16 項）：使用者規定「內容有變 = 寫入前這個目標檔的時間 + 1 秒」，不跟來源或備份比大小
        // 來源 A 是 2020 年、目標 B 是 2025 年：A 另存蓋掉 B，B 是 2025 + 1 秒（原本會退回 2020 + 1 秒）
        val a2020 = 1577836800000L
        val b2025 = 1735689600000L
        assertEquals(b2025 + 1000L, AzuMediaDates.afterSave(targetExisted = true, targetBefore = b2025, sourceTime = a2020))
        // 另存成新檔：沿用來源的時間（不加 1 秒）
        assertEquals(a2020, AzuMediaDates.afterSave(targetExisted = false, targetBefore = 0L, sourceTime = a2020))
        // 復原：目標（編輯過的）時間 + 1 秒，不再跟原圖備份的時間比
        assertEquals(may2023 + 1000L, AzuMediaDates.afterContentChange(may2023))
        // 上層（編輯器、旋轉、縮小、復原）都走同一個算法。azu27 第五輪（Codex 第 10 項）起由 AzuSafeWrite 在寫入鎖裡算
        // （寫入前的時間在鎖裡讀），上層不再自己先算（行為見 AzuWriteTimeTest）
        val safe = java.io.File(root, "azu/AzuSafeWrite.kt").readText().replace("\r\n", "\n")
        val replace = safe.substringAfter("    fun replace(\n").substringBefore("\n    private fun replaceLocked(")
        // azu27 第七輪（Codex 第 10 項）。原本斷言「記憶卡上次沒改成時改用記憶體裡記下的時間當基準」（baseTime）：
        // 那跟規則（寫入前目標檔實際的修改時間 + 1 秒）不一樣。換成更嚴的：基準一律是鎖裡實際讀到的時間，
        // 上次沒改成的先由「只差修改時間」的紀錄補上（行為見 AzuWriteTimeTest），而且整個檔不准再有記憶體裡記時間的那條路
        val lockAt = replace.indexOf("synchronized(lockFor(target.absolutePath))")
        val settleAt = replace.indexOf("settlePendingTime(target.absolutePath")
        val readAt = replace.indexOf("val actual = if (existed) target.lastModified() else 0L")
        assertTrue(lockAt in 0 until settleAt)
        assertTrue(settleAt < readAt)
        assertTrue(readAt < replace.indexOf("AzuMediaDates.afterSave(existed, actual, newFileTime)"))
        assertFalse(safe.contains("baseTime("))
        assertFalse(safe.contains("intendedTimes"))
        assertFalse(safe.contains("rememberIntended"))
        val edit = java.io.File(root, "activities/EditActivity.kt").readText().replace("\r\n", "\n")
        assertFalse(edit.contains("azuTimeAfterSave"))
        assertFalse(edit.contains("AzuMediaDates.afterSave("))
        // 存回別的 App 給的網址：azu27 第六輪（原則 5）起也走 AzuSafeWrite.direct，寫入前的時間在寫入鎖裡、打開之前讀
        // （行為見 AzuWriteTimeTest.directWrite_usesTheTimeReadBeforeOpening），打開輸出只在 DirectTarget.open 裡
        val toUri = edit.substringAfter("private fun saveBitmapToContentUri(").substringBefore("\n    private fun ")
        assertTrue(toUri.indexOf("timeOf = { AzuKeepDates.sourceTime(this, uri) }") in 0 until toUri.indexOf("AzuSafeWrite.direct(target,"))
        assertEquals(1, Regex("""contentResolver\.openOutputStream\(uri, "wt"\)""").findAll(edit).count())
        assertTrue(toUri.contains("contentResolver.openOutputStream(uri, \"wt\")"))
        assertFalse(edit.contains("azuTargetBefore"))
        val act = java.io.File(root, "extensions/Activity.kt").readText().replace("\r\n", "\n")
        assertEquals(0, Regex("AzuMediaDates\\.afterSave\\(|AzuMediaDates\\.afterContentChange\\(").findAll(act).count())
        val orig = java.io.File(root, "azu/AzuOriginals.kt").readText().replace("\r\n", "\n")
        assertFalse(orig.contains("fun revertTime("))
    }

    @Test
    fun contentChange_unknownTime_leavesFileAlone() {
        assertEquals(0L, AzuMediaDates.afterContentChange(0L))
        assertEquals(0L, AzuMediaDates.afterContentChange(-5L))
    }

    @Test
    fun contentChange_neverBecomesNow() {
        // 只加 1 秒：不會變成「現在」，相簿排序位置不變
        val before = System.currentTimeMillis() - 60_000L
        assertTrue(AzuMediaDates.afterContentChange(fileTime2023) < before)
    }
}
