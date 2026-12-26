package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.gallery.azu.AzuTrashBatch.Presence
import org.fossify.gallery.azu.AzuTrashJournal.Pause
import org.fossify.gallery.azu.AzuTrashJournal.State
import org.fossify.gallery.azu.AzuTrashReconcile.TaskProbe
import org.junit.After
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
 * azu27 第八輪（Codex 第 5、6 項，Claude 小 6）：處理中紀錄「讀不到」的時候，保護不能消失。
 *
 * 原本 App 啟動讀紀錄的那一步外面包著 try/catch、資料夾列不出檔案（listFiles 回 null）時當成空的：
 * 兩種都會變成「一筆處理中紀錄都沒有」——回收桶裡等刪原檔的那幾份沒人保護，清空、自動清理、同名再丟都碰得到；
 * 使用者之後在系統確認框按允許，原檔也被刪，兩份都沒了。
 *
 * 這裡走 App 啟動時真的在叫的入口（AzuTrashJournal.start，AzuTempFiles 接的就是它），真的建檔、寫紀錄；
 * 「讀不到」用列不出檔案的資料夾、拿資料夾時丟例外來模擬。之後的清空、還原、同名再丟、丟入、結算都用 App 跑的那幾個函式。
 */
class AzuTrashPauseTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var bin: File
    private lateinit var dir: File
    private lateinit var sd: File

    /** 模擬儲存空間出錯：紀錄資料夾列不出檔案／連資料夾都拿不到／開機次數那一步丟例外 */
    private var unlistable = false
    private var dirThrows = false
    private var bootThrows = false
    private var boot = 5
    private val forgotten = ArrayList<String>()

    @Before
    fun setUp() {
        bin = tmp.newFolder("files")
        dir = tmp.newFolder("azu_trash_pending")
        sd = tmp.newFolder("sd")
        launch()
    }

    @After
    fun tearDown() {
        AzuTrashJournal.resetForTest(null)
        AzuTrashLock.resetForTest()
        AzuTrashReconcile.resetForTest()
    }

    /** 像 App 啟動（新的行程：記憶體裡的東西都沒了），跟 AzuTempFiles 一樣叫 start */
    private fun launch() {
        AzuTrashLock.resetForTest()
        AzuTrashReconcile.resetForTest()
        AzuTrashJournal.resetForTest(null)
        AzuTrashJournal.start(
            dir = {
                if (dirThrows) throw SecurityException("拿不到資料夾")
                if (unlistable) object : File(dir.path) {
                    override fun listFiles(): Array<File>? = null
                } else dir
            },
            binRoot = { bin },
            bootCount = { if (bootThrows) throw IllegalStateException("讀不到開機次數") else boot },
        )
    }

    private fun stat(path: String) = File(path).takeIf { it.isFile }?.let { AzuTrashBatch.Stat(it.length(), it.lastModified()) }

    private fun sha(f: File): String? = AzuHash.sha256({ f.inputStream() })

    private fun photo(rel: String, bytes: ByteArray, modified: Long = 1_690_000_000_000L): File =
        File(sd, rel).apply { parentFile!!.mkdirs(); writeBytes(bytes); setLastModified(modified) }

    private fun copyToBin(src: File): File {
        val trash = File(bin, "storage/emulated/0/" + src.relativeTo(sd).path)
        trash.parentFile!!.mkdirs()
        src.copyTo(trash)
        trash.setLastModified(src.lastModified())
        return trash
    }

    private fun entryFor(src: File, trash: File, state: State = State.WAITING) = AzuTrashJournal.Entry(
        AzuTrashBatch.newOp(), src.path, trash.path, src.length(), src.lastModified(), state,
        "上一個行程", 1_700_000_060_000L, AzuHash.sha256(src.readBytes()),
    )

    /** 上一個行程留下來的：抄進回收桶、記了處理中 */
    private fun pending(src: File, state: State = State.WAITING): AzuTrashJournal.Entry {
        val e = entryFor(src, copyToBin(src), state)
        assertTrue(AzuTrashJournal.put(e))
        return e
    }

    private fun world() = AzuTrashReconcile.World(
        boot, 3_600_000L,
        probe = { TaskProbe.UNKNOWN },
        source = { if (File(it.source).exists()) Presence.PRESENT else Presence.ABSENT },
        sourceStat = ::stat,
        trashExists = { File(it).exists() },
        sourceSha = { sha(File(it.source)) },
        trashSha = { sha(File(it.trash)) },
        sameBytes = { AzuSameBytes.same(File(it.source), File(it.trash)) },
    )

    /** App 回到畫面時跑的結算 */
    private fun settle(): AzuTrashReconcile.Done = AzuTrashReconcile.settleNow(world()) { forgotten.add(it.source) }

    /** 清空回收桶（azuEmptyTheRecycleBin 接的就是這個；回傳刪不掉的、跳過的） */
    private fun emptyBin(): Pair<List<File>, List<File>> {
        val skipped = ArrayList<File>()
        val left = AzuTrashAdopt.emptyBin(bin, AzuTrashAdopt.roots(emptyList()), skip = { AzuTrashLock.isPending(it.path) }, skipped = skipped)
        return left to skipped
    }

    // ---------------- 紀錄資料夾讀不到（Codex 第 6 項、Claude 小 6） ----------------

    @Test
    fun journalFolderCannotBeListed_pausesTheWholeBin_untilItCanBeReadAgain() {
        val a = photo("DCIM/a.jpg", ByteArray(500) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(500) { 2 })
        // 上一個行程：a 抄好了、系統刪除確認還開著（編號 31）；b 是流程結束、可以結算的
        val ea = pending(a)
        assertTrue(AzuTrashJournal.openRequest(31, boot = 5, task = 12, ops = listOf(ea.op)))
        val eb = pending(b, State.UNKNOWN)
        // 回收桶裡另外有一張早就丟進來的普通項目
        val old = File(bin, "storage/emulated/0/DCIM/old.jpg").apply { writeBytes(byteArrayOf(8, 8)) }

        // App 被砍掉再開，這時紀錄資料夾列不出檔案
        unlistable = true
        launch()
        assertEquals(Pause.DIR, AzuTrashJournal.pause())
        assertTrue("不能當成一筆紀錄都沒有", AzuTrashJournal.brokenCount() > 0)
        assertTrue("等刪原檔的那一份照樣受保護", AzuTrashLock.isPending(ea.trash))
        assertTrue(AzuTrashLock.isPending(eb.trash))
        assertTrue("不知道有哪些紀錄：普通項目也先不能動", AzuTrashLock.isPending(old.path))
        assertFalse("回收桶外面的路徑不歸這裡管", AzuTrashLock.isPending(a.path))
        assertTrue(AzuTrashLock.blocksRestore(ea.trash))
        assertTrue(AzuTrashLock.blocksRestore(old.path))

        // 清空回收桶：一份都不刪，也不能回報清空了
        val (left, skipped) = emptyBin()
        assertEquals(3, skipped.size)
        assertTrue(File(ea.trash).isFile && File(eb.trash).isFile && old.isFile)
        assertFalse(AzuTrashAdopt.canClearAll(left, AzuTrashLock.pendingCount(), emptyList()))
        // 同名照片再丟進來：不能把舊的那份改名移走；連空著的位置也先不放新的進來
        assertTrue(AzuTrashLock.makeRoom(File(ea.trash), { File(it.parentFile, "a(1).jpg") }) is AzuTrashLock.Room.Busy)
        assertTrue(AzuTrashLock.makeRoom(old, { File(it.parentFile, "old(1).jpg") }) is AzuTrashLock.Room.Busy)
        assertTrue(AzuTrashLock.makeRoom(File(bin, "storage/emulated/0/DCIM/new.jpg"), { it }) is AzuTrashLock.Room.Busy)
        assertFalse(File(old.parentFile, "old(1).jpg").exists())
        // 新的一張要丟：處理中記不下來（呼叫的地方就不動原檔），也不會留在「流程還在跑」的名單上
        val c = photo("DCIM/c.jpg", byteArrayOf(3))
        val ec = entryFor(c, File(bin, "storage/emulated/0/DCIM/c.jpg"))
        assertFalse(AzuTrashLock.markPending(ec))
        assertFalse(AzuTrashLock.isFlying(ec.op))
        assertFalse("系統刪除請求也記不下來（呼叫的地方就不送）", AzuTrashJournal.openRequest(40, boot = 5, task = 12, ops = listOf(ea.op)))
        // 結算：一筆都不動（b 本來可以結算）
        val paused = settle()
        assertTrue(paused.settled.isEmpty() && paused.waiting.isEmpty() && paused.damaged.isEmpty())

        // 使用者這時在系統確認框按了允許：a 的原檔被刪了。回收桶那份是唯一的一份，還在
        a.delete()
        assertArrayEquals(ByteArray(500) { 1 }, File(ea.trash).readBytes())

        // 再試還是讀不到：照樣暫停
        assertFalse(AzuTrashJournal.retry())
        assertEquals(Pause.DIR, AzuTrashJournal.pause())
        assertTrue(AzuTrashLock.isPending(ea.trash))

        // 儲存空間好了：再試一次就讀進來，原本的紀錄、請求都在
        unlistable = false
        assertTrue(AzuTrashJournal.retry())
        assertNull(AzuTrashJournal.pause())
        assertEquals(0, AzuTrashJournal.brokenCount())
        assertEquals(2, AzuTrashJournal.count())
        assertEquals(31, AzuTrashJournal.requestOf(ea.op)?.id)
        assertTrue("那個編號還掛著", AzuTrashJournal.reservedRequest(31))
        assertTrue(AzuTrashLock.isPending(ea.trash))
        assertFalse("普通項目恢復正常", AzuTrashLock.isPending(old.path))
        // 這時才照實際狀態結算：a 的請求還沒確定結束 → 繼續等（原檔不在了也一樣）；b 兩份都在、一樣 → 多出一份
        val done = settle()
        assertEquals(listOf(ea.op), done.waiting.map { it.op })
        assertEquals(listOf(eb.op), done.duplicates.map { it.op })
        assertTrue(File(ea.trash).isFile && b.isFile && File(eb.trash).isFile)
        // 讀得進來的時候再叫一次不會重讀（記憶體裡的狀態不會被洗掉）
        assertTrue(AzuTrashJournal.retry())
        assertNull("結算掉的那一筆不會又跑回來", AzuTrashJournal.get(eb.op))
    }

    /** 啟動時連資料夾都拿不到（丟例外）：原本外面一層 try/catch 吃掉，之後當成沒有紀錄。現在一樣是暫停，之後再試得回來 */
    @Test
    fun startThatThrows_isAPause_notAnEmptyJournal() {
        val a = photo("DCIM/a.jpg", ByteArray(100) { 1 })
        val e = pending(a)
        for (broken in listOf("資料夾", "開機次數")) {
            dirThrows = broken == "資料夾"
            bootThrows = broken == "開機次數"
            launch()
            assertEquals(broken, Pause.DIR, AzuTrashJournal.pause())
            assertTrue(broken, AzuTrashLock.isPending(e.trash))
            assertTrue(broken, AzuTrashLock.blocksRestore(e.trash))
            assertFalse(broken, AzuTrashLock.isPending(a.path))
            assertEquals(broken, 1, emptyBin().second.size)
            assertTrue(broken, File(e.trash).isFile)
            assertFalse(broken, AzuTrashJournal.retry())
        }
        dirThrows = false
        bootThrows = false
        assertTrue(AzuTrashJournal.retry())
        assertNull(AzuTrashJournal.pause())
        assertEquals(e.op, AzuTrashJournal.entryOf(e.trash)?.op)
    }

    /** 列得出來、但讀到一半出錯：讀進來的不完整，一樣不能當成「就這幾筆」 */
    @Test
    fun readingBreaksHalfway_isAPauseToo() {
        val a = photo("DCIM/a.jpg", ByteArray(100) { 1 })
        val e = pending(a, State.UNKNOWN)
        var broken = true
        AzuTrashLock.resetForTest()
        AzuTrashReconcile.resetForTest()
        AzuTrashJournal.resetForTest(null)
        AzuTrashJournal.start(
            dir = {
                object : File(dir.path) {
                    override fun listFiles(): Array<File>? {
                        val real = File(dir.path).listFiles() ?: return null
                        if (!broken) return real
                        // 最後一個檔讀名字的時候出錯
                        return real + object : File(dir, "讀不到.rec") {
                            override fun getName(): String = throw SecurityException("讀不到")
                        }
                    }
                }
            },
            binRoot = { bin },
            bootCount = { 5 },
        )
        assertEquals(Pause.DIR, AzuTrashJournal.pause())
        assertTrue(AzuTrashLock.isPending(e.trash))
        assertTrue(AzuTrashLock.isPending(File(bin, "storage/emulated/0/DCIM/other.jpg").path))
        val paused = settle()
        assertTrue("讀進來的那幾筆不能拿去結算", paused.settled.isEmpty() && paused.waiting.isEmpty())
        assertFalse("也不能再往裡面記", AzuTrashJournal.put(e.copy(state = State.WAITING)))
        broken = false
        assertTrue(AzuTrashJournal.retry())
        assertNull(AzuTrashJournal.pause())
        assertEquals(1, AzuTrashJournal.count())
        assertEquals(listOf(e.op), settle().duplicates.map { it.op })
    }

    /**
     * 讀不懂、確定是上一次開機留下的紀錄要移到旁邊（留著不刪）——移不開的時候不能當成移開了（保護會消失）。
     * 而且這種重新開機也不會好，暫停的原因要分開（不能跟使用者說「重新開機後會恢復」，Codex 第 28 項）。
     */
    @Test
    fun oldUnreadableRecordThatCannotBeMovedAside_keepsTheBinPaused_asStuck() {
        val bad = File(dir, "z~4.rec").apply { writeText("壞掉") }
        // 旁邊那個名字被一個裡面有東西的資料夾佔住：移不過去
        val blocker = File(dir, "z~4.rec.bad").apply { mkdirs() }
        File(blocker, "佔位").writeText("x")
        launch()
        assertEquals(Pause.STUCK, AzuTrashJournal.pause())
        assertEquals(1, AzuTrashJournal.brokenCount())
        assertTrue("壞掉的那筆還在原處", bad.isFile)
        assertTrue(AzuTrashLock.isPending(File(bin, "storage/emulated/0/DCIM/old.jpg").path))
        // 重新開機也一樣
        boot = 6
        launch()
        assertEquals(Pause.STUCK, AzuTrashJournal.pause())
        // 對照：這次開機寫的壞紀錄，是「重新開機後會恢復」的那一種
        File(dir, "y~6.rec").writeText("壞掉")
        launch()
        assertEquals("有一筆卡住就照卡住講", Pause.STUCK, AzuTrashJournal.pause())
        assertEquals(2, AzuTrashJournal.brokenCount())
        // 擋住的東西拿掉了：下次開 App 那一筆就移得開
        File(blocker, "佔位").delete()
        blocker.delete()
        launch()
        assertEquals("剩下這次開機寫的那一筆", Pause.RECORD, AzuTrashJournal.pause())
        assertTrue(File(dir, "z~4.rec.bad").isFile)
        assertFalse(bad.exists())
        boot = 7
        launch()
        assertNull(AzuTrashJournal.pause())
        assertTrue(File(dir, "y~6.rec.bad").isFile)
    }

    // ---------------- 第六輪測試版留下的紀錄（Codex 第 5 項） ----------------

    /**
     * 第六輪測試版寫的處理中紀錄：檔名沒有開機次數、8 欄、沒有檢查碼、沒有雜湊；那一版也沒有請求檔。
     * 那一版在系統確認框開著的時候被砍掉，留下的就是「等刪原檔」——原本這種一開 App 就直接結算、解除保護
     * （確認框還開著；回收桶那份這時可以被清空，使用者之後按允許，原檔也沒了）。
     * 現在兩種狀態都一樣：當成這次開機寫的（次數補進檔名），重新開機之後才結算。
     */
    @Test
    fun sixthRoundRecords_stayProtectedUntilAReboot_whateverTheirState() {
        val a = photo("DCIM/a.jpg", ByteArray(300) { 1 })
        val b = photo("DCIM/b.jpg", ByteArray(300) { 2 })
        val ta = copyToBin(a)
        val tb = copyToBin(b)
        // 照第六輪的寫法：一欄一行、欄位裡的反斜線照樣轉寫，檔名就是操作編號（「時間-流水號」）
        fun old(op: String, src: File, trash: File, state: State) = File(dir, "$op.rec").writeText(
            listOf(op, src.path, trash.path, src.length().toString(), src.lastModified().toString(), state.name, "第六輪的行程", "1766000000000")
                .joinToString("\n") { AzuTrashJournal.Entry.escape(it) }
        )
        val opA = "1766000000000-1"
        val opB = "1766000000000-2"
        old(opA, a, ta, State.WAITING)
        old(opB, b, tb, State.UNKNOWN)
        launch()
        assertNull("讀得懂：不用暫停", AzuTrashJournal.pause())
        assertEquals(2, AzuTrashJournal.count())
        assertEquals("", AzuTrashJournal.get(opA)!!.sha)
        assertTrue("檔名補上這次的開機次數", File(dir, "$opA~5.rec").isFile && !File(dir, "$opA.rec").exists())
        assertEquals(5, AzuTrashJournal.bootOf(opB))
        repeat(2) {
            val done = settle()
            assertTrue("同一次開機：兩筆都不結算", done.settled.isEmpty() && done.damaged.isEmpty())
            assertEquals(setOf(opA, opB), done.waiting.map { it.op }.toSet())
            assertTrue(AzuTrashLock.isPending(ta.path) && AzuTrashLock.isPending(tb.path))
            assertTrue(AzuTrashLock.blocksRestore(ta.path))
            assertEquals(2, emptyBin().second.size)
            assertTrue(AzuTrashLock.makeRoom(ta, { File(it.parentFile, "a(1).jpg") }) is AzuTrashLock.Room.Busy)
            // App 被砍掉再開（同一次開機）
            launch()
        }
        // 使用者這時在那個還開著的確認框按了允許：a 的原檔被刪。回收桶那份還在、還受保護
        a.delete()
        assertTrue(settle().settled.isEmpty())
        assertArrayEquals(ByteArray(300) { 1 }, ta.readBytes())
        assertTrue(forgotten.isEmpty())
        // 重新開機：那時候的確認框不可能還開著，照實際狀態結算
        boot = 6
        launch()
        val done = settle()
        assertEquals("原檔不在了：正常的回收桶項目", listOf(opA), done.normal.map { it.op })
        assertEquals("原檔還在、內容一樣：多出一份（兩份都不刪）", listOf(opB), done.duplicates.map { it.op })
        assertTrue(ta.isFile && b.isFile && tb.isFile)
        assertFalse(AzuTrashLock.isPending(ta.path))
        assertEquals(listOf(a.path), forgotten)
    }

    // ---------------- 自動再試、真的程式的接法 ----------------

    @Test
    fun retryIsSpacedOut() {
        val every = AzuTrashReconcile.RETRY_EVERY_MS
        assertTrue("沒試過", AzuTrashReconcile.shouldRetry(now = 5_000L, last = 0L))
        assertFalse(AzuTrashReconcile.shouldRetry(now = 5_000L + every - 1L, last = 5_000L))
        assertTrue(AzuTrashReconcile.shouldRetry(now = 5_000L + every, last = 5_000L))
        assertTrue("時間倒退也試", AzuTrashReconcile.shouldRetry(now = 4_000L, last = 5_000L))
    }

    /** 真的程式：啟動時走 start（外面沒有吃掉例外的 try）；會動回收桶的操作之前先再試一次，暫停就不做 */
    @Test
    fun app_startsTheJournalThroughStart_andRetriesBeforeEveryBinOperation() {
        val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }
        fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")
        val temp = code("azu/AzuTempFiles.kt")
        assertTrue(temp.contains("AzuTrashJournal.start({ File(a.noBackupFilesDir, \"azu_trash_pending\") }, { a.filesDir }, { AzuTrashWorld.bootCount(a) })"))
        assertFalse("不能再直接叫 init（讀不到會被外面的 try 吃掉）", temp.contains("AzuTrashJournal.init("))
        // 整個 App 只有這一處設定紀錄資料夾
        val callers = root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") && it.name != "AzuTrashJournal.kt" }
            .filter { f -> f.readText().replace(Regex("""//.*"""), "").let { it.contains("AzuTrashJournal.start(") || it.contains("AzuTrashJournal.init(") } }
            .map { it.name }.toList()
        assertEquals(listOf("AzuTempFiles.kt"), callers)
        val act = code("extensions/Activity.kt")
        val gates = listOf(
            "fun BaseSimpleActivity.azuTrashPaths(" to "if (org.fossify.gallery.azu.AzuTrashJournal.brokenCount() > 0) {",
            "fun BaseSimpleActivity.azuRestoreRecycleBinPaths(" to "if (org.fossify.gallery.azu.AzuTrashLock.blocksRestore(source)) {",
            "private fun BaseSimpleActivity.azuEmptyTheRecycleBin(" to "val paused = org.fossify.gallery.azu.AzuTrashJournal.brokenCount() > 0",
        )
        for ((name, gate) in gates) {
            val body = act.substringAfter(name).substringBefore("\n}\n")
            val retry = body.indexOf("org.fossify.gallery.azu.AzuTrashJournal.retry()")
            assertTrue("$name：先再試一次，才看有沒有暫停", retry in 0 until body.indexOf(gate))
        }
        // 丟入：暫停就一張都不動（原檔都留在原處），照實際原因講
        val trash = act.substringAfter("fun BaseSimpleActivity.azuTrashPaths(").substringBefore("\n}\n")
        val pausedBranch = trash.substringAfter("if (org.fossify.gallery.azu.AzuTrashJournal.brokenCount() > 0) {").substringBefore("\n        }")
        assertTrue(pausedBranch.contains("org.fossify.gallery.azu.AzuNotice.postDialog(org.fossify.gallery.azu.AzuTrashWhy.pausedText(app))"))
        assertTrue(pausedBranch.contains("runOnUiThread { onDone(emptyList(), paths) }"))
        assertTrue(pausedBranch.trimEnd().endsWith("return@ensureBackgroundThread"))
        assertTrue("暫停的判斷在抄之前", trash.indexOf("return@ensureBackgroundThread") < trash.indexOf("movePathsInRecycleBin(paths, copiedList)"))
        // 暫停中回到畫面：紀錄資料夾讀不到的自動再試；讀得進來了就結算
        val reconcile = code("azu/AzuTrashReconcile.kt")
        val resume = reconcile.substringAfter("fun onResume(context: Context) {").substringBefore("\n    private fun ")
        assertTrue(resume.contains("if (pause == AzuTrashJournal.Pause.DIR) retryLater(app)"))
        val later = reconcile.substringAfter("private fun retryLater(app: Context) {")
        assertTrue(later.contains("if (!shouldRetry(now, retriedAt)) return"))
        assertTrue(later.contains("if (AzuTrashJournal.retry()) kick(app)"))
    }
}
