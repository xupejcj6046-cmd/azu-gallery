package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * azu27 第五輪：丟進回收桶的行為測試（真的建檔、刪檔，不是比對程式碼字串）。
 * - Codex 第 1 項：回收桶裡剛好有同名、同大小的舊檔時，這次被擋下、沒抄的照片絕對不能被刪。
 * - Codex 第 5 項、Claude 第 1 項：一批裡有幾張被擋下，只刪真的抄好的那幾張的原檔，其他留在原處。
 * - Codex 第 3 項：抄完到刪原檔之間原檔被改過、回收桶那份不見了，都不刪；刪除按取消時只在內容一模一樣才撤回。
 * - Codex 第 4 項：清拍攝時間紀錄只清自己那一次記的。
 * - Codex 第 17 項：清空回收桶列不出內容的資料夾算刪不掉；正在處理的不碰。
 */
class AzuTrashBatchTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var bin: File

    private fun stat(path: String) = File(path).takeIf { it.isFile }?.let { AzuTrashBatch.Stat(it.length(), it.lastModified()) }

    private fun photo(rel: String, bytes: ByteArray, modified: Long = 1_700_000_000_000L): File =
        File(tmp.root, rel).apply { parentFile!!.mkdirs(); writeBytes(bytes); setLastModified(modified) }

    private fun trashOf(src: File) = File(bin, src.path.removePrefix(tmp.root.path))

    /** 模擬「抄進回收桶、驗證過」的那一步 */
    private fun copyIn(src: File): AzuTrashBatch.Copied {
        val t = trashOf(src)
        t.parentFile!!.mkdirs()
        src.copyTo(t)
        t.setLastModified(src.lastModified())
        return AzuTrashBatch.Copied(src.path, t.path, src.length(), src.lastModified(), AzuTrashBatch.newOp())
    }

    private val undone = ArrayList<String>()
    private val doneList = ArrayList<String>()

    /** 跟 App 一樣的結算：原檔在不在、大小時間、內容一模一樣才撤回（撤回＝刪掉回收桶那份） */
    private fun look(c: AzuTrashBatch.Copied) = AzuTrashBatch.after(c, File(c.source).exists(), stat(c.source), File(c.trash).exists()) {
        AzuSameBytes.same(File(c.source), File(c.trash))
    }

    private fun undo(c: AzuTrashBatch.Copied) {
        undone.add(c.source)
        File(c.trash).delete()
    }

    /** 整個流程：核對 → 只刪核對過的原檔（[deleteOk] 模擬系統刪除確認按允許／取消）→ 逐張結算 */
    private fun run(result: AzuTrashBatch.Result, deleteOk: (AzuTrashBatch.Copied) -> Boolean = { true }): List<String> {
        AzuTrashBatch.toDelete(result, ::stat, ::stat).forEach { if (deleteOk(it)) File(it.source).delete() }
        return AzuTrashBatch.settle(result.copied, { it() }, ::look, ::undo) { doneList.add(it.trash) }
    }

    private fun setUpBin() {
        bin = tmp.newFolder("files")
    }

    // ---------------- Codex 第 1 項 ----------------

    @Test
    fun oldSameNameSameSizeCopyInBin_neverDeletesTheSkippedPhoto() {
        setUpBin()
        val src = photo("DCIM/a.jpg", byteArrayOf(1, 2, 3, 4, 5))
        // 回收桶裡有一張很久以前丟的同名、同大小的舊照片（內容不一樣）
        val old = trashOf(src).apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(9, 9, 9, 9, 9)) }
        // 這次 a.jpg 查不到拍攝時間，被擋下、沒抄
        val result = AzuTrashBatch.Result(emptyList(), unknownTaken = 1, keepFailed = 0, failed = 0)
        val gone = run(result)
        assertTrue(gone.isEmpty())
        assertArrayEquals("沒抄的照片不能被刪", byteArrayOf(1, 2, 3, 4, 5), src.readBytes())
        assertArrayEquals("回收桶裡的舊照片也不動", byteArrayOf(9, 9, 9, 9, 9), old.readBytes())
        val s = AzuTrashBatch.summary(result, gone.size)
        assertEquals(1, s.kept)
        assertEquals(1, s.unknownTaken)
    }

    // ---------------- Codex 第 5 項、Claude 第 1 項 ----------------

    @Test
    fun batchPartialFailure_deletesOnlyTheCopiedOriginals() {
        setUpBin()
        val a = photo("DCIM/a.jpg", ByteArray(100) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(100) { 2 })
        val c = photo("DCIM/c.jpg", ByteArray(100) { 3 })
        // a 抄好了；b 回收桶裡同名舊檔移不開；c 抄失敗（空間不夠…）
        val result = AzuTrashBatch.Result(listOf(copyIn(a)), unknownTaken = 0, keepFailed = 1, failed = 1)
        val gone = run(result)
        assertEquals(listOf(a.path), gone)
        assertFalse(a.exists())
        assertArrayEquals("a 完整在回收桶", ByteArray(100) { 1 }, trashOf(a).readBytes())
        assertTrue("被擋下的留在原處", b.isFile && c.isFile)
        val s = AzuTrashBatch.summary(result, gone.size)
        assertEquals(1, s.gone)
        assertEquals(2, s.kept)
        assertEquals(0, s.notDeleted)
        assertEquals("每張都有處理完（解除處理中）", listOf(trashOf(a).path), doneList)
    }

    @Test
    fun deleteCancelled_undoesTheIdenticalCopyAndKeepsTheOriginal() {
        setUpBin()
        val a = photo("DCIM/a.jpg", ByteArray(70_000) { (it % 251).toByte() })
        val result = AzuTrashBatch.Result(listOf(copyIn(a)), 0, 0, 0)
        // 系統刪除確認按取消：原檔沒刪
        val gone = run(result) { false }
        assertTrue(gone.isEmpty())
        assertTrue("原檔還在", a.isFile)
        assertEquals("內容一模一樣才撤回", listOf(a.path), undone)
        assertFalse("多出來的副本拿掉", trashOf(a).exists())
        assertEquals(1, AzuTrashBatch.summary(result, gone.size).notDeleted)
    }

    // ---------------- Codex 第 3 項 ----------------

    @Test
    fun originalChangedAfterCopy_notDeletedAndBothKept() {
        setUpBin()
        val a = photo("DCIM/a.jpg", byteArrayOf(1, 2, 3))
        val copied = copyIn(a)
        // 抄完之後別的程式改了原檔（同樣大小、修改時間變了）
        a.writeBytes(byteArrayOf(7, 7, 7))
        a.setLastModified(1_700_000_100_000L)
        val gone = run(AzuTrashBatch.Result(listOf(copied), 0, 0, 0))
        assertTrue(gone.isEmpty())
        assertArrayEquals("改過的原檔不能刪", byteArrayOf(7, 7, 7), a.readBytes())
        assertArrayEquals("回收桶那份也留著（兩份都不少）", byteArrayOf(1, 2, 3), trashOf(a).readBytes())
        assertTrue(undone.isEmpty())
    }

    @Test
    fun binCopySameSizeButDifferent_neverUndone() {
        setUpBin()
        val a = photo("DCIM/a.jpg", byteArrayOf(1, 2, 3, 4))
        val copied = copyIn(a)
        // 回收桶那份壞掉了（大小一樣、內容不一樣）、刪除又被取消：不能當成多出來的副本刪掉
        trashOf(a).writeBytes(byteArrayOf(1, 2, 3, 5))
        val gone = run(AzuTrashBatch.Result(listOf(copied), 0, 0, 0)) { false }
        assertTrue(gone.isEmpty())
        assertTrue(undone.isEmpty())
        assertTrue(a.isFile && trashOf(a).isFile)
    }

    @Test
    fun binCopyMissing_originalNotDeleted() {
        setUpBin()
        val a = photo("DCIM/a.jpg", byteArrayOf(1, 2, 3))
        val copied = copyIn(a)
        trashOf(a).delete()
        val gone = run(AzuTrashBatch.Result(listOf(copied), 0, 0, 0))
        assertTrue(gone.isEmpty())
        assertArrayEquals("回收桶那份不見了，原檔就不能刪", byteArrayOf(1, 2, 3), a.readBytes())
        assertEquals("紀錄改回原處", listOf(a.path), undone)
    }

    @Test
    fun readyToDelete_needsTheSameOriginalAndACompleteCopy() {
        val c = AzuTrashBatch.Copied("/s.jpg", "/t.jpg", 10, 500, "op")
        val same = AzuTrashBatch.Stat(10, 500)
        assertTrue(AzuTrashBatch.readyToDelete(c, same, same))
        assertFalse("原檔不在", AzuTrashBatch.readyToDelete(c, null, same))
        assertFalse("原檔大小變了", AzuTrashBatch.readyToDelete(c, AzuTrashBatch.Stat(11, 500), same))
        assertFalse("原檔修改時間變了", AzuTrashBatch.readyToDelete(c, AzuTrashBatch.Stat(10, 501), same))
        assertFalse("回收桶那份不在", AzuTrashBatch.readyToDelete(c, same, null))
        assertFalse("回收桶那份不完整", AzuTrashBatch.readyToDelete(c, same, AzuTrashBatch.Stat(9, 500)))
    }

    @Test
    fun settle_errorsStillFinishEveryItemInsideTheLock() {
        val a = AzuTrashBatch.Copied("/a.jpg", "/bin/a.jpg", 1, 1, "1")
        val b = AzuTrashBatch.Copied("/b.jpg", "/bin/b.jpg", 1, 1, "2")
        val c = AzuTrashBatch.Copied("/c.jpg", "/bin/c.jpg", 1, 1, "3")
        var inside = false
        var locks = 0
        val done = ArrayList<String>()
        val gone = AzuTrashBatch.settle(
            listOf(a, b, c),
            inLock = { block -> locks++; inside = true; try { block() } finally { inside = false } },
            look = { x ->
                assertTrue(inside)
                when (x) {
                    a -> throw IOException("讀不到")
                    b -> AzuTrashBatch.After.UNDO
                    else -> AzuTrashBatch.After.GONE
                }
            },
            undo = { throw SecurityException("刪不掉回收桶那份") },
            done = { assertTrue(inside); done.add(it.trash) },
        )
        assertEquals("看不出來的、撤回出錯的都不算丟進去了", listOf("/c.jpg"), gone)
        assertEquals("每張都在鎖裡結算", 3, locks)
        assertEquals("出錯也要解除處理中", listOf("/bin/a.jpg", "/bin/b.jpg", "/bin/c.jpg"), done)
    }

    @Test
    fun summary_numbersAddUp() {
        val copied = (1..3).map { AzuTrashBatch.Copied("/$it.jpg", "/bin/$it.jpg", 1, 1, "$it") }
        val s = AzuTrashBatch.summary(AzuTrashBatch.Result(copied, unknownTaken = 2, keepFailed = 1, failed = 1), gone = 2)
        assertEquals(2, s.gone)
        assertEquals(1, s.notDeleted)
        assertEquals(5, s.kept)
        assertEquals("丟了的＋留下的＝這次選的", 7, s.gone + s.kept)
    }

    @Test
    fun newOp_isDifferentEveryTime() {
        val ops = (1..1000).map { AzuTrashBatch.newOp(42L) }
        assertEquals(1000, ops.toSet().size)
        assertTrue(ops.none { '|' in it })
    }

    // ---------------- 內容比對 ----------------

    @Test
    fun sameBytes_comparesEveryByte() {
        val big = ByteArray(200_000) { (it * 7).toByte() }
        val a = tmp.newFile("a.bin").apply { writeBytes(big) }
        val b = tmp.newFile("b.bin").apply { writeBytes(big) }
        assertTrue(AzuSameBytes.same(a, b))
        val changed = big.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertFalse("一樣長、最後一個位元組不一樣", AzuSameBytes.same(a, tmp.newFile("c.bin").apply { writeBytes(changed) }))
        assertFalse("寫到一半（比較短）", AzuSameBytes.same(a, tmp.newFile("d.bin").apply { writeBytes(big.copyOf(150_000)) }))
        assertFalse("檔案不在", AzuSameBytes.same(a, File(tmp.root, "missing.bin")))
    }

    @Test
    fun sameBytes_streamsThatReadInSmallPiecesOrFail() {
        val data = ByteArray(100_000) { (it % 13).toByte() }
        // 一次只給 1～3 個位元組的串流（記憶卡、文件提供者常見）
        val trickle = {
            object : InputStream() {
                val src = ByteArrayInputStream(data)
                override fun read(): Int = src.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = src.read(b, off, minOf(len, 3))
            }
        }
        assertTrue(AzuSameBytes.same(trickle, { ByteArrayInputStream(data) }))
        assertFalse("打不開", AzuSameBytes.same({ null }, { ByteArrayInputStream(data) }))
        assertFalse("讀到一半出錯", AzuSameBytes.same({ throw IOException() }, { ByteArrayInputStream(data) }))
        val broken = {
            object : InputStream() {
                var n = 0
                override fun read(): Int = if (n++ < 10) 0 else throw IOException("拔掉了")
            }
        }
        assertFalse(AzuSameBytes.same(broken, { ByteArrayInputStream(ByteArray(20)) }))
    }

    // ---------------- Codex 第 4 項：只清自己那一次記的 ----------------

    @Test
    fun takenRecord_onlyTheSameOperationRemovesIt() {
        val first = AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Value(1684059630000L), null, "100-1"))
        val second = AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Null, 1700000000000L, "200-2"))
        assertEquals(AzuTrashTaken.Saved(Taken.Value(1684059630000L), null, "100-1"), AzuTrashTaken.decode(first))
        assertTrue(AzuTrashTaken.shouldRemove(first, "100-1"))
        // 還原的掃描回呼晚到時，同一路徑已經是後來又丟進來的另一張（second）：不能刪到它
        assertFalse(AzuTrashTaken.shouldRemove(second, "100-1"))
        // 舊版記的（沒有編號）只有不帶編號的才刪得掉
        assertTrue(AzuTrashTaken.shouldRemove("v:1684059630000", null))
        assertFalse(AzuTrashTaken.shouldRemove("v:1684059630000", "100-1"))
        assertFalse("沒記錄、壞掉的不算", AzuTrashTaken.shouldRemove(null, null))
        assertFalse(AzuTrashTaken.shouldRemove("壞掉", null))
        // 改名搬家時編號跟著走
        assertEquals(first, AzuTrashTaken.movedValue(first))
        // 編號裡有分隔符號就不記編號（不能弄壞整筆）
        assertEquals("v:5", AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Value(5L), null, "a|b")))
    }

    // ---------------- Codex 第 3 項：處理中的那幾份 ----------------

    @Test
    fun pending_blocksUntilSettledOrExpired() {
        val p = File(tmp.root, "files/storage/emulated/0/DCIM/p.jpg").path
        val before = AzuTrashLock.pendingCount(0L)
        AzuTrashLock.markPending(p, now = 0L)
        assertTrue(AzuTrashLock.isPending(p, now = 1_000L))
        assertTrue("同一個檔不同寫法也認得", AzuTrashLock.isPending(File(p).path + "", now = 1_000L))
        assertEquals(before + 1, AzuTrashLock.pendingCount(1_000L))
        AzuTrashLock.clearPending(p)
        assertFalse(AzuTrashLock.isPending(p, now = 1_000L))
        // 等的回呼丟了：超過時間就不再擋，免得那張永遠清不掉、還原不了
        AzuTrashLock.markPending(p, now = 0L)
        assertFalse(AzuTrashLock.isPending(p, now = AzuTrashLock.PENDING_MAX_MS + 1))
        assertFalse(AzuTrashLock.isPending(p, now = 1_000L))
    }

    // ---------------- Codex 第 17 項：清空回收桶 ----------------

    @Test
    fun emptyBin_skipsPendingAndCountsUnlistableFolders() {
        setUpBin()
        val pending = File(bin, "storage/emulated/0/DCIM/new.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(3)) }
        val old = File(bin, "storage/emulated/0/DCIM/old.jpg").apply { writeBytes(ByteArray(3)) }
        val locked = File(bin, "storage/emulated/0/Pictures/locked").apply { mkdirs() }
        val hidden = File(locked, "x.jpg").apply { writeBytes(ByteArray(3)) }
        val left = AzuTrashAdopt.emptyBin(
            bin, AzuTrashAdopt.roots(emptyList()),
            skip = { it.path == pending.path },
            list = { if (it.path == locked.path) null else it.listFiles() },
        )
        assertEquals("列不出內容的資料夾算刪不掉（裡面可能還有照片）", listOf(locked.path), left.map { it.path })
        assertTrue("剛抄進來、原檔還在等刪的不碰", pending.isFile)
        assertFalse(old.exists())
        assertTrue(hidden.isFile)
        assertFalse("有東西還在，不能全部清紀錄", AzuTrashAdopt.canClearAll(left, 0, emptyList()))
    }

    @Test
    fun canClearAll_onlyWhenNothingIsLeft() {
        setUpBin()
        val gone = File(bin, "gone.jpg")
        val still = File(bin, "still.jpg").apply { writeBytes(ByteArray(1)) }
        assertTrue(AzuTrashAdopt.canClearAll(emptyList(), 0, listOf(gone)))
        assertFalse("有刪不掉的", AzuTrashAdopt.canClearAll(listOf(still), 0, listOf(gone)))
        assertFalse("有正在處理的", AzuTrashAdopt.canClearAll(emptyList(), 1, listOf(gone)))
        assertFalse("有一列的檔還在（例如在沒列到的資料夾）", AzuTrashAdopt.canClearAll(emptyList(), 0, listOf(gone, still)))
    }
}
