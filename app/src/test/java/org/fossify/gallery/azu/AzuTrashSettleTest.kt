package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuSystemAsk
import org.fossify.gallery.azu.AzuTrashBatch.After
import org.fossify.gallery.azu.AzuTrashBatch.Presence
import org.fossify.gallery.azu.AzuTrashJournal.State
import org.fossify.gallery.azu.AzuTrashReconcile.Over
import org.fossify.gallery.azu.AzuTrashReconcile.TaskProbe
import org.fossify.gallery.azu.AzuTrashReconcile.Verdict
import org.junit.After as AfterTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * azu27 第七輪（原則 1；Codex 第 1、21、22、23 項，Claude 建議 1）：丟回收桶「什麼時候可以結算」的行為測試。
 * 真的建檔、真的寫處理中紀錄和請求檔、照事情發生的順序跑；「外面的狀態」（開機次數、系統畫面還在不在、原檔看不看得到）用假的。
 *
 * 規則只有一條：回收桶處理中的那一份，只要它的系統刪除請求可能還沒結束，就一直保護。
 * 畫面重建、App 被砍掉再開、隊伍空了，都不是「請求結束了」的證據。
 */
class AzuTrashSettleTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var bin: File
    private lateinit var dir: File
    private lateinit var sd: File

    private val wall = 1_700_000_000_000L
    private val margin = AzuTrashJournal.MARGIN_MS

    private var probe = TaskProbe.UNKNOWN
    private val probed = ArrayList<Int>()
    private var elapsed = 3_600_000L
    private var bootNow = 5

    /** 看不出在不在的原檔（只允許存取部分相片、記憶卡拔了） */
    private val unseen = HashSet<String>()
    private val forgotten = ArrayList<String>()

    @Before
    fun setUp() {
        AzuSystemAsk.resetForTest()
        bin = tmp.newFolder("files")
        dir = tmp.newFolder("azu_trash_pending")
        sd = tmp.newFolder("sd")
        start(5)
    }

    @AfterTest
    fun tearDown() {
        AzuTrashJournal.resetForTest(null)
        AzuTrashLock.resetForTest()
        AzuTrashReconcile.resetForTest()
        AzuSystemAsk.resetForTest()
    }

    /** 像 App 啟動：記憶體裡的東西都沒了，從檔案重新讀（[boot] 這次開機是第幾次） */
    private fun start(boot: Int) {
        AzuTrashLock.resetForTest()
        AzuTrashReconcile.resetForTest()
        AzuTrashJournal.resetForTest(dir, bin, bootCount = boot)
        bootNow = boot
    }

    private fun stat(path: String) = File(path).takeIf { it.isFile }?.let { AzuTrashBatch.Stat(it.length(), it.lastModified()) }

    private fun sha(f: File): String? = AzuHash.sha256({ f.inputStream() })

    private fun photo(rel: String, bytes: ByteArray, modified: Long = 1_690_000_000_000L): File =
        File(sd, rel).apply { parentFile!!.mkdirs(); writeBytes(bytes); setLastModified(modified) }

    private fun trashOf(src: File) = File(bin, "storage/emulated/0/" + src.relativeTo(sd).path)

    /**
     * 抄進回收桶、記處理中。[mine] 這個行程自己的流程（還在跑）；不然是上一個行程留下來的。
     */
    private fun pending(src: File, state: State = State.WAITING, mine: Boolean = false): AzuTrashJournal.Entry {
        val trash = trashOf(src)
        trash.parentFile!!.mkdirs()
        src.copyTo(trash)
        trash.setLastModified(src.lastModified())
        val e = AzuTrashJournal.Entry(
            AzuTrashBatch.newOp(), src.path, trash.path, src.length(), src.lastModified(), state,
            if (mine) AzuSafeWrite.processToken else "上一個行程", wall + 60_000L, AzuHash.sha256(src.readBytes()),
        )
        assertTrue(if (mine) AzuTrashLock.markPending(e) else AzuTrashJournal.put(e))
        return e
    }

    private fun copied(e: AzuTrashJournal.Entry) = AzuTrashBatch.Copied(e.source, e.trash, e.size, e.modified, e.op, e.sha)

    private fun presence(path: String) = when {
        File(path).exists() -> Presence.PRESENT
        path in unseen -> Presence.UNKNOWN
        else -> Presence.ABSENT
    }

    /** 結算時每次整份讀檔算雜湊：哪一份（原檔／回收桶）、哪一筆、那一刻這條執行緒是不是拿著回收桶的鎖 */
    private val hashed = ArrayList<Triple<String, String, Boolean>>()

    private fun world() = AzuTrashReconcile.World(
        bootNow, elapsed,
        probe = { probed.add(it); probe },
        source = { presence(it.source) },
        sourceStat = ::stat,
        trashExists = { File(it).exists() },
        sourceSha = { hashed.add(Triple("原檔", it.op, AzuTrashLock.heldByCurrentThread())); sha(File(it.source)) },
        trashSha = { hashed.add(Triple("回收桶", it.op, AzuTrashLock.heldByCurrentThread())); sha(File(it.trash)) },
        sameBytes = { AzuSameBytes.same(File(it.source), File(it.trash)) },
    )

    /** App 回到畫面、晚到的結果進來、等的時間到了，跑的都是這個 */
    private fun settle(): AzuTrashReconcile.Done = AzuTrashReconcile.settleNow(world()) { forgotten.add(it.source) }

    /** 丟的流程自己的結算（azuTrashPaths 接的就是這個） */
    private fun settleFlow(
        entries: List<AzuTrashJournal.Entry>,
        unknown: Set<String> = emptySet(),
        deleted: Set<String> = emptySet(),
        undone: MutableList<String> = ArrayList(),
    ) = AzuTrashBatch.settleAfterDelete(
        entries.map { copied(it) }, unknown, { it() },
        source = { presence(it.source) }, sourceStat = ::stat, trashExists = { File(it).exists() },
        sourceSha = { sha(File(it.source)) }, trashSha = { sha(File(it.trash)) },
        undo = { undone.add(it.source); File(it.trash).delete() },
        deleted = deleted,
    )

    private fun emptyBin(): Pair<List<File>, List<File>> {
        val skipped = ArrayList<File>()
        val left = AzuTrashAdopt.emptyBin(bin, AzuTrashAdopt.roots(emptyList()), skip = { AzuTrashLock.isPending(it.path) }, skipped = skipped)
        return left to skipped
    }

    // ---------------- 畫面重建、App 被砍掉再開（Codex 第 1 項、Claude 建議 1） ----------------

    /**
     * 系統確認框開著的時候 App 被砍掉。再開（同一次開機）幾次都不能把那一張判成「重複」、不能解除保護；
     * 使用者之後按了允許（原檔沒了）也還是等。重新開機之後那個請求才確定結束，照實際狀態結算。
     */
    @Test
    fun killedWhileTheSystemDialogIsOpen_reopened_staysProtected_untilARebootProvesTheRequestIsOver() {
        val bytes = ByteArray(5000) { (it % 13).toByte() }
        val a = photo("DCIM/a.jpg", bytes)
        // 上一個行程：抄好了、系統刪除確認送出去了（編號 31，第 5 次開機，工作 12），然後被砍掉
        val e = pending(a)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(e.op)))

        repeat(3) { round ->
            start(5)
            val done = settle()
            assertTrue("第 ${round + 1} 次開 App：一筆都不能結算", done.settled.isEmpty() && done.damaged.isEmpty())
            assertTrue("不能說多出一份", done.duplicates.isEmpty())
            assertEquals(listOf(e.op), done.waiting.map { it.op })
            assertTrue(AzuTrashLock.isPending(e.trash))
            assertTrue(AzuTrashLock.blocksRestore(e.trash))
        }
        assertEquals("去看了送出時的那個工作", listOf(12, 12, 12), probed)
        assertTrue("那個編號還掛著：新的系統確認不能拿去用", AzuTrashJournal.reservedRequest(31))

        // 這時清空回收桶：碰不到它，而且不能回報清空了
        val (left, skipped) = emptyBin()
        assertEquals(listOf(File(e.trash).path), skipped.map { it.path })
        assertFalse(AzuTrashAdopt.canClearAll(left, AzuTrashLock.pendingCount(), emptyList()))
        // 同名照片再丟進來：這個位置還在處理中
        assertTrue(AzuTrashLock.makeRoom(File(e.trash), { File(it.parentFile, "a(1).jpg") }) is AzuTrashLock.Room.Busy)

        // 使用者這時才按允許：系統刪了原檔。結果送不回來（那個工作早就沒有畫面在等）
        a.delete()
        val afterAllow = settle()
        assertTrue("原檔不在了也一樣：請求還沒確定結束就不結算", afterAllow.settled.isEmpty())
        assertArrayEquals(bytes, File(e.trash).readBytes())
        assertTrue(forgotten.isEmpty())

        // 重新開機：那時候的系統確認框不可能還開著
        start(6)
        assertNull(AzuTrashJournal.requestOf(e.op))
        assertFalse(AzuTrashJournal.reservedRequest(31))
        val done = settle()
        assertEquals("原檔不在、回收桶那份完整：正常的回收桶項目", listOf(e.op), done.normal.map { it.op })
        assertArrayEquals(bytes, File(e.trash).readBytes())
        assertFalse(AzuTrashLock.isPending(e.trash))
        assertEquals(listOf(a.path), forgotten)
    }

    /** 同上，但使用者一直沒按（或按了取消）：重新開機之後原檔還在、內容一樣，這時才說多出一份；兩份都不刪 */
    @Test
    fun rebootProvesTheRequestIsOver_thenTheLeftoverCopyIsReportedAsADuplicate() {
        val a = photo("DCIM/a.jpg", byteArrayOf(1, 2, 3, 4))
        val e = pending(a, State.UNKNOWN)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(e.op)))
        start(5)
        assertTrue(settle().duplicates.isEmpty())
        start(6)
        val done = settle()
        assertEquals(listOf(e.op), done.duplicates.map { it.op })
        assertTrue("結算絕不刪任何一份", a.isFile && File(e.trash).isFile)
        assertTrue("原檔還在：App 日期表那筆不清", forgotten.isEmpty())
        assertFalse(AzuTrashLock.isPending(e.trash))
    }

    /**
     * 開機次數讀不到的手機：不拿手機時間推算有沒有重新開過機（azu27 第八輪 Codex 第 8 項）。
     * 換成更嚴的——原本這個測試叫 bootCountUnreadable_fallsBackToTime，釘的是「請求檔的時間比這次開機早 10 分鐘以上
     * 就算上一次開機送的、收掉」。手機時間被調快、自動校時都會讓還開著的確認框被當成上一次開機的，保護跟著解除。
     * 現在：紀錄再舊都不算；等哪一次讀得到開機次數，先記成那一次的，之後重新開機才算結束。
     */
    @Test
    fun bootCountUnreadable_timeIsNeverTakenAsProofOfAReboot() {
        val a = photo("DCIM/a.jpg", byteArrayOf(1, 2, 3))
        start(-1)
        val e = pending(a, State.UNKNOWN)
        val longAgo = wall - 400L * 86_400_000L
        assertTrue(AzuTrashJournal.openRequest(31, boot = -1, task = 12, ops = listOf(e.op), now = longAgo))
        // 紀錄檔、請求檔的時間都是一年多以前（＝手機時間後來被調快了一年多）
        dir.listFiles()!!.forEach { assertTrue(it.setLastModified(longAgo)) }
        repeat(2) {
            start(-1)
            assertTrue("讀不到開機次數：再舊也不能當成上一次開機送的", AzuTrashJournal.reservedRequest(31))
            assertTrue(settle().settled.isEmpty())
            assertTrue(AzuTrashLock.isPending(e.trash))
        }
        // 這次讀得到開機次數了：不知道是哪一次送的，先記成這一次的（還是不能結算）
        start(9)
        assertEquals(9, AzuTrashJournal.requestOf(e.op)!!.boot)
        assertEquals(9, AzuTrashJournal.bootOf(e.op))
        assertTrue(settle().settled.isEmpty())
        assertTrue(AzuTrashLock.isPending(e.trash))
        // App 重開（同一次開機）：記下的還在
        start(9)
        assertEquals(9, AzuTrashJournal.requestOf(e.op)!!.boot)
        assertTrue(AzuTrashJournal.reservedRequest(31))
        assertTrue(settle().settled.isEmpty())
        // 重新開機：這才確定結束
        start(10)
        assertFalse(AzuTrashJournal.reservedRequest(31))
        assertEquals(1, settle().duplicates.size)
        assertTrue(a.isFile && File(e.trash).isFile)
    }

    // ---------------- 確認系統畫面不在（再等 10 分鐘） ----------------

    @Test
    fun systemScreenGone_isBelievedOnlyAfterTenMoreMinutesAndASecondLook() {
        val a = photo("DCIM/a.jpg", ByteArray(100) { 5 })
        val e = pending(a, State.UNKNOWN)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(e.op)))
        start(5)
        // 那個工作裡只剩這個 App 自己的畫面
        probe = TaskProbe.ONLY_OURS
        elapsed = 1_000_000L
        val first = settle()
        assertTrue("第一次確認：先記下時間，不結算", first.settled.isEmpty())
        assertEquals(margin, first.recheckInMs)
        assertEquals(1_000_000L, AzuTrashJournal.requestOf(e.op)!!.goneAt)
        assertTrue(AzuTrashLock.isPending(e.trash))

        // App 重開（同一次開機）：記下的時間還在，不用重新等
        start(5)
        assertEquals(1_000_000L, AzuTrashJournal.requestOf(e.op)!!.goneAt)
        elapsed = 1_000_000L + margin - 60_000L
        val second = settle()
        assertTrue("還沒過 10 分鐘", second.settled.isEmpty())
        assertEquals(60_000L, second.recheckInMs)

        // 過了 10 分鐘，可是這時那個工作裡又看不出來了（例如最上面是別人的畫面）：不算
        elapsed = 1_000_000L + margin + 1L
        probe = TaskProbe.UNKNOWN
        assertTrue(settle().settled.isEmpty())
        assertTrue(AzuTrashLock.isPending(e.trash))
        // azu27 第八輪（Codex 第 7 項）換成更嚴的：這一段原本是「下一次一看到沒有系統畫面就直接結算」（記的時間留著）。
        // 中間看不出來的那一段，系統畫面可能又出現過——要「連續」兩次、隔 10 分鐘都確認不在才算。
        // 所以看不出來的這一次要把記的時間清掉（寫進檔案），之後重新等
        assertEquals("記的時間作廢", 0L, AzuTrashJournal.requestOf(e.op)!!.goneAt)
        start(5)
        assertEquals("App 重開還是清掉的", 0L, AzuTrashJournal.requestOf(e.op)!!.goneAt)

        // 又看到沒有系統畫面：重新算第一次
        probe = TaskProbe.GONE
        val again = settle()
        assertTrue("不能直接結算", again.settled.isEmpty())
        assertEquals(margin, again.recheckInMs)
        assertEquals(elapsed, AzuTrashJournal.requestOf(e.op)!!.goneAt)
        assertTrue(AzuTrashLock.isPending(e.trash))
        elapsed += margin - 1L
        assertTrue("差 1 毫秒也還沒到", settle().settled.isEmpty())

        // 再過滿 10 分鐘、再確認一次還是沒有：這個請求確定結束了，照實際狀態結算
        elapsed += 1L
        val done = settle()
        assertEquals(listOf(e.op), done.duplicates.map { it.op })
        assertNull(AzuTrashJournal.requestOf(e.op))
        assertTrue(a.isFile && File(e.trash).isFile)
    }

    @Test
    fun requestSentFromSomeoneElsesTask_onlyAResultOrARebootEndsIt() {
        val a = photo("DCIM/a.jpg", byteArrayOf(1))
        val e = pending(a, State.UNKNOWN)
        // 從別的 App 開進來的畫面送的：那個工作不是這個 App 的，看不到裡面
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = -1, ops = listOf(e.op)))
        start(5)
        probe = TaskProbe.GONE
        elapsed = 9_000_000L
        assertTrue(settle().settled.isEmpty())
        elapsed += margin * 3
        assertTrue("等多久都一樣", settle().settled.isEmpty())
        assertTrue("根本不去看工作", probed.isEmpty())
        assertTrue(AzuTrashLock.isPending(e.trash))
        // 晚到的結果進來（使用者按了取消）才結束
        assertTrue(AzuTrashReconcile.noteLate(31, AzuSystemAsk.Answer.NO))
        assertEquals(1, settle().duplicates.size)
    }

    // ---------------- 晚到的結果（原則 1、2） ----------------

    /** 一個系統請求管好幾張：晚到的「允許」進來，每一張照自己的實際狀態結算 */
    @Test
    fun lateAllow_forARequestOfSeveral_eachSettledByItsOwnState() {
        val a = photo("DCIM/a.jpg", ByteArray(300) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(300) { 2 })
        val c = photo("DCIM/c.jpg", ByteArray(300) { 3 })
        val other = photo("DCIM/other.jpg", ByteArray(300) { 4 })
        val ea = pending(a, State.UNKNOWN)
        val eb = pending(b, State.UNKNOWN)
        val ec = pending(c, State.UNKNOWN)
        // 另一個請求（編號 32）管的那一張
        val eo = pending(other, State.UNKNOWN)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(ea.op, eb.op, ec.op)))
        assertTrue(AzuTrashJournal.openRequest(32, boot = 5, task = 12, ops = listOf(eo.op)))
        start(5)
        assertTrue(settle().settled.isEmpty())

        // 使用者對 31 按了允許：系統刪了 a、b；c 系統沒刪掉（還在）
        a.delete()
        b.delete()
        // b 在回收桶那份這時候壞了（一樣大、內容不一樣）
        File(eb.trash).writeBytes(ByteArray(300) { 9 })
        assertTrue(AzuTrashReconcile.noteLate(31, AzuSystemAsk.Answer.YES))
        assertFalse("同一個晚到的結果再來一次：已經收掉了", AzuTrashReconcile.noteLate(31, AzuSystemAsk.Answer.YES))
        val done = settle()
        assertEquals("原檔不在、回收桶那份完整", listOf(ea.op), done.normal.map { it.op })
        assertEquals("原檔不在、回收桶那份對不上：不能當成正常項目", listOf(eb.op), done.damaged.map { it.op })
        assertEquals("原檔還在、內容一樣", listOf(ec.op), done.duplicates.map { it.op })
        assertEquals("別的請求管的那一張照樣等", listOf(eo.op), done.waiting.map { it.op })
        assertTrue(AzuTrashLock.isPending(eo.trash))
        assertTrue(AzuTrashJournal.reservedRequest(32))
        assertEquals(listOf(a.path), forgotten)
    }

    /**
     * 只允許存取部分相片的手機：系統刪了之後「看不到原檔」，不能當成「不在了」（Codex 第 22 項）；
     * 但系統自己回了「允許」就是證據。這個證據記在檔案裡，App 剛好在這時被砍掉也不會忘。
     */
    @Test
    fun cannotSeeTheOriginal_onlySystemsOwnAllowCountsAsGone_andItSurvivesARestart() {
        val a = photo("DCIM/a.jpg", ByteArray(64) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(64) { 2 })
        val ea = pending(a, State.UNKNOWN)
        val eb = pending(b, State.UNKNOWN)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(ea.op)))
        assertTrue(AzuTrashJournal.openRequest(32, boot = 5, task = 12, ops = listOf(eb.op)))
        // 兩張的原檔之後都「看不到」
        unseen.add(a.path)
        unseen.add(b.path)
        a.delete()
        b.delete()
        // 31 晚到的結果是允許；32 是取消（那一張其實是被別的 App 搬走的）
        assertTrue(AzuTrashReconcile.noteLate(31, AzuSystemAsk.Answer.YES))
        assertTrue(AzuTrashReconcile.noteLate(32, AzuSystemAsk.Answer.NO))
        assertTrue(AzuTrashJournal.get(ea.op)!!.gone)
        assertFalse(AzuTrashJournal.get(eb.op)!!.gone)
        // App 在結算之前被砍掉、再開
        start(5)
        assertTrue("重開之後證據還在", AzuTrashJournal.get(ea.op)!!.gone)
        val done = settle()
        assertEquals("系統說刪了：照不在了算", listOf(ea.op), done.normal.map { it.op })
        assertEquals("沒有證據、又看不到：繼續等，不能當成丟進去了", listOf(eb.op), done.waiting.map { it.op })
        assertTrue(AzuTrashLock.isPending(eb.trash))
        // 之後看得到了（給了完整的權限），確定不在：才結算
        unseen.clear()
        assertEquals(listOf(eb.op), settle().normal.map { it.op })
    }

    /** 系統說允許、可是那一張其實還在（看得到）：照看到的算，不能硬當成不在了 */
    @Test
    fun systemSaidAllow_butTheOriginalIsStillVisible_isNotTreatedAsGone() {
        val a = photo("DCIM/a.jpg", ByteArray(64) { 1 })
        val e = pending(a, State.UNKNOWN)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(e.op)))
        assertTrue(AzuTrashReconcile.noteLate(31, AzuSystemAsk.Answer.YES))
        val done = settle()
        assertTrue(done.normal.isEmpty())
        assertEquals(listOf(e.op), done.duplicates.map { it.op })
        assertTrue(forgotten.isEmpty())
    }

    // ---------------- 回收桶那份對不上（原則 1：兩件事都確認了才能結算） ----------------

    @Test
    fun originalGone_butTheBinCopyDoesNotMatch_staysProtectedAndOnlyRestoreIsAllowed() {
        val a = photo("DCIM/a.jpg", ByteArray(2000) { 6 })
        val e = pending(a, State.UNKNOWN)
        a.delete()
        // 回收桶那份一樣大、修改時間也一樣，但內容不一樣
        File(e.trash).apply { writeBytes(ByteArray(2000) { 7 }); setLastModified(e.modified) }
        val first = settle()
        assertEquals(listOf(e.op), first.damaged.map { it.op })
        assertTrue("不算結算完", first.settled.isEmpty())
        assertEquals(State.DAMAGED, AzuTrashJournal.get(e.op)?.state)
        assertTrue("清空、自動清理、永久刪除都不碰", AzuTrashLock.isPending(e.trash))
        assertFalse("唯一剩下的一份：要讓使用者還原得出來", AzuTrashLock.blocksRestore(e.trash))
        assertEquals(listOf(File(e.trash).path), emptyBin().second.map { it.path })
        assertTrue("原檔沒確定安全丟進去：App 日期表那筆先不清", forgotten.isEmpty())
        // 回到畫面再結算：不重複提示、也不用每次整份重讀
        val again = settle()
        assertTrue(again.damaged.isEmpty() && again.settled.isEmpty())
        // 下次開 App 重新看一次：這次讀得出來、對得上了（上次只是一時讀錯）→ 恢復成正常項目
        File(e.trash).apply { writeBytes(ByteArray(2000) { 6 }); setLastModified(e.modified) }
        start(5)
        val healed = settle()
        assertEquals(listOf(e.op), healed.normal.map { it.op })
        assertFalse(AzuTrashLock.isPending(e.trash))
    }

    @Test
    fun damagedCopy_restoredByTheUser_clearsTheRecord_othersUntouched() {
        val a = photo("DCIM/a.jpg", ByteArray(50) { 6 })
        val b = photo("DCIM/b.jpg", ByteArray(50) { 8 })
        val e = pending(a, State.UNKNOWN)
        val waiting = pending(b, State.UNKNOWN)
        assertTrue(AzuTrashJournal.openRequest(40, boot = 5, task = 12, ops = listOf(waiting.op)))
        a.delete()
        File(e.trash).writeBytes(ByteArray(50) { 7 })
        settle()
        assertEquals(State.DAMAGED, AzuTrashJournal.get(e.op)?.state)
        // 還原：那一份放回去、回收桶那份刪掉之後才拿掉紀錄
        AzuTrashLock.clearDamaged(waiting.trash)
        assertTrue("還在等系統結果的不能因為這樣被解除", AzuTrashLock.isPending(waiting.trash))
        assertTrue(AzuTrashLock.blocksRestore(waiting.trash))
        File(e.trash).delete()
        AzuTrashLock.clearDamaged(e.trash)
        assertNull(AzuTrashJournal.get(e.op))
        assertFalse(AzuTrashLock.isPending(e.trash))
    }

    // ---------------- 丟的流程自己的結算（azuTrashPaths） ----------------

    @Test
    fun flow_requestStillOpen_isNeverSettled_whateverTheFilesLookLike() {
        val a = photo("DCIM/a.jpg", ByteArray(40) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(40) { 2 })
        val ea = pending(a, mine = true)
        val eb = pending(b, mine = true)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(ea.op, eb.op)))
        // a 的原檔現在看起來不在了，b 還在；呼叫的地方沒說結果不明（例如回呼出錯、沒收到）——請求檔還在就是還沒結束
        a.delete()
        val undone = ArrayList<String>()
        val (gone, outcomes) = settleFlow(listOf(ea, eb), undone = undone)
        assertEquals(listOf(After.UNSURE, After.UNSURE), outcomes)
        assertTrue("不能當成丟進去了", gone.isEmpty())
        assertTrue("不能撤回（刪回收桶那份）", undone.isEmpty() && File(eb.trash).isFile)
        assertTrue(AzuTrashLock.isPending(ea.trash) && AzuTrashLock.isPending(eb.trash))
        assertEquals(State.UNKNOWN, AzuTrashJournal.get(ea.op)?.state)
        // 流程結束之後交給結算：請求還開著，照樣等
        AzuTrashLock.flowEnded(listOf(ea.op, eb.op))
        assertEquals(2, settle().waiting.size)
    }

    @Test
    fun flow_answerKnown_settlesRightAway() {
        val a = photo("DCIM/a.jpg", ByteArray(40) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(40) { 2 })
        val c = photo("DCIM/c.jpg", ByteArray(40) { 3 })
        val ea = pending(a, mine = true)
        val eb = pending(b, mine = true)
        val ec = pending(c, mine = true)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(ea.op, eb.op, ec.op)))
        // 系統回了允許：刪了 a；b 沒刪掉（還在、沒變）；c 這段時間被別的 App 改過
        a.delete()
        c.writeBytes(ByteArray(40) { 4 })
        assertTrue(AzuTrashJournal.closeRequest(31))
        val undone = ArrayList<String>()
        val (gone, outcomes) = settleFlow(listOf(ea, eb, ec), deleted = setOf(a.path, b.path, c.path), undone = undone)
        assertEquals(listOf(After.GONE, After.UNDO, After.KEEP_BOTH), outcomes)
        assertEquals(listOf(a.path), gone)
        assertEquals("原檔還在、兩份一模一樣的才撤回", listOf(b.path), undone)
        assertTrue("被改過的那張兩份都留", c.isFile && File(ec.trash).isFile)
        assertEquals("結算完都解除處理中", 0, AzuTrashJournal.count())
    }

    /** 沒有完整讀取權：刪完「看不到」不能當成不在了；系統回了允許、或這個 App 自己刪成功的才算 */
    @Test
    fun flow_cannotSeeTheOriginal_needsEvidenceOfTheDelete() {
        val a = photo("DCIM/a.jpg", ByteArray(40) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(40) { 2 })
        val ea = pending(a, mine = true)
        val eb = pending(b, mine = true)
        unseen.add(a.path)
        unseen.add(b.path)
        a.delete()
        b.delete()
        val (gone, outcomes) = settleFlow(listOf(ea, eb), deleted = setOf(a.path))
        assertEquals(listOf(After.GONE, After.UNSURE), outcomes)
        assertEquals(listOf(a.path), gone)
        assertNull(AzuTrashJournal.get(ea.op))
        assertTrue("沒有證據的繼續受保護", AzuTrashLock.isPending(eb.trash))
        assertFalse(AzuTrashJournal.get(eb.op)!!.gone)
    }

    @Test
    fun flow_originalGoneButBinCopyDamaged_countsAsGoneFromThePlaceButStaysProtected() {
        val a = photo("DCIM/a.jpg", ByteArray(40) { 1 })
        val e = pending(a, mine = true)
        a.delete()
        File(e.trash).writeBytes(ByteArray(40) { 2 })
        val (gone, outcomes) = settleFlow(listOf(e))
        assertEquals(listOf(After.DAMAGED), outcomes)
        assertEquals("原處已經沒有這張（畫面拿掉）", listOf(a.path), gone)
        assertEquals(State.DAMAGED, AzuTrashJournal.get(e.op)?.state)
        assertTrue(AzuTrashLock.isPending(e.trash))
        val s = AzuTrashBatch.summary(AzuTrashBatch.Result(listOf(copied(e)), 0, 0, 0), outcomes)
        assertEquals(1, s.damaged)
        assertEquals(0, s.kept)
    }

    @Test
    fun after_rules() {
        val c = AzuTrashBatch.Copied("/s.jpg", "/t.jpg", 10, 500, "op", "aa")
        val same = AzuTrashBatch.Stat(10, 500)
        var sourceReads = 0
        var trashReads = 0
        fun run(
            source: Presence, stat: AzuTrashBatch.Stat? = same, trash: Boolean = true, unknown: Boolean = false,
            sourceSha: String? = "aa", trashSha: String? = "aa", copied: AzuTrashBatch.Copied = c,
        ) = AzuTrashBatch.after(copied, source, stat, trash, unknown, { sourceReads++; sourceSha }, { trashReads++; trashSha })

        // 回收桶那份已經不見了：沒有要保護的東西
        assertEquals(After.UNDO, run(Presence.PRESENT, trash = false, unknown = true))
        assertEquals(After.GONE, run(Presence.ABSENT, stat = null, trash = false))
        assertEquals(After.UNSURE, run(Presence.UNKNOWN, stat = null, trash = false))
        // 結果不明：不管原檔現在看起來在不在，都不結算
        assertEquals(After.UNSURE, run(Presence.PRESENT, unknown = true))
        assertEquals(After.UNSURE, run(Presence.ABSENT, stat = null, unknown = true))
        // 原檔看不出在不在：不結算（Codex 第 22 項）
        assertEquals(After.UNSURE, run(Presence.UNKNOWN, stat = null))
        assertEquals("還不能結算的不用白算雜湊", 0, sourceReads + trashReads)
        // 原檔確定不在：回收桶那份的雜湊對得上才算丟進去了
        assertEquals(After.GONE, run(Presence.ABSENT, stat = null))
        assertEquals(After.DAMAGED, run(Presence.ABSENT, stat = null, trashSha = "bb"))
        assertEquals("讀不出來也不算", After.DAMAGED, run(Presence.ABSENT, stat = null, trashSha = null))
        assertEquals("原檔不在的時候不去讀原檔", 0, sourceReads)
        // 原檔確定在：大小、修改時間、兩份的雜湊都對得上才撤回
        assertEquals(After.UNDO, run(Presence.PRESENT))
        assertEquals(After.KEEP_BOTH, run(Presence.PRESENT, sourceSha = "bb"))
        assertEquals(After.KEEP_BOTH, run(Presence.PRESENT, sourceSha = null))
        assertEquals(After.KEEP_BOTH, run(Presence.PRESENT, trashSha = "bb"))
        assertEquals(After.KEEP_BOTH, run(Presence.PRESENT, stat = AzuTrashBatch.Stat(10, 501)))
        assertEquals(After.KEEP_BOTH, run(Presence.PRESENT, stat = AzuTrashBatch.Stat(11, 500)))
        assertEquals(After.KEEP_BOTH, run(Presence.PRESENT, stat = null))
        // 沒記到雜湊（不該發生）：什麼都證明不了——不撤回、也不當成安全丟進去了
        val noSha = c.copy(sha = "")
        assertEquals(After.KEEP_BOTH, run(Presence.PRESENT, sourceSha = "", trashSha = "", copied = noSha))
        assertEquals(After.DAMAGED, run(Presence.ABSENT, stat = null, trashSha = "", copied = noSha))
    }

    // ---------------- 規則本身（不碰檔案） ----------------

    private fun entry(state: State = State.UNKNOWN, sha: String = "a".repeat(64), at: Long = wall + 60_000L, gone: Boolean = false) =
        AzuTrashJournal.Entry("op", "/s.jpg", "/t.jpg", 10, 500, state, "上一個行程", at, sha, gone)

    private fun pure(
        probe: TaskProbe = TaskProbe.UNKNOWN, boot: Int = 5, now: Long = 3_600_000L,
        source: Presence = Presence.PRESENT, trash: Boolean = true, sourceSha: String? = "a".repeat(64), trashSha: String? = "a".repeat(64),
        stats: List<AzuTrashBatch.Stat?> = listOf(AzuTrashBatch.Stat(10, 500)), sameBytes: Boolean = false, asked: MutableList<Int>? = null,
    ): AzuTrashReconcile.World {
        var i = 0
        return AzuTrashReconcile.World(
            boot, now, { asked?.add(it); probe }, { source }, { stats[minOf(i++, stats.size - 1)] }, { trash },
            { sourceSha }, { trashSha }, { sameBytes },
        )
    }

    @Test
    fun requestOver_rules() {
        val e = entry()
        fun request(boot: Int = 5, task: Int = 12, goneAt: Long = 0L, at: Long = wall + 60_000L) =
            AzuTrashJournal.Request(31, boot, task, listOf("op"), goneAt, at)
        // 沒有請求掛著：沒送過、或已經確定結束（請求檔收掉了）
        assertTrue(AzuTrashReconcile.requestOver(e, null, pure()) is Over.Yes)
        assertTrue(AzuTrashReconcile.requestOver(entry(State.WAITING), null, pure()) is Over.Yes)
        // 重新開過機
        assertTrue(AzuTrashReconcile.requestOver(e, request(boot = 4), pure()) is Over.Yes)
        // 同一次開機：看那個工作
        assertTrue(AzuTrashReconcile.requestOver(e, request(), pure(probe = TaskProbe.UNKNOWN)) is Over.No)
        val asked = ArrayList<Int>()
        assertTrue(AzuTrashReconcile.requestOver(e, request(task = -1), pure(probe = TaskProbe.GONE, asked = asked)) is Over.No)
        assertTrue(asked.isEmpty())
        // 第一次確認系統畫面不在：只記時間
        for (p in listOf(TaskProbe.GONE, TaskProbe.ONLY_OURS)) {
            val first = AzuTrashReconcile.requestOver(e, request(), pure(probe = p, now = 5_000_000L))
            assertTrue(first is Over.NoteGone)
            assertEquals(31, (first as Over.NoteGone).requestId)
            assertEquals(5_000_000L, first.at)
            val soon = AzuTrashReconcile.requestOver(e, request(goneAt = 5_000_000L), pure(probe = p, now = 5_000_000L + margin - 1L))
            assertEquals(1L, (soon as Over.Soon).inMs)
            assertTrue(AzuTrashReconcile.requestOver(e, request(goneAt = 5_000_000L), pure(probe = p, now = 5_000_000L + margin)) is Over.Yes)
            // 記下的時間比現在還晚（不可能：當成沒記過，重新記）
            assertTrue(AzuTrashReconcile.requestOver(e, request(goneAt = 9_000_000L), pure(probe = p, now = 5_000_000L)) is Over.NoteGone)
        }
        // azu27 第八輪（Codex 第 7 項）換成更嚴的：記過時間、過了 10 分鐘，但這次看不出來——原本只是「這次不算」（Over.No），
        // 記的時間留著，下一次一看到不在就直接結算。現在是「記的時間作廢」（Over.Forget：一樣不結算，還要把時間清掉重新等）
        val forget = AzuTrashReconcile.requestOver(e, request(goneAt = 1L), pure(probe = TaskProbe.UNKNOWN, now = margin * 5))
        assertEquals(31, (forget as Over.Forget).requestId)
        assertTrue("沒記過時間的照舊", AzuTrashReconcile.requestOver(e, request(goneAt = 0L), pure(probe = TaskProbe.UNKNOWN, now = margin * 5)) is Over.No)
        // azu27 第八輪（Codex 第 8 項）換成更嚴的：開機次數讀不到——原本照時間推算（請求比這次開機早 10 分鐘以上就算
        // 上一次開機送的，這裡原本有兩個 Over.Yes）。手機時間被調快、自動校時都會中。現在讀不到就是證明不了：再舊都不算
        assertTrue(AzuTrashReconcile.requestOver(e, request(boot = -1, at = wall - margin * 99), pure(boot = -1)) is Over.No)
        assertTrue(AzuTrashReconcile.requestOver(e, request(boot = -1, at = 1L), pure(boot = 7)) is Over.No)
        assertTrue(AzuTrashReconcile.requestOver(e, request(boot = 4, at = 1L), pure(boot = -1)) is Over.No)
        assertTrue("兩邊開機次數都讀得到就照開機次數，不看時間", AzuTrashReconcile.requestOver(e, request(at = wall - margin * 9), pure()) is Over.No)
        // azu27 第八輪（Codex 第 5、8 項）換成更嚴的：第六輪測試版留下的舊紀錄（沒有雜湊、沒有請求檔）——
        // 原本「結果不明」的照記的時間推算、「等刪原檔」的直接當成沒送過（Over.Yes）。可是系統確認框開著時 App 被砍掉，
        // 留下的就是「等刪原檔」：那時解除保護，回收桶那份可以被清空，使用者之後按允許，兩份就都沒了。
        // 現在兩種狀態都一樣：這一筆和這次開機的次數都讀得到、而且不一樣（＝重新開過機）才算結束
        for (state in listOf(State.UNKNOWN, State.WAITING)) {
            val legacy = entry(state, sha = "", at = wall - margin * 99)
            assertTrue("$state 不知道是哪一次開機寫的", AzuTrashReconcile.requestOver(legacy, null, pure()) is Over.No)
            assertTrue("$state 這次開機寫的", AzuTrashReconcile.requestOver(legacy, null, pure(), recordBoot = 5) is Over.No)
            assertTrue("$state 上一次開機寫的", AzuTrashReconcile.requestOver(legacy, null, pure(), recordBoot = 4) is Over.Yes)
            assertTrue("$state 這次的開機次數讀不到", AzuTrashReconcile.requestOver(legacy, null, pure(boot = -1), recordBoot = 4) is Over.No)
        }
        // 有雜湊的（第七輪以後寫的）不受影響：請求檔是送出之前寫的，沒有請求檔就是沒送過、或已經確定結束
        assertTrue(AzuTrashReconcile.requestOver(entry(State.WAITING), null, pure(boot = -1)) is Over.Yes)
    }

    @Test
    fun verdict_rules() {
        val e = entry()
        fun v(w: AzuTrashReconcile.World, over: Over = Over.Yes, entry: AzuTrashJournal.Entry = e) = AzuTrashReconcile.verdict(entry, over, w)
        // 請求還沒確定結束：什麼都不看
        for (over in listOf(Over.No, Over.NoteGone(31, 1L), Over.Soon(5L), Over.Forget(31))) {
            assertEquals(Verdict.WAIT, v(pure(source = Presence.ABSENT), over))
            assertEquals(Verdict.WAIT, v(pure(trash = false), over))
        }
        assertEquals(Verdict.DROPPED, v(pure(trash = false)))
        assertEquals(Verdict.WAIT, v(pure(source = Presence.UNKNOWN)))
        // 看不到原檔，但系統自己說刪了
        assertEquals(Verdict.NORMAL, v(pure(source = Presence.UNKNOWN), entry = entry(gone = true)))
        assertEquals(Verdict.DAMAGED, v(pure(source = Presence.UNKNOWN, trashSha = "b".repeat(64)), entry = entry(gone = true)))
        assertEquals("看得到就照看到的", Verdict.DUPLICATE, v(pure(source = Presence.PRESENT), entry = entry(gone = true)))
        // 原檔確定不在
        assertEquals(Verdict.NORMAL, v(pure(source = Presence.ABSENT)))
        assertEquals(Verdict.DAMAGED, v(pure(source = Presence.ABSENT, trashSha = "b".repeat(64))))
        assertEquals(Verdict.DAMAGED, v(pure(source = Presence.ABSENT, trashSha = null)))
        // 原檔確定在
        assertEquals(Verdict.DUPLICATE, v(pure()))
        assertEquals(Verdict.DIFFERENT, v(pure(sourceSha = "b".repeat(64))))
        assertEquals(Verdict.DIFFERENT, v(pure(trashSha = "b".repeat(64))))
        assertEquals(Verdict.DIFFERENT, v(pure(sourceSha = null)))
        assertEquals("算雜湊的時候原檔被換掉", Verdict.DIFFERENT, v(pure(stats = listOf(AzuTrashBatch.Stat(10, 500), AzuTrashBatch.Stat(10, 501)))))
        assertEquals(Verdict.DIFFERENT, v(pure(stats = listOf(null))))
        // 第六輪測試版留下的舊紀錄（沒有雜湊）：原檔在的時候只能兩份逐位元組比
        val legacy = entry(sha = "")
        assertEquals(Verdict.DUPLICATE, v(pure(sameBytes = true), entry = legacy))
        assertEquals(Verdict.DIFFERENT, v(pure(sameBytes = false), entry = legacy))
        assertEquals(Verdict.NORMAL, v(pure(source = Presence.ABSENT, trashSha = null), entry = legacy))
        // 看的時候出錯：留著下次再看
        val throwing = AzuTrashReconcile.World(5, 1L, { TaskProbe.UNKNOWN }, { throw SecurityException() }, { null }, { true }, { null }, { null })
        assertEquals(Verdict.WAIT, v(throwing))
        val noTrash = AzuTrashReconcile.World(5, 1L, { TaskProbe.UNKNOWN }, { Presence.ABSENT }, { null }, { throw SecurityException() }, { null }, { null })
        assertEquals(Verdict.WAIT, v(noTrash))
    }

    @Test
    fun taskProbe_rules() {
        val me = "com.azucat.gallery"
        // 工作裡的畫面比這個 App 自己活著的多：多出來的可能就是系統確認框
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(2, me, me, ours = 1))
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(3, me, me, ours = 2))
        // 最上面不是這個 App 的畫面（Android 12 以上別人的畫面會顯示成空白名稱）
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(1, "", me, ours = 1))
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(1, "com.google.android.providers.media.module", me, ours = 1))
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(1, null, me, ours = 1))
        // App 剛被砍掉再開、畫面還沒重新建起來：數不出來，不能當成沒有
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(2, me, me, ours = 0))
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(-1, me, me, ours = 5))
        // 每一個畫面都是這個 App 自己還活著的
        assertEquals(TaskProbe.ONLY_OURS, AzuTaskWatch.decide(1, me, me, ours = 1))
        assertEquals(TaskProbe.ONLY_OURS, AzuTaskWatch.decide(2, me, me, ours = 2))
        // 工作只剩在最近使用清單裡、裡面沒有畫面
        assertEquals(TaskProbe.ONLY_OURS, AzuTaskWatch.decide(0, null, me, ours = 0))
        // azu27 第八輪（Codex 第 7 項）：兩邊數到的要剛好一樣。原本「系統說的 ≤ 自己數到的」就算只剩自己的——
        // 畫面重建到一半自己會多數到一個，這時系統確認框還在（系統說 2 個：自己 1 個＋確認框）也對得上
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(1, me, me, ours = 2))
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(2, me, me, ours = 3))
        assertEquals("系統說沒有畫面、自己卻還數到一個：對不上", TaskProbe.UNKNOWN, AzuTaskWatch.decide(0, null, me, ours = 1))
        assertEquals(TaskProbe.UNKNOWN, AzuTaskWatch.decide(1, me, me, ours = -1))
    }

    @Test
    fun presence_rules() {
        assertEquals(Presence.PRESENT, AzuTrashWorld.decidePresence(exists = true, mounted = false, seesAll = false))
        assertEquals(Presence.ABSENT, AzuTrashWorld.decidePresence(exists = false, mounted = true, seesAll = true))
        assertEquals("記憶卡拔了", Presence.UNKNOWN, AzuTrashWorld.decidePresence(exists = false, mounted = false, seesAll = true))
        assertEquals("只允許存取部分相片", Presence.UNKNOWN, AzuTrashWorld.decidePresence(exists = false, mounted = true, seesAll = false))
    }

    // ---------------- 紀錄檔本身（Codex 第 21、23 項） ----------------

    @Test
    fun requestRecord_lifecycle() {
        val a = photo("DCIM/a.jpg", byteArrayOf(1))
        val b = photo("DCIM/b.jpg", byteArrayOf(2))
        val ea = pending(a, mine = true)
        val eb = pending(b, mine = true)
        assertFalse(AzuTrashJournal.reservedRequest(31))
        // 只記得下有處理中紀錄的那幾張；一張都沒有＝記不下來（呼叫的地方就不送）
        assertTrue(AzuTrashJournal.openRequest(31, 5, 12, listOf(ea.op, "不存在的編號", eb.op)))
        assertEquals(listOf(ea.op, eb.op), AzuTrashJournal.requestOps(31))
        assertFalse(AzuTrashJournal.openRequest(33, 5, 12, listOf("不存在的編號")))
        assertFalse(AzuTrashJournal.reservedRequest(33))
        assertEquals(31, AzuTrashJournal.requestOf(ea.op)?.id)
        // 讓位之後重新核對，這次只剩一張：同一個編號整份換掉
        assertTrue(AzuTrashJournal.openRequest(31, 5, 12, listOf(eb.op)))
        assertNull(AzuTrashJournal.requestOf(ea.op))
        assertEquals(listOf(eb.op), AzuTrashJournal.requestOps(31))
        // 重新核對後一張都不送了：這個編號收掉
        assertTrue(AzuTrashJournal.openRequest(31, 5, 12, emptyList()))
        assertFalse(AzuTrashJournal.reservedRequest(31))
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".rq") })
        // 再記一次、App 重開（同一次開機）：還在
        assertTrue(AzuTrashJournal.openRequest(31, 5, 12, listOf(ea.op, eb.op)))
        start(5)
        assertEquals(listOf(ea.op, eb.op), AzuTrashJournal.requestOps(31))
        assertEquals(12, AzuTrashJournal.requestOf(eb.op)?.task)
        // 管的那幾張都結算掉了：請求檔沒有東西要保護，下次開 App 收掉
        AzuTrashLock.clearPending(ea.op)
        AzuTrashLock.clearPending(eb.op)
        start(5)
        assertFalse(AzuTrashJournal.reservedRequest(31))
        assertTrue(dir.listFiles()!!.isEmpty())
        // 還沒設定存放的地方：記不下來
        AzuTrashJournal.resetForTest(null)
        assertFalse(AzuTrashJournal.openRequest(31, 5, 12, listOf(ea.op)))
    }

    /** P0（Codex 第 21 項）：正式紀錄損壞——不失去尚待確認的保護，而且這段時間一筆都不結算 */
    @Test
    fun damagedRecordFiles_pauseTheWholeBin_untilAReboot() {
        val a = photo("DCIM/a.jpg", ByteArray(30) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(30) { 2 })
        val ea = pending(a, State.UNKNOWN)
        // b 的紀錄檔之後會壞掉；b 的系統確認還開著
        val eb = pending(b, State.UNKNOWN)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(eb.op)))
        val recB = dir.listFiles()!!.single { it.name.startsWith(eb.op) }
        // 內容被改掉一個字（看起來還像一筆紀錄，但檢查碼對不上）
        recB.writeText(recB.readText().replace(eb.trash.takeLast(5), "x" + eb.trash.takeLast(4)))
        start(5)
        assertEquals(1, AzuTrashJournal.brokenCount())
        assertNull("讀不懂的那筆不在紀錄裡", AzuTrashJournal.get(eb.op))
        assertTrue("但它保護的那份照樣受保護", AzuTrashLock.isPending(eb.trash))
        assertTrue(AzuTrashLock.blocksRestore(eb.trash))
        assertTrue("連早就丟進來的普通項目也先不能動（不知道壞掉的那筆指的是哪一份）", AzuTrashLock.isPending(File(bin, "storage/emulated/0/DCIM/old.jpg").path))
        assertTrue(AzuTrashLock.blocksRestore(ea.trash))
        // a 本來可以結算（沒有請求、原檔還在、內容一樣），但現在一筆都不結算：不知道哪個請求還掛著
        val paused = settle()
        assertTrue(paused.settled.isEmpty() && paused.waiting.isEmpty())
        assertEquals(2, AzuTrashJournal.count() + AzuTrashJournal.brokenCount())
        assertTrue(AzuTrashLock.isPending(ea.trash))
        assertTrue("b 的請求編號照樣留著，不能被新的系統確認拿去用", AzuTrashJournal.reservedRequest(31))
        // 清空：兩份都碰不到
        val (left, skipped) = emptyBin()
        assertEquals(2, skipped.size)
        assertFalse(AzuTrashAdopt.canClearAll(left, AzuTrashLock.pendingCount(), emptyList()))
        assertTrue(File(ea.trash).isFile && File(eb.trash).isFile)
        // 使用者按了允許、系統刪了 b 的原檔：回收桶那份是唯一的一份，還在
        b.delete()
        assertArrayEquals(ByteArray(30) { 2 }, File(eb.trash).readBytes())

        // 重新開機：壞掉的那筆確定是上一次開機留下的，移到旁邊（留著不刪），回收桶恢復
        start(6)
        assertEquals(0, AzuTrashJournal.brokenCount())
        assertTrue(File(dir, recB.name + ".bad").isFile)
        assertFalse("b 那份變成普通的回收桶項目（沒有被刪）", AzuTrashLock.isPending(eb.trash))
        assertTrue(File(eb.trash).isFile)
        assertEquals(listOf(ea.op), settle().duplicates.map { it.op })
    }

    @Test
    fun everyKindOfUnreadableRecord_isCaught() {
        val a = photo("DCIM/a.jpg", ByteArray(30) { 1 })
        val e = pending(a, State.UNKNOWN)
        val good = dir.listFiles()!!.single { it.name.endsWith(".rec") }.readText()
        fun brokenWith(name: String, text: String): Int {
            dir.listFiles()!!.filter { it.name != "${e.op}~5.rec" }.forEach { it.delete() }
            File(dir, name).writeText(text)
            start(5)
            return AzuTrashJournal.brokenCount()
        }
        assertEquals("亂碼", 1, brokenWith("x~5.rec", "壞掉"))
        assertEquals("空檔", 1, brokenWith("x~5.rec", ""))
        assertEquals("只有前半段", 1, brokenWith("x~5.rec", good.take(good.length / 2)))
        // 檢查碼對、但內容不合理：回收桶路徑不在回收桶裡（照做會動到別的檔）
        val outside = AzuTrashJournal.Entry("op-out", a.path, File(sd, "DCIM/a.jpg").path, 30, 1L, State.WAITING, "t", 1L, "a".repeat(64))
        assertEquals("回收桶路徑不在回收桶裡", 1, brokenWith("op-out~5.rec", outside.encode()))
        val dots = outside.copy(trash = File(bin, "storage/../../sd/DCIM/a.jpg").path)
        assertEquals("用 .. 繞出回收桶", 1, brokenWith("op-out~5.rec", dots.encode()))
        val badSha = outside.copy(trash = File(bin, "storage/x.jpg").path, sha = "不是雜湊")
        assertEquals("雜湊格式不對", 1, brokenWith("op-out~5.rec", badSha.encode()))
        val badOp = outside.copy(op = "../逃出去", trash = File(bin, "storage/x.jpg").path)
        assertEquals("操作編號不合理", 1, brokenWith("x~5.rec", badOp.encode()))
        assertEquals("請求檔壞掉也一樣", 1, brokenWith("req-9~5.rq", "壞掉"))
        assertEquals("請求檔沒有管任何一張", 1, brokenWith("req-9~5.rq", AzuTrashJournal.Request(9, 5, 12, emptyList(), 0L, 1L).encode()))
        // 每一種的時候，原本好的那一筆照樣讀得到
        assertEquals(e.source, AzuTrashJournal.get(e.op)?.source)
        // 合理的照樣讀得進來（不是什麼都擋）
        val fine = outside.copy(trash = File(bin, "storage/x.jpg").path)
        assertEquals(0, brokenWith("op-out~5.rec", fine.encode()))
        assertEquals(2, AzuTrashJournal.count())
        // 沒寫完的（.part）不算數也不算壞：寫紀錄在動原檔之前，那一筆還沒生效
        assertEquals(0, brokenWith("y~5.rec.part", good.take(10)))
        assertFalse(File(dir, "y~5.rec.part").exists())
    }

    /**
     * 檔名裡沒有開機次數、又讀不懂的紀錄（開機次數讀不到的手機寫的）：不照檔案時間判斷（azu27 第八輪 Codex 第 8 項）。
     * 換成更嚴的——原本這個測試叫 unreadableRecord_withoutABootNumber_usesTheFileTime，釘的是「檔案時間比這次開機早
     * 10 分鐘以上就當成上一次開機留下的、移到旁邊」。手機時間被調快就會中，整個回收桶的保護跟著解除。
     * 現在：檔案時間再舊都不算（而且這種要照「卡住」講，不能說重新開機後會恢復）；
     * 等哪一次讀得到開機次數，補記進檔名，之後重新開機才移到旁邊。
     */
    @Test
    fun unreadableRecord_withoutABootNumber_isNeverReleasedByTheClock() {
        start(-1)
        val bad = File(dir, "z~x.rec").apply { writeText("壞掉") }
        val inBin = File(bin, "storage/emulated/0/DCIM/old.jpg").path
        for (time in listOf(wall + 5_000L, wall - margin + 60_000L, wall - margin - 60_000L, wall - 400L * 86_400_000L)) {
            assertTrue(bad.setLastModified(time))
            start(-1)
            assertEquals(1, AzuTrashJournal.brokenCount())
            assertEquals("重新開機也證明不了它是舊的", AzuTrashJournal.Pause.STUCK, AzuTrashJournal.pause())
            assertTrue(bad.isFile)
            assertFalse(File(dir, "z~x.rec.bad").exists())
            assertTrue(AzuTrashLock.isPending(inBin))
        }
        // 這次讀得到開機次數了：補記成這一次的（還是不能確定是舊的，但重新開機之後就認得出來）
        start(7)
        assertEquals(1, AzuTrashJournal.brokenCount())
        assertEquals(AzuTrashJournal.Pause.RECORD, AzuTrashJournal.pause())
        assertTrue(File(dir, "z~7.rec").isFile)
        assertFalse(bad.exists())
        start(7)
        assertEquals(AzuTrashJournal.Pause.RECORD, AzuTrashJournal.pause())
        assertTrue(AzuTrashLock.isPending(inBin))
        // 重新開機：確定是上一次開機留下的，移到旁邊（留著不刪），保護解除
        start(8)
        assertEquals(0, AzuTrashJournal.brokenCount())
        assertNull(AzuTrashJournal.pause())
        assertEquals("壞掉", File(dir, "z~7.rec.bad").readText())
        assertFalse(AzuTrashLock.isPending(inBin))
    }

    @Test
    fun record_roundTrip_andTheSixthRoundFormatStillReads() {
        val odd = "/storage/emulated/0/DCIM/a\\b\nc 照片.jpg"
        val e = AzuTrashJournal.Entry("op-1", odd, File(bin, "storage/x.jpg").path, 12, 34, State.DAMAGED, "tok", 56, "c".repeat(64), gone = true)
        assertEquals(e, AzuTrashJournal.Entry.decode(e.encode()))
        assertEquals(e.copy(gone = false), AzuTrashJournal.Entry.decode(e.copy(gone = false).encode()))
        // 第六輪測試版的格式（8 欄、沒有檢查碼）：照樣讀得進來，雜湊是空的
        val old = listOf("op-1", "/s.jpg", "/bin/s.jpg", "12", "34", "UNKNOWN", "tok", "56").joinToString("\n")
        val decoded = AzuTrashJournal.Entry.decode(old)!!
        assertEquals("", decoded.sha)
        assertEquals(State.UNKNOWN, decoded.state)
        assertFalse(decoded.gone)
        // 新格式改掉任何一個字都讀不過
        val text = e.encode()
        assertNull(AzuTrashJournal.Entry.decode(text.replace("DAMAGED", "WAITING")))
        assertNull(AzuTrashJournal.Entry.decode(text.dropLast(1)))
        val r = AzuTrashJournal.Request(31, 5, 12, listOf("op-1", "op-2"), 777L, 888L)
        assertEquals(r, AzuTrashJournal.Request.decode(r.encode()))
        assertNull(AzuTrashJournal.Request.decode(r.encode().replace("op-2", "op-3")))
        // 兩種檔不會互相認錯
        assertNull(AzuTrashJournal.Request.decode(e.encode()))
        assertNull(AzuTrashJournal.Entry.decode(r.encode()))
    }

    /** Codex 第 23 項：同一個檔的不同寫法（多的斜線、「.」）都認得是同一份 */
    @Test
    fun protection_followsTheFile_notTheSpelling() {
        val a = photo("DCIM/a.jpg", byteArrayOf(1))
        val e = pending(a, State.UNKNOWN)
        val t = File(e.trash)
        assertTrue(AzuTrashLock.isPending(File(t.parentFile, "./" + t.name).path))
        assertTrue(AzuTrashLock.isPending(File(File(t.parentFile, "../DCIM"), t.name).path))
        assertTrue(AzuTrashLock.owns(e.op, File(t.parentFile, "./" + t.name).path))
        assertFalse(AzuTrashLock.isPending(File(t.parentFile, "b.jpg").path))
        assertEquals(e.op, AzuTrashJournal.entryOf(File(t.parentFile, "./" + t.name).path)?.op)
    }

    // ---------------- azu27 第八輪（Claude 小 7）：大檔——結算的雜湊在回收桶的鎖外面算 ----------------

    /**
     * 結算要整份讀原檔、回收桶那份來比雜湊。原本是拿著回收桶的鎖讀：幾 GB 的影片要讀很久，這段時間丟回收桶、還原、
     * 清空、自動清理全部卡住。現在先在鎖外面算好，鎖裡只看大小、修改時間有沒有變。
     * 走 App 回到畫面時跑的那個結算（settleNow，真的鎖）。
     */
    @Test
    fun settling_hashesOutsideTheBinLock_andEachFileOnlyOnce() {
        val a = photo("DCIM/a.jpg", ByteArray(3000) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(3000) { 2 })
        val c = photo("DCIM/c.jpg", ByteArray(3000) { 3 })
        val ea = pending(a, State.UNKNOWN)
        val eb = pending(b, State.UNKNOWN)
        val ec = pending(c, State.UNKNOWN)
        // b 的原檔已經刪了；c 的系統請求還掛著（還不能結算）
        b.delete()
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(ec.op)))
        val done = settle()
        assertEquals(listOf(ea.op), done.duplicates.map { it.op })
        assertEquals(listOf(eb.op), done.normal.map { it.op })
        assertEquals(listOf(ec.op), done.waiting.map { it.op })
        assertTrue("整份讀檔都在鎖外面：$hashed", hashed.none { it.third })
        assertEquals("兩份都在：各讀一次（回收桶那份先）", listOf("回收桶", "原檔"), hashed.filter { it.second == ea.op }.map { it.first })
        assertEquals("原檔不在：只讀回收桶那份", listOf("回收桶"), hashed.filter { it.second == eb.op }.map { it.first })
        assertTrue("還不能結算的不用讀", hashed.none { it.second == ec.op })
        assertTrue("結算絕不刪任何一份", a.isFile && File(ea.trash).isFile && File(eb.trash).isFile)
    }

    /** 鎖外面算好之後、輪到它之前，原檔被改掉了（大小、修改時間變了）：算好的不算數，在鎖裡重算，照現在的內容結算 */
    @Test
    fun settling_fileChangedAfterThePreHash_isRehashedUnderTheLock() {
        val a = photo("DCIM/a.jpg", ByteArray(3000) { 1 })
        val e = pending(a, State.UNKNOWN)
        val w = world()
        var changed = false
        val swapping = AzuTrashReconcile.World(
            w.bootNow, w.elapsedNow, w.probe, w.source, w.sourceStat, w.trashExists,
            sourceSha = { x ->
                val out = w.sourceSha(x)
                // 第一次算完（鎖外面）之後，別的 App 把原檔改掉了
                if (!changed) {
                    changed = true
                    a.writeBytes(ByteArray(4000) { 9 })
                    a.setLastModified(e.modified + 5_000L)
                }
                out
            },
            trashSha = w.trashSha, sameBytes = w.sameBytes,
        )
        val done = AzuTrashReconcile.settleNow(swapping) { forgotten.add(it.source) }
        assertEquals("照現在的內容：兩份不一樣", listOf(e.op), done.different.map { it.op })
        assertTrue(done.duplicates.isEmpty())
        assertEquals(
            listOf(Triple("回收桶", e.op, false), Triple("原檔", e.op, false), Triple("原檔", e.op, true)),
            hashed,
        )
        assertTrue("兩份都還在", a.isFile && File(e.trash).isFile)
        assertArrayEquals(ByteArray(3000) { 1 }, File(e.trash).readBytes())
    }

    /** 回收桶那份在鎖外面算好之後被動過（不該發生；大小、修改時間變了）：一樣在鎖裡重算 */
    @Test
    fun settling_binCopyChangedAfterThePreHash_isRehashedUnderTheLock() {
        val a = photo("DCIM/a.jpg", ByteArray(3000) { 1 })
        val e = pending(a, State.UNKNOWN)
        a.delete()
        val w = world()
        var changed = false
        val swapping = AzuTrashReconcile.World(
            w.bootNow, w.elapsedNow, w.probe, w.source, w.sourceStat, w.trashExists, w.sourceSha,
            trashSha = { x ->
                val out = w.trashSha(x)
                if (!changed) {
                    changed = true
                    File(e.trash).writeBytes(ByteArray(3000) { 7 })
                    File(e.trash).setLastModified(e.modified + 5_000L)
                }
                out
            },
            sameBytes = w.sameBytes,
        )
        val done = AzuTrashReconcile.settleNow(swapping) { forgotten.add(it.source) }
        assertEquals("原檔不在了、回收桶那份跟記的不一樣：標成對不上，繼續保護", listOf(e.op), done.damaged.map { it.op })
        assertTrue(done.normal.isEmpty())
        assertEquals(listOf(Triple("回收桶", e.op, false), Triple("回收桶", e.op, true)), hashed)
        assertTrue(AzuTrashLock.isPending(e.trash))
        assertTrue("沒有當成正常結算：App 日期表那筆不清", forgotten.isEmpty())
    }
}
