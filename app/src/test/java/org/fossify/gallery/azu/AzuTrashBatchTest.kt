package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuDeletePlan
import org.fossify.commons.helpers.AzuDeleteWatch
import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    /** 這個檔現在的內容雜湊（不在、讀不到是 null） */
    private fun sha(f: File): String? = AzuHash.sha256({ f.inputStream() })

    /** 測試用的「原檔在不在」：暫存資料夾一定看得到，所以只有在、不在兩種 */
    private fun presence(path: String) =
        if (File(path).exists()) AzuTrashBatch.Presence.PRESENT else AzuTrashBatch.Presence.ABSENT

    /** 模擬「抄進回收桶、驗證過」的那一步（azu27 第七輪：抄的時候記下內容雜湊） */
    private fun copyIn(src: File): AzuTrashBatch.Copied {
        val t = trashOf(src)
        t.parentFile!!.mkdirs()
        src.copyTo(t)
        t.setLastModified(src.lastModified())
        return AzuTrashBatch.Copied(src.path, t.path, src.length(), src.lastModified(), AzuTrashBatch.newOp(), AzuHash.sha256(src.readBytes()))
    }

    private val undone = ArrayList<String>()
    private val doneList = ArrayList<String>()

    /** 跟 App 一樣的結算：原檔在不在、大小時間、兩份的內容雜湊都等於記下的才撤回（撤回＝刪掉回收桶那份） */
    private fun look(c: AzuTrashBatch.Copied) = AzuTrashBatch.after(
        c, presence(c.source), stat(c.source), File(c.trash).exists(), unknown = false,
        sourceSha = { sha(File(c.source)) }, trashSha = { sha(File(c.trash)) },
    )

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
        val c = AzuTrashBatch.Copied("/s.jpg", "/t.jpg", 10, 500, "op", "s")
        val same = AzuTrashBatch.Stat(10, 500)
        assertTrue(AzuTrashBatch.readyToDelete(c, same, same))
        assertFalse("原檔不在", AzuTrashBatch.readyToDelete(c, null, same))
        assertFalse("原檔大小變了", AzuTrashBatch.readyToDelete(c, AzuTrashBatch.Stat(11, 500), same))
        assertFalse("原檔修改時間變了", AzuTrashBatch.readyToDelete(c, AzuTrashBatch.Stat(10, 501), same))
        assertFalse("回收桶那份不在", AzuTrashBatch.readyToDelete(c, same, null))
        assertFalse("回收桶那份不完整", AzuTrashBatch.readyToDelete(c, same, AzuTrashBatch.Stat(9, 500)))
    }

    /**
     * azu27 第七輪換成更嚴的（原則 1）：原本「看的時候出錯」那一張也照樣解除處理中（三張都進 done）。
     * 可是出錯＝不知道現在是什麼狀態——它的系統請求萬一還沒結束，回收桶那份就沒人保護了。
     * 現在：看不出來的那一張不解除（進 unsure，繼續受保護、之後照實際狀態結算）；撤回出錯、正常結束的照舊解除。
     * 其他的斷言（每張都在鎖裡結算、出錯的不算丟進去了）原樣保留。
     */
    @Test
    fun settle_errorsStillFinishEveryItemInsideTheLock() {
        val a = AzuTrashBatch.Copied("/a.jpg", "/bin/a.jpg", 1, 1, "1", "s")
        val b = AzuTrashBatch.Copied("/b.jpg", "/bin/b.jpg", 1, 1, "2", "s")
        val c = AzuTrashBatch.Copied("/c.jpg", "/bin/c.jpg", 1, 1, "3", "s")
        var inside = false
        var locks = 0
        val done = ArrayList<String>()
        val unsure = ArrayList<String>()
        val outcomes = ArrayList<AzuTrashBatch.After>()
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
            unsure = { assertTrue(inside); unsure.add(it.trash) },
            outcome = { _, o -> outcomes.add(o) },
        )
        assertEquals("看不出來的、撤回出錯的都不算丟進去了", listOf("/c.jpg"), gone)
        assertEquals("每張都在鎖裡結算", 3, locks)
        assertEquals("看不出來的那一張繼續受保護，不解除處理中", listOf("/bin/a.jpg"), unsure)
        assertEquals("撤回出錯、正常結束的解除處理中", listOf("/bin/b.jpg", "/bin/c.jpg"), done)
        assertEquals(listOf(AzuTrashBatch.After.UNSURE, AzuTrashBatch.After.KEEP_BOTH, AzuTrashBatch.After.GONE), outcomes)
    }

    @Test
    fun summary_numbersAddUp() {
        val copied = (1..3).map { AzuTrashBatch.Copied("/$it.jpg", "/bin/$it.jpg", 1, 1, "$it", "s") }
        val s = AzuTrashBatch.summary(AzuTrashBatch.Result(copied, unknownTaken = 2, keepFailed = 1, failed = 1), gone = 2)
        assertEquals(2, s.gone)
        assertEquals(1, s.notDeleted)
        assertEquals(5, s.kept)
        assertEquals("丟了的＋留下的＝這次選的", 7, s.gone + s.kept)
    }

    /**
     * azu27 第七輪（Codex 第 23 項）：編號改成 UUID（原本是「時間＋這個行程裡的流水號」，App 重開後同一毫秒會撞號）。
     * 原本的兩個斷言留著，多驗：處理中紀錄收得下這種編號（當檔名、當欄位都可以）。
     */
    @Test
    fun newOp_isDifferentEveryTime() {
        val ops = (1..1000).map { AzuTrashBatch.newOp() }
        assertEquals(1000, ops.toSet().size)
        assertTrue(ops.none { '|' in it })
        val dir = tmp.newFolder("journal-op")
        AzuTrashJournal.resetForTest(dir)
        assertTrue(AzuTrashJournal.put(entry(ops[0], "/a.jpg", "/bin/a.jpg")))
        AzuTrashJournal.resetForTest(dir)
        assertEquals("重開之後照編號讀得回來", "/a.jpg", AzuTrashJournal.get(ops[0])?.source)
        AzuTrashJournal.resetForTest(null)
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
        // azu27 第十輪（Codex 抽查 (c)）：現在記的紀錄多一段版本記號（原本是 "v:5"）；編號照舊不記
        assertEquals("v:5|r:2", AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Value(5L), null, "a|b")))
    }

    // ---------------- Codex 第 3 項：處理中的那幾份（azu27 第六輪：記在檔案裡、不會逾時） ----------------

    private fun entry(
        op: String, source: String, trash: String, state: AzuTrashJournal.State = AzuTrashJournal.State.WAITING,
        token: String = AzuSafeWrite.processToken, sha: String = "",
    ) = AzuTrashJournal.Entry(op, source, trash, 3, 1_700_000_000_000L, state, token, 0L, sha)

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

    /**
     * azu27 第七輪換成更嚴的（Codex 第 21 項；第八節 P0「正式 pending 紀錄損壞 → 不失去尚待確認的保護」）：
     * 原本叫 journal_encodesOddPathsAndIgnoresHalfWrittenRecords，斷言「讀不懂的正式紀錄（z.rec）被當成沒有」——
     * 那正是問題：那一筆保護的回收桶副本就沒人保護了。現在：
     * - 怪路徑照樣讀得回來、寫到一半的 .part 照樣不算（原樣保留）；
     * - 讀不懂的正式紀錄不能當成沒有：整個回收桶都算受保護，清空也不能說全部清掉了；
     * - 確定是上一次開機留下的（重新開過機）才移到旁邊（.bad，留著不刪），保護才解除。
     */
    @Test
    fun journal_encodesOddPaths_dropsHalfWritten_butABrokenRecordProtectsTheWholeBin() {
        val dir = tmp.newFolder("journal2")
        val binRoot = tmp.newFolder("files2")
        AzuTrashJournal.resetForTest(dir, binRoot, bootCount = 7)
        val odd = "/storage/emulated/0/DCIM/a\\b\nc 照片.jpg"
        val oddTrash = File(binRoot, "storage/emulated/0/DCIM/odd.jpg").path
        assertTrue(AzuTrashJournal.put(entry("x", odd, oddTrash)))
        // 寫到一半被砍掉的紀錄（.part）、讀不懂的正式紀錄
        File(dir, "y.rec.part").writeText("半份")
        File(dir, "z~7.rec").writeText("壞掉")
        AzuTrashJournal.resetForTest(dir, binRoot, bootCount = 7)
        assertEquals(odd, AzuTrashJournal.get("x")?.source)
        assertEquals(1, AzuTrashJournal.count())
        assertFalse("沒寫完的紀錄不算", File(dir, "y.rec.part").exists())
        assertEquals("讀不懂的正式紀錄不能當成沒有", 1, AzuTrashJournal.brokenCount())
        assertTrue("留著不刪", File(dir, "z~7.rec").isFile)
        val other = File(binRoot, "storage/emulated/0/DCIM/other.jpg").path
        assertTrue("不知道它保護哪一份：回收桶裡每一份都算受保護", AzuTrashLock.isPending(other))
        assertTrue(AzuTrashLock.blocksRestore(other))
        assertFalse("回收桶外面的路徑不歸這裡管", AzuTrashLock.isPending(File(tmp.root, "DCIM/elsewhere.jpg").path))
        assertEquals("清空不能說全部清掉了", 2, AzuTrashLock.pendingCount())
        assertFalse(AzuTrashAdopt.canClearAll(emptyList(), AzuTrashLock.pendingCount(), emptyList()))
        // 同一次開機再開幾次 App 都一樣
        AzuTrashJournal.resetForTest(dir, binRoot, bootCount = 7)
        assertEquals(1, AzuTrashJournal.brokenCount())
        // 重新開過機：那一筆確定是上一次開機留下的，移到旁邊（留著不刪），保護解除
        AzuTrashJournal.resetForTest(dir, binRoot, bootCount = 8)
        assertEquals(0, AzuTrashJournal.brokenCount())
        assertTrue(File(dir, "z~7.rec.bad").isFile)
        assertFalse(AzuTrashLock.isPending(other))
        assertTrue("讀得懂的那一筆照樣在", AzuTrashLock.isPending(oddTrash))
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
        assertTrue(AzuTrashLock.markPending(entry(c.op, c.source, c.trash, sha = c.sha).copy(size = c.size, modified = c.modified)))
        return c
    }

    private fun settleLikeTheApp(copied: List<AzuTrashBatch.Copied>, watch: org.fossify.commons.helpers.AzuDeleteWatch) =
        AzuTrashBatch.settleAfterDelete(
            copied, HashSet(watch.unknown), { it() },
            source = { presence(it.source) }, sourceStat = ::stat, trashExists = { File(it).exists() },
            sourceSha = { sha(File(it.source)) }, trashSha = { sha(File(it.trash)) }, undo = ::undo,
        )

    /** 結算時看的東西：系統畫面還在不在預設「看不出來」（＝可能還開著） */
    private fun world(
        bootNow: Int = 5,
        elapsedNow: Long = 3_600_000L,
        probe: (Int) -> AzuTrashReconcile.TaskProbe = { AzuTrashReconcile.TaskProbe.UNKNOWN },
        source: (AzuTrashJournal.Entry) -> AzuTrashBatch.Presence = { presence(it.source) },
    ) = AzuTrashReconcile.World(
        bootNow, elapsedNow, probe, source, ::stat, { File(it).exists() },
        { sha(File(it.source)) }, { sha(File(it.trash)) }, { AzuSameBytes.same(File(it.source), File(it.trash)) },
    )

    private val forgotten = ArrayList<String>()

    /** App 回到畫面、晚到的結果進來時跑的結算（同一個函式；只有「外面的狀態」換成測試的） */
    private fun reconcile(w: AzuTrashReconcile.World): AzuTrashReconcile.Done = AzuTrashReconcile.settleNow(w) { forgotten.add(it.source) }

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
     * 畫面在系統確認框開著的時候被關掉（結果收不到）：兩份都留，回收桶那份繼續受保護。
     *
     * azu27 第七輪換成更嚴的（原則 1；Codex 第 1 項、Claude 建議 1；第八節 P0 第一項「結果不明，先結算、再清空、最後允許」）：
     * 原本這裡是「使用者按了允許 → 回到畫面就照實際狀態結算」，測不到真正出事的順序。現在照出事的順序走：
     * 1. 送出、畫面關掉 → 結果不明；
     * 2. 另一個畫面回到前面、結算跑了（系統確認框其實還開著）→ **不能解除保護、不能說多出一份**；
     * 3. 這時清空回收桶 → 那一份被跳過；
     * 4. 使用者這時才按允許、系統刪了原檔，那個編號晚到的結果進來 → 才結算成正常的回收桶項目，內容完整。
     */
    @Test
    fun resultLost_thenUserAllows_reconciledAsNormalBinItem() {
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        AzuTrashReconcile.resetForTest()
        setUpBin()
        val dir = tmp.newFolder("journal-p0")
        AzuTrashJournal.resetForTest(dir, bin, bootCount = 5)
        val bytes = ByteArray(3000) { (it % 31).toByte() }
        val b = photo("storage/emulated/0/Download/b.jpg", bytes)
        val c = copyInPending(b)
        // 回收桶裡另外有一張早就丟進來的普通項目
        val old = File(bin, "storage/emulated/0/Download/old.jpg").apply { writeBytes(byteArrayOf(8, 8)) }
        val watch = org.fossify.commons.helpers.AzuDeleteWatch()
        val owner = Any()
        var outcomes: List<AzuTrashBatch.After>? = null
        var late: Pair<Int, org.fossify.commons.helpers.AzuSystemAsk.Answer>? = null
        // App.kt 接的就是這個：晚到的結果照編號記帳
        org.fossify.commons.helpers.AzuSystemAsk.onLate = { id, answer ->
            late = id to answer
            AzuTrashReconcile.noteLate(id, answer)
        }
        val ask = org.fossify.commons.helpers.AzuSystemAsk.submit(owner, org.fossify.commons.helpers.AzuSystemAsk.Kind.DELETE, { ask ->
            // 送出前：這個系統請求管哪幾張，先記到檔案
            assertTrue(AzuTrashJournal.openRequest(ask.id, boot = 5, task = 12, ops = listOf(c.op)))
            org.fossify.commons.helpers.AzuSystemAsk.markSent(ask)
        }) { answer ->
            if (answer == org.fossify.commons.helpers.AzuSystemAsk.Answer.UNKNOWN) watch.markUnknown(listOf(b.path))
            outcomes = settleLikeTheApp(listOf(c), watch).second
            AzuTrashLock.flowEnded(listOf(c.op))
        }
        // 1. 系統確認框開著的時候，送出的畫面被關掉：結果收不到
        org.fossify.commons.helpers.AzuSystemAsk.ownerGone(owner)
        assertEquals(listOf(AzuTrashBatch.After.UNSURE), outcomes)
        assertTrue("原檔還在也不撤回", undone.isEmpty())
        assertArrayEquals(bytes, File(c.trash).readBytes())
        assertTrue("繼續受保護（清空、還原都跳過）", AzuTrashLock.isPending(c.trash))
        assertTrue(AzuTrashLock.blocksRestore(c.trash))
        assertEquals(AzuTrashJournal.State.UNKNOWN, AzuTrashJournal.get(c.op)?.state)
        assertTrue("App 的隊伍已經空了——這不能當成請求結束的證據", org.fossify.commons.helpers.AzuSystemAsk.isIdle())

        // 2. 另一個畫面回到前面：結算跑了，可是系統確認框還開著（那個工作裡還有系統畫面）
        val early = reconcile(world())
        assertTrue("不能說多出一份", early.duplicates.isEmpty())
        assertTrue("一筆都不能結算", early.settled.isEmpty() && early.damaged.isEmpty())
        assertEquals(listOf(c.op), early.waiting.map { it.op })
        assertTrue("保護不能解除", AzuTrashLock.isPending(c.trash))
        // App 被砍掉再開（同一次開機）也一樣：不能因為「上一個行程的事」就結算
        AzuTrashLock.resetForTest()
        AzuTrashReconcile.resetForTest()
        AzuTrashJournal.resetForTest(dir, bin, bootCount = 5)
        val afterRestart = reconcile(world())
        assertTrue(afterRestart.settled.isEmpty() && afterRestart.duplicates.isEmpty())
        assertTrue(AzuTrashLock.isPending(c.trash))

        // 3. 這時清空回收桶：那一份被跳過（別的照清），而且不能回報「清空了」
        val skipped = ArrayList<File>()
        val left = AzuTrashAdopt.emptyBin(bin, AzuTrashAdopt.roots(emptyList()), skip = { AzuTrashLock.isPending(it.path) }, skipped = skipped)
        assertFalse("普通項目照常清掉", old.exists())
        assertEquals(listOf(File(c.trash).path), skipped.map { it.path })
        assertArrayEquals("清空碰不到它", bytes, File(c.trash).readBytes())
        val cleared = AzuTrashAdopt.canClearAll(left, AzuTrashLock.pendingCount(), emptyList())
        assertFalse(cleared)
        assertTrue(AzuTrashAdopt.leftAfterEmpty(cleared, left.size + skipped.size) > 0)

        // 4. 使用者這時才按「允許」：系統刪掉原檔，那個編號晚到的結果進來
        b.delete()
        assertFalse("那個要求早就結束了，不會再叫它的回呼", org.fossify.commons.helpers.AzuSystemAsk.result(Any(), ask.id, org.fossify.commons.helpers.AzuSystemAsk.Answer.YES))
        assertEquals(ask.id to org.fossify.commons.helpers.AzuSystemAsk.Answer.YES, late)
        assertNull("照編號把那個請求收掉了", AzuTrashJournal.requestOf(c.op))
        val done = reconcile(world())
        assertEquals("原檔不在了、回收桶那份的雜湊對得上：正常的回收桶項目", listOf(c.op), done.normal.map { it.op })
        assertTrue("原檔不在了，不算重複", done.duplicates.isEmpty())
        assertArrayEquals("回收桶那份完整", bytes, File(c.trash).readBytes())
        assertFalse(AzuTrashLock.isPending(c.trash))
        assertFalse("可以還原了", AzuTrashLock.blocksRestore(c.trash))
        assertEquals("原檔確定不在了才清 App 日期表那筆", listOf(b.path), forgotten)
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        AzuTrashJournal.resetForTest(null)
    }

    /**
     * azu27 第七輪換成更嚴的（原則 1）：原本結果不明之後馬上結算、看到兩份都在就報「多出一份」。
     * 現在：請求可能還沒結束的時候不能報；晚到的結果是「取消」（請求確定結束）、原檔還在、兩份雜湊都等於記下的，才報。
     */
    @Test
    fun resultLost_userCancelled_reconcileKeepsBothAndReportsTheDuplicate() {
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        AzuTrashReconcile.resetForTest()
        startJournal()
        setUpBin()
        val b = photo("Download/b.jpg", byteArrayOf(4, 5, 6))
        val c = copyInPending(b)
        assertTrue(AzuTrashJournal.openRequest(77, boot = 5, task = 12, ops = listOf(c.op)))
        val watch = org.fossify.commons.helpers.AzuDeleteWatch().apply { markUnknown(listOf(b.path)) }
        assertEquals(listOf(AzuTrashBatch.After.UNSURE), settleLikeTheApp(listOf(c), watch).second)
        AzuTrashLock.flowEnded(listOf(c.op))
        // 系統確認框還開著：兩份都在，但不能報「多出一份」
        val early = reconcile(world())
        assertTrue(early.duplicates.isEmpty() && early.settled.isEmpty())
        assertTrue(AzuTrashLock.isPending(c.trash))
        // 「結果不明」不是結果：請求照樣掛著
        assertFalse(AzuTrashReconcile.noteLate(77, org.fossify.commons.helpers.AzuSystemAsk.Answer.UNKNOWN))
        assertTrue(reconcile(world()).settled.isEmpty())
        // 使用者按了取消：晚到的結果進來，請求確定結束
        assertTrue(AzuTrashReconcile.noteLate(77, org.fossify.commons.helpers.AzuSystemAsk.Answer.NO))
        val done = reconcile(world())
        assertEquals("原檔還在、內容一樣、請求結束了：回收桶那份是重複的，告訴使用者", listOf(c.op), done.duplicates.map { it.op })
        assertTrue("兩份都留（結算絕不刪檔）", b.isFile && File(c.trash).isFile)
        assertFalse(AzuTrashLock.isPending(c.trash))
        assertTrue("原檔還在：App 日期表那筆不清", forgotten.isEmpty())
        org.fossify.commons.helpers.AzuSystemAsk.resetForTest()
        AzuTrashJournal.resetForTest(null)
    }

    /**
     * azu27 第七輪：這個行程自己「流程還在跑」的不碰，改成看流程名單（原本看紀錄是哪個行程寫的＋狀態）；
     * 別的行程留下、沒送過系統請求的那一筆照樣馬上結算（原本的斷言都留著）。
     */
    @Test
    fun killedBetweenCopyAndDelete_nextLaunchReconcilesWithoutDeletingAnything() {
        val dir = startJournal()
        setUpBin()
        val b = photo("DCIM/b.jpg", byteArrayOf(7, 8, 9))
        val c = copyIn(b)
        // 上一個行程記的（抄好了、還在等刪原檔就被砍掉；系統刪除確認還沒送出）
        assertTrue(AzuTrashJournal.put(entry(c.op, c.source, c.trash, token = "上一次的行程", sha = c.sha)))
        // 這個行程自己還在等刪的不碰
        val mine = copyInPending(photo("DCIM/m.jpg", byteArrayOf(1)))
        AzuTrashReconcile.resetForTest()
        AzuTrashJournal.resetForTest(dir)
        val picked = AzuTrashReconcile.pick(AzuTrashJournal.all(), AzuSafeWrite.processToken) { AzuTrashLock.isFlying(it) }
        assertEquals(listOf(c.op), picked.map { it.op })
        val done = reconcile(world())
        assertEquals(listOf(c.op), done.duplicates.map { it.op })
        assertEquals("自己還在跑的那一筆連看都不看", 0, done.waiting.size)
        assertTrue(b.isFile && File(c.trash).isFile)
        assertTrue("這個行程還在等的照樣受保護", AzuTrashLock.isPending(mine.trash))
        AzuTrashLock.resetForTest()
        AzuTrashJournal.resetForTest(null)
    }

    /**
     * azu27 第七輪換成更嚴的（Codex 第 22 項）：原本只有「查的時候丟例外」才留著；查得到答案、但答案是「看不出來」
     * （記憶卡拔了、沒有完整的讀取權）的時候，也不能結算。丟例外的照舊留著。
     */
    @Test
    fun reconcile_cannotTellWhetherFilesExist_keepsTheRecord() {
        AzuTrashReconcile.resetForTest()
        startJournal()
        setUpBin()
        val a = photo("DCIM/s.jpg", byteArrayOf(1, 2, 3))
        val c = copyIn(a)
        assertTrue(AzuTrashJournal.put(entry(c.op, c.source, c.trash, AzuTrashJournal.State.UNKNOWN, token = "上一次的行程", sha = c.sha)))
        // 原檔現在「看不到」（例如記憶卡被拔掉），不代表不在了
        a.delete()
        val threw = reconcile(world(source = { throw SecurityException("沒權限") }))
        assertTrue("看不出來就留著，下次再看", threw.settled.isEmpty() && threw.damaged.isEmpty())
        val unsure = reconcile(world(source = { AzuTrashBatch.Presence.UNKNOWN }))
        assertTrue(unsure.settled.isEmpty() && unsure.damaged.isEmpty())
        assertEquals(listOf(c.op), unsure.waiting.map { it.op })
        assertTrue(AzuTrashLock.isPending(c.trash))
        assertTrue("原檔沒確定不在：App 日期表那筆不清", forgotten.isEmpty())
        // 確定不在了才結算
        assertEquals(listOf(c.op), reconcile(world()).normal.map { it.op })
        AzuTrashJournal.resetForTest(null)
    }

    /**
     * 原則 3：刪前最後一刻核對（比完之後原檔被換掉也抓得到）。
     * azu27 第七輪：改比內容雜湊（原本兩份逐位元組比）。原本的四種情況都留著，多一種：
     * 原檔被換成「一樣大、修改時間也被改回去」的另一張——只看大小和時間抓不到，雜湊抓得到。
     */
    @Test
    fun stillSameBeforeDelete_catchesChangesRightBeforeTheDelete() {
        startJournal()
        setUpBin()
        val a = photo("DCIM/a.jpg", ByteArray(1000) { 3 })
        val c = copyInPending(a)
        val src = { x: AzuTrashBatch.Copied -> sha(File(x.source)) }
        val bin = { x: AzuTrashBatch.Copied -> sha(File(x.trash)) }
        assertTrue(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, src, bin))
        // 回收桶那份一樣大但內容壞了
        File(c.trash).writeBytes(ByteArray(1000) { 4 })
        assertFalse(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, src, bin))
        File(c.trash).writeBytes(ByteArray(1000) { 3 })
        assertTrue(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, src, bin))
        // 原檔被換成一樣大的另一張，修改時間也改回去了
        a.writeBytes(ByteArray(1000) { 5 })
        a.setLastModified(c.modified)
        assertEquals("大小、修改時間看起來都沒變", AzuTrashBatch.Stat(c.size, c.modified), stat(a.path))
        assertFalse("內容不一樣就不能刪", AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, src, bin))
        a.writeBytes(ByteArray(1000) { 3 })
        a.setLastModified(c.modified)
        assertTrue(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, src, bin))
        // 比對的時候原檔被別的程式換掉（修改時間變了）
        val changing = { x: AzuTrashBatch.Copied -> a.setLastModified(1_700_000_999_000L); src(x) }
        assertFalse(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, changing, bin))
        // 雜湊算不出來（讀不到）
        a.setLastModified(c.modified)
        assertFalse(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, { null }, bin))
        assertFalse(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, src, { null }))
        // 已經不歸這一次管
        AzuTrashLock.clearPending(c.op)
        assertFalse(AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, src, bin))
        AzuTrashJournal.resetForTest(null)
    }

    /**
     * azu27 第七輪（原則 3；Codex 第 4 項，Claude 建議 4）：一批很多大檔丟回收桶、要送系統確認的時候，
     * 第 1 張核對完（兩份各算一次雜湊）到真的送出，中間還要核對後面每一張，可能隔好幾分鐘。
     * 照真的程式的送出前計畫跑（azuDeleteSDK30Paths：[AzuDeletePlan]；azuTrashPaths 給的核對和最後一眼）：
     * 核對的時候都還對、送出前的最後一眼發現變了的，不送給系統（原檔留著）。
     */
    @Test
    fun bigBatch_changedWhileLaterPhotosWereStillBeingVerified_isNotSentToTheSystem() {
        startJournal()
        setUpBin()
        val files = (1..5).map { photo("DCIM/azu27g_$it.jpg", ByteArray(1000 + it) { 3 }) }
        val copied = files.map { copyInPending(it) }
        val bySource = copied.associateBy { it.source }
        val src = { x: AzuTrashBatch.Copied -> sha(File(x.source)) }
        val bin = { x: AzuTrashBatch.Copied -> sha(File(x.trash)) }
        val edited = ByteArray(2000) { 9 }
        // 同 azuTrashPaths 建的 watch（核對：stillSameBeforeDelete；最後一眼：readyToDelete＋還歸這一次管）
        val watch = AzuDeleteWatch(
            check = check@{ path ->
                val c = bySource[path] ?: return@check false
                val ok = AzuTrashBatch.stillSameBeforeDelete(c, ::stat, ::stat, src, bin)
                if (path == copied[4].source) {
                    // 正在核對最後一張的時候：
                    files[0].writeBytes(edited) // 第 1 張的原檔被別的 App 改了
                    File(copied[1].trash).writeBytes(ByteArray(10) { 3 }) // 第 2 張回收桶那份被截短
                    assertTrue(File(copied[2].trash).delete()) // 第 3 張回收桶那份不見了
                    AzuTrashLock.clearPending(copied[3].op) // 第 4 張已經不歸這一次管（被別的動作結算掉）
                }
                ok
            },
            glance = glance@{ path ->
                val c = bySource[path] ?: return@glance false
                AzuTrashBatch.readyToDelete(c, stat(c.source), stat(c.trash)) && AzuTrashLock.owns(c.op, c.trash)
            },
        )
        // 同 azuDeleteSDK30Paths 的送出前計畫
        // azu27 第八輪（Codex 第 2 項）：核對完會再查一次媒體庫編號（只查剩下要送的），所以假的媒體庫要像真的一樣——
        // 同一個檔每次查到的編號都一樣。原本照「這次查的清單裡排第幾個」給編號，第二次只查一張就變成 1，真的媒體庫不會這樣。
        // 原本的斷言一個都沒改，另外多釘一條：第二次只查剩下要送的那一張
        val idOf = copied.map { it.source }.withIndex().associate { it.value to (it.index + 1L) }
        val asked = ArrayList<List<String>>()
        val plan = AzuDeletePlan.plan(
            copied.map { it.source },
            pathOf = { it },
            ids = { paths ->
                asked.add(paths)
                paths.associateWith { idOf.getValue(it) }
            },
            verify = { watch.passes(it) },
            glance = { watch.glances(it) },
        )
        assertEquals("核對時五張都還對；送出前變了的四張不送", listOf(copied[4].source to 5L), plan)
        assertEquals("編號查兩次：一開始整批，核對完只查剩下要送的那一張", listOf(copied.map { it.source }, listOf(copied[4].source)), asked)
        assertEquals(copied.take(4).map { it.source }.toSet(), watch.skipped.toSet())
        // 沒送的原檔都還在（第 1 張是改過的新內容）；回收桶那份還在的也沒有被動到
        assertArrayEquals(edited, files[0].readBytes())
        (1..3).forEach { assertTrue(files[it].isFile) }
        assertTrue(File(copied[3].trash).isFile)
        // 對照：沒有最後一眼的話（第六輪的做法），這四張會照核對時的結果送出去
        assertFalse(AzuTrashBatch.readyToDelete(copied[0], stat(copied[0].source), stat(copied[0].trash)))
        AzuTrashJournal.resetForTest(null)
        // 真的程式給的就是這兩個檢查
        val roots = listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
        val act = File(roots.first { it.isDirectory }, "org/fossify/gallery/extensions/Activity.kt").readText().replace("\r\n", "\n")
        val trash = act.substringAfter("val watch = org.fossify.commons.helpers.AzuDeleteWatch(\n            check = check@{ path ->").substringBefore("\n        )\n")
        assertTrue(trash.contains("org.fossify.gallery.azu.AzuTrashBatch.stillSameBeforeDelete(c, sourceStat, trashStat, sourceSha, trashSha)"))
        val glance = trash.substringAfter("glance = glance@{ path ->")
        assertTrue(glance.contains("val c = readyBySource[path] ?: return@glance false"))
        assertTrue(glance.contains("org.fossify.gallery.azu.AzuTrashBatch.readyToDelete(c, sourceStat(c.source), trashStat(c.trash)) &&\n                    org.fossify.gallery.azu.AzuTrashLock.owns(c.op, c.trash)"))
    }

    @Test
    fun summary_separatesUndoneBothKeptAndUnsure() {
        val copied = (1..5).map { AzuTrashBatch.Copied("/$it.jpg", "/bin/$it.jpg", 1, 1, "$it", "s") }
        val s = AzuTrashBatch.summary(
            AzuTrashBatch.Result(copied, 0, 0, 0, busy = 1),
            listOf(
                AzuTrashBatch.After.GONE, AzuTrashBatch.After.UNDO, AzuTrashBatch.After.KEEP_BOTH, AzuTrashBatch.After.UNSURE,
                // azu27 第七輪：原檔不在了、回收桶那份對不上——原處已經沒有這張（算丟了的），另外提示
                AzuTrashBatch.After.DAMAGED,
            ),
        )
        assertEquals(2, s.gone)
        assertEquals("回收桶那份對不上的另外數", 1, s.damaged)
        assertEquals("只剩原處那張", 1, s.undone)
        assertEquals("兩份都留", 1, s.bothKept)
        assertEquals("結果不明", 1, s.unsure)
        assertEquals(1, s.busy)
        assertEquals("丟了的＋留下的＝這次選的", 6, s.gone + s.kept)
    }

    @Test
    fun undoThatCannotRemoveTheBinCopy_isCountedAsBothKept() {
        startJournal()
        setUpBin()
        val a = photo("DCIM/a.jpg", byteArrayOf(1, 1))
        val c = copyInPending(a)
        val (gone, outcomes) = AzuTrashBatch.settleAfterDelete(
            listOf(c), emptySet(), { it() }, { presence(it.source) }, ::stat, { File(it).exists() },
            { sha(File(it.source)) }, { sha(File(it.trash)) },
            undo = { throw java.io.IOException("回收桶那份刪不掉") },
        )
        assertTrue(gone.isEmpty())
        assertEquals("提示要說兩份都留著（Codex 第 16 項）", listOf(AzuTrashBatch.After.KEEP_BOTH), outcomes)
        assertTrue(a.isFile && File(c.trash).isFile)
        AzuTrashJournal.resetForTest(null)
    }

    // ---------------- azu27 第八輪（Claude 小 7、Codex 第 26 項）：大檔——原檔的雜湊在回收桶的鎖外面算、少讀幾次 ----------------

    /** 跟 azuTrashPaths 一樣的結算，用真的回收桶鎖；[reads]／[trashReads] 記下每次整份讀檔的那一刻是不是拿著鎖 */
    private fun settleWithRealLock(
        copied: List<AzuTrashBatch.Copied>,
        reads: MutableList<Boolean>,
        unknown: Set<String> = emptySet(),
        clock: () -> Long = { 0L },
        beforeLock: () -> Unit = {},
        trashReads: MutableList<Boolean>? = null,
    ) = AzuTrashBatch.settleAfterDelete(
        copied, unknown,
        inLock = { block ->
            beforeLock()
            AzuTrashLock.withLock(block)
        },
        source = { presence(it.source) }, sourceStat = ::stat, trashExists = { File(it).exists() },
        sourceSha = { c ->
            reads.add(AzuTrashLock.heldByCurrentThread())
            sha(File(c.source))
        },
        trashSha = { c ->
            trashReads?.add(AzuTrashLock.heldByCurrentThread())
            sha(File(c.trash))
        },
        undo = ::undo,
        clock = clock,
    )

    /**
     * 系統刪除確認按了取消（原檔還在）：要撤回，得整份讀原檔確認它還是抄的那一份。
     * 原本拿著回收桶的鎖讀——幾 GB 的影片要讀很久，這段時間還原、清空、自動清理、別的丟入全部卡住。
     * 現在在鎖外面讀，而且只讀一次。
     */
    @Test
    fun cancelledDelete_theOriginalIsHashedOutsideTheBinLock_once() {
        startJournal()
        setUpBin()
        val a = photo("DCIM/a.jpg", ByteArray(5000) { 7 })
        val c = copyInPending(a)
        val reads = ArrayList<Boolean>()
        val (gone, outcomes) = settleWithRealLock(listOf(c), reads)
        assertEquals(listOf(AzuTrashBatch.After.UNDO), outcomes)
        assertTrue(gone.isEmpty())
        assertEquals("原檔只讀一次，而且那時沒有拿著回收桶的鎖", listOf(false), reads)
        assertEquals(listOf(a.path), undone)
        assertFalse(File(c.trash).exists())
        assertArrayEquals(ByteArray(5000) { 7 }, a.readBytes())
        assertFalse(AzuTrashLock.isPending(c.trash))
        AzuTrashJournal.resetForTest(null)
    }

    /** 鎖外面算好的值只在「剛剛才算的」時候用：等鎖等超過 WARM_MS（別的操作佔著鎖）就在鎖裡重算，時間倒退也重算 */
    @Test
    fun cancelledDelete_waitedTooLongForTheLock_isRehashedUnderTheLock() {
        startJournal()
        setUpBin()
        val cases = listOf(
            0L to listOf(false),
            AzuTrashBatch.WARM_MS to listOf(false),
            AzuTrashBatch.WARM_MS + 1L to listOf(false, true),
            -1L to listOf(false, true),
        )
        cases.forEachIndexed { i, (waited, expected) ->
            val a = photo("DCIM/w$i.jpg", ByteArray(2000) { i.toByte() })
            val c = copyInPending(a)
            var now = 50_000L
            val reads = ArrayList<Boolean>()
            val (_, outcomes) = settleWithRealLock(listOf(c), reads, clock = { now }, beforeLock = { now += waited })
            assertEquals("等了 $waited 毫秒", expected, reads)
            assertEquals("等了 $waited 毫秒：內容沒變，照樣撤回", listOf(AzuTrashBatch.After.UNDO), outcomes)
            assertFalse(File(c.trash).exists())
            assertTrue(a.isFile)
        }
        AzuTrashJournal.resetForTest(null)
    }

    /** 鎖外面算完之後、等鎖的時候原檔被改了（大小或修改時間變了）：算好的值不能用，也不撤回——兩份都留 */
    @Test
    fun cancelledDelete_originalChangedWhileWaitingForTheLock_keepsBoth() {
        startJournal()
        setUpBin()
        val a = photo("DCIM/a.jpg", ByteArray(5000) { 7 })
        val c = copyInPending(a)
        val reads = ArrayList<Boolean>()
        val (gone, outcomes) = settleWithRealLock(listOf(c), reads, beforeLock = {
            a.writeBytes(ByteArray(6000) { 9 })
            a.setLastModified(c.modified + 9_000L)
        })
        assertEquals(listOf(AzuTrashBatch.After.KEEP_BOTH), outcomes)
        assertTrue(gone.isEmpty())
        assertEquals("大小、修改時間就看得出來，不用再整份讀一次", listOf(false), reads)
        assertTrue(undone.isEmpty())
        assertArrayEquals("回收桶那份（改之前的內容）還在", ByteArray(5000) { 7 }, File(c.trash).readBytes())
        assertArrayEquals(ByteArray(6000) { 9 }, a.readBytes())
        AzuTrashJournal.resetForTest(null)
    }

    /**
     * 等鎖等很久的時候，原檔被換成「大小、修改時間都一樣」的另一個檔：算好的值已經過期（超過 WARM_MS），鎖裡重算就抓得到。
     * （過期之前的那幾秒換的抓不到——已知限制；刪回收桶那份之前還會再看一次大小、修改時間，見 mayDropCopy。）
     */
    @Test
    fun cancelledDelete_swappedForALookalikeDuringALongWait_isCaughtByTheRehash() {
        startJournal()
        setUpBin()
        val a = photo("DCIM/a.jpg", ByteArray(5000) { 7 })
        val c = copyInPending(a)
        var now = 50_000L
        val reads = ArrayList<Boolean>()
        val (gone, outcomes) = settleWithRealLock(listOf(c), reads, clock = { now }, beforeLock = {
            now += AzuTrashBatch.WARM_MS + 1L
            a.writeBytes(ByteArray(5000) { 8 })
            a.setLastModified(c.modified)
        })
        assertEquals(listOf(AzuTrashBatch.After.KEEP_BOTH), outcomes)
        assertTrue(gone.isEmpty())
        assertEquals(listOf(false, true), reads)
        assertTrue(undone.isEmpty())
        assertArrayEquals(ByteArray(5000) { 7 }, File(c.trash).readBytes())
        AzuTrashJournal.resetForTest(null)
    }

    /** 要讀原檔的只有「可能要撤回」那一種；原檔已經刪了（最常見）、結果不明、還有系統請求掛著、不歸這一次管的，都不讀原檔 */
    @Test
    fun originalIsOnlyHashedWhenAnUndoIsPossible() {
        startJournal()
        setUpBin()
        val deleted = photo("DCIM/deleted.jpg", ByteArray(900) { 1 })
        val unsure = photo("DCIM/unsure.jpg", ByteArray(900) { 2 })
        val asked = photo("DCIM/asked.jpg", ByteArray(900) { 3 })
        val notMine = photo("DCIM/notmine.jpg", ByteArray(900) { 4 })
        val cDeleted = copyInPending(deleted)
        val cUnsure = copyInPending(unsure)
        val cAsked = copyInPending(asked)
        // 只抄了、沒記處理中（＝回收桶那份不歸這一次管）
        val cNotMine = copyIn(notMine)
        deleted.delete()
        assertTrue(AzuTrashJournal.openRequest(77, boot = 5, task = 1, ops = listOf(cAsked.op)))
        val reads = ArrayList<Boolean>()
        val trashReads = ArrayList<Boolean>()
        val (gone, outcomes) = settleWithRealLock(
            listOf(cDeleted, cUnsure, cAsked, cNotMine), reads, unknown = setOf(unsure.path), trashReads = trashReads,
        )
        assertEquals(
            listOf(AzuTrashBatch.After.GONE, AzuTrashBatch.After.UNSURE, AzuTrashBatch.After.UNSURE, AzuTrashBatch.After.KEEP_BOTH),
            outcomes,
        )
        assertEquals(listOf(deleted.path), gone)
        assertTrue("一次都沒讀原檔", reads.isEmpty())
        assertEquals("回收桶那份只有「原檔不在了」那一張要讀（確認它完整）", 1, trashReads.size)
        AzuTrashJournal.resetForTest(null)
    }

    /** 撤回之前的兩次比對：先比回收桶那份、最後才比原檔（原檔算完到刪回收桶那份之間，不再插一次整份讀檔）；前面對不上就不用讀後面的 */
    @Test
    fun after_readsTheBinCopyFirst_andTheOriginalLast() {
        val c = AzuTrashBatch.Copied("/s.jpg", "/bin/s.jpg", 10, 500, "op", "aa")
        fun compare(sourceSha: String, trashSha: String): Pair<AzuTrashBatch.After, List<String>> {
            val order = ArrayList<String>()
            val a = AzuTrashBatch.after(
                c, AzuTrashBatch.Presence.PRESENT, AzuTrashBatch.Stat(10, 500), trashExists = true, unknown = false,
                sourceSha = {
                    order.add("原檔")
                    sourceSha
                },
                trashSha = {
                    order.add("回收桶")
                    trashSha
                },
            )
            return a to order
        }
        assertEquals(AzuTrashBatch.After.UNDO to listOf("回收桶", "原檔"), compare("aa", "aa"))
        assertEquals(AzuTrashBatch.After.KEEP_BOTH to listOf("回收桶"), compare("aa", "bb"))
        assertEquals(AzuTrashBatch.After.KEEP_BOTH to listOf("回收桶", "原檔"), compare("bb", "aa"))
    }

    /** Codex 第 26 項：撤回要刪回收桶那份之前，再看一次原檔還是不是抄的那一份（大小、修改時間）；刪的時候拿抄的時候記的大小去比 */
    @Test
    fun undo_dropsTheBinCopyOnlyWhileTheOriginalIsStillTheCopiedOne() {
        val c = AzuTrashBatch.Copied("/s.jpg", "/bin/s.jpg", 10, 500, "op", "aa")
        assertTrue(AzuTrashBatch.mayDropCopy(c, AzuTrashBatch.Stat(10, 500)))
        assertFalse("原檔不見了", AzuTrashBatch.mayDropCopy(c, null))
        assertFalse("大小變了", AzuTrashBatch.mayDropCopy(c, AzuTrashBatch.Stat(11, 500)))
        assertFalse("修改時間變了", AzuTrashBatch.mayDropCopy(c, AzuTrashBatch.Stat(10, 501)))
        // 真的程式：先看原檔，再刪回收桶那份；不行就丟例外（結算算成「兩份都留著」，見 undoThatCannotRemoveTheBinCopy_isCountedAsBothKept）
        val roots = listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
        val act = File(roots.first { it.isDirectory }, "org/fossify/gallery/extensions/Activity.kt").readText().replace("\r\n", "\n")
        val undo = act.substringAfter("private fun BaseSimpleActivity.azuUndoTrash(").substringBefore("\n}\n")
        val look = undo.indexOf("val sourceNow = org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, c.source, config.OTGPath)")
        val gate = undo.indexOf("if (!org.fossify.gallery.azu.AzuTrashBatch.mayDropCopy(c, sourceNow) ||")
        val drop = undo.indexOf("!org.fossify.gallery.azu.AzuRestore.removeTrashCopy(trash, File(recycleBinPath), c.size, File(c.source))")
        assertTrue(look >= 0 && gate > look && drop > gate)
        assertEquals("刪回收桶那份只有這一處", 1, Regex("""removeTrashCopy\(""").findAll(undo).count())
        assertFalse("不能拿回收桶那份現在的大小去比（等於只比「兩份現在一樣大」）", undo.contains("trash.length()"))
        assertTrue(undo.substring(drop).contains("throw java.io.IOException("))
    }

    /** 回收桶那份剛抄好時整份讀回來驗過；之後大小、修改時間沒變就不用再整份讀（原本同一份前後要讀三次） */
    @Test
    fun verifiedBinCopy_isNotReadAgainWhileItsSizeAndTimeStayTheSame() {
        setUpBin()
        val t = File(bin, "storage/emulated/0/DCIM/a.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(700) { 3 })
            setLastModified(1_700_000_000_000L)
        }
        val v = AzuTrashWorld.Verified()
        assertNull("沒驗過", v.shaOf("op-1", t.path))
        v.note("op-1", t.path, "aa")
        assertEquals("aa", v.shaOf("op-1", t.path))
        assertEquals("同一個檔的不同寫法也認", "aa", v.shaOf("op-1", File(t.parentFile, "./" + t.name).path))
        assertNull("別次丟的不能用", v.shaOf("op-2", t.path))
        assertNull("別的路徑不能用", v.shaOf("op-1", File(t.parentFile, "b.jpg").path))
        // 修改時間變了：不能用；改回來又對得上
        t.setLastModified(1_700_000_005_000L)
        assertNull(v.shaOf("op-1", t.path))
        t.setLastModified(1_700_000_000_000L)
        assertEquals("aa", v.shaOf("op-1", t.path))
        // 大小變了
        t.writeBytes(ByteArray(701) { 3 })
        t.setLastModified(1_700_000_000_000L)
        assertNull(v.shaOf("op-1", t.path))
        // 檔不在了
        t.delete()
        assertNull(v.shaOf("op-1", t.path))
        // 那份不在的時候不記；沒有雜湊的不記
        v.note("op-3", t.path, "cc")
        t.writeBytes(ByteArray(700) { 3 })
        assertNull(v.shaOf("op-3", t.path))
        v.note("op-4", t.path, "")
        assertNull(v.shaOf("op-4", t.path))
        // 用不到了就忘掉
        v.note("op-5", t.path, "ee")
        assertEquals("ee", v.shaOf("op-5", t.path))
        v.forget("op-5")
        assertNull(v.shaOf("op-5", t.path))
        // 只留最近的幾筆（不會一直長大）
        val small = AzuTrashWorld.Verified(keep = 2)
        small.note("1", t.path, "s1")
        small.note("2", t.path, "s2")
        small.note("3", t.path, "s3")
        assertNull(small.shaOf("1", t.path))
        assertEquals("s2", small.shaOf("2", t.path))
        assertEquals("s3", small.shaOf("3", t.path))
    }

    @Test
    fun trashShaOf_usesTheVerifiedValue_andFallsBackToReadingTheFile() {
        setUpBin()
        val t = File(bin, "storage/emulated/0/DCIM/v.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(700) { 3 })
            setLastModified(1_700_000_000_000L)
        }
        val real = AzuHash.sha256(ByteArray(700) { 3 })
        val op = "op-" + System.nanoTime()
        try {
            assertEquals("沒驗過：整份讀出來算", real, AzuTrashWorld.trashShaOf(op, t.path))
            // 記一個假的值：拿得到它＝真的沒有重讀
            AzuTrashWorld.verified.note(op, t.path, "f".repeat(64))
            assertEquals("f".repeat(64), AzuTrashWorld.trashShaOf(op, t.path))
            // 那份被動過（修改時間變了）：驗過的不算，整份重讀
            t.setLastModified(1_700_000_009_000L)
            assertEquals(real, AzuTrashWorld.trashShaOf(op, t.path))
            // 這一次的處理中紀錄結案（結算完、撤回、重開後的結算都走 AzuTrashLock.clearPending）：驗過的值一起忘掉
            AzuTrashWorld.verified.note(op, t.path, "e".repeat(64))
            assertEquals("e".repeat(64), AzuTrashWorld.trashShaOf(op, t.path))
            AzuTrashLock.clearPending(op)
            assertEquals("結案之後不能還拿著舊的驗證結果", real, AzuTrashWorld.trashShaOf(op, t.path))
        } finally {
            AzuTrashWorld.verified.forget(op)
        }
    }

    /** 真的程式：抄好、驗過、記了處理中才記進「驗過的」；刪原檔前的核對、流程的結算、重開後的結算都透過 trashShaOf 拿 */
    @Test
    fun app_notesTheVerifiedBinCopy_andAsksThroughTrashShaOf() {
        val roots = listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
        val root = File(roots.first { it.isDirectory }, "org/fossify/gallery")
        val act = File(root, "extensions/Activity.kt").readText().replace("\r\n", "\n")
        val copy = act.substringAfter("private fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\n}\n")
        assertTrue(copy.contains("if (recorded) org.fossify.gallery.azu.AzuTrashWorld.verified.note(c.op, c.trash, c.sha)"))
        // 忘掉的地方在 AzuTrashLock.clearPending（行為在上面那個測試）；流程裡撤回一張就是叫它
        assertTrue(copy.contains("unjournal = { op -> org.fossify.gallery.azu.AzuTrashLock.clearPending(op) },"))
        val trash = act.substringAfter("fun BaseSimpleActivity.azuTrashPaths(").substringBefore("\n}\n")
        assertTrue(trash.contains("val trashSha: (org.fossify.gallery.azu.AzuTrashBatch.Copied) -> String? = { org.fossify.gallery.azu.AzuTrashWorld.trashShaOf(it.op, it.trash) }"))
        assertFalse("流程裡不再直接整份讀回收桶那份", trash.contains("AzuTrashWorld.trashSha("))
        val world = File(root, "azu/AzuTrashWorld.kt").readText().replace("\r\n", "\n")
        assertTrue(world.substringAfter("fun of(context: Context)").contains("trashSha = { trashShaOf(it.op, it.trash) },"))
        // 流程的結算走 settleAfterDelete（鎖外面先算原檔的雜湊在它裡面）
        assertTrue(trash.contains("org.fossify.gallery.azu.AzuTrashBatch.settleAfterDelete("))
    }
}
