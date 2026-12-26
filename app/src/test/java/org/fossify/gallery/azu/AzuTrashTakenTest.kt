package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 實機測試發現：回收桶單張永久刪除後，記的拍攝時間還留著；之後同名的舊檔改名到那個名字時，
 * 舊檔自己沒記錄就會拿到別張照片的拍攝時間。
 */
class AzuTrashTakenTest {
    private fun source(rel: String): String {
        val roots = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery"))
        val root = roots.first { it.isDirectory }
        return File(root, rel).readText().replace("\r\n", "\n")
    }

    @Test
    fun movedValue_keepsTheRecordOrClearsTheNewName() {
        val raw = AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Value(1684059630000L), null))
        assertEquals("v:1684059630000", raw)
        assertEquals(raw, AzuTrashTaken.movedValue(raw))
        assertEquals("null|a:1700000000000", AzuTrashTaken.movedValue("null|a:1700000000000"))
        assertNull(AzuTrashTaken.movedValue(null))
        assertNull(AzuTrashTaken.movedValue("壞掉的記錄"))
    }

    /**
     * azu27 第七輪（Codex 第 13 項）：丟進回收桶時媒體庫的拍攝時間要記成什麼、還原時要放回什麼。
     * 原本只記「有值」「NULL」兩種：0（1970 年的壞資料）和「媒體庫沒有這一筆」都不記，跟「沒記到」分不出來。
     */
    @Test
    fun whatGetsRecorded_andWhatIsPutBack() {
        val utc = 1684059630000L
        // 查到什麼就記什麼；只有查詢失敗（不知道原本是什麼）不記
        listOf(Taken.Value(utc), Taken.Null, Taken.Zero, Taken.Absent).forEach { assertEquals("$it", it, AzuTrashTaken.storeToSave(it)) }
        assertNull(AzuTrashTaken.storeToSave(Taken.Failed))
        assertNull(AzuTrashTaken.storeToSave(null))
        // 四種都存得回來，而且彼此分得開
        assertEquals("zero|o:op-1", AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Zero, null, "op-1")))
        assertEquals("absent|a:1684030830000|o:op-9", AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Absent, 1684030830000L, "op-9")))
        for (store in listOf(Taken.Value(utc), Taken.Null, Taken.Zero, Taken.Absent)) {
            val saved = AzuTrashTaken.Saved(store, 1684030830000L, "op-9")
            assertEquals("$store", saved, AzuTrashTaken.decode(AzuTrashTaken.encode(saved)))
            assertEquals("$store", AzuTrashTaken.Saved(store, null), AzuTrashTaken.decode(AzuTrashTaken.encode(AzuTrashTaken.Saved(store, null))))
        }
        // 查詢失敗、也沒有 App 表的值：不記（這個路徑上以前別張留下的舊紀錄會被清掉，見 put）
        assertNull(AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Failed, null, "op-1")))
        assertNull(AzuTrashTaken.encode(AzuTrashTaken.Saved(AzuTrashTaken.storeToSave(Taken.Failed), null, "op-1")))
        // 還原時放回什麼：有值、NULL 放回同一個；0 放回 NULL（一樣是「沒有日期」，不寫成 1970）；
        // 沒有這一筆、沒記到：不放回任何值（照系統掃描）
        assertEquals(Taken.Value(utc), AzuTrashTaken.toPutBack(Taken.Value(utc)))
        assertEquals(Taken.Null, AzuTrashTaken.toPutBack(Taken.Null))
        assertEquals(Taken.Null, AzuTrashTaken.toPutBack(Taken.Zero))
        assertNull(AzuTrashTaken.toPutBack(Taken.Absent))
        assertNull(AzuTrashTaken.toPutBack(Taken.Failed))
        assertNull(AzuTrashTaken.toPutBack(null))
        // 還原的兩個地方（登記要放回的值、掃描完讀回確認）都走 toPutBack，不能直接拿記的值去寫
        val restore = source("extensions/Activity.kt").substringAfter("fun BaseSimpleActivity.azuRestoreRecycleBinPaths(").substringBefore("\n}\n")
        assertTrue(restore.contains("org.fossify.gallery.azu.AzuTrashTaken.toPutBack(azuSaved.store)?.let { org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(destination, it) }"))
        assertTrue(restore.contains("val store = org.fossify.gallery.azu.AzuTrashTaken.toPutBack(saved.store)"))
        assertTrue(restore.contains("if (store == null || org.fossify.commons.helpers.AzuTakenKeep.settled(this, destination, store)) {"))
        assertEquals(1, Regex("""keepCommitted\(""").findAll(restore).count())
    }

    /** 記的紀錄要等真的寫到儲存裝置上才算數（commit，不是排到背景的 apply）；寫不進去回傳 false */
    @Test
    fun putWaitsForTheWriteAndReportsFailure() {
        val body = source("azu/AzuTrashTaken.kt").substringAfter("fun put(context: Context, trashPath: String, saved: Saved): Boolean = try {").substringBefore("\n    /**")
        assertTrue(body.contains("val written = editor.commit()"))
        assertTrue(!body.contains(".apply()"))
        assertTrue(body.trimEnd().endsWith("} catch (e: Exception) {\n        false\n    }"))
    }

    @Test
    fun moveAlwaysReplacesWhatTheNewNameHad() {
        val body = source("azu/AzuTrashTaken.kt").substringAfter("fun move(").substringBefore("fun movedValue(")
        assertTrue(body.contains("val v = movedValue(p.all[key(oldTrashPath)])"))
        assertTrue(body.contains("if (v != null) editor.putString(key(newTrashPath), v) else editor.remove(key(newTrashPath))"))
        assertTrue("舊的那份沒記錄時不能提早 return", !body.contains("?: return"))
    }

    @Test
    fun deletingFromTheBinClearsTheRecord() {
        val body = source("extensions/Context.kt").substringAfter("fun Context.deleteDBPath(").substringBefore("\nfun ")
        // azu27 第五輪（Codex 第 4 項）：在回收桶的鎖裡看、在鎖裡清（同一路徑剛好又丟進一張新的也不會清到它的）
        val inBin = body.indexOf("if (path.startsWith(recycleBinPath)) {")
        val lock = body.indexOf("org.fossify.gallery.azu.AzuTrashLock.withLock {")
        val remove = body.indexOf("if (!java.io.File(path).exists()) org.fossify.gallery.azu.AzuTrashTaken.remove(this, path)")
        assertTrue(inBin in 0 until lock)
        assertTrue(lock in 0 until remove)
    }
}
