package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第十輪（Codex 抽查 (c)）：修之前就丟進回收桶的照片，還原後拍攝日期被清空。
 *
 * 第九輪補修三之前，放在隱藏資料夾的照片丟進回收桶時，記的拍攝時間是 NULL——那其實是「媒體庫那一筆不是圖片、系統沒替它算」，
 * 不是「這張照片本來就沒有拍攝時間」。補修三改了記的方式（改記成「沒有這一筆」），但修之前就在回收桶裡的，紀錄還是舊的：
 * 還原之後系統照 EXIF 算出日期，App 再照紀錄把它寫成空的（Android 8～10）。
 *
 * 修法：現在記的紀錄多一段版本記號（|r:2）。沒有記號的是舊紀錄，它的 NULL 來源不明，還原時不放回（保留系統掃描的結果）；
 * 有值的不管新舊都照樣放回。
 */
class AzuTrashRound10Test {
    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private val restore by lazy {
        code("extensions/Activity.kt").substringAfter("fun BaseSimpleActivity.azuRestoreRecycleBinPaths(").substringBefore("\n}\n")
    }

    private val utc = 1684059630000L
    private val fromExif = 1625735411000L // 系統照 EXIF 算出來的

    private fun oldRecord(store: Taken?, app: Long? = null, op: String? = null) = AzuTrashTaken.Saved(store, app, op, trusted = false)

    private fun newRecord(store: Taken?, app: Long? = null, op: String? = null) = AzuTrashTaken.Saved(store, app, op)

    // ---------------------------------------------------------------- 還原時放回什麼

    @Test
    fun anOldRecordsEmptyDate_isNotPutBack() {
        // Codex 說的那一條：舊紀錄的 NULL 證明不了原本就是空的 → 不放回（照系統掃描）
        assertNull(AzuTrashTaken.toPutBack(oldRecord(Taken.Null)))
        assertNull(AzuTrashTaken.toPutBack(oldRecord(Taken.Null, app = 1700000000000L, op = "op-9")))
        // 現在記的 NULL 確定是圖片那一筆本來就空的：照舊放回 NULL
        assertEquals(Taken.Null, AzuTrashTaken.toPutBack(newRecord(Taken.Null)))
    }

    @Test
    fun anOldRecordsRealDate_isStillPutBack() {
        assertEquals(Taken.Value(utc), AzuTrashTaken.toPutBack(oldRecord(Taken.Value(utc))))
        assertEquals(Taken.Value(utc), AzuTrashTaken.toPutBack(AzuTrashTaken.decode("v:$utc|o:100-1")!!))
    }

    @Test
    fun zeroAndTheRest_followTheSameRules_oldOrNew() {
        for (trusted in listOf(true, false)) {
            assertEquals("0 放回 NULL（不寫成 1970）", Taken.Null, AzuTrashTaken.toPutBack(AzuTrashTaken.Saved(Taken.Zero, null, null, trusted)))
            assertNull(AzuTrashTaken.toPutBack(AzuTrashTaken.Saved(Taken.Absent, null, null, trusted)))
            assertNull(AzuTrashTaken.toPutBack(AzuTrashTaken.Saved(Taken.Failed, null, null, trusted)))
            assertNull(AzuTrashTaken.toPutBack(AzuTrashTaken.Saved(null, 5L, null, trusted)))
        }
    }

    @Test
    fun theCaseFromCodex_trashedBeforeTheFix_restoredAfterIt() {
        // 修之前：放在隱藏資料夾的照片丟進回收桶，記的是 "null"（沒有版本記號）
        val saved = AzuTrashTaken.decode("null|o:op-9")!!
        // 還原時不登記任何要放回的值……
        assertNull(AzuTrashTaken.toPutBack(saved))
        // ……所以掃描後系統照 EXIF 算出來的日期留著（原本登記的是 NULL：掃描後有值就會被寫回空的）
        assertEquals(AzuTakenKeep.Action.WriteNull, AzuTakenKeep.decide(Taken.Null, Taken.Value(fromExif)))
        // 讀回確認那一步：沒有要放回的值就直接算確認過，紀錄照常清掉（不會因為「讀回跟記的不一樣」一直留著）
        assertTrue(restore.contains("if (store == null || org.fossify.commons.helpers.AzuTakenKeep.settled(this, destination, store)) {"))
        // 修好之後才丟的同一種照片：記的是「沒有這一筆」，一樣不放回
        assertNull(AzuTrashTaken.toPutBack(AzuTrashTaken.decode("absent|o:op-9|r:2")!!))
        // 圖片那一筆本來就空的（截圖）：現在記的 NULL 照舊放回
        assertEquals(Taken.Null, AzuTrashTaken.toPutBack(AzuTrashTaken.decode("null|o:op-9|r:2")!!))
    }

    // ---------------------------------------------------------------- 紀錄怎麼分新舊

