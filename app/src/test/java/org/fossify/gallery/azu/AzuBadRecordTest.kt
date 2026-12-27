package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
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
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * azu27 第十輪（Codex 抽查 A5）：直接寫的處理中紀錄讀不懂（改名成 .bad）之後，那次編輯唯一的一份不能被開 App 的清理刪掉。
 *
 * 照情境跑：真的 AzuSafeWrite.direct 寫到一半丟 [Killed]（行程被砍掉）、把紀錄檔改成讀不懂的內容、真的 AzuDirectJournal 從資料夾重新讀、
 * 真的 AzuDirectRecover.recover、真的三處清理（AzuSafeWrite.cleanupDirectStage、AzuTempFiles.cleanupCache、AzuSafeWrite.cleanupLeftovers）、
 * 真的 AzuBadRecords.sweep；只有另存出去那一步換成假的（抄到一個資料夾）。
 * 一項測試只看一件事（故意改壞時才看得出是哪一個判斷沒有測試顧著）。
 */
class AzuBadRecordTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L
    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour

    private lateinit var appFiles: File
    private lateinit var journalDir: File

    /** 行程被砍掉（不是一般的錯誤：AzuSafeWrite 不會接住它、不會放回） */
    private class Killed : Error()

    private val original = ByteArray(64) { (it * 3).toByte() }
    private val edited = ByteArray(80) { (it * 7 + 1).toByte() }
    private val other = ByteArray(30) { 42 }

    @Before
    fun setUp() {
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
        appFiles = tmp.newFolder("files")
        AzuSafeWrite.init(appFiles)
        journalDir = tmp.newFolder("direct_pending")
        AzuDirectJournal.resetForTest(journalDir)
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    private fun cache() = File(tmp.root, "cache")

    private fun stage() = File(cache(), AzuSafeWrite.DIRECT_STAGE_DIR)

    private fun encodeDir() = File(cache(), AzuTempFiles.ENCODE_DIR)

    private fun rescue() = File(appFiles, AzuSafeWrite.RESCUE_DIR)

    /** 記「照片資料夾裡有哪個暫存檔」的那些小紀錄放的地方（AzuSafeWrite.init 設的） */
    private fun tmpRecords() = File(appFiles, "azu_safe_write")

    private val exported by lazy { File(tmp.root, "Pictures/阿梓相簿救回") }

    private fun photo(name: String = "IMG_K.jpg", bytes: ByteArray = original): File = File(tmp.root, name).apply {
        writeBytes(bytes)
        setLastModified(t0)
    }

    /** 寫進 [limit] 個位元組之後行程就被砍掉 */
    private fun killedAfter(f: File, limit: Long): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0L

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            val room = (limit - n).coerceAtLeast(0L).coerceAtMost(len.toLong()).toInt()
            o.write(b, off, room)
            n += room
            if (room < len) {
                o.flush()
                throw Killed()
            }
        }

        override fun close() = o.close()
    }

    private fun target(f: File, open: () -> OutputStream? = { FileOutputStream(f) }) = AzuSafeWrite.DirectTarget(
        file = f, uri = null, name = f.name,
        presence = { if (f.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE },
        open = open, read = { if (f.isFile) f.inputStream() else null },
        timeOf = { f.lastModified() }, setTime = { AzuSafeWrite.setTimeChecked(f, it) }, discard = { f.delete() },
    )

    private fun writeAndDie(f: File, staged: File? = null) {
        val t = target(f, open = { killedAfter(f, 20) })
        try {
            if (staged != null) {
                AzuSafeWrite.direct(t, stage(), rescue(), staged = staged)
            } else {
                AzuSafeWrite.direct(t, stage(), rescue(), verify = { true }) { it.write(edited); true }
            }
        } catch (e: Killed) {
            return
        }
        throw AssertionError("應該在寫的中途被砍掉")
    }

    /** 這個行程留下的那一筆處理中紀錄檔 */
    private fun recordFile(): File = journalDir.listFiles()!!.single { it.name.endsWith(".rec") }

    /** 那筆紀錄之後變成讀不懂的內容（讀得出來、解不開） */
    private fun goesBad(rec: File = recordFile()): File = rec.apply { writeText("這不是紀錄") }

    /** 之前啟動已經改名留下的 .bad */
    private fun badLeftEarlier(name: String = "更早的那一筆.rec.bad"): File = File(journalDir, name).apply { writeText("這不是紀錄") }

    private val requests = ArrayList<AzuRescueCopy.Request>()

    /** 假的匯出：抄到「看得到的資料夾」，撞名就在前面加編號；空的檔存不出去（跟正式的 AzuRescueCopy.run 一樣） */
    private fun exportTo(request: AzuRescueCopy.Request): AzuRescueCopy.Result? {
        requests.add(request)
        if (!request.file.isFile || request.file.length() <= 0L) return null
        exported.mkdirs()
        var dst = File(exported, request.name)
        var i = 1
        while (dst.exists()) dst = File(exported, "${i++}-${request.name}")
        request.file.copyTo(dst)
        if (request.time > 0L) dst.setLastModified(request.time)
        return AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
    }

    private fun exportedFiles(): List<File> = (exported.listFiles() ?: emptyArray()).sortedBy { it.name }

    /** 重開 App：紀錄從資料夾重新讀進來（讀不懂的在這時候改名成 .bad），用新的行程代號救回 */
    private fun relaunch(
        now: Long = System.currentTimeMillis(),
        journal: File = journalDir,
        exportWorks: (AzuRescueCopy.Request) -> Boolean = { true },
    ): AzuDirectRecover.Done {
        AzuDirectJournal.resetForTest(journal)
        val io = AzuDirectRecover.Io(
            read = { e -> File(e.target).takeIf { it.isFile }?.inputStream() },
            open = { null },
            discard = { e -> File(e.target).delete() },
            timeOf = { e -> File(e.target).lastModified() },
            setTime = { e, t -> AzuSafeWrite.setTimeChecked(File(e.target), t) },
            export = { request -> if (exportWorks(request)) exportTo(request) else null },
        )
        return AzuDirectRecover.recover(AzuDirectJournal.all(), "next-launch", rescue(), io, now)
    }

    /** 開 App、救回做完之後的那一步（跟 AzuTempFiles 傳的東西一樣） */
    private fun sweep(
        now: Long,
        dirs: List<File> = listOf(stage(), encodeDir()),
        rescueDir: File = rescue(),
        tmps: List<Pair<File, File>>? = AzuSafeWrite.leftoverTmps(),
        exportWorks: (AzuRescueCopy.Request) -> Boolean = { true },
    ) = AzuBadRecords.sweep(dirs, rescueDir, tmps, export = { request -> if (exportWorks(request)) exportTo(request) else null }, now = now)

    /** 這個資料夾列不出檔案 */
    private fun unlistable(dir: File): File = object : File(dir.path) {
        override fun listFiles(): Array<File>? = null
    }

    /** 這個紀錄資料夾列得出來，但裡面的檔每一個都經過 [each]（拿來模擬改不了名、刪不掉） */
    private fun listing(dir: File, each: (File) -> File): File = object : File(dir.path) {
        override fun listFiles(): Array<File>? = super.listFiles()?.map(each)?.toTypedArray()
    }

    /** 編輯器的編碼暫存裡放一份（那次要寫的內容） */
    private fun encoded(bytes: ByteArray = edited): File {
        encodeDir().mkdirs()
        return File.createTempFile("enc", ".img", encodeDir()).apply { writeBytes(bytes) }
    }

    /** 照片資料夾裡留一個暫存檔，連記著它的那筆小紀錄（都是 [age] 之前的）。回傳（暫存檔, 紀錄） */
    private fun photoFolderTmp(
        name: String = ".IMG_K.jpg.1.azusave.tmp",
        bytes: ByteArray = edited,
        age: Long = 2 * day,
        entryName: String = "t1.txt",
    ): Pair<File, File> {
        val at = System.currentTimeMillis() - age
        val left = File(tmp.root, name).apply {
            writeBytes(bytes)
            setLastModified(at)
        }
        val entry = File(tmpRecords(), entryName).apply {
            parentFile!!.mkdirs()
            writeText(left.absolutePath)
            setLastModified(at)
        }
        return left to entry
    }

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    // ================================================================ 讀不懂的紀錄算不算「還沒處理完」

    @Test
    fun unreadableRecord_isPending_fromTheLaunchThatFoundIt() {
        val f = photo()
        writeAndDie(f)
        goesBad()
        AzuDirectJournal.resetForTest(journalDir)
        assertTrue("這次開 App 才發現讀不懂的：算還沒處理完", AzuDirectJournal.pendingBad())
    }

    @Test
    fun unreadableRecord_leftByAnEarlierLaunch_isStillPending() {
        // Codex：「下次啟動也算」。上次啟動已經改名成 .bad、這次沒有新的讀不懂的紀錄
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        assertEquals("不會再跟使用者說一次", 0, AzuDirectJournal.takeUnreadable())
        assertTrue("留著的 .bad 還在：還是算沒處理完", AzuDirectJournal.pendingBad())
    }

    @Test
    fun unreadableRecord_thatCannotBeRenamed_isPendingToo() {
        val f = photo()
        writeAndDie(f)
        val rec = goesBad()
        // 改不了名（儲存裝置出錯、唯讀…）：還叫原本的名字
        AzuDirectJournal.resetForTest(listing(journalDir) { object : File(it.path) { override fun renameTo(dest: File) = false } })
        assertTrue(rec.isFile)
        assertFalse(File(journalDir, rec.name + AzuDirectJournal.BAD_SUFFIX).exists())
        assertTrue("改不了名的也算還沒處理完", AzuDirectJournal.pendingBad())
    }

    @Test
    fun withOnlyReadableRecords_nothingIsPending() {
        val f = photo()
        writeAndDie(f)
        AzuDirectJournal.resetForTest(journalDir)
        assertEquals(1, AzuDirectJournal.all().size)
        assertFalse(AzuDirectJournal.pendingBad())
    }

    @Test
    fun whilePending_anyFileCountsAsStillInUse() {
        // Codex 說的原樣：紀錄改名成 .bad，卻沒有設 unlisted，uses() 保護不到
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        assertTrue("資料夾列得出來", AzuDirectJournal.listed())
        assertTrue("那筆紀錄指著哪些檔沒有人知道：一律當成還要用", AzuDirectJournal.uses(File(stage(), "direct-隨便.jpg")))
    }

    @Test
    fun named_onlyAnswersForRecordsThatCouldBeRead_evenWhilePending() {
        val f = photo()
        writeAndDie(f)
        val staged = stage().listFiles()!!.single()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        assertTrue(AzuDirectJournal.pendingBad())
        assertTrue("讀得懂的那筆指著的", AzuDirectJournal.named(staged))
        assertFalse("沒有讀得懂的紀錄指著的", AzuDirectJournal.named(File(stage(), "direct-沒人指著.jpg")))
    }

    // ================================================================ 收掉讀不懂的紀錄（clearBad）

    @Test
    fun clearBad_removesTheFiles_soTheNextLaunchIsNotPausedAgain() {
        val bad = badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        assertTrue(AzuDirectJournal.clearBad())
        assertFalse("紀錄檔真的刪掉了", bad.exists())
        AzuDirectJournal.resetForTest(journalDir)
        assertFalse("下次啟動不會再暫停", AzuDirectJournal.pendingBad())
    }

    @Test
    fun clearBad_endsThePause_inThisLaunch() {
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        AzuDirectJournal.clearBad()
        assertFalse(AzuDirectJournal.pendingBad())
        assertFalse("收掉之後照常判斷", AzuDirectJournal.uses(File(stage(), "direct-隨便.jpg")))
    }

    @Test
    fun clearBad_aRecordThatCannotBeRemoved_staysPending() {
        badLeftEarlier()
        AzuDirectJournal.resetForTest(listing(journalDir) { object : File(it.path) { override fun delete() = false } })
        assertFalse("刪不掉：不能說收掉了", AzuDirectJournal.clearBad())
        assertTrue(AzuDirectJournal.pendingBad())
    }

    @Test
    fun clearBad_aRecordThatIsAlreadyGone_countsAsCleared() {
        val bad = badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        assertTrue(bad.delete())
        assertTrue("已經不在的不用再刪", AzuDirectJournal.clearBad())
        assertFalse(AzuDirectJournal.pendingBad())
    }

    @Test
    fun clearBad_alsoRemovesTheOneThatCouldNotBeRenamed() {
        val f = photo()
        writeAndDie(f)
        val rec = goesBad()
        var stubborn = true
        AzuDirectJournal.resetForTest(listing(journalDir) { object : File(it.path) { override fun renameTo(dest: File) = if (stubborn) false else super.renameTo(dest) } })
        stubborn = false
        assertTrue(AzuDirectJournal.clearBad())
        assertFalse("還叫原本名字的那一筆也收掉（不然下次啟動又讀到它）", rec.exists())
    }

    // ================================================================ 三處清理：還沒處理完的時候都不刪

    @Test
    fun editorSave_killedHalfway_recordUnreadable_theEncodedEditSurvivesTheStartupCleanup_evenDaysLater() {
        // Codex A5 的情境：救回紀錄檔讀得出來、解不開，編輯檔還留在 azu_encode
        val f = photo()
        val enc = encoded()
        writeAndDie(f, staged = enc)
        goesBad()
        val later = System.currentTimeMillis() + 2 * day
        relaunch(now = later, exportWorks = { false })
        AzuTempFiles.cleanupCache(cache(), later)
        assertTrue("那次編輯唯一的一份不能清（原本：放超過一天就刪）", enc.isFile)
        assertArrayEquals(edited, enc.readBytes())
    }

    @Test
    fun directWrite_killedHalfway_recordUnreadable_theStagedEditSurvivesTheStartupCleanup() {
        val f = photo()
        writeAndDie(f)
        val staged = stage().listFiles()!!.single()
        goesBad()
        val later = System.currentTimeMillis() + 3 * hour
        relaunch(now = later, exportWorks = { false })
        AzuSafeWrite.cleanupDirectStage(stage(), later)
        assertTrue("暫存區那一份不能清（原本：放超過 1 小時就刪）", staged.isFile)
        assertArrayEquals(edited, staged.readBytes())
    }

    @Test
    fun photoFolderTmp_survivesTheFirstLaunch_whileTheUnreadableRecordIsPending() {
        // Codex 沒提到、最快的一處：照片資料夾裡的暫存檔，原本第一次開 App 就刪
        val (left, _) = photoFolderTmp()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("可能就是那筆紀錄指著的那一份：不能刪", left.isFile)
        assertArrayEquals(edited, left.readBytes())
    }

    @Test
    fun photoFolderTmp_itsRecordIsKeptToo_whileTheUnreadableRecordIsPending() {
        val (_, entry) = photoFolderTmp()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("除了這筆沒有人記得照片資料夾裡有那個暫存檔（原本照樣刪掉這筆）", entry.isFile)
    }

    @Test
    fun theNextLaunch_isStillPaused_whenNothingWasHandledYet() {
        // Codex：「包含下次啟動」。第一次啟動存不出去；第二次啟動（沒有新的壞紀錄）清理照樣不能刪
        val f = photo()
        val enc = encoded()
        writeAndDie(f, staged = enc)
        goesBad()
        val later = System.currentTimeMillis() + 2 * day
        relaunch(now = later, exportWorks = { false })
        sweep(later, exportWorks = { false })
        AzuTempFiles.cleanupCache(cache(), later)
        // 再下一次啟動
        relaunch(now = later + day, exportWorks = { false })
        AzuTempFiles.cleanupCache(cache(), later + day)
        assertTrue(enc.isFile)
    }

    // ---------------------------------------------------------------- azu27 第十一輪（Codex 抽查 A5）：不相關的暫存照常清

    /** 分享、動態相片、上傳圖床、編輯後分享這四個暫存資料夾各放一個舊檔（直接寫的紀錄從來不會指到這裡） */
    private fun unrelatedLeftovers(): List<File> = AzuTempFiles.DAY_OLD_DIRS.filter { it !in AzuTempFiles.WRITE_DIRS }.map { name ->
        File(cache(), "$name/舊的.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes(other)
        }
    }

    @Test
    fun unrelatedTempFolders_areCleanedAsUsual_whileTheUnreadableRecordIsPending() {
        // 原本：還有讀不懂的紀錄沒處理完（另存一直存不出去），五個暫存資料夾全部不清——分享、上傳留下的複本越積越多
        val f = photo()
        val enc = encoded()
        writeAndDie(f, staged = enc)
        goesBad()
        val shared = unrelatedLeftovers()
        assertEquals(4, shared.size)
        val later = System.currentTimeMillis() + 2 * day
        relaunch(now = later, exportWorks = { false })
        assertTrue(AzuDirectJournal.pendingBad())
        AzuTempFiles.cleanupCache(cache(), later)
        assertEquals("不相關的四個照常清掉", emptyList<String>(), shared.filter { it.exists() }.map { it.parentFile!!.name })
        assertTrue("那次編輯唯一的一份照舊不能清", enc.isFile)
        assertArrayEquals(edited, enc.readBytes())
        // 一直存不出去、再開幾次都一樣
        relaunch(now = later + day, exportWorks = { false })
        sweep(later + day, exportWorks = { false })
        val again = unrelatedLeftovers()
        AzuTempFiles.cleanupCache(cache(), later + 3 * day)
        assertEquals(emptyList<String>(), again.filter { it.exists() }.map { it.parentFile!!.name })
        assertTrue(enc.isFile)
    }

    @Test
    fun unrelatedTempFolders_areCleanedAsUsual_whenTheRecordsCannotBeListed() {
        val enc = encoded()
        val shared = unrelatedLeftovers()
        AzuDirectJournal.resetForTest(unlistable(journalDir))
        assertFalse(AzuDirectJournal.listed())
        val later = System.currentTimeMillis() + 2 * day
        AzuTempFiles.cleanupCache(cache(), later)
        assertEquals(emptyList<String>(), shared.filter { it.exists() }.map { it.parentFile!!.name })
        assertTrue("不知道還有哪些紀錄：會放直接寫內容的那個資料夾照舊不清", enc.isFile)
    }

    @Test
    fun unrelatedTempFolders_stillSpareAFileThatAReadableRecordNames() {
        // 照理不會有紀錄指到這幾個資料夾；真的有讀得懂的紀錄點名，還是不刪（旁邊沒人要的照清）
        val shared = unrelatedLeftovers()
        val used = shared.first()
        val e = AzuDirectJournal.Entry(
            "op-1", File(tmp.root, "IMG.jpg").path, false, "IMG.jpg", "", 0L, "", 0L,
            used.path, false, other.size.toLong(), "aa", t0, "別的行程", 5L,
        )
        assertTrue(AzuDirectJournal.put(e))
        AzuTempFiles.cleanupCache(cache(), System.currentTimeMillis() + 2 * day)
        assertTrue(used.isFile)
        assertEquals(emptyList<String>(), shared.drop(1).filter { it.exists() }.map { it.parentFile!!.name })
    }

    @Test
    fun unrelatedTempFolders_youngFilesAreLeftAlone() {
        // 對照組：照舊只清放超過一天的（收檔案的那個 App 可能還沒讀完）
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val shared = unrelatedLeftovers()
        AzuTempFiles.cleanupCache(cache(), System.currentTimeMillis() + day / 2)
        assertEquals(4, shared.count { it.isFile })
    }

    @Test
    fun onlyTheFoldersThatHoldDirectWrites_arePaused() {
        assertEquals(setOf(AzuTempFiles.ENCODE_DIR), AzuTempFiles.WRITE_DIRS)
        assertTrue(AzuTempFiles.DAY_OLD_DIRS.containsAll(AzuTempFiles.WRITE_DIRS))
        // 跟收拾讀不懂的紀錄時翻的資料夾對得上：它翻的（直接寫的暫存、編碼暫存）就是清理要暫停的
        val startup = code("azu/AzuTempFiles.kt")
        assertTrue(startup.contains("listOf(File(cache, AzuSafeWrite.DIRECT_STAGE_DIR), File(cache, ENCODE_DIR)),"))
        // 編輯器要寫的內容放在編碼暫存，沒有放到別的暫存資料夾
        val edit = code("activities/EditActivity.kt")
        assertTrue(edit.contains("val dir = File(cacheDir, org.fossify.gallery.azu.AzuTempFiles.ENCODE_DIR).apply { mkdirs() }"))
    }

    @Test
    fun withoutAnUnreadableRecord_theCleanupWorksAsBefore() {
        // 對照組：沒有讀不懂的紀錄時，沒有紀錄指著的照常清（上面那幾項不是靠「什麼都不清」過的）
        val enc = encoded(other)
        stage().mkdirs()
        val staged = File(stage(), "direct-舊的.jpg").apply { writeBytes(other) }
        val (left, entry) = photoFolderTmp()
        AzuDirectJournal.resetForTest(journalDir)
        val later = System.currentTimeMillis() + 2 * day
        AzuSafeWrite.cleanupDirectStage(stage(), later)
        AzuTempFiles.cleanupCache(cache(), later)
        AzuSafeWrite.cleanupLeftovers()
        assertEquals("四個都清掉", emptyList<String>(), listOf(enc, staged, left, entry).filter { it.exists() }.map { it.name })
    }

    // ================================================================ 照片資料夾暫存檔的那筆小紀錄：什麼時候留

    @Test
    fun tmpRecord_pointingAtSomethingThatIsNotOurTmp_isDroppedAsBefore() {
        val f = photo()
        val entry = File(tmpRecords(), "t9.txt").apply {
            parentFile!!.mkdirs()
            writeText(f.absolutePath)
            setLastModified(System.currentTimeMillis() - 2 * day)
        }
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.cleanupLeftovers()
        assertFalse("指著的不是暫存檔：這筆照舊收掉", entry.exists())
        assertArrayEquals("照片當然不能動", original, f.readBytes())
    }

    @Test
    fun tmpRecord_pointingAtAPhoto_neverDeletesThePhoto() {
        // azu27 第十二輪：清理改成「先看在不在、看得到的才刪」之後補的對照組。上一項有讀不懂的紀錄擋著（清理本來就暫停）；
        // 這一項什麼都沒擋：紀錄裡寫的如果是照片本身（不是 App 自己的暫存檔），照樣絕對不能刪
        val f = photo()
        val entry = File(tmpRecords(), "t9.txt").apply {
            parentFile!!.mkdirs()
            writeText(f.absolutePath)
            setLastModified(System.currentTimeMillis() - 2 * day)
        }
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("照片還在", f.isFile)
        assertArrayEquals(original, f.readBytes())
        assertFalse("指著的不是暫存檔：這筆收掉", entry.exists())
    }

    @Test
    fun tmpRecord_whoseTmpIsGone_isDroppedAsBefore() {
        val (left, entry) = photoFolderTmp()
        assertTrue(left.delete())
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.cleanupLeftovers()
        assertFalse("暫存檔已經不在：沒有東西要記", entry.exists())
    }

    @Test
    fun tmpRecord_ofATmpThatIsWaitingToBeCopied_staysWhileTheTmpIsThere_andGoesWithIt() {
        // 等著抄進原檔的暫存檔有自己的紀錄（這個行程自己留的那種不會在開 App 時處理，所以紀錄和暫存檔都還在）
        // azu27 第十三輪（Codex 抽查第十二輪 A5）：原本這裡要求「有別的紀錄記得它：這筆照舊收掉」。新的規則是「抄」紀錄還在、
        // 暫存檔又不是確定不在，兩筆紀錄都留著（補抄那一段讀不到、清理這一段又讀得到的時候，兩段看到的不一樣；
        // 見 AzuSafRound13Test 的 a5_*）。確定不在了照舊收掉——下面第二段
        val f = photo()
        val (left, entry) = photoFolderTmp()
        val copy = File(appFiles, "azu_safe_write_copy/" + Integer.toHexString(left.absolutePath.hashCode()) + ".txt").apply {
            parentFile!!.mkdirs()
            writeText(AzuSafeWrite.CopyRecord(left, f, AzuSafeWrite.processToken, left.length(), "0".repeat(64), t0).encode())
        }
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("抄的那筆紀錄還在、暫存檔還在", copy.isFile && left.isFile)
        assertTrue("暫存檔還在：記著它的這筆也留著", entry.isFile)
        // 這個行程自己抄完了（暫存檔和「抄」紀錄都收掉）：下次清理，這筆就收掉
        assertTrue(left.delete() && copy.delete())
        AzuSafeWrite.cleanupLeftovers()
        assertFalse("暫存檔確定不在：這筆收掉", entry.exists())
    }

    @Test
    fun tmpRecord_ofATmpThatAReadableRecordPointsAt_isDroppedAsBefore() {
        // 讀得懂的直接寫紀錄指著的暫存檔：救回時會照紀錄處理，這筆小紀錄照舊收掉
        val f = photo()
        val (left, entry) = photoFolderTmp()
        writeAndDie(f, staged = left)
        left.setLastModified(System.currentTimeMillis() - 2 * day)
        AzuDirectJournal.resetForTest(journalDir)
        assertTrue(AzuDirectJournal.named(left))
        AzuSafeWrite.cleanupLeftovers()
        assertTrue(left.isFile)
        assertFalse(entry.exists())
    }

    // ================================================================ leftoverTmps：哪些暫存檔交給收拾的那一步

    @Test
    fun leftoverTmps_listsTheTmpWithItsRecord() {
        val (left, entry) = photoFolderTmp()
        assertEquals(listOf(left.absolutePath to entry.absolutePath), AzuSafeWrite.leftoverTmps()!!.map { it.first.absolutePath to it.second.absolutePath })
    }

    @Test
    fun leftoverTmps_neverReturnsAFileThatIsNotOurTmp() {
        // 最要緊的一條：回傳的檔之後會被「另存出去再刪掉」——紀錄裡寫的如果是照片本身，絕對不能回傳
        val f = photo()
        File(tmpRecords(), "t9.txt").apply {
            parentFile!!.mkdirs()
            writeText(f.absolutePath)
        }
        assertEquals(emptyList<String>(), AzuSafeWrite.leftoverTmps()!!.map { it.first.name })
    }

    @Test
    fun leftoverTmps_leavesOutTmpsThatAreGone() {
        val (left, _) = photoFolderTmp()
        assertTrue(left.delete())
        assertEquals(emptyList<String>(), AzuSafeWrite.leftoverTmps()!!.map { it.first.name })
    }

    @Test
    fun leftoverTmps_leavesOutTheOnesWaitingToBeCopied() {
        val f = photo()
        val (left, _) = photoFolderTmp()
        File(appFiles, "azu_safe_write_copy/" + Integer.toHexString(left.absolutePath.hashCode()) + ".txt").apply {
            parentFile!!.mkdirs()
            writeText(AzuSafeWrite.CopyRecord(left, f, "previous-run", left.length(), "0".repeat(64), t0).encode())
        }
        assertEquals("有自己的紀錄、自己的救回", emptyList<String>(), AzuSafeWrite.leftoverTmps()!!.map { it.first.name })
    }

    @Test
    fun leftoverTmps_recordFolderThatCannotBeListed_isNull_notEmpty() {
        // 紀錄資料夾的位置上是一個檔（listFiles 回傳 null）：不知道有哪些，不能回答「沒有」
        File(appFiles, "azu_safe_write").writeText("不是資料夾")
        assertNull(AzuSafeWrite.leftoverTmps())
    }

    @Test
    fun leftoverTmps_noRecordFolderYet_isEmpty() {
        assertFalse(tmpRecords().exists())
        assertEquals(0, AzuSafeWrite.leftoverTmps()!!.size)
    }

    // ================================================================ 救援資料夾：寫入前的版本照樣另存出去

    @Test
    fun unreadableRecord_theVersionFromBeforeWriting_isStillSavedOut() {
        val f = photo()
        writeAndDie(f)
        goesBad()
        val done = relaunch(now = System.currentTimeMillis() + 2 * day)
        assertTrue(AzuDirectJournal.pendingBad())
        assertEquals("各處清理暫停，但寫入前的版本正是這時候該另存出去的", 1, done.exported)
        assertArrayEquals(original, exportedFiles().single().readBytes())
    }

    // ================================================================ 收拾（sweep）：一個一個另存，存好才刪

    /** 編輯器存檔寫到一半被砍掉、紀錄壞了，隔了兩天重開 App（寫入前的版本這時候另存出去了）。回傳（編碼暫存那一份, 現在的時間） */
    private fun editKilledHalfway_recordBad_relaunchedDaysLater(): Pair<File, Long> {
        val f = photo()
        val enc = encoded()
        writeAndDie(f, staged = enc)
        goesBad()
        val later = System.currentTimeMillis() + 2 * day
        relaunch(now = later)
        requests.clear()
        return enc to later
    }

    @Test
    fun sweep_savesTheEditOut_withItsContentIntact() {
        val (_, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        val before = exportedFiles().map { it.name }
        sweep(later)
        val saved = exportedFiles().single { it.name !in before }
        assertArrayEquals("那次編輯的結果交到使用者手上", edited, saved.readBytes())
    }

    @Test
    fun sweep_reportsHowManyWereSavedOut() {
        val (_, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        assertEquals(1, sweep(later).exported)
    }

    @Test
    fun sweep_reportsWhereTheyWent() {
        val (_, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        assertEquals("Pictures/阿梓相簿救回", sweep(later).to)
    }

    @Test
    fun sweep_namesTheCopyAfterItsTime_andKeepsItsTime() {
        val (enc, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        val at = enc.lastModified()
        sweep(later)
        val request = requests.single()
        assertEquals(AzuRescueCopy.orphanName(enc.name, at) to at, request.name to request.time)
    }

    @Test
    fun sweep_removesTheAppCopy_onlyAfterItWasSavedOut() {
        val (enc, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        sweep(later)
        assertFalse("另存好了：App 裡那一份收掉", enc.exists())
    }

    @Test
    fun sweep_whatCannotBeSavedOut_staysInTheApp() {
        val (enc, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        sweep(later, exportWorks = { false })
        assertArrayEquals("存不出去：App 裡那一份原封不動", edited, enc.readBytes())
    }

    @Test
    fun sweep_whatCannotBeSavedOut_keepsTheRecordPending() {
        val (_, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        val r = sweep(later, exportWorks = { false })
        assertEquals("還有 1 個沒處理、紀錄沒收", 1 to false, r.left to r.cleared)
        assertTrue(AzuDirectJournal.pendingBad())
    }

    @Test
    fun sweep_exportThatThrows_countsAsNotSaved_andTheRestIsStillHandled() {
        val (enc, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        val second = encoded(other)
        val r = AzuBadRecords.sweep(
            listOf(stage(), encodeDir()), rescue(), AzuSafeWrite.leftoverTmps(),
            export = { request -> if (request.file.name == enc.name) throw IllegalStateException("儲存裝置出錯") else exportTo(request) },
            now = later,
        )
        assertEquals("丟例外的那一個留著，另一個照樣另存", listOf(true, false, 1, 1), listOf(enc.isFile, second.exists(), r.exported, r.left))
    }

    @Test
    fun sweep_whenEverythingIsHandled_closesTheUnreadableRecord() {
        val (_, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        val r = sweep(later)
        assertTrue("全部處理完：收掉", r.cleared)
        assertFalse(AzuDirectJournal.pendingBad())
        assertTrue("紀錄檔也刪了", journalDir.listFiles()!!.none { it.name.endsWith(AzuDirectJournal.BAD_SUFFIX) })
    }

    @Test
    fun sweep_afterClosing_theCleanupGoesBackToNormal() {
        val (_, later) = editKilledHalfway_recordBad_relaunchedDaysLater()
        sweep(later)
        val leftover = encoded(other)
        AzuTempFiles.cleanupCache(cache(), later + 2 * day)
        assertFalse("收掉之後，沒有紀錄指著的舊暫存檔照常清", leftover.exists())
    }

    @Test
    fun sweep_aFileThatIsTooNew_isNotTouched() {
        // 剛建的：可能是現在正在存的那一張（寫好了、紀錄還沒寫進去的那一下）
        val enc = encoded()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        sweep(System.currentTimeMillis() + AzuDirectRecover.ORPHAN_AGE_MS - minute)
        assertTrue(enc.isFile)
        assertTrue("也沒有另存", requests.isEmpty())
    }

    @Test
    fun sweep_aFileThatIsTooNew_keepsTheRecordPending() {
        encoded()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + AzuDirectRecover.ORPHAN_AGE_MS - minute)
        assertEquals(1 to false, r.left to r.cleared)
        assertTrue("它可能就是那筆紀錄指著的：還不能收", AzuDirectJournal.pendingBad())
    }

    @Test
    fun sweep_aFileThatAReadableRecordStillPointsAt_isLeftToTheRecovery() {
        // 另一張照片的紀錄讀得懂：它指著的那一份由救回照紀錄處理，這裡不碰、也不擋收尾
        val f = photo()
        val enc = encoded()
        writeAndDie(f, staged = enc)
        badLeftEarlier()
        val later = System.currentTimeMillis() + 2 * day
        relaunch(now = later, exportWorks = { false })
        requests.clear()
        val r = sweep(later, rescueDir = File(tmp.root, "沒有救援資料夾"))
        assertTrue(enc.isFile)
        assertEquals("沒有另存、不算沒處理完", listOf(0, 0, 0), listOf(requests.size, r.exported, r.left))
    }

    @Test
    fun sweep_anEmptyLeftover_isJustRemoved_andDoesNotBlock() {
        val empty = encoded(ByteArray(0))
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + 2 * day)
        assertFalse("空的：沒有東西可以救", empty.exists())
        assertEquals("沒有拿去另存、不擋", listOf(0, 0, true), listOf(requests.size, r.left, r.cleared))
    }

    @Test
    fun sweep_anEmptyLeftoverThatCannotBeRemoved_keepsTheRecordPending() {
        val (left, entry) = photoFolderTmp(bytes = ByteArray(0))
        val stuck = object : File(left.path) {
            override fun delete() = false
        }
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + 2 * day, tmps = listOf(stuck to entry))
        assertEquals(1 to false, r.left to r.cleared)
        assertTrue("暫存檔還在，記著它的那筆也要留著", entry.isFile)
    }

    @Test
    fun sweep_anEmptyPhotoFolderTmp_goesTogetherWithItsRecord() {
        val (left, entry) = photoFolderTmp(bytes = ByteArray(0))
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        sweep(System.currentTimeMillis() + 2 * day)
        assertEquals(emptyList<String>(), listOf(left, entry).filter { it.exists() }.map { it.name })
    }

    @Test
    fun sweep_aPhotoFolderTmp_isSavedOut_withItsContentIntact() {
        val (left, _) = photoFolderTmp()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        sweep(System.currentTimeMillis() + 2 * day)
        assertArrayEquals(edited, exportedFiles().single().readBytes())
        assertFalse(left.exists())
    }

    @Test
    fun sweep_aPhotoFolderTmp_itsRecordGoesWithIt() {
        val (_, entry) = photoFolderTmp()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        sweep(System.currentTimeMillis() + 2 * day)
        assertFalse("暫存檔另存好、刪掉了：記著它的那筆也收掉", entry.exists())
    }

    @Test
    fun sweep_aPhotoFolderTmpThatCannotBeSavedOut_keepsItsRecord() {
        val (left, entry) = photoFolderTmp()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        sweep(System.currentTimeMillis() + 2 * day, exportWorks = { false })
        assertTrue(left.isFile && entry.isFile)
    }

    @Test
    fun sweep_aSubfolderInTheStageFolder_isLeftAlone() {
        val sub = File(stage(), "不是檔").apply { mkdirs() }
        sub.setLastModified(System.currentTimeMillis() - 2 * day)
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + 2 * day)
        assertTrue(sub.isDirectory)
        assertEquals("不拿去另存、不擋", listOf(0, 0), listOf(requests.size, r.left))
    }

    @Test
    fun sweep_aStageFolderThatCannotBeListed_keepsTheRecordPending() {
        stage().mkdirs()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + 2 * day, dirs = listOf(unlistable(stage()), encodeDir()))
        assertEquals("不知道裡面有什麼：還不能收", 1 to false, r.left to r.cleared)
    }

    @Test
    fun sweep_aStageFolderThatDoesNotExist_doesNotBlock() {
        assertFalse(stage().exists() || encodeDir().exists())
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + 2 * day)
        assertEquals("沒有那個資料夾＝裡面沒有東西", 0 to true, r.left to r.cleared)
    }

    @Test
    fun sweep_tmpRecordsThatCannotBeListed_keepTheRecordPending() {
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + 2 * day, tmps = null)
        assertEquals(1 to false, r.left to r.cleared)
    }

    @Test
    fun sweep_aVersionFromBeforeWritingStillWaitingInTheRescueFolder_keepsTheRecordPending() {
        // 寫入前的版本這次存不出去、還留在救援資料夾：那筆紀錄還不能收
        val f = photo()
        writeAndDie(f)
        stage().listFiles()!!.single().delete()
        goesBad()
        val later = System.currentTimeMillis() + 2 * day
        relaunch(now = later, exportWorks = { false })
        val r = sweep(later)
        assertEquals(1 to false, r.left to r.cleared)
    }

    @Test
    fun sweep_aHalfWrittenRescueFile_doesNotBlock() {
        // 存到一半就被砍掉的（還沒改成正式檔名＝目標還沒被打開）：不是救援檔
        rescue().mkdirs()
        File(rescue(), "before-x.jpg" + AzuSafeWrite.PART_SUFFIX).writeBytes(other)
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + 2 * day)
        assertEquals(0 to true, r.left to r.cleared)
    }

    @Test
    fun sweep_aRescueFileThatAReadableRecordPointsAt_doesNotBlock() {
        val f = photo()
        writeAndDie(f)
        badLeftEarlier()
        val later = System.currentTimeMillis() + 2 * day
        // 那一張的紀錄讀得懂，這次救不回來也存不出去：寫入前的版本留在救援資料夾，有紀錄顧著
        relaunch(now = later, exportWorks = { false })
        assertTrue(rescue().listFiles()!!.any { it.name.startsWith("before-") })
        val r = sweep(later)
        assertEquals(0 to true, r.left to r.cleared)
    }

    @Test
    fun sweep_aRescueFolderThatCannotBeListed_keepsTheRecordPending() {
        rescue().mkdirs()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + 2 * day, rescueDir = unlistable(rescue()))
        assertEquals(1 to false, r.left to r.cleared)
    }

    @Test
    fun sweep_withoutAnUnreadableRecord_touchesNothing() {
        // 平常（沒有讀不懂的紀錄）：這一步什麼都不做——沒有紀錄指著的舊暫存檔不會被另存出去，照常由清理刪掉
        val enc = encoded(other)
        val (left, entry) = photoFolderTmp()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis() + 2 * day)
        assertEquals(listOf(0, 0, false), listOf(r.exported, r.left, r.cleared))
        assertTrue("都沒動", requests.isEmpty() && enc.isFile && left.isFile && entry.isFile)
    }

    @Test
    fun sweep_whenTheRecordsCouldNotAllBeRead_touchesNothing_andDoesNotClose() {
        // 有 .bad，同時還有一筆紀錄檔讀不出來（不知道它指著哪些檔）：哪些檔有紀錄會處理分不出來，這次都不動
        val enc = encoded()
        val bad = badLeftEarlier()
        File(journalDir, "讀不出來.rec").mkdirs()
        AzuDirectJournal.resetForTest(journalDir)
        assertFalse(AzuDirectJournal.listed())
        val r = sweep(System.currentTimeMillis() + 2 * day)
        assertFalse(r.cleared)
        assertTrue("沒有另存、沒有刪、紀錄還在", requests.isEmpty() && enc.isFile && bad.isFile)
    }

    // ================================================================ 接到 App 的那幾行

    @Test
    fun app_runsTheSweep_afterTheRecovery_andBeforeAnyCleanup() {
        val startup = code("azu/AzuTempFiles.kt").substringAfter("fun cleanupInBackground(context: Context) {")
        val run = startup.indexOf("AzuDirectRecover.run(app)")
        val at = startup.indexOf("AzuBadRecords.sweep(")
        val wrong = ArrayList<String>()
        if (!(run in 0 until at)) wrong.add("救回做完才收拾（寫入前的版本先另存）")
        if (!(at in 0 until startup.indexOf("cleanupCache(cache)"))) wrong.add("收拾完才清暫存區")
        if (!(at in 0 until startup.indexOf("AzuSafeWrite.cleanupLeftovers("))) wrong.add("收拾完才清照片資料夾的暫存檔")
        val call = startup.substringAfter("AzuBadRecords.sweep(").substringBefore("} catch")
        if (!call.contains("listOf(File(cache, AzuSafeWrite.DIRECT_STAGE_DIR), File(cache, ENCODE_DIR)),\n")) wrong.add("暫存區、編碼暫存兩個資料夾都要看")
        if (!call.contains("File(app.filesDir, AzuSafeWrite.RESCUE_DIR),\n")) wrong.add("救援資料夾")
        if (!call.contains("AzuSafeWrite.leftoverTmps(),\n")) wrong.add("照片資料夾裡的暫存檔")
        if (!call.contains("export = { request -> AzuRescueExport.export(app, request) },\n")) wrong.add("另存走正式的匯出")
        if (!call.contains(
                "if (swept.exported > 0) {\n" +
                    "                    AzuNotice.postImportant(app.getString(R.string.azu_direct_bad_exported, swept.exported, swept.to ?: AzuRescueExport.shownPath))\n",
            )
        ) {
            wrong.add("另存了要告訴使用者")
        }
        assertEquals("開 App 的接線", emptyList<String>(), wrong)
    }

    @Test
    fun app_theThreeCleanups_askWhetherAFileIsStillInUse() {
        // 三處清理問的都是 uses()（讀不懂的紀錄還沒處理完時一律回答還要用），不是只看讀得懂的紀錄
        val safe = code("azu/AzuSafeWrite.kt")
        val temp = code("azu/AzuTempFiles.kt")
        val wrong = ArrayList<String>()
        if (!safe.contains("stageDir.listFiles()?.forEach { if (now - it.lastModified() > 60 * 60 * 1000L && !AzuDirectJournal.uses(it)) it.delete() }")) wrong.add("暫存區")
        // azu27 第十一輪（Codex 抽查 A5）：原本釘的是「這五個資料夾一律問 uses()」。換成更嚴的：會放直接寫內容的照舊問 uses()，
        // 而且哪幾個算、怎麼傳下去（連資料夾裡面那一層）都釘住；其他的改問 named()（行為在上面 unrelatedTempFolders_… 那幾項）
        if (!temp.contains(
                "        val inUse = if (mayHoldWrites) AzuDirectJournal.uses(f) else AzuDirectJournal.named(f)\n" +
                    "        return !inUse && f.delete()\n",
            )
        ) {
            wrong.add("放超過一天的暫存資料夾")
        }
        if (!temp.contains("    internal val WRITE_DIRS = setOf(ENCODE_DIR)\n")) wrong.add("哪些資料夾會放直接寫的內容")
        if (!temp.contains("            val mayHoldWrites = name in WRITE_DIRS\n")) wrong.add("照資料夾分")
        if (!temp.contains("                if (now - entry.lastModified() > DAY_MS) removeUnlessInUse(entry, mayHoldWrites)\n")) wrong.add("傳給清理")
        if (!temp.contains("            children.forEach { if (!removeUnlessInUse(it, mayHoldWrites)) all = false }\n")) wrong.add("資料夾裡面那一層")
        // azu27 第十二輪（Codex 抽查 A-5）：原本釘的是「不是還要用的就 tmp.delete()、照 File.exists 決定紀錄留不留」那四行。
        // 換成更嚴的：照舊問 uses()，而且「在不在」要用分三種的 tmpSeen（看得到的才刪、刪成了才算不在），結果交給 keepsTmpEntry；
        // 這幾行裡不准再直接問 File.isFile／exists（行為在最下面「暫存檔一時看不到」那幾項）
        val leftovers = safe.substringAfter("    fun cleanupLeftovers(").substringBefore("    private fun keepsTmpEntry(")
        // azu27 第十四輪（Codex 抽查第十三輪 A5）：「有沒有補抄紀錄」和「要不要等」中間多了一段（補抄紀錄壞了照暫存檔紀錄處理，
        // rescueBrokenCopy），兩行拆開釘，再要求順序：先問補抄紀錄 → 壞了的另外處理 → 問要不要等 → 看在不在、刪
        val asks = leftovers.indexOf(
            "                val copyEntry = copyJournalFor(tmp)\n" +
                "                val copying = copyEntry?.exists() == true\n",
        )
        val broken = leftovers.indexOf("                        rescueBrokenCopy(tmp, copyEntry!!, entry, setAside)\n")
        val waits = leftovers.indexOf("                val waiting = copying || AzuDirectJournal.uses(tmp)\n")
        if (!(asks in 0 until broken && broken < waits)) wrong.add("照片資料夾的暫存檔：壞掉的補抄紀錄")
        val acts = leftovers.indexOf(
            "                var seen = if (isOurTmp(tmp)) tmpSeen(tmp) else AzuDocSwap.Seen.NO\n" +
                "                if (seen == AzuDocSwap.Seen.YES && !waiting && tmp.delete()) seen = AzuDocSwap.Seen.NO\n" +
                "                if (keepsTmpEntry(tmp, copying, seen)) return@forEach\n",
        )
        if (asks < 0 || acts < waits) wrong.add("照片資料夾的暫存檔")
        val tmpLines = leftovers.substringAfter("journalDir?.listFiles()?.forEach")
        if (tmpLines.contains("tmp.isFile") || tmpLines.contains("tmp.exists()")) wrong.add("照片資料夾的暫存檔：直接問檔案在不在")
        assertEquals("清理的接線", emptyList<String>(), wrong)
    }

    @Test
    fun theNotice_existsInBothLanguages() {
        val wrong = ArrayList<String>()
        for (lang in listOf("values", "values-zh-rTW")) {
            val xml = File(root, "res/$lang/azu_strings.xml").readText()
            val line = xml.lineSequence().firstOrNull { it.contains("<string name=\"azu_direct_bad_exported\">") }
            if (line == null) {
                wrong.add("$lang 沒有這一句")
            } else {
                for (arg in listOf("%1\$d", "%2\$s")) if (!line.contains(arg)) wrong.add("$lang 少了 $arg")
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    // ================================================================ azu27 第十一輪（Codex 抽查 A-5）：暫存檔紀錄有一筆讀不出來

    /**
     * 照片資料夾裡留一個暫存檔（那次編輯的結果），記著它的那筆小紀錄現在讀不出來
     * （用「那個位置上是一個資料夾」模擬讀取失敗：readText 會丟例外）。回傳（暫存檔, 紀錄的位置）
     */
    private fun tmpWhoseRecordCannotBeRead(): Pair<File, File> {
        val (left, entry) = photoFolderTmp()
        assertTrue(entry.delete())
        assertTrue(entry.mkdirs())
        entry.setLastModified(System.currentTimeMillis() - 2 * day)
        try {
            entry.readText()
            throw AssertionError("這筆紀錄應該讀不出來")
        } catch (e: java.io.IOException) {
        }
        return left to entry
    }

    /** 那筆紀錄之後又讀得出來了 */
    private fun readableAgain(left: File, entry: File) {
        assertTrue(entry.delete())
        entry.writeText(left.absolutePath)
        entry.setLastModified(System.currentTimeMillis() - 2 * day)
    }

    @Test
    fun leftoverTmps_aRecordThatCannotBeRead_meansTheListIsNotComplete() {
        tmpWhoseRecordCannotBeRead()
        photoFolderTmp(name = ".IMG_A.jpg.2.azusave.tmp", entryName = "t2.txt")
        assertNull("有一筆讀不出來：它記著哪個暫存檔不知道，不能只回傳讀得到的那幾筆", AzuSafeWrite.leftoverTmps())
    }

    @Test
    fun sweep_aTmpRecordThatCannotBeRead_keepsTheUnreadableRecordPending() {
        tmpWhoseRecordCannotBeRead()
        val bad = badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis())
        assertEquals("沒盤點完：算還有 1 個沒處理，不收", 1 to false, r.left to r.cleared)
        assertTrue(AzuDirectJournal.pendingBad() && bad.isFile)
    }

    @Test
    fun tmpRecordThatCannotBeReadAtFirst_theEditIsNotDeletedByTheCleanupThatFollows() {
        // Codex 的情境：有讀不懂的直接寫紀錄；照片資料夾暫存檔的那筆紀錄，收拾的時候讀失敗，接著清理的時候又讀得出來。
        // 原本：收拾以為都處理完了、把讀不懂的紀錄收掉，清理就把這個暫存檔當一般殘留刪掉
        val (left, entry) = tmpWhoseRecordCannotBeRead()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        sweep(System.currentTimeMillis())
        readableAgain(left, entry)
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("那次編輯唯一的一份還在", left.isFile)
        assertArrayEquals(edited, left.readBytes())
    }

    @Test
    fun tmpRecordThatCannotBeReadAtFirst_isSavedOutOnTheNextLaunch() {
        val (left, entry) = tmpWhoseRecordCannotBeRead()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        sweep(System.currentTimeMillis())
        readableAgain(left, entry)
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("記著它的那筆也還在", entry.isFile)
        // 下一次開 App
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis())
        assertEquals(listOf(1, 0, true), listOf(r.exported, r.left, r.cleared))
        assertArrayEquals("交到使用者手上", edited, exportedFiles().single().readBytes())
        assertFalse("另存好了才收掉暫存檔和記著它的那筆", left.exists() || entry.exists())
    }

    @Test
    fun cleanup_aTmpRecordThatCannotBeRead_isKept_notDropped() {
        // 清理的時候讀失敗：這筆紀錄記著哪個暫存檔不知道，刪掉的話那個暫存檔就再也沒有人記得（也不會被另存出去）
        val (left, entry) = tmpWhoseRecordCannotBeRead()
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("紀錄留著，下次再讀", entry.exists())
        assertTrue(left.isFile)
    }

    @Test
    fun cleanup_onceTheTmpRecordCanBeReadAgain_worksAsBefore() {
        // 對照組：沒有讀不懂的直接寫紀錄時，讀得出來之後照常清（上一項不是靠「永遠不清」過的）
        val (left, entry) = tmpWhoseRecordCannotBeRead()
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.cleanupLeftovers()
        readableAgain(left, entry)
        AzuSafeWrite.cleanupLeftovers()
        assertFalse(left.exists() || entry.exists())
    }

    // ---------------------------------------------------------------- 舊版留下的「抄進原檔」紀錄讀不出來

    /** [left] 這個暫存檔等著抄進 [target] 的那筆紀錄的位置 */
    private fun copyRecordOf(left: File) = File(appFiles, "azu_safe_write_copy/" + Integer.toHexString(left.absolutePath.hashCode()) + ".txt")

    @Test
    fun cleanup_aCopyRecordThatCannotBeRead_isKept_andTheEditItNamesIsNotDeleted() {
        // 「抄進原檔抄到一半」的紀錄現在讀不出來（那個位置上是一個資料夾）：不能當成壞掉的紀錄刪掉——
        // 刪了，抄到一半的照片沒有人補，那次編輯的結果（暫存檔）下一步也被當成一般殘留清掉
        photo()
        val (left, _) = photoFolderTmp()
        val record = copyRecordOf(left).apply {
            assertTrue(mkdirs())
            setLastModified(System.currentTimeMillis() - 2 * day)
        }
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("紀錄留著，下次開 App 再讀", record.exists())
        assertTrue("那次編輯的結果還在", left.isFile)
        assertArrayEquals(edited, left.readBytes())
    }

    @Test
    fun cleanup_aCopyRecordThatReadsButIsNotARecord_isDroppedOnceTheEditIsSavedOut() {
        // 對照組：讀得出來、但內容不是紀錄的不會一直留著（上一項不是靠「一律不刪」過的）。
        // azu27 第十四輪（Codex 抽查第十三輪 A5）改嚴：原本這裡要求「照舊直接收掉」——同一次清理接著就把它護著的暫存檔
        // 當一般殘留刪掉（原本這項沒看暫存檔）。現在暫存檔紀錄還靠它護著的，先把那次編輯的結果另存出去才收，暫存檔也是另存好才刪；
        // 沒有人靠它的照舊直接收（見 AzuSafRound14Test 的 a5_*）
        photo()
        val (left, entry) = photoFolderTmp()
        val record = copyRecordOf(left).apply {
            parentFile!!.mkdirs()
            writeText("這不是紀錄")
            setLastModified(System.currentTimeMillis() - 2 * day)
        }
        val saved = ArrayList<Pair<String, ByteArray>>()
        AzuSafeWrite.exporter = { r ->
            saved.add(r.name to r.file.readBytes())
            AzuRescueCopy.Result("Pictures/阿梓相簿救回", r.name)
        }
        AzuSafeWrite.cleanupLeftovers()
        assertEquals(listOf("IMG_K-編輯後-可能不完整.jpg"), saved.map { it.first })
        assertArrayEquals("另存的是那次編輯的結果", edited, saved.single().second)
        assertFalse(record.exists())
        assertFalse(entry.exists())
        assertFalse("另存好了才刪", left.exists())
    }

    // ================================================================ azu27 第十二輪（Codex 抽查 A-5）：暫存檔一時看不到
    //
    // 原本問的是 File.isFile／exists：記憶卡、資料夾當下讀不到的時候也回答「不在」，跟真的不在分不出來。
    // 盤點（leftoverTmps）略過它 → 收拾（sweep）以為都處理完、把讀不懂的紀錄收掉 → 等它又看得到，清理就把它當一般殘留刪掉；
    // 清理的時候看不到 → 記著它的那筆紀錄被收掉，之後再也沒有人記得它。
    // 現在分三種（AzuSafeWrite.tmpSeen）：在／確定不在／無法確認；無法確認的不刪、紀錄留著、盤點算沒做完。

    private val seenYes = AzuDocSwap.Seen.YES
    private val seenNo = AzuDocSwap.Seen.NO
    private val seenUnknown = AzuDocSwap.Seen.UNKNOWN

    private fun openedSize(f: File): Long? = try {
        java.io.RandomAccessFile(f, "r").use { it.length() }
    } catch (e: Exception) {
        null
    }

    /**
     * 假的記憶卡：真的資料夾（[dir]）。拔掉（[eject]）＝整個資料夾搬到別的名字去：卡上的路徑全部看不到、列不出來，
     * 上一層列得出來、裡面卻沒有這張卡——真的機器上 /storage 就是這樣。[insert] 再搬回來，檔案一個都沒少。
     * 「儲存空間掛著嗎」照真的機器回答：卡上的資料夾＝掛著；卡的上一層（等於 /storage 那一層）系統不認得是哪個儲存空間＝沒掛著
     */
    private inner class Card {
        val dir = File(tmp.root, "card").apply { mkdirs() }
        private val away = File(tmp.root, "拔掉的卡")

        init {
            AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = { it.absolutePath != tmp.root.absolutePath })
        }

        fun eject() = assertTrue(dir.renameTo(away))

        fun insert() = assertTrue(away.renameTo(dir))
    }

    /** 記憶卡的照片資料夾裡留一個暫存檔（那次編輯的結果），連記著它的那筆小紀錄，都是 2 天前的。回傳（暫存檔, 紀錄） */
    private fun cardTmp(card: Card, name: String = ".IMG_K.jpg.1.azusave.tmp", bytes: ByteArray = edited, entryName: String = "c1.txt"): Pair<File, File> {
        val at = System.currentTimeMillis() - 2 * day
        val folder = File(card.dir, "DCIM").apply { mkdirs() }
        val left = File(folder, name).apply {
            writeBytes(bytes)
            setLastModified(at)
        }
        val entry = File(tmpRecords(), entryName).apply {
            parentFile!!.mkdirs()
            writeText(left.absolutePath)
            setLastModified(at)
        }
        return left to entry
    }

    // ---------------------------------------------------------------- tmpSeen：在／確定不在／無法確認

    @Test
    fun tmpSeen_aFileThatIsThere_isYes() {
        val (left, _) = photoFolderTmp()
        assertEquals(seenYes, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_notInAFolderThatLists_onMountedStorage_isNo() {
        val (left, _) = photoFolderTmp()
        assertTrue(left.delete())
        assertEquals("資料夾列得出來、裡面沒有它、儲存空間掛著：確定不在", seenNo, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_notInAFolderThatLists_butTheStorageIsNotMounted_isUnknown() {
        val (left, _) = photoFolderTmp()
        assertTrue(left.delete())
        AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = { false })
        assertEquals("列不到不算數：那一層不是掛著的儲存空間", seenUnknown, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_theWholeFolderIsGone_onMountedStorage_isNo() {
        // 整個相簿資料夾被刪掉了（連裡面的暫存檔）：往上一層列得出來、沒有那個資料夾——確定不在，不會永遠卡著
        val card = Card()
        val (left, _) = cardTmp(card)
        assertTrue(left.delete())
        assertTrue(left.parentFile!!.delete())
        assertEquals(seenNo, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_theCardIsOut_isUnknown_notGone() {
        // 記憶卡拔掉：往上找到列得出來的那一層（/storage）裡沒有這張卡，但那一層不是掛著的儲存空間——不能說「確定不在」
        val card = Card()
        val (left, _) = cardTmp(card)
        card.eject()
        assertFalse("這時候直接問檔案系統，答案是「不在」", left.exists())
        assertEquals(seenUnknown, AzuSafeWrite.tmpSeen(left))
        card.insert()
        assertEquals("插回來就看得到了", seenYes, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_asksAboutTheStorage_ofTheFolderItCouldList() {
        // 問「掛著嗎」的對象是列得出來的那個資料夾（不是暫存檔自己、也不是列不出來的那幾層）
        val card = Card()
        val (left, _) = cardTmp(card)
        val asked = ArrayList<String>()
        AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = { asked.add(it.absolutePath); true })
        assertTrue(left.delete())
        AzuSafeWrite.tmpSeen(left)
        assertTrue(left.parentFile!!.delete())
        AzuSafeWrite.tmpSeen(left)
        assertEquals(listOf(left.parentFile!!.absolutePath, card.dir.absolutePath), asked)
    }

    @Test
    fun tmpSeen_aFolderThatCannotBeListed_butIsStillThere_isUnknown() {
        // 資料夾自己列不出來（讀取出錯），上一層列得出來、而且看得到這個資料夾的名字：東西可能還在裡面
        val (left, _) = photoFolderTmp()
        val folder = left.parentFile!!
        AzuSafeWrite.probe = AzuSafeWrite.Probe(
            isFile = { false },
            list = { if (it.absolutePath == folder.absolutePath) null else it.list() },
            mounted = { true },
        )
        assertEquals(seenUnknown, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_nothingListsAllTheWayUp_isUnknown() {
        val (left, _) = photoFolderTmp()
        assertTrue(left.delete())
        AzuSafeWrite.probe = AzuSafeWrite.Probe(list = { null }, mounted = { true })
        assertEquals(seenUnknown, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_theNameIsListed_butItCannotBeSeenAsAFile_isUnknown() {
        // 名字在資料夾裡，卻看不出是一個檔（讀取出錯、權限）：不能說不在
        val (left, _) = photoFolderTmp()
        AzuSafeWrite.probe = AzuSafeWrite.Probe(isFile = { false }, mounted = { true })
        assertEquals(seenUnknown, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_comparesNamesWithoutCase() {
        // 記憶卡的檔案系統不分大小寫：資料夾裡列出來的名字大小寫跟紀錄記的不一樣，也算「名字在」
        val (left, _) = photoFolderTmp()
        AzuSafeWrite.probe = AzuSafeWrite.Probe(
            isFile = { false },
            list = { it.list()?.map { n -> n.uppercase() }?.toTypedArray() },
            mounted = { true },
        )
        assertEquals(seenUnknown, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_whenLookingFails_isUnknown() {
        val (left, _) = photoFolderTmp()
        assertTrue(left.delete())
        AzuSafeWrite.probe = AzuSafeWrite.Probe(list = { throw java.io.IOException("讀取出錯") }, mounted = { true })
        assertEquals(seenUnknown, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun tmpSeen_whenAskingAboutTheStorageFails_isUnknown() {
        val (left, _) = photoFolderTmp()
        assertTrue(left.delete())
        AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = { throw IllegalStateException("問不到") })
        assertEquals(seenUnknown, AzuSafeWrite.tmpSeen(left))
    }

    // ---------------------------------------------------------------- 盤點（leftoverTmps）

    @Test
    fun leftoverTmps_aTmpThatCannotBeSeenNow_meansTheListIsNotComplete() {
        val card = Card()
        cardTmp(card)
        photoFolderTmp(name = ".IMG_A.jpg.2.azusave.tmp", entryName = "t2.txt")
        card.eject()
        assertNull("有一個現在看不出來在不在：不能只回傳看得到的那幾個", AzuSafeWrite.leftoverTmps())
    }

    @Test
    fun leftoverTmps_onceTheCardIsBack_listsItAgain() {
        val card = Card()
        val (left, _) = cardTmp(card)
        card.eject()
        assertNull(AzuSafeWrite.leftoverTmps())
        card.insert()
        assertEquals(listOf(left.absolutePath), AzuSafeWrite.leftoverTmps()!!.map { it.first.absolutePath })
    }

    @Test
    fun leftoverTmps_aTmpThatIsGoneForSure_doesNotBlockTheList() {
        // 對照組：確定不在的照舊只是不列（上面不是靠「不在就一律 null」過的）
        val card = Card()
        val (left, _) = cardTmp(card)
        assertTrue(left.delete())
        assertEquals(emptyList<String>(), AzuSafeWrite.leftoverTmps()!!.map { it.first.name })
    }

    @Test
    fun leftoverTmps_aTmpThatCannotBeSeenNow_butWaitsToBeCopied_doesNotBlockTheList() {
        // 等著抄進原檔的有自己的紀錄、自己的救回，本來就不歸這份清單管：它現在看不到也不算沒盤點完
        val card = Card()
        val (left, _) = cardTmp(card)
        copyRecordOf(left).apply {
            parentFile!!.mkdirs()
            writeText(AzuSafeWrite.CopyRecord(left, File(left.parentFile, "IMG_K.jpg"), "previous-run", left.length(), "0".repeat(64), t0).encode())
        }
        card.eject()
        assertEquals(emptyList<String>(), AzuSafeWrite.leftoverTmps()!!.map { it.first.name })
    }

    // ---------------------------------------------------------------- Codex 的情境：收拾的時候卡讀不到，清理的時候又好了

    /** 有讀不懂的直接寫紀錄；記憶卡上留著那次編輯的結果。收拾（sweep）的那一下卡讀不到。回傳（卡, 暫存檔, 它的紀錄, 讀不懂的紀錄, 收拾的結果） */
    private class Out(val card: Any, val left: File, val entry: File, val bad: File, val swept: AzuBadRecords.Swept)

    private fun sweptWhileTheCardWasOut(): Out {
        val card = Card()
        val (left, entry) = cardTmp(card)
        val bad = badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        card.eject()
        val r = sweep(System.currentTimeMillis())
        card.insert()
        return Out(card, left, entry, bad, r)
    }

    @Test
    fun cardOutDuringTheSweep_theUnreadableRecordIsNotClosed() {
        val o = sweptWhileTheCardWasOut()
        assertEquals("沒盤點完：算還有 1 個沒處理，不收", 1 to false, o.swept.left to o.swept.cleared)
        assertTrue(o.bad.isFile && AzuDirectJournal.pendingBad())
    }

    @Test
    fun cardOutDuringTheSweep_backDuringTheCleanup_theEditIsNotDeleted() {
        // 原本：盤點看不到就略過 → 收拾把讀不懂的紀錄收掉 → 清理的時候卡又好了，這個暫存檔被當成一般殘留刪掉
        val o = sweptWhileTheCardWasOut()
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("那次編輯唯一的一份還在", o.left.isFile)
        assertArrayEquals(edited, o.left.readBytes())
    }

    @Test
    fun cardOutDuringTheSweep_theTmpRecordStays() {
        val o = sweptWhileTheCardWasOut()
        AzuSafeWrite.cleanupLeftovers()
        assertTrue("記著它的那筆也還在", o.entry.isFile)
    }

    @Test
    fun cardOutDuringTheSweep_theNextLaunchSavesTheEditOut_andOnlyThenClosesEverything() {
        val o = sweptWhileTheCardWasOut()
        AzuSafeWrite.cleanupLeftovers()
        // 下一次開 App，卡是好的
        AzuDirectJournal.resetForTest(journalDir)
        val r = sweep(System.currentTimeMillis())
        assertEquals(listOf(1, 0, true), listOf(r.exported, r.left, r.cleared))
        assertArrayEquals("交到使用者手上", edited, exportedFiles().single().readBytes())
        assertFalse("另存好了才收掉暫存檔、記著它的那筆、讀不懂的紀錄", o.left.exists() || o.entry.exists() || o.bad.exists())
    }

    @Test
    fun cardOutDuringTheCleanupToo_nothingIsLost_andTheRecordsStay() {
        // 收拾、清理的時候卡都讀不到：什麼都不能收
        val card = Card()
        val (left, entry) = cardTmp(card)
        val bad = badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        card.eject()
        sweep(System.currentTimeMillis())
        AzuSafeWrite.cleanupLeftovers()
        card.insert()
        assertTrue(left.isFile && entry.isFile && bad.isFile)
    }

    // ---------------------------------------------------------------- 清理（cleanupLeftovers）：沒有讀不懂的紀錄的時候

    @Test
    fun cleanup_aTmpOnACardThatIsOut_keepsItsRecord() {
        // 原本：看不到就當成不在、把記著它的那筆收掉——卡插回來之後，這個隱藏的暫存檔就永遠留在照片資料夾裡，沒有人記得
        val card = Card()
        val (_, entry) = cardTmp(card)
        AzuDirectJournal.resetForTest(journalDir)
        card.eject()
        AzuSafeWrite.cleanupLeftovers()
        assertTrue(entry.isFile)
    }

    @Test
    fun cleanup_onceTheCardIsBack_theLeftoverIsCleanedAsBefore() {
        // 對照組：沒有讀不懂的紀錄時，看得到之後照常清掉（上一項不是靠「永遠不清」過的）
        val card = Card()
        val (left, entry) = cardTmp(card)
        AzuDirectJournal.resetForTest(journalDir)
        card.eject()
        AzuSafeWrite.cleanupLeftovers()
        card.insert()
        AzuSafeWrite.cleanupLeftovers()
        assertFalse(left.exists() || entry.exists())
    }

    /** 看的那一下看不到 [left]（名字在、卻看不出是一個檔），檔案其實還在、也刪得掉 */
    private fun cannotBeSeenRightNow(left: File) {
        AzuSafeWrite.probe = AzuSafeWrite.Probe(isFile = { it.absolutePath != left.absolutePath && it.isFile }, mounted = { true })
        assertEquals(seenUnknown, AzuSafeWrite.tmpSeen(left))
    }

    @Test
    fun cleanup_aTmpThatCannotBeSeenRightNow_isNotDeleted() {
        // 看不出來在不在的不碰：就算刪的那一下它又刪得掉
        val (left, _) = photoFolderTmp()
        AzuDirectJournal.resetForTest(journalDir)
        cannotBeSeenRightNow(left)
        AzuSafeWrite.cleanupLeftovers()
        assertTrue(left.isFile)
        assertArrayEquals(edited, left.readBytes())
    }

    @Test
    fun cleanup_whileAnUnreadableRecordIsPending_aTmpThatCannotBeSeenRightNow_keepsItsRecord() {
        // 有讀不懂的紀錄（本來就不會刪暫存檔）：記著它的那筆也不能因為「看不到」就收掉
        val (left, entry) = photoFolderTmp()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        cannotBeSeenRightNow(left)
        AzuSafeWrite.cleanupLeftovers()
        assertTrue(entry.isFile)
        assertTrue(left.isFile)
    }

    @Test
    fun cleanup_aTmpThatIsSeen_andCanBeDeleted_goesWithItsRecord_withoutLookingAgain() {
        // 對照組：看得到、不是還要用的照舊刪掉，刪成了就算不在（不用再列一次資料夾），記著它的那筆跟著收掉
        val (left, entry) = photoFolderTmp()
        AzuDirectJournal.resetForTest(journalDir)
        var lists = 0
        AzuSafeWrite.probe = AzuSafeWrite.Probe(list = { lists++; it.list() }, mounted = { true })
        AzuSafeWrite.cleanupLeftovers()
        assertFalse(left.exists() || entry.exists())
        assertEquals(0, lists)
    }

    // ---------------------------------------------------------------- 收拾（sweep）：大小要打開來量

    @Test
    fun sweep_aLeftoverWhoseLengthReadsAsZero_butIsNotEmpty_isSavedOut_notJustDeleted() {
        // File.length() 在檔案一時讀不到的時候回傳 0。原本照它當成空的、沒有另存就直接刪
        val (left, entry) = photoFolderTmp()
        val flaky = object : File(left.path) {
            override fun length() = 0L
        }
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        // 另存的那一步照實際的檔讀（假的匯出會先看大小，這裡給它一個照實回答的 File）
        val r = AzuBadRecords.sweep(
            listOf(stage(), encodeDir()), rescue(), listOf(flaky to entry),
            export = { request -> exportTo(AzuRescueCopy.Request(File(request.file.path), request.name, request.time)) },
            now = System.currentTimeMillis(),
        )
        assertArrayEquals("內容交到使用者手上", edited, exportedFiles().single().readBytes())
        assertEquals(1, r.exported)
        assertFalse("另存好了才刪", left.exists() || entry.exists())
    }

    @Test
    fun sweep_aLeftoverThatCannotBeOpenedNow_isNotTouched() {
        val (left, entry) = photoFolderTmp()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = { true }, size = { if (it.absolutePath == left.absolutePath) null else openedSize(it) })
        sweep(System.currentTimeMillis())
        assertTrue("打不開＝現在讀不到：不刪", left.isFile)
        assertArrayEquals(edited, left.readBytes())
        assertTrue(entry.isFile)
        assertTrue("也沒有拿去另存", requests.isEmpty())
    }

    @Test
    fun sweep_aLeftoverThatCannotBeOpenedNow_keepsTheUnreadableRecordPending() {
        val (left, _) = photoFolderTmp()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = { true }, size = { if (it.absolutePath == left.absolutePath) null else openedSize(it) })
        val r = sweep(System.currentTimeMillis())
        assertEquals(1 to false, r.left to r.cleared)
        assertTrue(AzuDirectJournal.pendingBad())
    }

    @Test
    fun sweep_whenMeasuringFails_theLeftoverIsNotTouched() {
        val (left, _) = photoFolderTmp()
        badLeftEarlier()
        AzuDirectJournal.resetForTest(journalDir)
        AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = { true }, size = { throw java.io.IOException("讀取出錯") })
        val r = sweep(System.currentTimeMillis())
        assertTrue(left.isFile)
        assertEquals(1 to false, r.left to r.cleared)
    }

    @Test
    fun sizeNow_measuresByOpening_andSaysNullWhenItCannot() {
        val (left, _) = photoFolderTmp()
        AzuSafeWrite.probe = AzuSafeWrite.Probe()
        assertEquals(edited.size.toLong(), AzuSafeWrite.sizeNow(left))
        assertEquals("真的空的是 0", 0L, AzuSafeWrite.sizeNow(encoded(ByteArray(0))))
        assertNull("不在＝打不開", AzuSafeWrite.sizeNow(File(tmp.root, "沒有這個檔.tmp")))
        assertNull("資料夾打不開來量", AzuSafeWrite.sizeNow(tmp.root))
    }

    // ---------------------------------------------------------------- 接到正式的判斷

    @Test
    fun theRealProbe_asksAndroidAboutTheStorage_andCountsAnyDoubtAsNotMounted() {
        // 正式的「掛著嗎」只能在真機上跑（模擬器實測見決策紀錄）；這裡釘它問的是誰、問不出來怎麼算
        val safe = code("azu/AzuSafeWrite.kt")
        val body = safe.substringAfter("    private fun volumeMounted(dir: File): Boolean = try {").substringBefore("    /** 把檔案打開來量大小")
        val wrong = ArrayList<String>()
        if (!body.contains("android.os.Environment.getExternalStorageState(dir)")) wrong.add("問系統這個位置的儲存空間")
        if (!body.contains("state == android.os.Environment.MEDIA_MOUNTED || state == android.os.Environment.MEDIA_MOUNTED_READ_ONLY")) wrong.add("掛著（唯讀也算）才算")
        if (!body.contains("    } catch (_: Throwable) {\n        false\n    }")) wrong.add("問不出來算沒掛著")
        if (!safe.contains("        val mounted: (File) -> Boolean = { volumeMounted(it) },\n")) wrong.add("預設用正式的判斷")
        if (!safe.contains("        val size: (File) -> Long? = { openedSize(it) },\n")) wrong.add("預設打開來量")
        if (Regex("mounted = \\{ true \\}").findAll(safe).count() != 1 || !safe.substringAfter("    internal fun resetDirectForTest() {").substringBefore("\n    }\n").contains("probe = Probe(mounted = { true })")) {
            wrong.add("只有單元測試的重設可以一律算掛著")
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun inThisJvm_theRealProbe_cannotAskAndroid_soNothingIsEverGoneForSure() {
        // 單元測試裡沒有 Android：正式的判斷問不到，照規則算沒掛著——「不在」的暫存檔變成無法確認（安全的那一邊）
        val (left, _) = photoFolderTmp()
        assertTrue(left.delete())
        AzuSafeWrite.probe = AzuSafeWrite.Probe()
        assertEquals(seenUnknown, AzuSafeWrite.tmpSeen(left))
    }
}
