package org.fossify.commons.helpers

import org.fossify.commons.helpers.AzuTakenKeep.Action
import org.fossify.commons.helpers.AzuTakenKeep.FileId
import org.fossify.commons.helpers.AzuTakenKeep.Taken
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
 * 修改時間接近時當地時間：1684030830000；fixDateTaken 一律照手機時區：1684030830000。
 * realme（Android 16）修改時間接近：1684030830123（含次秒），差很遠：NULL。
 * azu27 審查（12/25 第三輪）：記的值綁操作＋檔案身分、五種值分清楚、原本 NULL 要維持 NULL。
 */
class AzuTakenKeepTest {
    private fun parse(tz: String): Long = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone(tz)
    }.parse("2023:05:14 10:20:30")!!.time

    private val systemUtc = 1684059630000L   // Android 9、修改時間差很遠：當 UTC
    private val phoneTz = 1684030830000L     // 修改時間接近／fixDateTaken：當手機時區 UTC+8
    private val realmeSubsec = 1684030830123L // realme：修改時間接近，當地時間含次秒

    private val idA = FileId(1L, 100L, 95366L)
    private val idB = FileId(1L, 101L, 95366L) // 同一個路徑換上另一張（大小剛好一樣）

    @After
    fun clear() = AzuTakenKeep.clearForTest()

    @Test
    fun theEightHourGapIsReal() {
        assertEquals(systemUtc, parse("UTC"))
        assertEquals(phoneTz, parse("Asia/Taipei"))
        assertEquals(8 * 3600_000L, systemUtc - phoneTz)
    }

    @Test
    fun fiveKindsOfValueAreKeptApart() {
        assertEquals(Taken.Null, Taken.of(true, 0L))
        assertEquals(Taken.Zero, Taken.of(false, 0L))
        assertEquals(Taken.Zero, Taken.of(false, -5L))
        assertEquals(Taken.Value(systemUtc), Taken.of(false, systemUtc))
    }

    @Test
    fun decideRestoresTheValueFromBeforeTheOperation() {
        // 原本有效值：掃描算成手機時區、算不出來（NULL）、0 都寫回原本的
        assertEquals(Action.Write(systemUtc), AzuTakenKeep.decide(Taken.Value(systemUtc), Taken.Value(phoneTz)))
        assertEquals(Action.Write(systemUtc), AzuTakenKeep.decide(Taken.Value(systemUtc), Taken.Null))
        assertEquals(Action.Write(realmeSubsec), AzuTakenKeep.decide(Taken.Value(realmeSubsec), Taken.Zero))
        assertEquals(Action.None, AzuTakenKeep.decide(Taken.Value(systemUtc), Taken.Value(systemUtc)))
        // 原本 NULL（realme 修改時間差很遠）：掃描後被系統補了值就寫回 NULL，還是 NULL 就不動
        assertEquals(Action.WriteNull, AzuTakenKeep.decide(Taken.Null, Taken.Value(phoneTz)))
        assertEquals(Action.None, AzuTakenKeep.decide(Taken.Null, Taken.Null))
        // 查詢失敗不能當成「原本沒有」；沒有這一筆、0：不知道原本是什麼，都不動
        assertEquals(Action.None, AzuTakenKeep.decide(Taken.Failed, Taken.Value(phoneTz)))
        assertEquals(Action.None, AzuTakenKeep.decide(Taken.Absent, Taken.Value(phoneTz)))
        assertEquals(Action.None, AzuTakenKeep.decide(Taken.Zero, Taken.Value(phoneTz)))
        // 掃描後還查不到（查詢失敗、那一筆還沒建好）：先不動
        assertEquals(Action.None, AzuTakenKeep.decide(Taken.Value(systemUtc), Taken.Failed))
        assertEquals(Action.None, AzuTakenKeep.decide(Taken.Value(systemUtc), Taken.Absent))
    }

    @Test
    fun onlyCommittedEntriesOfTheSameFileAreUsed() {
        val p = "/sdcard/Pictures/b/a.jpg"
        val now = 1_000_000_000L
        val op = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(p, Taken.Value(systemUtc), op, source = "/sdcard/DCIM/a.jpg", now = now)
        // 還沒 commit（動作還在做、或失敗了）：不用
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, now + 10, idA))
        assertNull(AzuTakenKeep.sourceOf(p, now + 10, idA))
        // 別的操作不能替它 commit
        assertFalse(AzuTakenKeep.commit(p, AzuTakenKeep.newOp(), idA, now + 20))
        assertTrue(AzuTakenKeep.commit(p, op, idA, now + 20))
        assertEquals(true to Taken.Value(systemUtc), AzuTakenKeep.peekForTest(p, now + 30, idA))
        assertEquals("/sdcard/DCIM/a.jpg", AzuTakenKeep.sourceOf(p, now + 30, idA))
    }

    @Test
    fun pathReuseDropsTheOldValue() {
        // 刪掉 A 再放 B 到同一個路徑：檔案身分不一樣，A 的日期立刻作廢（不會套到 B）
        val p = "/sdcard/Pictures/b/a.jpg"
        val now = 2_000_000_000L
        AzuTakenKeep.keepCommitted(p, Taken.Value(systemUtc), source = "/sdcard/DCIM/a.jpg", id = idA, now = now)
        assertNull(AzuTakenKeep.sourceOf(p, now + 1_000, idB))
        assertEquals(false to null, AzuTakenKeep.takeForTest(p, now + 1_000, idB))
        // 作廢後就算換回同一個身分也不再用
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, now + 2_000, idA))
        // 拿不到檔案身分（stat 失敗）：只在 commit 後 1 分鐘內有效
        AzuTakenKeep.keepCommitted(p, Taken.Value(systemUtc), id = null, now = now)
        assertEquals(true to Taken.Value(systemUtc), AzuTakenKeep.peekForTest(p, now + 59_000, null))
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, now + 61_000, null))
    }

    @Test
    fun aSecondScanOfTheSameOperationStillGetsTheValue() {
        // 複製時 CopyMoveTask 掃一次、相簿複製完又掃一次：第一次用掉後 1 分鐘內第二次照樣拿到動作前的值
        val now = 3_000_000_000L
        val p = "/sdcard/Pictures/b/a.jpg"
        AzuTakenKeep.keepCommitted(p, Taken.Value(systemUtc), id = idA, now = now)
        assertEquals(true to Taken.Value(systemUtc), AzuTakenKeep.takeForTest(p, now + 1_000, idA))
        assertEquals(true to Taken.Value(systemUtc), AzuTakenKeep.takeForTest(p, now + 30_000, idA))
        assertEquals(false to null, AzuTakenKeep.takeForTest(p, now + 62_000, idA))
        assertTrue(AzuTakenKeep.usable(now, now, idA, idA, null, now + 5 * 60_000L))
        assertTrue(AzuTakenKeep.usable(now, now, idA, idA, now + 1_000, now + 61_000))
        assertFalse(AzuTakenKeep.usable(now, now, idA, idA, now + 1_000, now + 61_001))
        assertFalse(AzuTakenKeep.usable(now, now, idA, idA, now + 1_000, now))      // 時鐘倒退
        assertFalse(AzuTakenKeep.usable(now, now, idA, idA, null, now + 11 * 60_000L)) // 10 分鐘後
        assertFalse(AzuTakenKeep.usable(now, null, idA, idA, null, now + 1))        // 沒 commit
        assertFalse(AzuTakenKeep.usable(now, now, idA, null, null, now + 1))        // 現在 stat 失敗，認不出是同一個檔
    }

    @Test
    fun rememberingNullIsKeptAsNull() {
        // 原本 NULL 記成 NULL（不是「沒記」），還原後才會維持 NULL
        val p = "/sdcard/DCIM/far.jpg"
        AzuTakenKeep.keepCommitted(p, Taken.Null, id = idA, now = 5L)
        assertEquals(true to Taken.Null, AzuTakenKeep.peekForTest(p, 6L, idA))
    }

    @Test
    fun manualFixAndFailuresForgetTheValue() {
        val p = "/sdcard/Pictures/b/a.jpg"
        AzuTakenKeep.keepCommitted(p, Taken.Value(systemUtc), source = "/sdcard/DCIM/a.jpg", id = idA, now = 10L)
        AzuTakenKeep.forget(listOf(p))
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, 11L, idA))
        assertNull(AzuTakenKeep.sourceOf(p, 11L, idA))
    }

    @Test
    fun snapshotIsOnlyTrustedWhenTheRowDescribesThisFile() {
        assertTrue(AzuTakenKeep.trustSnapshot(95366L, 95366L))
        // 那一筆的大小跟檔案不一樣：描述的是換上之前的舊檔（Android 9 寫完檔還沒掃描）
        assertFalse(AzuTakenKeep.trustSnapshot(95366L, 40000L))
        assertFalse(AzuTakenKeep.trustSnapshot(null, 95366L))
        assertFalse(AzuTakenKeep.trustSnapshot(0L, 0L))
        assertFalse(AzuTakenKeep.trustSnapshot(95366L, null))
    }

    private fun src(rel: String): String = listOf(File("src/main/kotlin/$rel"), File("commons/src/main/kotlin/$rel"), File("commons/commons/src/main/kotlin/$rel"))
        .first { it.isFile }.readText().replace("\r\n", "\n")

    @Test
    fun rescanIsASingleTrackedScanOffTheMainThread() {
        val storage = src("org/fossify/commons/extensions/Context-storage.kt")
        val rescan = storage.substringAfter("fun Context.rescanPaths(").substringBefore("\nfun ")
        // 不再同時發廣播（那次掃描沒有回呼，晚到會蓋掉剛寫回的值）
        assertFalse(rescan.contains("sendBroadcast("))
        assertFalse(rescan.contains("ACTION_MEDIA_SCANNER_SCAN_FILE)"))
        // 查媒體庫在背景：beforeScan 在 ensureBackgroundThread 裡面
        assertTrue(rescan.indexOf("ensureBackgroundThread {") in 0 until rescan.indexOf("AzuTakenKeep.beforeScan("))
        assertTrue(rescan.indexOf("AzuTakenKeep.beforeScan(") < rescan.indexOf("MediaScannerConnection.scanFile("))
        assertTrue(rescan.indexOf("AzuTakenKeep.afterScan(") in 0 until rescan.indexOf("callback?.invoke()\n            }"))
    }

    @Test
    fun writesAreVerified() {
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val write = keep.substringAfter("fun write(context: Context, path: String, action: Action): Boolean {").substringBefore("\n    fun ")
        // 用那一筆的 item URI 更新、檢查筆數、讀回比對 _ID 和值，失敗記 log；不准刪掉再新增
        assertTrue(write.contains("contentResolver.update(itemUri(row), values, null, null)"))
        assertTrue(write.contains("if (count != 1)"))
        assertTrue(write.contains("back.id == row.id && back.taken == wanted"))
        assertTrue(write.contains("Log.w(TAG"))
        assertFalse(keep.contains("contentResolver.delete("))
        assertFalse(keep.contains("contentResolver.insert("))
        // Android 11 以上 MediaProvider 不讓 App 改 datetaken（realme 實測「Ignoring mutation of datetaken」）：記 log、不再重試
        assertFalse(AzuTakenKeep.platformRefusesWrites(28))
        assertFalse(AzuTakenKeep.platformRefusesWrites(29))
        assertTrue(AzuTakenKeep.platformRefusesWrites(30))
        assertTrue(AzuTakenKeep.platformRefusesWrites(36))
        assertTrue(keep.contains("if (ok || !platformRefusesWrites()) scheduleRecheck("))
    }

    @Test
    fun copyMoveAndRenameRegisterOnlyAfterSuccess() {
        val task = src("org/fossify/commons/asynctasks/CopyMoveTask.kt")
        val copyFile = task.substringAfter("private fun copyFile(").substringBefore("private fun updateLastModifiedValues(")
        // 來源的值在複製（搬移會刪來源）之前查，確定目的檔在了才登記
        assertTrue(copyFile.indexOf("AzuTakenKeep.before(") in 0 until copyFile.indexOf("AzuTransfer.copy("))
        assertTrue(copyFile.indexOf("AzuTakenKeep.keepCommitted(") > copyFile.indexOf("throw IOException(\"找不到目的檔案"))
        assertTrue(copyFile.indexOf("AzuTakenKeep.keepCommitted(") < copyFile.indexOf("deleteSourceFile(source)"))
        // 交回實際的目的路徑（保留兩者改過名的）
        assertTrue(copyFile.contains("mResults.add(source.path to destination.path)"))
        assertTrue(task.contains("listener.copySucceededWithResults("))
        // 來源沒有拍攝時間不寫 0
        assertTrue(task.contains("if (dateTaken > 0L) put(MediaStore.Images.Media.DATE_TAKEN, dateTaken)"))
        assertTrue(src("org/fossify/commons/extensions/Activity-sdk30.kt").contains("if (dateTaken > 0L) put(MediaStore.Images.Media.DATE_TAKEN, dateTaken)"))

        val base = src("org/fossify/commons/activities/BaseSimpleActivity.kt")
        val fast = base.substringAfter("val updatedPaths = ArrayList<String>(fileDirItems.size)").substringBefore("runOnUiThread {")
        assertTrue(fast.indexOf("AzuTakenKeep.queryRows(") in 0 until fast.indexOf(".renameTo(newFile)"))
        assertTrue(fast.indexOf("AzuTakenKeep.keepCommitted(") > fast.indexOf(".renameTo(newFile)"))
        assertTrue(fast.contains("moved.add(oldFileDirItem.path to newFile.absolutePath)"))

        val act = src("org/fossify/commons/extensions/Activity.kt")
        val entry = act.substringAfter("private fun BaseSimpleActivity.renameCasually(").substringBefore("private fun BaseSimpleActivity.azuRenameCasually(")
        // 查原本的值不在主執行緒：主執行緒叫的先到背景查、再回主執行緒改名；本來就在背景的直接查。Android 8～10 也查（不再限 Android 11 以上）
        assertTrue(entry.contains("if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {"))
        val ui = entry.substringAfterLast("} else {")
        assertTrue(ui.indexOf("ensureBackgroundThread {") in 0 until ui.indexOf("AzuTakenKeep.before("))
        assertTrue(ui.indexOf("AzuTakenKeep.before(") < ui.indexOf("runOnUiThread { azuRenameCasually("))
        assertFalse(entry.contains("VERSION_CODES.R"))
        val rename = act.substringAfter("private fun BaseSimpleActivity.azuRenameCasually(").substringBefore("\nfun ")
        val direct = rename.substringAfter("if (azuDirect == org.fossify.commons.helpers.AzuRenameMode.Result.RENAMED) {").substringBefore("val tempFile = try {")
        assertTrue(direct.contains("AzuTakenKeep.keepCommitted(newPath, takenBefore"))
        // 改名成功（舊做法兩步都成功）才登記
        val twoStep = rename.substringAfter("if (oldToTempSucceeds && tempToNewSucceeds) {").substringBefore("} else {\n        // Azu 相簿：原本這裡是")
        assertTrue(twoStep.contains("AzuTakenKeep.keepCommitted(newPath, takenBefore"))
        val failed = rename.substringAfter("// Azu 相簿：原本這裡是 tempFile.delete() + newFile.delete()。")
        assertFalse(failed.contains("AzuTakenKeep.keep"))
        assertFalse(rename.substringBefore("if (azuDirect == org.fossify.commons.helpers.AzuRenameMode.Result.RENAMED) {").contains("AzuTakenKeep.keep"))
    }
}
