package org.fossify.commons.helpers

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 12/25：複製、搬移、改名、旋轉、縮小、從回收桶還原之後，媒體庫的拍攝時間要跟動作前一樣。
 * 情境：EXIF 拍攝時間 2023:05:14 10:20:30、沒寫時區（沒有 OffsetTimeOriginal），手機在 UTC+8。
 * Fire 平板（Android 9）在檔案修改時間跟拍攝時間差很遠時把 EXIF 當 UTC：1684059630000；
 * 原本的 fixDateTaken 照手機時區算：1684030830000，少 8 小時。
 */
class AzuTakenKeepTest {
    private fun parse(tz: String): Long = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone(tz)
    }.parse("2023:05:14 10:20:30")!!.time

    private val systemUtc = 1684059630000L   // Android 9、修改時間差很遠：當 UTC
    private val phoneTz = 1684030830000L     // fixDateTaken：當手機時區 UTC+8
    private val realmeSubsec = 1684030830123L // realme（Android 15）：修改時間接近，當地時間含次秒

    @After
    fun clear() = AzuTakenKeep.clearForTest()

    @Test
    fun theEightHourGapIsReal() {
        assertEquals(systemUtc, parse("UTC"))
        assertEquals(phoneTz, parse("Asia/Taipei"))
        assertEquals(8 * 3600_000L, systemUtc - phoneTz)
    }

    @Test
    fun restoresTheValueFromBeforeTheOperation() {
        // 掃描（或以前的 fixDateTaken）算成手機時區、或算不出來：寫回動作前的值
        assertEquals(systemUtc, AzuTakenKeep.toRestore(systemUtc, phoneTz))
        assertEquals(systemUtc, AzuTakenKeep.toRestore(systemUtc, null))
        assertEquals(realmeSubsec, AzuTakenKeep.toRestore(realmeSubsec, phoneTz))
        // 一樣就不寫
        assertNull(AzuTakenKeep.toRestore(systemUtc, systemUtc))
        // 動作前媒體庫沒有值（realme 修改時間差很遠時是 NULL）：不寫，讓系統照 EXIF 決定
        assertNull(AzuTakenKeep.toRestore(null, phoneTz))
        assertNull(AzuTakenKeep.toRestore(0L, phoneTz))
    }

    @Test
    fun rememberedValueWinsOverTheSnapshotTakenRightBeforeScanning() {
        // Android 11 以上寫檔當下系統就掃描過了，rescanPaths 掃描前查到的已經是新算的值：要用動作前記的
        assertEquals(systemUtc, AzuTakenKeep.pick(true, systemUtc, true, phoneTz))
        // 動作前記的是「沒有值」：就算掃描前查到有值也不寫
        assertNull(AzuTakenKeep.pick(true, null, true, phoneTz))
        // 沒記過：用掃描前查到的（一般的重新掃描：PhotoVideoActivity、改名…）
        assertEquals(systemUtc, AzuTakenKeep.pick(false, null, true, systemUtc))
        // 都沒有（新檔）：不寫
        assertNull(AzuTakenKeep.pick(false, null, false, null))
    }

    @Test
    fun rememberedValuesExpireAndCarryTheSource() {
        val now = 1_000_000_000L
        AzuTakenKeep.remember("/sdcard/Pictures/b/a.jpg", systemUtc, source = "/sdcard/DCIM/a.jpg", now = now)
        assertEquals(true to systemUtc, AzuTakenKeep.rememberedForTest("/sdcard/Pictures/b/a.jpg", now + 1000))
        assertEquals("/sdcard/DCIM/a.jpg", AzuTakenKeep.sourceOf("/sdcard/Pictures/b/a.jpg", now + 1000))
        // 目的地原本就有的同名照片（沒有記錄）不會被當成這次複製的
        assertNull(AzuTakenKeep.sourceOf("/sdcard/Pictures/b/other.jpg", now + 1000))
        // 10 分鐘後不再用（不會套到之後剛好用了同一個路徑的別張照片）
        assertNull(AzuTakenKeep.sourceOf("/sdcard/Pictures/b/a.jpg", now + 11 * 60_000L))
        assertEquals(false to null, AzuTakenKeep.rememberedForTest("/sdcard/Pictures/b/a.jpg", now + 11 * 60_000L))
        assertTrue(AzuTakenKeep.expired(now, now + 11 * 60_000L))
        assertFalse(AzuTakenKeep.expired(now, now + 60_000L))
        // 時鐘倒退也當過期
        assertTrue(AzuTakenKeep.expired(now, now - 1))
    }

    @Test
    fun rememberingNoValueIsKept() {
        AzuTakenKeep.remember("/sdcard/DCIM/far.jpg", null, now = 5L)
        assertEquals(true to null, AzuTakenKeep.rememberedForTest("/sdcard/DCIM/far.jpg", 6L))
    }

    @Test
    fun aSecondScanOfTheSameFileStillGetsTheRememberedValue() {
        // 複製時 CopyMoveTask 掃一次、相簿複製完又掃一次：第一次用掉後 1 分鐘內第二次照樣拿到動作前的值
        val now = 2_000_000_000L
        val p = "/sdcard/Pictures/b/a.jpg"
        AzuTakenKeep.remember(p, systemUtc, source = "/sdcard/DCIM/a.jpg", now = now)
        assertEquals(true to systemUtc, AzuTakenKeep.takeForTest(p, now + 1_000))
        assertEquals(true to systemUtc, AzuTakenKeep.takeForTest(p, now + 30_000))
        // 第一次用掉的時間（now+1s）算起超過 1 分鐘就不再用
        assertEquals(false to null, AzuTakenKeep.takeForTest(p, now + 62_000))
        assertTrue(AzuTakenKeep.usable(now, null, now + 5 * 60_000L))
        assertTrue(AzuTakenKeep.usable(now, now + 1_000, now + 61_000))
        assertFalse(AzuTakenKeep.usable(now, now + 1_000, now + 61_001))
        assertFalse(AzuTakenKeep.usable(now, now + 1_000, now))      // 時鐘倒退
        assertFalse(AzuTakenKeep.usable(now, null, now + 11 * 60_000L))
    }

    @Test
    fun manualFixForgetsTheRememberedValue() {
        // 使用者手動「修正拍攝日期」：之後的掃描不准再放回之前記的值，來源也不再抄
        val p = "/sdcard/Pictures/b/a.jpg"
        AzuTakenKeep.remember(p, systemUtc, source = "/sdcard/DCIM/a.jpg", now = 10L)
        AzuTakenKeep.forget(listOf(p))
        assertEquals(false to null, AzuTakenKeep.rememberedForTest(p, 11L))
        assertNull(AzuTakenKeep.sourceOf(p, 11L))
    }

    private fun src(rel: String): String = listOf(File("src/main/kotlin/$rel"), File("commons/src/main/kotlin/$rel"), File("commons/commons/src/main/kotlin/$rel"))
        .first { it.isFile }.readText().replace("\r\n", "\n")

    @Test
    fun everyScanGoesThroughTheKeeper() {
        val storage = src("org/fossify/commons/extensions/Context-storage.kt")
        val rescan = storage.substringAfter("fun Context.rescanPaths(").substringBefore("\nfun ")
        assertTrue(rescan.indexOf("AzuTakenKeep.beforeScan(") in 0 until rescan.indexOf("MediaScannerConnection.scanFile("))
        assertTrue(rescan.indexOf("AzuTakenKeep.afterScan(") in 0 until rescan.indexOf("callback?.invoke()\n        }"))
    }

    @Test
    fun copyMoveAndRenameRememberTheSourceValue() {
        val task = src("org/fossify/commons/asynctasks/CopyMoveTask.kt")
        val copyFile = task.substringAfter("private fun copyFile(").substringBefore("private fun updateLastModifiedValues(")
        // 來源的值要在複製（搬移會刪來源）之前查
        assertTrue(copyFile.indexOf("AzuTakenKeep.query(") in 0 until copyFile.indexOf("AzuTransfer.copy("))
        assertTrue(copyFile.indexOf("AzuTakenKeep.remember(") in 0 until copyFile.indexOf("deleteSourceFile(source)"))
        // 來源沒有拍攝時間不寫 0
        assertTrue(task.contains("if (dateTaken > 0L) put(MediaStore.Images.Media.DATE_TAKEN, dateTaken)"))

        val base = src("org/fossify/commons/activities/BaseSimpleActivity.kt")
        val fast = base.substringAfter("val updatedPaths = ArrayList<String>(fileDirItems.size)").substringBefore("runOnUiThread {")
        assertTrue(fast.indexOf("AzuTakenKeep.query(") in 0 until fast.indexOf(".renameTo(newFile)"))
        assertTrue(fast.indexOf("AzuTakenKeep.remember(") in 0 until fast.indexOf("deleteFromMediaStore(oldFileDirItem.path)"))

        val act = src("org/fossify/commons/extensions/Activity.kt")
        val rename = act.substringAfter("private fun BaseSimpleActivity.renameCasually(").substringBefore("val tempFile = try {")
        assertTrue(rename.indexOf("AzuTakenKeep.rememberNow(") in 0 until rename.indexOf("AzuRenameMode.tryDirect("))
        assertTrue(rename.contains("AzuTakenKeep.afterScan("))
    }
}
