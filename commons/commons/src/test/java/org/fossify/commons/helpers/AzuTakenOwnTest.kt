package org.fossify.commons.helpers

import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第十輪（Codex 抽查 (a)）：登記拍攝時間時多記一件事——這次要寫進去的內容，是不是照這個路徑自己編輯出來的（own）。
 *
 * 用途：原圖備份要分得出「照片放在隱藏資料夾時備份、之後一直是同一張」和「另一張另存蓋到這個路徑上」。兩種情況備份時記到的
 * 都是「媒體庫沒有這一筆」、現在媒體庫都有值；差別只在 App 有沒有把別張的內容寫進過這個路徑。各個寫入的動作本來就會先在這裡
 * 登記（旋轉、縮小、編輯器存檔、復原），所以由登記的地方說明，寫完通知原圖備份時查（[AzuTakenKeep.plannedOwn]）。
 * 沒有 Robolectric：start、startOrNull 要 Context，那兩行用讀原始碼釘住。
 */
class AzuTakenOwnTest {
    private val root = listOf(File("src/main/kotlin"), File("commons/src/main/kotlin"), File("commons/commons/src/main/kotlin")).first { it.isDirectory }

    private fun src(rel: String): String = File(root, rel).readText().replace("\r\n", "\n")

    private val p = "/sdcard/DCIM/azu27g_own.jpg"
    private val t0 = 1_798_400_000_000L
    private val taken = Taken.Value(1684059630000L)
    private val keepMs = 10 * 60_000L

    @After
    fun clear() = AzuTakenKeep.clearForTest()

    @Test
    fun nothingRegistered_isUnknown() {
        assertNull(AzuTakenKeep.plannedOwn(p, t0))
    }

    @Test
    fun registeredAsThePathsOwn_isTrue() {
        AzuTakenKeep.keep(p, taken, AzuTakenKeep.newOp(), now = t0, own = true)
        assertEquals(true, AzuTakenKeep.plannedOwn(p, t0 + 5))
        assertNull("別的路徑不受影響", AzuTakenKeep.plannedOwn("/sdcard/DCIM/azu27g_else.jpg", t0 + 5))
    }

    @Test
    fun registeredWithoutSayingSo_isFalse_notUnknown() {
        // 複製、搬移、另存（有來源）和沒特別說的登記：都不是「照這個路徑自己的」
        AzuTakenKeep.keep(p, taken, AzuTakenKeep.newOp(), source = "/sdcard/DCIM/azu27g_other.jpg", now = t0)
        assertEquals(false, AzuTakenKeep.plannedOwn(p, t0 + 5))
        AzuTakenKeep.keep(p, taken, AzuTakenKeep.newOp(), now = t0)
        assertEquals(false, AzuTakenKeep.plannedOwn(p, t0 + 5))
        // 後登記的蓋掉先登記的：先說是自己的、後來另存蓋過來 → 不是
        AzuTakenKeep.keep(p, taken, AzuTakenKeep.newOp(), now = t0, own = true)
        AzuTakenKeep.keep(p, taken, AzuTakenKeep.newOp(), source = "/sdcard/DCIM/azu27g_other.jpg", now = t0 + 1)
        assertEquals(false, AzuTakenKeep.plannedOwn(p, t0 + 5))
    }

    @Test
    fun onceCommitted_itIsNoLongerThisWrite() {
        // 寫完（commit）之後那一筆是「上一個動作的」：接下來沒登記就寫的動作不能沾到它
        val op = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(p, taken, op, now = t0, own = true)
        assertTrue(AzuTakenKeep.commit(p, op, id = null, now = t0 + 10))
        assertNull(AzuTakenKeep.plannedOwn(p, t0 + 20))
    }

    @Test
    fun afterTheKeepTime_itIsUnknown() {
        AzuTakenKeep.keep(p, taken, AzuTakenKeep.newOp(), now = t0, own = true)
        assertEquals("剛好到期那一刻還算", true, AzuTakenKeep.plannedOwn(p, t0 + keepMs))
        assertNull(AzuTakenKeep.plannedOwn(p, t0 + keepMs + 1))
    }

    @Test
    fun whenTheClockWentBack_itIsUnknown() {
        AzuTakenKeep.keep(p, taken, AzuTakenKeep.newOp(), now = t0, own = true)
        assertNull(AzuTakenKeep.plannedOwn(p, t0 - 1))
    }

    @Test
    fun renewing_keepsWhetherItIsThePathsOwn() {
        // 等使用者授權等超過保留時間才回來：重新起算之後還是當初登記的那個答案
        val op = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(p, taken, op, now = t0, own = true)
        assertNull(AzuTakenKeep.plannedOwn(p, t0 + keepMs + 60_000L))
        assertTrue(AzuTakenKeep.renew(p, op, t0 + keepMs + 60_000L))
        assertEquals(true, AzuTakenKeep.plannedOwn(p, t0 + keepMs + 60_001L))
    }

    @Test
    fun realCode_start_saysItIsThePathsOwn_onlyWhenWritingThePathItself() {
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val start = keep.substringAfter("fun start(context: Context, path: String, from: String = path): Long {").substringBefore("\n    }\n")
        assertTrue(start.contains("keep(path, before(context, from), op, source = if (from == path) null else from, own = from == path)\n"))
    }

    @Test
    fun realCode_startOrNull_saysItIsThePathsOwn_onlyWhenWritingThePathItself() {
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val startOrNull = keep.substringAfter("fun startOrNull(context: Context, path: String, from: String = path): Long? {").substringBefore("\n    }\n")
        assertTrue(startOrNull.contains("keep(path, taken, op, source = if (from == path) null else from, own = from == path)\n"))
    }
}
