package org.fossify.commons.helpers

import org.fossify.commons.helpers.AzuTakenKeep.FileId
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * azu27 第十一輪（Codex 抽查 A-4）：登記拍攝時間時可以附一個條件（still），之後每次要用這一筆之前都再問一次。
 *
 * 用途：開 App 的救回把「這份內容該有的拍攝時間」登記起來，等系統重新掃描完再放回媒體庫。掃描是之後才回來的，
 * 這段時間同一個路徑可能又被存進別的內容——登記的值只屬於救回當下那一份，條件不成立就整筆作廢，不能放回到新的那一份上。
 * 原本只比檔案身分（裝置、節點編號、大小）：原地改寫成一樣大小的看不出來。
 * 沒有 Robolectric：掃描完放回、送出寫入、3 秒後再看那三處要 Context，用讀原始碼釘住。
 */
class AzuTakenStillTest {
    private val root = listOf(File("src/main/kotlin"), File("commons/src/main/kotlin"), File("commons/commons/src/main/kotlin")).first { it.isDirectory }

    private fun src(rel: String): String = File(root, rel).readText().replace("\r\n", "\n")

    private val p = "/sdcard/DCIM/azu27g_still.jpg"
    private val t0 = 1_798_400_000_000L
    private val taken = Taken.Value(1684059630000L)
    private val other = Taken.Value(1500000000000L)
    private val idA = FileId(1L, 100L, 5000L)
    private val idB = FileId(1L, 200L, 5000L)

    /** 條件現在成不成立（測試裡直接改） */
    @Volatile
    private var ok = true

    @After
    fun clear() = AzuTakenKeep.clearForTest()

    private fun register(still: (() -> Boolean)? = { ok }, source: String? = null) =
        AzuTakenKeep.keepCommitted(p, taken, source = source, id = idA, now = t0, still = still)

    // ---------------------------------------------------------------- holds

    @Test
    fun holds_withoutACondition_isTrue() {
        assertTrue(AzuTakenKeep.holds(null))
    }

    @Test
    fun holds_asksTheCondition() {
        assertTrue(AzuTakenKeep.holds { true })
        assertFalse(AzuTakenKeep.holds { false })
    }

    @Test
    fun holds_aConditionThatFails_isFalse() {
        assertFalse(AzuTakenKeep.holds { throw IllegalStateException("讀不到檔") })
    }

    // ---------------------------------------------------------------- 掃描完要用的時候（afterScan 走的那條）

    @Test
    fun conditionThatHolds_theValueIsUsed() {
        register()
        assertEquals(true to taken, AzuTakenKeep.peekForTest(p, t0 + 5, idA))
    }