    @Test
    fun recordsWithoutTheVersionMark_readAsOld() {
        assertEquals(oldRecord(Taken.Null), AzuTrashTaken.decode("null"))
        assertEquals(oldRecord(Taken.Null, 1700000000000L, "op-9"), AzuTrashTaken.decode("null|a:1700000000000|o:op-9"))
        assertEquals(oldRecord(Taken.Value(utc), null, "100-1"), AzuTrashTaken.decode("v:$utc|o:100-1"))
        assertEquals(oldRecord(Taken.Absent), AzuTrashTaken.decode("absent"))
        // 有記號的是現在記的；不認得的部分照舊略過
        assertEquals(newRecord(Taken.Null, 1700000000000L, "op-9"), AzuTrashTaken.decode("null|a:1700000000000|o:op-9|r:2"))
        assertEquals(newRecord(Taken.Value(5L)), AzuTrashTaken.decode("v:5|zz:1|r:2"))
    }

    @Test
    fun theOldestRecords_aPlainNumber_readAsOld() {
        assertEquals(oldRecord(Taken.Value(utc)), AzuTrashTaken.decode(utc))
        assertEquals("有值的照樣放回", Taken.Value(utc), AzuTrashTaken.toPutBack(AzuTrashTaken.decode(utc)!!))
    }

    @Test
    fun aVersionMarkThatCannotBeRead_isOld() {
        for (raw in listOf("null|r:x", "null|r:", "null|r:2x", "null|r:-", "null|r:二")) {
            assertFalse(raw, AzuTrashTaken.decode(raw)!!.trusted)
        }
    }

    @Test
    fun onlyVersion2AndLater_countAsNew() {
        assertFalse(AzuTrashTaken.decode("null|r:1")!!.trusted)
        assertFalse(AzuTrashTaken.decode("null|r:0")!!.trusted)
        assertFalse(AzuTrashTaken.decode("null|r:-5")!!.trusted)
        assertTrue(AzuTrashTaken.decode("null|r:2")!!.trusted)
        assertTrue("之後的版本也算", AzuTrashTaken.decode("null|r:3")!!.trusted)
    }

    @Test
    fun newRecords_carryTheVersionMark() {
        assertEquals(2, AzuTrashTaken.REV)
        assertEquals("null|r:2", AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Null, null)))
        assertEquals("v:$utc|a:1684030830000|o:op-9|r:2", AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Value(utc), 1684030830000L, "op-9")))
        assertEquals("-|a:1684030830000|r:2", AzuTrashTaken.encode(AzuTrashTaken.Saved(null, 1684030830000L)))
        assertTrue("存了再讀回來還是現在記的", AzuTrashTaken.decode(AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Null, null, "op-1")))!!.trusted)
    }

    @Test
    fun oldRecords_stayOld_whenWrittenAgain() {
        assertEquals("null", AzuTrashTaken.encode(oldRecord(Taken.Null)))
        assertEquals("v:$utc|o:100-1", AzuTrashTaken.encode(oldRecord(Taken.Value(utc), null, "100-1")))
        // 回收桶裡改名（同名檔加編號）時紀錄跟著搬：舊紀錄不會因此變成現在記的
        assertEquals("null|a:1700000000000", AzuTrashTaken.movedValue("null|a:1700000000000"))
        assertEquals("null|o:op-9", AzuTrashTaken.movedValue("null|o:op-9"))
        assertNull(AzuTrashTaken.toPutBack(AzuTrashTaken.decode(AzuTrashTaken.movedValue("null|o:op-9"))!!))
        // 現在記的搬了還是現在記的
        assertEquals("null|o:op-9|r:2", AzuTrashTaken.movedValue("null|o:op-9|r:2"))
    }

    // ---------------------------------------------------------------- 接到還原、丟進回收桶的那幾行

    @Test
    fun realCode_restore_registersWhatToPutBack_fromTheWholeRecord() {
        assertTrue(restore.contains("org.fossify.gallery.azu.AzuTrashTaken.toPutBack(azuSaved)?.let { org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(destination, it) }"))
    }

    @Test
    fun realCode_restore_checksAfterTheScan_withTheWholeRecord() {
        assertTrue(restore.contains("val store = org.fossify.gallery.azu.AzuTrashTaken.toPutBack(saved)\n"))
    }

    @Test
    fun realCode_onlyRecordsReadFromOldDataAreOld() {
        val act = code("extensions/Activity.kt")
        // 丟進回收桶時建的紀錄：照查到的記，不另外標（預設就是現在記的）
        assertTrue(act.contains("val s = org.fossify.gallery.azu.AzuTrashTaken.Saved(\n                org.fossify.gallery.azu.AzuTrashTaken.storeToSave(takenBefore.taken(source)),"))
        assertFalse(act.contains("trusted = false"))
        val trash = code("azu/AzuTrashTaken.kt")
        assertEquals("只有讀最舊格式（一個數字）那一行自己寫明是舊的", 1, Regex("trusted = false").findAll(trash).count())
        assertTrue(trash.contains("if (raw is Long) return if (raw > 0L) Saved(Taken.Value(raw), null, trusted = false) else null // 舊版"))
        assertTrue(trash.contains("return if (store == null && app == null) null else Saved(store, app, op, trusted = rev >= REV)"))
    }
}
