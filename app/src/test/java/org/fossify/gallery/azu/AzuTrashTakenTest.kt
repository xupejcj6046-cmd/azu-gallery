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