    @Test
    fun conditionThatNoLongerHolds_theValueIsNotUsed() {
        register()
        ok = false
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, t0 + 5, idA))
    }

    @Test
    fun conditionThatNoLongerHolds_theRegistrationIsDroppedForGood() {
        register()
        ok = false
        AzuTakenKeep.peekForTest(p, t0 + 5, idA)
        assertNull("整筆作廢", AzuTakenKeep.entryForTest(p))
        ok = true
        assertEquals("之後條件又成立也不會回來", false to null, AzuTakenKeep.peekForTest(p, t0 + 6, idA))
    }

    @Test
    fun conditionIsStillAsked_afterTheValueWasUsedOnce() {
        // 第一次用掉之後 1 分鐘內還能再用（晚到的掃描）：那時候也要再問
        register()
        assertEquals(true to taken, AzuTakenKeep.takeForTest(p, t0 + 5, idA))
        ok = false
        assertEquals(false to null, AzuTakenKeep.takeForTest(p, t0 + 6, idA))
    }

    @Test
    fun aRegistrationWithoutACondition_isUsedAsBefore() {
        register(still = null)
        assertEquals(true to taken, AzuTakenKeep.peekForTest(p, t0 + 5, idA))
    }

    @Test
    fun theIdentityCheck_isStillThere() {
        // 條件成立也一樣：檔案身分換了就不用（原本就有的那一關沒有被條件取代）
        register()
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, t0 + 5, idB))
    }

    @Test
    fun aNewerRegistrationByAnotherOperation_isNotAffectedByTheOldCondition() {
        register(still = { false })
        AzuTakenKeep.keepCommitted(p, other, id = idB, now = t0 + 1)
        assertEquals(true to other, AzuTakenKeep.peekForTest(p, t0 + 5, idB))
    }

    @Test
    fun droppingAStaleRegistration_neverRemovesOneThatCameInMeanwhile() {
        // 問條件的那一刻別的操作剛好登記了新的一筆：作廢的只能是問的那一筆
        register(still = {
            AzuTakenKeep.keepCommitted(p, other, id = idA, now = t0 + 1)
            false
        })
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, t0 + 5, idA))
        assertEquals(other, AzuTakenKeep.entryForTest(p)?.second)
    }

    // ---------------------------------------------------------------- 下一個動作開始前查「上一個動作記的原本的值」

    @Test
    fun pendingOriginal_usesAValueWhoseConditionHolds() {
        register()
        assertEquals(taken, AzuTakenKeep.pendingOriginal(p, t0 + 5, idA))
    }

    @Test
    fun pendingOriginal_ignoresAValueWhoseConditionNoLongerHolds() {
        register()
        ok = false
        assertNull(AzuTakenKeep.pendingOriginal(p, t0 + 5, idA))
    }

    @Test
    fun pendingOriginal_onlyLooks_itDoesNotDropTheRegistration() {
        register()
        ok = false
        AzuTakenKeep.pendingOriginal(p, t0 + 5, idA)
        assertNotNull(AzuTakenKeep.entryForTest(p))
    }

    @Test
    fun sourceOf_ignoresAValueWhoseConditionNoLongerHolds() {
        register(source = "/sdcard/DCIM/azu27g_from.jpg")
        assertEquals("/sdcard/DCIM/azu27g_from.jpg", AzuTakenKeep.sourceOf(p, t0 + 5, idA))
        ok = false
        assertNull(AzuTakenKeep.sourceOf(p, t0 + 5, idA))
    }

    // ---------------------------------------------------------------- 條件在鎖外面問

    /** 條件裡面要用到登記表的鎖（另一個執行緒查同一張表）：條件要是在鎖裡面問的，那個執行緒就卡住、等不到 */
    private fun needsTheTable(): () -> Boolean = {
        val done = CountDownLatch(1)
        Thread {
            AzuTakenKeep.planned(p, t0)
            done.countDown()
        }.start()
        done.await(3, TimeUnit.SECONDS)
    }

    @Test
    fun conditionIsAskedOutsideTheLock_whenTheValueIsTaken() {
        register(still = needsTheTable())
        assertEquals(true to taken, AzuTakenKeep.peekForTest(p, t0 + 5, idA))
    }

    @Test
    fun conditionIsAskedOutsideTheLock_whenLookingForThePendingOriginal() {
        register(still = needsTheTable())
        assertEquals(taken, AzuTakenKeep.pendingOriginal(p, t0 + 5, idA))
    }

    @Test
    fun conditionIsAskedOutsideTheLock_whenLookingForTheSource() {
        register(still = needsTheTable(), source = "/sdcard/DCIM/azu27g_from.jpg")
        assertEquals("/sdcard/DCIM/azu27g_from.jpg", AzuTakenKeep.sourceOf(p, t0 + 5, idA))
    }

    // ---------------------------------------------------------------- 接線（要 Context 才跑得到的三處）

    @Test
    fun scanWriteBack_asksTheConditionBeforeEveryWrite() {
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val wrong = ArrayList<String>()
        fun pin(text: String, what: String, wanted: String) {
            if (!text.contains(wanted)) wrong.add(what)
        }
        val after = keep.substringAfter("    fun afterScan(").substringBefore("    private fun scheduleRecheck(")
        pin(after, "掃描完：拿登記的值時先問條件", "val entry = live(path, consume = true, now = now, currentId = id)")
        pin(after, "掃描完：送出寫入時帶著條件", "val ok = write(context, path, action, expectId = id, expectRowId = rowId, still = entry?.still)")
        pin(after, "掃描完：3 秒後再看也帶著條件", "scheduleRecheck(context, path, wanted, id, rowId, entry?.still)")
        if (after.contains("= take(path")) wrong.add("掃描完：還在直接拿、不問條件")
        val write = keep.substringAfter("    fun write(").substringBefore("    fun platformRefusesWrites(")
        val same = write.indexOf("if (!stillSame(expectId, fileId(path), expectRowId, row.id)) {")
        val asks = write.indexOf("if (!holds(still)) {\n            Log.w(TAG, \"不寫：\$path 已經不是登記時那一份（\$action）\")\n            return false\n        }")
        val update = write.indexOf("context.contentResolver.update(itemUri(row), values, null, null)")
        if (!(same in 0 until asks && asks < update)) wrong.add("寫入：查完媒體庫、送出之前問條件")
        val recheck = keep.substringAfter("    private fun scheduleRecheck(").substringBefore("    fun scanFiles(")
        val asked = recheck.indexOf("if (!holds(still)) return@ensureBackgroundThread")
        val rewrite = recheck.indexOf("write(app, path, action, expectId = id, expectRowId = rowId, still = still)")
        if (!(asked in 0 until rewrite)) wrong.add("3 秒後再看：補寫之前問條件")
        assertTrue("正式程式的接線少了：" + wrong.joinToString("、"), wrong.isEmpty())
    }
}
