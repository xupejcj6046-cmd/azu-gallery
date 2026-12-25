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
        return AzuTrashBatch.settle(result.copied, { it() }, ::look, ::undo, done = { doneList.add(it.trash) })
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

    // ---------------- Codex 第 3 項：處理中的那幾份（azu27 第六輪：記在檔案裡、不會逾時） ----------------

    private fun entry(op: String, source: String, trash: String, state: AzuTrashJournal.State = AzuTrashJournal.State.WAITING, token: String = AzuSafeWrite.processToken) =
        AzuTrashJournal.Entry(op, source, trash, 3, 1_700_000_000_000L, state, token, 0L)

    @Test
    fun pending_neverExpires_andSurvivesAppRestart() {
        val dir = tmp.newFolder("journal")
        AzuTrashJournal.resetForTest(dir)
        val p = File(tmp.root, "files/storage/emulated/0/DCIM/p.jpg").path
        assertTrue(AzuTrashLock.markPending(entry("op-1", "/storage/emulated/0/DCIM/p.jpg", p)))
        assertTrue(AzuTrashLock.isPending(p))
        assertTrue("同一個檔不同寫法也認得", AzuTrashLock.isPending(File(p).path + ""))
        assertEquals(1, AzuTrashLock.pendingCount())
        // azu27 第六輪（Codex 第 3 項）：不再因為時間到就解除（原本 30 分鐘後不擋，系統確認框可能還開著）。
        // App 被砍掉重開（換一個「行程」重新讀檔）也還在
        AzuTrashJournal.resetForTest(dir)
        assertTrue("重開 App 之後照樣受保護", AzuTrashLock.isPending(p))
        assertTrue(AzuTrashLock.owns("op-1", p))
        assertFalse("別次的編號不算擁有", AzuTrashLock.owns("op-2", p))
        // 結果不明：標成 UNKNOWN，照樣受保護
        assertTrue(AzuTrashLock.markUnsure("op-1"))
        AzuTrashJournal.resetForTest(dir)
        assertEquals(AzuTrashJournal.State.UNKNOWN, AzuTrashJournal.get("op-1")?.state)
        assertTrue(AzuTrashLock.isPending(p))
        AzuTrashLock.clearPending("op-1")
        assertFalse(AzuTrashLock.isPending(p))
        AzuTrashJournal.resetForTest(dir)
        assertFalse("拿掉之後重開也不在", AzuTrashLock.isPending(p))
        AzuTrashJournal.resetForTest(null)
    }

    @Test
    fun journal_encodesOddPathsAndIgnoresHalfWrittenRecords() {
        val dir = tmp.newFolder("journal2")
        AzuTrashJournal.resetForTest(dir)
        val odd = "/storage/emulated/0/DCIM/a\\b\nc 照片.jpg"
        assertTrue(AzuTrashJournal.put(entry("x", odd, "/bin$odd")))
        // 寫到一半被砍掉的紀錄（.part）、讀不懂的檔
        File(dir, "y.rec.part").writeText("半份")
        File(dir, "z.rec").writeText("壞掉")
        AzuTrashJournal.resetForTest(dir)
        assertEquals(odd, AzuTrashJournal.get("x")?.source)
        assertEquals(1, AzuTrashJournal.count())
        assertFalse("沒寫完的紀錄不算", File(dir, "y.rec.part").exists())
        AzuTrashJournal.resetForTest(null)
        // 沒有地方記（還沒初始化）：記不進去，呼叫的地方就不刪原檔
        assertFalse(AzuTrashJournal.put(entry("w", "/a.jpg", "/bin/a.jpg")))
    }

    @Test
    fun sameNameTrashedAgainWhilePending_isBusyAndTheFirstCopyStaysPut() {
        val dir = tmp.newFolder("journal3")
        AzuTrashJournal.resetForTest(dir)
        setUpBin()
        val a = photo("DCIM/a.jpg", byteArrayOf(1, 2, 3))
        val first = copyIn(a)
        assertTrue(AzuTrashLock.markPending(entry(first.op, first.source, first.trash)))
        // 工作 B 又要把同一路徑丟進來：不能把 A 那份改名移走（保護跟著舊路徑，改了名就沒人保護）
        val room = AzuTrashLock.makeRoom(File(first.trash), { File(it.parentFile, "a(1).jpg") })
        assertTrue(room is AzuTrashLock.Room.Busy)
        assertArrayEquals(byteArrayOf(1, 2, 3), File(first.trash).readBytes())
        assertFalse(File(File(first.trash).parentFile, "a(1).jpg").exists())
        AzuTrashJournal.resetForTest(null)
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
    fun emptyBin_onlyPendingLeft_isNotReportedAsEmptied() {
        // azu27 第六輪（Codex 第 17 項）：只剩處理中的兩張時，原本回傳 0（＝清空了），「清空並停用」還會把回收桶關掉
        setUpBin()
        val p1 = File(bin, "storage/emulated/0/DCIM/p1.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(3)) }
        val p2 = File(bin, "storage/emulated/0/DCIM/p2.jpg").apply { writeBytes(ByteArray(3)) }
        val skipped = ArrayList<File>()
        val left = AzuTrashAdopt.emptyBin(bin, AzuTrashAdopt.roots(emptyList()), skip = { it == p1 || it == p2 }, skipped = skipped)
        assertTrue(left.isEmpty())
        assertEquals("處理中的算在還留著裡", 2, left.size + skipped.size)
        assertTrue(p1.isFile && p2.isFile)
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

    // ---------------- azu27 第六輪 原則 2：系統確認結果不明，兩份都留 ----------------

    private fun startJournal(): File = tmp.newFolder("journal-" + System.nanoTime()).also { AzuTrashJournal.resetForTest(it) }

    /** 抄進回收桶、記處理中（跟 movePathsInRecycleBin 一樣：記不進去就不算抄好） */
    private fun copyInPending(src: File): AzuTrashBatch.Copied {
        val c = copyIn(src)
        assertTrue(AzuTrashLock.markPending(entry(c.op, c.source, c.trash).copy(size = c.size, modified = c.modified)))
        return c
    }

    private fun settleLikeTheApp(copied: List<AzuTrashBatch.Copied>, watch: org.fossify.commons.helpers.AzuDeleteWatch) =
        AzuTrashBatch.settleAfterDelete(
            copied, HashSet(watch.unknown), { it() },
            sourceExists = { File(it).exists() }, sourceStat = ::stat, trashExists = { File(it).exists() },
            sameBytes = { AzuSameBytes.same(File(it.source), File(it.trash)) }, undo = ::undo,
        )

    /**
     * 必修 1（Codex 第 1 項、Claude 必修 1）：B 的系統刪除確認框還開著，另一個操作送出資料夾授權。
     * 原本 B 的回呼被換掉、收到「沒刪」→ 撤回（刪回收桶那份）→ 使用者接著按允許、原檔也被刪，兩份都沒了。
     * 現在授權只能排隊，B 等到真正的結果：使用者按允許 → 原檔刪掉、回收桶那份完整。
     */
    @Test
    fun deleteDialogOpen_otherRequestArrives_userAllowsLater_binCopySurvives() {
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        startJournal()
        setUpBin()
        val bytes = ByteArray(5000) { (it % 97).toByte() }
        val b = photo("Download/b.jpg", bytes)
        val c = copyInPending(b)
        val watch = org.fossify.commons.helpers.AzuDeleteWatch()
        val owner = Any()
        var settled: Pair<List<String>, List<AzuTrashBatch.After>>? = null
        // azu27 第七輪（原則 2）：系統結果只認編號，所以這裡記下這個要求（斷言不變）
        val deleteAsk = org.fossify.commons.helpers.AzuSystemAsk.submit(owner, org.fossify.commons.helpers.AzuSystemAsk.Kind.DELETE, { ask ->
            org.fossify.commons.helpers.AzuSystemAsk.markSent(ask) // 系統刪除確認框打開了
        }) { answer ->
            if (answer == org.fossify.commons.helpers.AzuSystemAsk.Answer.UNKNOWN) watch.markUnknown(listOf(b.path))
            settled = settleLikeTheApp(listOf(c), watch)
        }
        var safAsked = false
        org.fossify.commons.helpers.AzuSystemAsk.submit(owner, org.fossify.commons.helpers.AzuSystemAsk.Kind.SAF_SDK30, { safAsked = true }) {}
        assertEquals("還沒有結果，不能結算", null, settled)
        assertFalse("授權框不會疊上去", safAsked)
        assertTrue(File(c.trash).isFile)

        // 使用者這時候才按「允許」：系統刪掉原檔，結果送回來
        b.delete()
        assertTrue(org.fossify.commons.helpers.AzuSystemAsk.answer(deleteAsk.id, org.fossify.commons.helpers.AzuSystemAsk.Answer.YES))
        assertEquals(listOf(b.path), settled!!.first)
        assertArrayEquals("回收桶那份完整", bytes, File(c.trash).readBytes())
        assertTrue(undone.isEmpty())
        assertFalse("結算完解除處理中", AzuTrashLock.isPending(c.trash))
        assertTrue("輪到授權了", safAsked)
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        AzuTrashJournal.resetForTest(null)
    }

    /**
     * 畫面在系統確認框開著的時候被關掉（結果收不到）：兩份都留，回收桶那份繼續受保護；
     * 使用者之後才按允許、系統刪了原檔 → 回到畫面時結算：回收桶那份就是正常的回收桶項目。
     */
    @Test
    fun resultLost_thenUserAllows_reconciledAsNormalBinItem() {
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        val dir = startJournal()
        setUpBin()
        val bytes = ByteArray(3000) { (it % 31).toByte() }
        val b = photo("Download/b.jpg", bytes)
        val c = copyInPending(b)
        val watch = org.fossify.commons.helpers.AzuDeleteWatch()
        val owner = Any()
        var outcomes: List<AzuTrashBatch.After>? = null
        org.fossify.commons.helpers.AzuSystemAsk.submit(owner, org.fossify.commons.helpers.AzuSystemAsk.Kind.DELETE, { org.fossify.commons.helpers.AzuSystemAsk.markSent(it) }) { answer ->
            if (answer == org.fossify.commons.helpers.AzuSystemAsk.Answer.UNKNOWN) watch.markUnknown(listOf(b.path))
            outcomes = settleLikeTheApp(listOf(c), watch).second
        }
        org.fossify.commons.helpers.AzuSystemAsk.ownerGone(owner)
        assertEquals(listOf(AzuTrashBatch.After.UNSURE), outcomes)
        assertTrue("原檔還在也不撤回", undone.isEmpty())
        assertArrayEquals(bytes, File(c.trash).readBytes())
        assertTrue("繼續受保護（清空、還原都跳過）", AzuTrashLock.isPending(c.trash))
        assertEquals(AzuTrashJournal.State.UNKNOWN, AzuTrashJournal.get(c.op)?.state)

        // 系統確認框其實還開著，使用者按了允許
        b.delete()
        // 回到畫面（沒有排隊中的系統確認）：照實際狀態結算
        AzuTrashJournal.resetForTest(dir)
        val picked = AzuTrashReconcile.pick(AzuTrashJournal.all(), AzuSafeWrite.processToken)
        assertEquals(1, picked.size)
        val done = AzuTrashReconcile.settle(picked, { it() }, { File(it).exists() }, { File(it).exists() }) { AzuTrashLock.clearPending(it.op) }
        assertTrue("原檔不在了，不算重複", done.duplicates.isEmpty())
        assertArrayEquals("回收桶那份還在", bytes, File(c.trash).readBytes())
        assertFalse(AzuTrashLock.isPending(c.trash))
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        AzuTrashJournal.resetForTest(null)
    }

    @Test
    fun resultLost_userCancelled_reconcileKeepsBothAndReportsTheDuplicate() {
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        startJournal()
        setUpBin()
        val b = photo("Download/b.jpg", byteArrayOf(4, 5, 6))
        val c = copyInPending(b)
        val watch = org.fossify.commons.helpers.AzuDeleteWatch().apply { markUnknown(listOf(b.path)) }
        assertEquals(listOf(AzuTrashBatch.After.UNSURE), settleLikeTheApp(listOf(c), watch).second)
        // 使用者按了取消（或系統確認框根本沒跳出來）：原檔還在
        val done = AzuTrashReconcile.settle(
            AzuTrashReconcile.pick(AzuTrashJournal.all(), AzuSafeWrite.processToken), { it() }, { File(it).exists() }, { File(it).exists() },
        ) { AzuTrashLock.clearPending(it.op) }
        assertEquals("原檔還在：回收桶那份是重複的，告訴使用者", listOf(c.op), done.duplicates.map { it.op })
        assertTrue("兩份都留（結算絕不刪檔）", b.isFile && File(c.trash).isFile)
        assertFalse(AzuTrashLock.isPending(c.trash))
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        AzuTrashJournal.resetForTest(null)
    }

    @Test
    fun killedBetweenCopyAndDelete_nextLaunchReconcilesWithoutDeletingAnything() {
        val dir = startJournal()
        setUpBin()
        val b = photo("DCIM/b.jpg", byteArrayOf(7, 8, 9))
        val c = copyIn(b)
        // 上一個行程記的（抄好了、還在等刪原檔就被砍掉）
        assertTrue(AzuTrashJournal.put(entry(c.op, c.source, c.trash, token = "上一次的行程")))
        // 這個行程自己還在等刪的不碰
        val mine = copyIn(photo("DCIM/m.jpg", byteArrayOf(1)))
        assertTrue(AzuTrashJournal.put(entry(mine.op, mine.source, mine.trash)))
        AzuTrashJournal.resetForTest(dir)
        val picked = AzuTrashReconcile.pick(AzuTrashJournal.all(), AzuSafeWrite.processToken)
        assertEquals(listOf(c.op), picked.map { it.op })
        val done = AzuTrashReconcile.settle(picked, { it() }, { File(it).exists() }, { File(it).exists() }) { AzuTrashLock.clearPending(it.op) }
        assertEquals(1, done.duplicates.size)
        assertTrue(b.isFile && File(c.trash).isFile)
        assertTrue("這個行程還在等的照樣受保護", AzuTrashLock.isPending(mine.trash))
        AzuTrashJournal.resetForTest(null)
    }

    @Test
    fun reconcile_cannotTellWhetherFilesExist_keepsTheRecord() {
        val e = entry("q", "/s.jpg", "/bin/s.jpg", AzuTrashJournal.State.UNKNOWN)
        val removed = ArrayList<String>()
        val done = AzuTrashReconcile.settle(listOf(e), { it() }, { throw SecurityException("沒權限") }, { true }) { removed.add(it.op) }
        assertTrue("看不出來就留著，下次再看", removed.isEmpty())
        assertTrue(done.settled.isEmpty())
    }

    /** 原則 3：刪前最後一刻核對（比完之後原檔被換掉也抓得到） */
    @Test
    fun stillSameBeforeDelete_catchesChangesRightBeforeTheDelete() {
        startJournal()
        setUpBin()
        val a = photo("DCIM/a.jpg", ByteArray(1000) { 3 })
        val c = copyInPending(a)
        val same = { x: AzuTrashBatch.Copied -> AzuSameBytes.same(File(x.source), File(x.trash)) }
        assertTrue(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, same))
        // 回收桶那份一樣大但內容壞了
        File(c.trash).writeBytes(ByteArray(1000) { 4 })
        assertFalse(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, same))
        File(c.trash).writeBytes(ByteArray(1000) { 3 })
        // 比對的時候原檔被別的程式換掉（修改時間變了）
        val changing = { x: AzuTrashBatch.Copied -> a.setLastModified(1_700_000_999_000L); same(x) }
        assertFalse(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, changing))
        // 已經不歸這一次管
        a.setLastModified(c.modified)
        AzuTrashLock.clearPending(c.op)
        assertFalse(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, same))
        AzuTrashJournal.resetForTest(null)
    }

    @Test
    fun summary_separatesUndoneBothKeptAndUnsure() {
        val copied = (1..4).map { AzuTrashBatch.Copied("/$it.jpg", "/bin/$it.jpg", 1, 1, "$it") }
        val s = AzuTrashBatch.summary(
            AzuTrashBatch.Result(copied, 0, 0, 0, busy = 1),
            listOf(AzuTrashBatch.After.GONE, AzuTrashBatch.After.UNDO, AzuTrashBatch.After.KEEP_BOTH, AzuTrashBatch.After.UNSURE),
        )
        assertEquals(1, s.gone)
        assertEquals("只剩原處那張", 1, s.undone)
        assertEquals("兩份都留", 1, s.bothKept)
        assertEquals("結果不明", 1, s.unsure)
        assertEquals(1, s.busy)
        assertEquals("丟了的＋留下的＝這次選的", 5, s.gone + s.kept)
    }

    @Test
    fun undoThatCannotRemoveTheBinCopy_isCountedAsBothKept() {
        startJournal()
        setUpBin()
        val a = photo("DCIM/a.jpg", byteArrayOf(1, 1))
        val c = copyInPending(a)
        val (gone, outcomes) = AzuTrashBatch.settleAfterDelete(
            listOf(c), emptySet(), { it() }, { File(it).exists() }, ::stat, { File(it).exists() },
            { AzuSameBytes.same(File(it.source), File(it.trash)) },
        ) { throw java.io.IOException("回收桶那份刪不掉") }
        assertTrue(gone.isEmpty())
        assertEquals("提示要說兩份都留著（Codex 第 16 項）", listOf(AzuTrashBatch.After.KEEP_BOTH), outcomes)
        assertTrue(a.isFile && File(c.trash).isFile)
        AzuTrashJournal.resetForTest(null)
    }
}
