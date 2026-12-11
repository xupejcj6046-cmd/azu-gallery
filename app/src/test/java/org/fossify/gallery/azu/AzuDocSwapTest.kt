package org.fossify.gallery.azu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** 記憶卡（SAF）上存回原檔：先寫暫存檔、確認好，再用 renameDocument 換上 */
class AzuDocSwapTest {

    /** 假的資料夾：檔名 → 內容。canRename=false 模擬不支援改名的檔案系統；failAt 模擬第幾次改名時被砍掉 */
    private class FakeDocs(var canRename: Boolean = true, var killAtRename: Int = -1) : AzuDocSwap.Docs {
        val files = LinkedHashMap<String, ByteArray>()
        var renames = 0

        override fun exists(name: String) = name in files
        override fun create(name: String): OutputStream? {
            if (name in files) return null
            files[name] = ByteArray(0)
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    files[name] = toByteArray()
                }
            }
        }

        override fun open(name: String): InputStream? = files[name]?.inputStream()
        override fun rename(from: String, to: String): Boolean {
            if (!canRename || from !in files || to in files) return false
            renames++
            if (renames == killAtRename) throw Killed()
            files[to] = files.remove(from)!!
            return true
        }

        override fun delete(name: String) = files.remove(name) != null
    }

    // 模擬整個程式被砍掉：用 Error，程式裡的 try/catch(Exception) 接不到
    private class Killed : Error()

    private val names = AzuDocSwap.Names(target = "a.jpg", tmp = ".a.jpg.1.azusave.tmp", old = ".a.jpg.1.azuold.tmp")
    private val good: (AzuDocSwap.Docs, String) -> Boolean = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) > 0 }

    private fun write(bytes: ByteArray): (OutputStream) -> Boolean = { it.write(bytes); true }

    @Test
    fun swapsInNewContent() {
        val docs = FakeDocs().apply { files["a.jpg"] = "old".toByteArray() }
        val r = AzuDocSwap.replace(docs, names, verify = good, prepare = { true }, write = write("new".toByteArray()))
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertArrayEquals("new".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun failedWriteLeavesOriginalAndNoTemp() {
        val docs = FakeDocs().apply { files["a.jpg"] = "old".toByteArray() }
        val r = AzuDocSwap.replace(docs, names, verify = good, prepare = { true }, write = { false })
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun brokenOutputIsNeverSwappedIn() {
        val docs = FakeDocs().apply { files["a.jpg"] = "old".toByteArray() }
        val r = AzuDocSwap.replace(docs, names, verify = good, prepare = { true }, write = { true })  // 寫了 0 bytes
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
    }

    @Test
    fun noRenameSupport_fallsBackWithOriginalUntouched() {
        // 檔案系統不支援改名：回 NO_DIRECT_ACCESS 讓呼叫的人走原本的做法（已先備份），原檔沒動、暫存檔清掉
        val docs = FakeDocs(canRename = false).apply { files["a.jpg"] = "old".toByteArray() }
        val r = AzuDocSwap.replace(docs, names, verify = good, prepare = { true }, write = write("new".toByteArray()))
        assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun cannotCreateTemp_fallsBack() {
        val docs = object : AzuDocSwap.Docs by FakeDocs() {
            override fun create(name: String): OutputStream? = null
        }
        assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, AzuDocSwap.replace(docs, names, good, { true }, write("x".toByteArray())))
    }

    @Test
    fun killedBetweenTheTwoRenames_recoveryFinishes() {
        // 原檔已改成 .azuold、新內容還在暫存名時被砍：下次開 App 換上新內容、刪掉舊的（舊的已在 App 裡備份）
        val docs = FakeDocs(killAtRename = 2).apply { files["a.jpg"] = "old".toByteArray() }
        try {
            AzuDocSwap.replace(docs, names, good, { true }, write("new".toByteArray()))
        } catch (e: Killed) {
        }
        assertFalse(docs.exists("a.jpg"))
        docs.killAtRename = -1
        AzuDocSwap.recover(docs, names)
        assertArrayEquals("new".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun killedBeforeSwap_recoveryRemovesTempOnly() {
        val docs = FakeDocs(killAtRename = 1).apply { files["a.jpg"] = "old".toByteArray() }
        try {
            AzuDocSwap.replace(docs, names, good, { true }, write("new".toByteArray()))
        } catch (e: Killed) {
        }
        AzuDocSwap.recover(docs, names)
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun killedWithOnlyOldLeft_recoveryPutsOriginalBack() {
        // 暫存檔不見了（例如被別的 App 清掉），只剩改了名的原檔：放回原名
        val docs = FakeDocs().apply { files[names.old] = "old".toByteArray() }
        AzuDocSwap.recover(docs, names)
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertTrue(docs.files.keys == setOf("a.jpg"))
    }

    @Test
    fun killedWhileSavingANewFile_recoveryRemovesUnfinishedTemp() {
        // 另存成新檔名（原本沒有這個檔）時被砍：暫存檔一定是沒完成的新檔，刪掉
        val docs = FakeDocs().apply { files[names.tmp] = "half".toByteArray() }
        AzuDocSwap.recover(docs, names)
        assertTrue(docs.files.isEmpty())
    }
}
