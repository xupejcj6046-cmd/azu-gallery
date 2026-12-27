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

    // ---------------- azu27 第九輪（Codex 抽查第 5 項） ----------------

    @Test
    fun plannedIsWhatThisOperationRegistered_untilItIsCommitted() {
        // 把甲另存、蓋到乙上：動手前在乙的路徑登記「寫完之後該有的拍攝時間」＝甲的。寫壞了要另存「這次編輯的結果」時帶這個值
        val b = "/sdcard/DCIM/b.jpg"
        val now = 3_000_000_000L
        assertNull("沒登記", AzuTakenKeep.planned(b, now))
        val op = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(b, Taken.Value(systemUtc), op, source = "/sdcard/DCIM/a.jpg", now = now)
        assertEquals(Taken.Value(systemUtc), AzuTakenKeep.planned(b, now + 1_000))
        assertNull("別的路徑沒有", AzuTakenKeep.planned("/sdcard/DCIM/c.jpg", now + 1_000))
        // 只看不動：問過之後照常 commit、照常放回
        assertEquals(Taken.Value(systemUtc), AzuTakenKeep.planned(b, now + 2_000))
        // 等授權等很久：過了保留時間就不算；重新起算之後又算
        assertNull(AzuTakenKeep.planned(b, now + 11 * 60_000L))
        assertNull("時鐘被往回調", AzuTakenKeep.planned(b, now - 1))
        assertTrue(AzuTakenKeep.renew(b, op, now + 11 * 60_000L))
        assertEquals(Taken.Value(systemUtc), AzuTakenKeep.planned(b, now + 12 * 60_000L))
        // 寫完（commit）之後那是上一個動作的值了，不是「這次要寫的」
        assertTrue(AzuTakenKeep.commit(b, op, idA, now + 12 * 60_000L + 500))
        assertNull(AzuTakenKeep.planned(b, now + 12 * 60_000L + 600))
        assertEquals(true to Taken.Value(systemUtc), AzuTakenKeep.peekForTest(b, now + 12 * 60_000L + 700, idA))
        // 原本是 NULL、查詢失敗也照登記的回傳（不會變成「沒登記」而退回去用被蓋掉那一張的值）
        val op2 = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(b, Taken.Null, op2, now = now)
        assertEquals(Taken.Null, AzuTakenKeep.planned(b, now + 1))
        AzuTakenKeep.keep(b, Taken.Failed, AzuTakenKeep.newOp(), now = now)
        assertEquals(Taken.Failed, AzuTakenKeep.planned(b, now + 1))
        // 動作失敗拿掉登記之後就沒有了
        AzuTakenKeep.forget(listOf(b))
        assertNull(AzuTakenKeep.planned(b, now + 2))
    }

    // ---------------- azu27 第七輪（Codex 第 16 項） ----------------

    @Test
    fun aFailedOlderOperationDoesNotForgetTheNewerOnesEntry() {
        // 同一張照片兩個操作：先登記的那個失敗了，不能把後登記的那一筆清掉（原本失敗一律 forget(listOf(path))，不看是誰登記的）
        val p = "/sdcard/DCIM/a.jpg"
        val old = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(p, Taken.Value(systemUtc), old, now = 100L)
        val newer = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(p, Taken.Value(phoneTz), newer, now = 200L)
        assertFalse(AzuTakenKeep.forget(p, old))
        assertTrue(AzuTakenKeep.commit(p, newer, idA, 300L))
        assertEquals(true to Taken.Value(phoneTz), AzuTakenKeep.peekForTest(p, 400L, idA))
        // 沒有這個路徑的、不是它登記的：都不動
        assertFalse(AzuTakenKeep.forget("/sdcard/DCIM/other.jpg", newer))
        assertEquals(true to Taken.Value(phoneTz), AzuTakenKeep.peekForTest(p, 450L, idA))
        // 自己登記的才拿得掉，拿掉就沒有了
        assertTrue(AzuTakenKeep.forget(p, newer))
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, 500L, idA))
        assertFalse(AzuTakenKeep.forget(p, newer))
    }

    @Test
    fun aLongWaitRenewsItsOwnEntry_orLearnsItIsGone() {
        val p = "/sdcard/DCIM/a.jpg"
        val t0 = 10_000_000_000L
        val wait = 20 * 60_000L
        // 對照：沒重新起算，等 20 分鐘才寫完，commit 成功但掃描時已經用不了（放不回原本的值）
        val plain = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(p, Taken.Value(systemUtc), plain, now = t0)
        assertTrue(AzuTakenKeep.commit(p, plain, idA, t0 + wait + 1_000))
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, t0 + wait + 5_000, idA))
        AzuTakenKeep.clearForTest()
        // 等授權回來、寫之前重新起算：寫完 commit，掃描時放得回去
        val op = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(p, Taken.Value(systemUtc), op, source = "/sdcard/DCIM/src.jpg", now = t0)
        assertTrue(AzuTakenKeep.renew(p, op, t0 + wait))
        assertEquals("重新起算不等於寫完了", false to null, AzuTakenKeep.peekForTest(p, t0 + wait + 500, idA))
        assertTrue(AzuTakenKeep.commit(p, op, idA, t0 + wait + 1_000))
        assertEquals(true to Taken.Value(systemUtc), AzuTakenKeep.peekForTest(p, t0 + wait + 5_000, idA))
        assertEquals("來源也還在", "/sdcard/DCIM/src.jpg", AzuTakenKeep.sourceOf(p, t0 + wait + 5_000, idA))
        // 已經 commit 的不重新起算（那是寫完的，不是還在等的）
        assertFalse(AzuTakenKeep.renew(p, op, t0 + wait + 6_000))
        // 那一筆被別的動作換掉了：回傳 false（呼叫的地方不能照舊寫）
        val a = AzuTakenKeep.newOp()
        val b = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(p, Taken.Value(systemUtc), a, now = t0)
        AzuTakenKeep.keep(p, Taken.Value(phoneTz), b, now = t0 + 1)
        assertFalse(AzuTakenKeep.renew(p, a, t0 + 2))
        assertTrue(AzuTakenKeep.renew(p, b, t0 + 2))
        // 被清掉了（手動修正拍攝日期、過期）：回傳 false
        AzuTakenKeep.forget(listOf(p))
        assertFalse(AzuTakenKeep.renew(p, b, t0 + 3))
    }

    @Test
    fun aSecondActionRightAfterTheFirstSeesTheOriginalNotTheRescannedValue() {
        // 連按兩次旋轉（Android 8～10）：第二次開始時，第一次的掃描可能已經把媒體庫改成系統重算的值、還沒放回去。
        // 第一次登記、已經寫完的值還在：第二次拿它當「原本的」，不查媒體庫
        val p = "/sdcard/DCIM/a.jpg"
        val t = 20_000_000_000L
        AzuTakenKeep.keepCommitted(p, Taken.Value(systemUtc), id = idA, now = t)
        assertEquals(Taken.Value(systemUtc), AzuTakenKeep.pendingOriginal(p, t + 2_000, idA))
        // 掃描用掉之後也一樣（只看不動；晚到的掃描可能又把媒體庫改掉），超過「用掉後 1 分鐘」也還是它
        assertEquals(true to Taken.Value(systemUtc), AzuTakenKeep.takeForTest(p, t + 3_000, idA))
        assertEquals(Taken.Value(systemUtc), AzuTakenKeep.pendingOriginal(p, t + 5 * 60_000L, idA))
        assertEquals("只看不動：一般掃描照原本的規則（用掉後 1 分鐘內）", true to Taken.Value(systemUtc), AzuTakenKeep.peekForTest(p, t + 30_000, idA))
        // 檔案換了（同一路徑換上別張）、現在拿不到身分、超過保留時間、時鐘倒退：不用（回頭查媒體庫）
        assertNull(AzuTakenKeep.pendingOriginal(p, t + 2_000, idB))
        assertNull(AzuTakenKeep.pendingOriginal(p, t + 2_000, null))
        assertNull(AzuTakenKeep.pendingOriginal(p, t + 10 * 60_000L + 1, idA))
        assertNull(AzuTakenKeep.pendingOriginal(p, t - 1, idA))
        assertNull("沒登記過的路徑", AzuTakenKeep.pendingOriginal("/sdcard/DCIM/none.jpg", t, idA))
        // 還沒 commit（動作還在做）：不用
        AzuTakenKeep.clearForTest()
        AzuTakenKeep.keep(p, Taken.Value(systemUtc), AzuTakenKeep.newOp(), now = t)
        assertNull(AzuTakenKeep.pendingOriginal(p, t + 1, idA))
        // commit 時拿不到檔案身分：認不出是不是同一個檔，不用
        AzuTakenKeep.clearForTest()
        AzuTakenKeep.keepCommitted(p, Taken.Value(systemUtc), id = null, now = t)
        assertNull(AzuTakenKeep.pendingOriginal(p, t + 1, null))
        assertNull(AzuTakenKeep.pendingOriginal(p, t + 1, idA))
        // 原本是 NULL 也是知道的值；查詢失敗、沒有這一筆、0 不是
        AzuTakenKeep.clearForTest()
        AzuTakenKeep.keepCommitted(p, Taken.Null, id = idA, now = t)
        assertEquals(Taken.Null, AzuTakenKeep.pendingOriginal(p, t + 1, idA))
        listOf(Taken.Failed, Taken.Absent, Taken.Zero).forEach { unknown ->
            AzuTakenKeep.clearForTest()
            AzuTakenKeep.keepCommitted(p, unknown, id = idA, now = t)
            assertNull(unknown.toString(), AzuTakenKeep.pendingOriginal(p, t + 1, idA))
        }
        // 手動修正拍攝日期之後：不用
        AzuTakenKeep.clearForTest()
        AzuTakenKeep.keepCommitted(p, Taken.Value(systemUtc), id = idA, now = t)
        AzuTakenKeep.forget(listOf(p))
        assertNull(AzuTakenKeep.pendingOriginal(p, t + 1, idA))
        // 動作前的值：Android 8～10 先看上一個動作記的，沒有才查媒體庫；Android 11 以上只查媒體庫。
        // 讀回確認（回收桶還原後的確認、3 秒後的延遲檢查）看的是媒體庫現在的值，不能拿記的值自己比自己
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        // azu27 第九輪補修三：沒有記的值時，查的是「原本的值」（original：非媒體那一筆的空值不算數，見 AzuTakenOriginalTest），
        // 不再直接拿媒體庫現在的值（stored）。原本釘「?: stored(context, path)」的那一行換成下面三行（多釘 original 怎麼查、before 不准再碰 stored）
        assertTrue(keep.contains("fun before(context: Context, path: String): Taken = (if (mayWriteTaken()) pendingOriginal(path) else null) ?: original(context, path)"))
        assertTrue(keep.contains("fun original(context: Context, path: String): Taken = queryRows(context, listOf(path)).original(path)"))
        assertFalse(keep.substringAfter("fun before(context: Context, path: String): Taken = ").substringBefore("\n").contains("stored("))
        assertTrue(keep.contains("fun stored(context: Context, path: String): Taken = queryRows(context, listOf(path)).taken(path)"))
        assertTrue(keep.substringAfter("fun settled(").substringBefore("\n    }").contains("val now = stored(context, path)"))
        val recheck = keep.substringAfter("private fun scheduleRecheck(").substringBefore("\n    /**")
        assertTrue(recheck.contains("decide(wanted, stored(app, path))"))
        assertFalse(recheck.contains("before(app, path)"))
        // 動作開始登記用的是「原本的值」
        assertTrue(keep.substringAfter("fun startOrNull(").substringBefore("\n    }").contains("val taken = before(context, from)"))
        assertTrue(keep.substringAfter("fun start(context: Context").substringBefore("\n    }").contains("keep(path, before(context, from), op"))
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

    // azu27 第十一輪（Codex 抽查 A-4）：write 多了一個參數（登記時附的條件，送出之前再問一次），下面四項釘的那一行跟著換；
    // 掃描後、延遲檢查叫 write 的那兩行也換成更嚴的——除了檔案身分、媒體庫那一筆的 _ID，還要把條件帶進去
    // （條件本身的行為見 AzuTakenStillTest）
    private val WRITE_SIGNATURE = "    fun write(\n        context: Context, path: String, action: Action, expectId: FileId? = null, expectRowId: Long? = null, " +
        "still: (() -> Boolean)? = null,\n    ): Boolean {"

    @Test
    fun writesAreVerified() {
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val write = keep.substringAfter(WRITE_SIGNATURE).substringBefore("\n    fun ")
        assertTrue(write.length > 200)
        // 用那一筆的 item URI 更新、檢查筆數、讀回比對 _ID 和值，失敗記 log；不准刪掉再新增
        assertTrue(write.contains("contentResolver.update(itemUri(row), values, null, null)"))
        assertTrue(write.contains("if (count != 1)"))
        assertTrue(write.contains("back.id == row.id && back.taken == wanted"))
        assertTrue(write.contains("Log.w(TAG"))
        assertFalse(keep.contains("contentResolver.delete("))
        assertFalse(keep.contains("contentResolver.insert("))
        // Android 11 以上 MediaProvider 不讓 App 改 datetaken（realme 實測「Ignoring mutation of datetaken」）
        assertFalse(AzuTakenKeep.platformRefusesWrites(28))
        assertFalse(AzuTakenKeep.platformRefusesWrites(29))
        assertTrue(AzuTakenKeep.platformRefusesWrites(30))
        assertTrue(AzuTakenKeep.platformRefusesWrites(36))
    }

    @Test
    fun lastCheckBeforeWritingCatchesASwapDuringTheQuery() {
        // azu27 第五輪（Codex 第 9 項）：核對身分 → 查媒體庫（會重試、會等）→ 寫入，中間被換檔就不能寫
        val a = AzuTakenKeep.FileId(1, 100, 5000)
        val b = AzuTakenKeep.FileId(1, 200, 5000) // 同一路徑換上一樣大小的別張
        assertTrue("查完還是 A、還是掃描後那一筆：寫", AzuTakenKeep.stillSame(a, a, 7L, 7L))
        assertFalse("查詢途中被換成 B：不寫", AzuTakenKeep.stillSame(a, b, 7L, 7L))
        assertFalse("刪掉重放（媒體庫那一筆換了）：不寫", AzuTakenKeep.stillSame(a, a, 7L, 8L))
        assertFalse("現在拿不到身分：不寫", AzuTakenKeep.stillSame(a, null, 7L, 7L))
        assertTrue("沒有預期值的那一項不比", AzuTakenKeep.stillSame(null, null, null, 9L))
        assertFalse(AzuTakenKeep.stillSame(null, null, 7L, 9L))
        // write() 裡：查完媒體庫、送出 update 之前核對；掃描後、延遲檢查都帶掃描後那一筆的 _ID
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val write = keep.substringAfter(WRITE_SIGNATURE).substringBefore("\n    fun ")
        val query = write.indexOf("queryRows(context, listOf(path)).rows[path]")
        val check = write.indexOf("if (!stillSame(expectId, fileId(path), expectRowId, row.id)) {")
        assertTrue(query in 0 until check)
        assertTrue(check < write.indexOf("contentResolver.update("))
        val after = keep.substringAfter("fun afterScan(").substringBefore("\n    /** 晚到的掃描")
        assertTrue(after.contains("write(context, path, action, expectId = id, expectRowId = rowId, still = wanted.still)"))
        assertTrue(keep.substringAfter("private fun scheduleRecheck(").contains("write(app, path, action, expectId = id, expectRowId = rowId, still = still)"))
    }

    @Test
    fun android11AndUpNeverSendsAWrite() {
        // azu27 審查（Codex 第 2 項）：使用者規定 Android 11（API 30）以上連寫入請求都不送，只讀、比對、記 log
        assertTrue(AzuTakenKeep.mayWriteTaken(26))
        assertTrue(AzuTakenKeep.mayWriteTaken(29))
        assertFalse(AzuTakenKeep.mayWriteTaken(30))
        assertFalse(AzuTakenKeep.mayWriteTaken(36))
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val write = keep.substringAfter(WRITE_SIGNATURE).substringBefore("\n    fun ")
        // 判斷在送出 update 之前（原本是 update 回 0 筆才發現）
        assertTrue(write.indexOf("if (!mayWriteTaken()) {") in 0 until write.indexOf("contentResolver.update("))
        val gate = write.substringAfter("if (!mayWriteTaken()) {").substringBefore("\n        }")
        assertTrue(gate.contains("return false"))
        // 掃描後也是先判斷、只記 log，不叫 write
        val after = keep.substringAfter("fun afterScan(").substringBefore("\n    /** 晚到的掃描")
        assertTrue(after.indexOf("if (!mayWriteTaken()) {") in 0 until after.indexOf("write(context, path, action, expectId = id, expectRowId = rowId, still = wanted.still)"))
        assertTrue(after.substringAfter("if (!mayWriteTaken()) {").substringBefore("\n                }").contains("continue"))
        // 整個檔案裡會改 DATE_TAKEN 的只有 write() 那一份 ContentValues
        assertEquals(1, Regex("""put\(MediaStore\.Images\.ImageColumns\.DATE_TAKEN""").findAll(keep).count())
        assertEquals(1, Regex("""putNull\(MediaStore\.Images\.ImageColumns\.DATE_TAKEN""").findAll(keep).count())
        assertTrue(write.contains("put(MediaStore.Images.ImageColumns.DATE_TAKEN"))
    }

    @Test
    fun copiesSplitModifiedFromTakenAndSkipTakenOnAndroid11() {
        // azu27 審查（Codex 第 2 項）：複製保留日期的兩個地方，修改時間和拍攝時間分開寫；拍攝時間只在 Android 8～10、來源有有效值時寫
        listOf(
            src("org/fossify/commons/asynctasks/CopyMoveTask.kt").substringAfter("private fun copyOldLastModified(").substringBefore("\n}"),
            src("org/fossify/commons/extensions/Activity-sdk30.kt").substringAfter("fun BaseSimpleActivity.copyOldLastModified(").substringBefore("\n}"),
        ).forEach { fn ->
            assertTrue(fn.contains("val modified = ContentValues().apply { put(MediaStore.Images.Media.DATE_MODIFIED, dateModified) }"))
            assertTrue(fn.contains("val taken = ContentValues().apply { put(MediaStore.Images.Media.DATE_TAKEN, dateTaken) }"))
            assertTrue(Regex("""if \((org\.fossify\.commons\.helpers\.)?AzuTakenKeep\.mayWriteTaken\(\) && dateTaken > 0L\) \{""").containsMatchIn(fn))
            assertTrue(fn.indexOf("mayWriteTaken()") < fn.indexOf("val taken = ContentValues()"))
            // 同一份 ContentValues 不會同時有兩個欄位
            assertFalse(fn.contains("put(MediaStore.Images.Media.DATE_MODIFIED, dateModified)\n                    put(MediaStore.Images.Media.DATE_TAKEN"))
            assertEquals(1, Regex("""DATE_TAKEN, dateTaken""").findAll(fn).count())
        }
    }

    @Test
    fun queriesAreRetriedBeforeCountingAsFailed() {
        // azu27 審查（Codex 第 7 項）：媒體庫忙的時候第一次查詢常失敗：先重試
        var calls = 0
        val pauses = ArrayList<Int>()
        val logged = ArrayList<Int>()
        val got = AzuTakenKeep.retry(3, pause = { pauses.add(it) }, log = { a, _ -> logged.add(a) }) {
            calls++
            if (calls < 3) throw IllegalStateException("busy") else "ok"
        }
        assertEquals("ok", got)
        assertEquals(3, calls)
        assertEquals(listOf(1, 2), pauses)
        assertEquals(listOf(1, 2), logged)    // 每次失敗都記 log
        // 一直拿不到 cursor（null）：試滿次數回傳 null，不會多等最後一次
        calls = 0
        pauses.clear()
        assertNull(AzuTakenKeep.retry<String>(3, pause = { pauses.add(it) }, log = { _, _ -> }) { calls++; null })
        assertEquals(3, calls)
        assertEquals(listOf(1, 2), pauses)
        // 一直丟例外：試滿次數回傳 null
        calls = 0
        logged.clear()
        assertNull(AzuTakenKeep.retry<String>(3, pause = {}, log = { a, _ -> logged.add(a) }) { calls++; throw IllegalStateException("busy") })
        assertEquals(3, calls)
        assertEquals(listOf(1, 2, 3), logged)
        // 第一次就成功不等
        pauses.clear()
        assertEquals(5, AzuTakenKeep.retry(3, pause = { pauses.add(it) }, log = { _, _ -> }) { 5 })
        assertTrue(pauses.isEmpty())
        // 記憶體不足不重試
        calls = 0
        try {
            AzuTakenKeep.retry<String>(3, pause = {}, log = { _, _ -> }) { calls++; throw OutOfMemoryError() }
            assertTrue(false)
        } catch (e: OutOfMemoryError) {
        }
        assertEquals(1, calls)
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val query = keep.substringAfter("fun queryRows(").substringBefore("\n    /** 查一個路徑")
        assertTrue(query.contains("retry(QUERY_TRIES)"))
        assertEquals(3, AzuTakenKeep.QUERY_TRIES)
    }

    @Test
    fun irreversibleStepsStopWhenTheOldValueIsUnknownOnAndroid8To10() {
        // azu27 審查（Codex 第 7 項）：重試過還是查詢失敗，Android 8～10 會覆蓋、搬走、刪掉原檔的動作要停手（掃描後放不回去）
        assertTrue(AzuTakenKeep.mustStop(Taken.Failed, 28))
        assertTrue(AzuTakenKeep.mustStop(Taken.Failed, 29))
        // Android 11 以上本來就不寫，查不到也不影響結果
        assertFalse(AzuTakenKeep.mustStop(Taken.Failed, 30))
        // 其他四種都知道原本是什麼（或確定沒有），照做
        listOf(Taken.Absent, Taken.Null, Taken.Zero, Taken.Value(systemUtc)).forEach { assertFalse(it.toString(), AzuTakenKeep.mustStop(it, 28)) }
        // 每個會動原檔的地方都有擋
        val task = src("org/fossify/commons/asynctasks/CopyMoveTask.kt").substringAfter("private fun copyFile(").substringBefore("private fun updateLastModifiedValues(")
        assertTrue(task.indexOf("AzuTakenKeep.before(") < task.indexOf("AzuTakenKeep.mustStop(takenBefore)"))
        assertTrue(task.indexOf("AzuTakenKeep.mustStop(takenBefore)") < task.indexOf("AzuTransfer.copy("))
        val base = src("org/fossify/commons/activities/BaseSimpleActivity.kt")
        val fast = base.substringAfter("val updatedPaths = ArrayList<String>(fileDirItems.size)").substringBefore("runOnUiThread {")
        assertTrue(fast.indexOf("AzuTakenKeep.mustStop(takenBefore.taken(oldFileDirItem.path))") in 0 until fast.indexOf(".renameTo(newFile)"))
        val act = src("org/fossify/commons/extensions/Activity.kt")
        val entry = act.substringAfter("private fun BaseSimpleActivity.renameCasually(").substringBefore("private fun BaseSimpleActivity.azuRenameCasually(")
        assertEquals(2, Regex("""azuStopForUnknownTaken\(takenBefore, callback\)""").findAll(entry).count())
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val start = keep.substringAfter("fun startOrNull(").substringBefore("\n    }")
        assertTrue(start.indexOf("if (mustStop(taken)) {") in 0 until start.indexOf("keep(path, taken, op"))
    }

    @Test
    fun plainScansNeedTheSameFileIdentity() {
        // azu27 審查（Codex 第 8 項）：沒有操作紀錄的一般掃描，掃描前後檔案身分要一樣（同一路徑換上一樣大小的別張擋得住）
        val p = "/sdcard/DCIM/a.jpg"
        val rows = AzuTakenKeep.Rows(mapOf(p to AzuTakenKeep.Row(7L, Taken.Value(systemUtc), 95366L, 1)), emptySet())
        val snap = AzuTakenKeep.Snapshot(rows, mapOf(p to 95366L), mapOf(p to idA))
        assertEquals(Taken.Value(systemUtc), snap.taken(p, idA))
        assertEquals(Taken.Failed, snap.taken(p, idB))      // 換成一樣大小的另一張
        assertEquals(Taken.Failed, snap.taken(p, null))     // 現在拿不到身分
        assertEquals(Taken.Failed, AzuTakenKeep.Snapshot(rows, mapOf(p to 95366L)).taken(p, idA)) // 掃描前沒記到身分
        assertFalse(AzuTakenKeep.sameFile(null, null))
        assertFalse(AzuTakenKeep.sameFile(idA, idB))
        assertTrue(AzuTakenKeep.sameFile(idA, FileId(1L, 100L, 95366L)))
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        assertTrue(keep.contains("val ids = paths.associateWith { fileId(it) }"))
        val after = keep.substringAfter("fun afterScan(").substringBefore("\n    /** 晚到的掃描")
        // azu27 第十二輪（Codex 抽查 B）：看掃描前查到的值（連檔案身分一起交給快照比）搬到 wantedAfterScan，
        // 而且只有「沒有登記」才看——原本釘在 afterScan 裡，登記已經失效的也會走到。這個檔另外三處釘的寫入那一行，
        // 條件跟著改從 wantedAfterScan 給的拿（still = wanted.still，原本是 entry?.still）
        val wantedFn = keep.substringAfter("internal fun wantedAfterScan(").substringBefore("    /** 掃描完呼叫：")
        assertTrue(wantedFn.contains("Found.None -> Wanted(snapshot.taken(path, id), null)"))
        assertEquals(1, wantedFn.split("snapshot.taken(").size - 1)
        assertFalse(after.contains("snapshot.taken("))
        assertTrue(after.contains("val wanted = wantedAfterScan(path, snapshot, now, id)"))
        assertTrue(after.contains("write(context, path, action, expectId = id, expectRowId = rowId, still = wanted.still)"))
        // 寫之前再核對一次
        val write = keep.substringAfter(WRITE_SIGNATURE).substringBefore("\n    fun ")
        assertTrue(write.indexOf("if (expectId != null && !sameFile(expectId, fileId(path))) {") in 0 until write.indexOf("contentResolver.update("))
        // 延遲檢查：一律核對身分（原本只有操作紀錄的才核對），拿不到身分就不排
        val recheck = keep.substringAfter("private fun scheduleRecheck(").substringBefore("\n    /**")
        assertTrue(recheck.contains("if (id == null) return"))
        assertTrue(recheck.contains("if (!sameFile(id, fileId(path))) return@ensureBackgroundThread"))
        assertTrue(recheck.contains("write(app, path, action, expectId = id, expectRowId = rowId, still = still)"))
        assertFalse(recheck.contains("fromEntry"))
    }

    @Test
    fun sdCardRenameAlsoKeepsTheDate() {
        // azu27 審查（Codex 第 14 項）：記憶卡（Android 8～10 走 SAF）改名：改名前查好，確定新名字在了才登記，再掃描
        // （azu27 第五輪 Codex 第 20 項：「新名字在了」改成核對真的改成要的名字、是同一張，見 AzuRenameCheckTest；
        // 第七輪 Codex 第 29 項：核對多帶檔案身分、實際列出來的名字、是不是只改大小寫——釘的那一句跟著多三項）
        val act = src("org/fossify/commons/extensions/Activity.kt")
        val saf = act.substringAfter("} else if (needsStupidWritePermissions(newPath)) {").substringBefore("} else renameCasually(")
        val before = saf.indexOf("AzuTakenKeep.before(applicationContext, oldPath)")
        val rename = saf.indexOf("DocumentsContract.renameDocument(")
        val exists = saf.indexOf("if (!org.fossify.commons.helpers.AzuRenameCheck.renamedAsAsked(azuNewName, azuActualName, azuNewExists, azuNewSize, azuSizeBefore, azuOldGone, azuNewWasFree, azuSameFile, azuExactName, azuCaseOnly)) {")
        val keep = saf.indexOf("AzuTakenKeep.keepCommitted(newPath, takenBefore, source = oldPath)")
        val scan = saf.indexOf("rescanPaths(arrayListOf(oldPath, newPath))")
        assertTrue(before in 0 until rename)
        assertTrue(saf.indexOf("AzuTakenKeep.mustStop(takenBefore)") in before until rename)
        assertTrue(exists in rename until keep)
        assertTrue(keep in exists until scan)
        assertTrue(saf.indexOf("updateInMediaStore(oldPath, newPath)") in keep until scan)
    }

    @Test
    fun copyMoveAndRenameRegisterOnlyAfterSuccess() {
        val task = src("org/fossify/commons/asynctasks/CopyMoveTask.kt")
        val copyFile = task.substringAfter("private fun copyFile(").substringBefore("private fun updateLastModifiedValues(")
        // 來源的值在複製（搬移會刪來源）之前查，確定目的檔在了才登記
        assertTrue(copyFile.indexOf("AzuTakenKeep.before(") in 0 until copyFile.indexOf("AzuTransfer.copy("))
        assertTrue(copyFile.indexOf("AzuTakenKeep.keepCommitted(") > copyFile.indexOf("throw Failure(R.string.azu_copy_target_missing)"))
        assertTrue(copyFile.indexOf("AzuTakenKeep.keepCommitted(") in 0 until copyFile.indexOf("deleteSourceFile(source, "))
        // 交回實際的目的路徑（保留兩者改過名的）
        assertTrue(copyFile.contains("mResults.add(source.path to destination.path)"))
        // azu27 審查（Codex 第 12、13 項）：交給這次操作自己的 listener，帶著原檔還在的來源（見 AzuCopyMoveTest）
        assertTrue(task.contains("mListener.copySucceededWithResults(copyOnly, copiedAll, mDestinationPath, oneFile, results, kept)"))
        // 來源沒有拍攝時間不寫 0（詳見 copiesSplitModifiedFromTakenAndSkipTakenOnAndroid11）
        assertTrue(task.contains("if (AzuTakenKeep.mayWriteTaken() && dateTaken > 0L) {"))
        assertTrue(src("org/fossify/commons/extensions/Activity-sdk30.kt").contains("if (org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken() && dateTaken > 0L) {"))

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
        // 查完回主執行緒：先看要不要停手（Codex 第 7 項），才改名
        val back = ui.substringAfter("AzuTakenKeep.before(").substringAfter("runOnUiThread {")
        assertTrue(ui.indexOf("AzuTakenKeep.before(") < ui.indexOf("runOnUiThread {"))
        assertTrue(back.indexOf("if (azuStopForUnknownTaken(takenBefore, callback)) return@runOnUiThread") in 0 until back.indexOf("azuRenameCasually("))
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
