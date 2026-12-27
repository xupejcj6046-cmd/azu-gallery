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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第九輪（Codex 抽查第 1～5 項）：直接寫和開 App 救回這一段。
 *
 * 跟第八輪的測試一樣走正式的入口照情境跑（真的 AzuSafeWrite.direct 寫、中途丟 [Killed] 模擬行程被砍掉、真的 AzuDirectJournal
 * 從資料夾重新讀、真的 AzuDirectRecover.recover 救回、真的 AzuTempFiles.cleanupCache 清暫存；只有打開、讀、匯出換成假的）。
 * - 抽查 1：開 App 清暫存，處理中紀錄還指著的檔（編輯器放在 cache/azu_encode 的那一份）不能清。
 * - 抽查 2：App 裡留的那一份「現在讀不到」不等於「內容不同」，也不等於「不在了」：讀不到留著、內容不同另存不刪、確定沒有才收。
 * - 抽查 3：改記成「只差這一份」沒寫成的時候，舊紀錄和它要用的檔都要留著。
 * - 抽查 4：整份寫完了、flush／close 才丟例外：內容是完整的，不能被舊版蓋回去。
 * - 抽查 5：另存出去的「這次編輯的結果」帶它自己該有的拍攝時間（甲的），寫入前的版本帶被蓋掉那一張的（乙的）。
 */
class AzuDirectRound9Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L
    private val day = 24L * 60 * 60 * 1000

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

    private fun rescue() = File(tmp.root, "files/azu_rescue")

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

    /** 寫進 [limit] 個位元組就斷掉（一般的錯誤：AzuSafeWrite 會接住、想辦法放回） */
    private fun breaksAfter(f: File, limit: Int): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0

        override fun write(b: Int) {
            if (n++ < limit) o.write(b) else throw IOException("記憶卡被拔掉")
        }

        override fun close() = o.close()
    }

    private fun target(
        f: File,
        open: () -> OutputStream? = { FileOutputStream(f) },
        takenOf: () -> String = { AzuDirectJournal.NO_TAKEN },
        editedTakenOf: () -> String? = { null },
    ) = AzuSafeWrite.DirectTarget(
        file = f, uri = null, name = f.name,
        presence = { if (f.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE },
        open = open, read = { if (f.isFile) f.inputStream() else null },
        timeOf = { f.lastModified() }, setTime = { AzuSafeWrite.setTimeChecked(f, it) }, discard = { f.delete() },
        takenOf = takenOf, editedTakenOf = editedTakenOf,
    )

    private fun write(t: AzuSafeWrite.DirectTarget, bytes: ByteArray = edited) =
        AzuSafeWrite.direct(t, stage(), rescue(), verify = { true }) { it.write(bytes); true }

    private fun writeAndDie(t: AzuSafeWrite.DirectTarget, staged: File? = null) {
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

    private var opens = 0
    private val requests = ArrayList<AzuRescueCopy.Request>()

    /** 假的匯出：抄到「看得到的資料夾」，撞名就在前面加編號 */
    private fun exportTo(request: AzuRescueCopy.Request): AzuRescueCopy.Result {
        exported.mkdirs()
        var dst = File(exported, request.name)
        var i = 1
        while (dst.exists()) dst = File(exported, "${i++}-${request.name}")
        request.file.copyTo(dst)
        if (request.time > 0L) dst.setLastModified(request.time)
        return AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
    }

    /** 重開 App：紀錄從資料夾重新讀進來，用新的行程代號救回。[openKept]：讀 App 裡留的那一份檔 */
    private fun relaunch(
        exportWorks: (AzuRescueCopy.Request) -> Boolean = { true },
        now: Long = System.currentTimeMillis(),
        open: (File) -> OutputStream? = { FileOutputStream(it) },
        journal: File = journalDir,
        openKept: (File) -> InputStream? = { it.inputStream() },
    ): AzuDirectRecover.Done {
        AzuDirectJournal.resetForTest(journal)
        opens = 0
        requests.clear()
        val io = AzuDirectRecover.Io(
            read = { e -> File(e.target).takeIf { it.isFile }?.inputStream() },
            open = { e ->
                opens++
                open(File(e.target))
            },
            discard = { e -> File(e.target).delete() },
            timeOf = { e -> File(e.target).lastModified() },
            setTime = { e, t -> AzuSafeWrite.setTimeChecked(File(e.target), t) },
            export = { request ->
                requests.add(request)
                if (exportWorks(request)) exportTo(request) else null
            },
            openKept = openKept,
        )
        return AzuDirectRecover.recover(AzuDirectJournal.all(), "next-launch", rescue(), io, now)
    }

    /** 讓這一筆紀錄再也寫不進去（改狀態會失敗）：紀錄檔要先寫成的那個 .part 位置放一個有東西的資料夾。回傳那個資料夾 */
    private fun blockRecord(op: String): File = File(journalDir, "$op.rec.part").apply {
        mkdirs()
        File(this, "擋住").writeText("x")
    }

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    // ---------------------------------------------------------------- 抽查 1：清暫存要先問處理中紀錄

    @Test
    fun startupCleanup_keepsTheEditorsEncodedFileThatARecordStillPointsAt_evenAfterDays() {
        // 編輯器真正用的目錄：cache/azu_encode（EditActivity.azuEncodeWithExif 把編碼好的圖放這裡，再整個檔交給直接寫）
        assertEquals("azu_encode", AzuTempFiles.ENCODE_DIR)
        val encodeDir = File(cache(), AzuTempFiles.ENCODE_DIR).apply { mkdirs() }
        val encoded = File.createTempFile("enc", ".img", encodeDir).apply { writeBytes(edited) }
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }), staged = encoded)
        assertEquals("處理中紀錄的「這次要寫的內容」就是指著 azu_encode 裡那個檔", encoded.path, AzuDirectJournal.all().single().stage)
        // 隔了兩天才再開 App。那次救回：照片打不開（放不回去），兩份也都匯不出去——紀錄和兩份檔都要留著
        val later = System.currentTimeMillis() + 2 * day
        val first = relaunch(now = later, open = { null }, exportWorks = { false })
        assertEquals(1, first.waiting)
        // 沒有紀錄指著的舊暫存檔（對照組：清理真的有在清）
        val leftover = File(encodeDir, "enc-沒人要.img").apply { writeBytes(other) }
        val shared = File(cache(), "azu_share/舊的分享").apply { mkdirs() }
        File(shared, "a.jpg").writeBytes(other)
        // 救回做完之後接著清暫存（AzuTempFiles 的順序）。原本：azu_encode 裡放超過一天的一律刪，使用者那次編輯的結果就沒了
        AzuTempFiles.cleanupCache(cache(), later)
        assertTrue("紀錄還指著的那一份不能清", encoded.isFile)
        assertArrayEquals(edited, encoded.readBytes())
        assertFalse("沒有紀錄指著的照常清掉", leftover.exists())
        assertFalse("整個舊資料夾照常清掉", shared.exists())
        // 之後匯得出去了：寫入前的版本和這次編輯的結果都交得出來，確認過才收掉 App 裡的
        val second = relaunch(now = later, open = { null })
        assertEquals(1, second.exported)
        assertEquals(1, second.edited)
        assertArrayEquals(original, File(exported, "IMG_K.jpg").readBytes())
        assertArrayEquals("那次編輯的結果沒有因為隔了兩天就不見", edited, File(exported, "IMG_K-編輯後.jpg").readBytes())
        assertFalse(encoded.exists())
        assertTrue(AzuDirectJournal.all().isEmpty())
        // 紀錄收掉之後，同一個位置的檔就照常會被清
        val again = File(encodeDir, encoded.name).apply { writeBytes(edited) }
        AzuTempFiles.cleanupCache(cache(), System.currentTimeMillis() + 2 * day)
        assertFalse(again.exists())
    }

    @Test
    fun startupCleanup_keepsAFolderThatStillHoldsARecordedFile_andKeepsWhatMayHoldWritesWhenTheRecordsCannotBeListed() {
        // 資料夾裡還有紀錄要用的檔：那個檔和資料夾留著，旁邊沒人要的照清。
        // azu27 第十一輪（Codex 抽查 A5）：這一項原本把紀錄指著的檔放在 azu_share 裡（實際上直接寫的內容不會放在那裡），
        // 並要求「紀錄列不出來時連 azu_share 也什麼都不清」。現在分享、上傳那幾個資料夾不再因為紀錄的狀態暫停清理，
        // 所以情境搬到真的會放直接寫內容的編碼暫存：原本的每一個檢查都照舊，另外多檢查不相關的資料夾這時候照常清
        val dir = File(cache(), AzuTempFiles.ENCODE_DIR + "/一包").apply { mkdirs() }
        val used = File(dir, "要用.img").apply { writeBytes(edited) }
        val unused = File(dir, "不用.img").apply { writeBytes(other) }
        val e = AzuDirectJournal.Entry(
            "op-1", File(tmp.root, "IMG.jpg").path, false, "IMG.jpg", "", 0L, "", 0L,
            used.path, false, edited.size.toLong(), "aa", t0, "別的行程", 5L,
        )
        assertTrue(AzuDirectJournal.put(e))
        val later = System.currentTimeMillis() + 2 * day
        AzuTempFiles.cleanupCache(cache(), later)
        assertTrue(used.isFile)
        assertFalse(unused.exists())
        // 紀錄資料夾列不出來（不知道還有哪些紀錄）：這次什麼都不清
        val loose = File(cache(), AzuTempFiles.ENCODE_DIR + "/enc-不知道.img").apply {
            parentFile!!.mkdirs()
            writeBytes(other)
        }
        AzuDirectJournal.resetForTest(object : File(journalDir.path) {
            override fun listFiles(): Array<File>? = null
        })
        assertFalse(AzuDirectJournal.listed())
        val shared = File(cache(), "azu_share/舊的分享.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes(other)
        }
        AzuTempFiles.cleanupCache(cache(), later)
        assertTrue(loose.isFile)
        assertTrue(used.isFile)
        assertFalse("不會放直接寫內容的資料夾照常清", shared.exists())
        // 讀得到了、而且沒有紀錄指著：照常清
        AzuDirectJournal.resetForTest(journalDir)
        AzuDirectJournal.remove("op-1")
        AzuTempFiles.cleanupCache(cache(), later)
        assertFalse(loose.exists())
        assertFalse(used.exists())
        assertFalse(dir.exists())
    }

    @Test
    fun startupCleanup_isWiredAfterRecovery_andTheEditorUsesTheSameFolder() {
        // 單元測試跑不到的接線（EditActivity、AzuTempFiles.cleanupInBackground 要 Context）
        val temp = code("azu/AzuTempFiles.kt")
        val startup = temp.substringAfter("fun cleanupInBackground(context: Context) {")
        assertTrue("救回之後才清暫存", startup.indexOf("AzuDirectRecover.run(app)") in 0 until startup.indexOf("cleanupCache(cache)"))
        assertFalse("開 App 那一段不再自己整個刪", startup.contains("deleteRecursively()"))
        val encode = code("activities/EditActivity.kt").substringAfter("private fun azuEncodeWithExif(").substringBefore("\n    }")
        assertTrue(encode.contains("val dir = File(cacheDir, org.fossify.gallery.azu.AzuTempFiles.ENCODE_DIR).apply { mkdirs() }"))
        assertTrue(encode.contains("File.createTempFile(\"enc\", \".img\", dir)"))
        assertTrue(AzuTempFiles.ENCODE_DIR in AzuTempFiles.DAY_OLD_DIRS)
    }

    // ---------------------------------------------------------------- 抽查 2：讀不到 ≠ 內容不同 ≠ 不在了

    private fun sha(bytes: ByteArray) = org.fossify.commons.helpers.AzuHash.sha256(bytes)

    @Test
    fun keptFileState_tellsUnreadableDifferentAndGoneApart() {
        val dir = tmp.newFolder("kept")
        val f = File(dir, "before-a").apply { writeBytes(original) }
        val size = original.size.toLong()
        val want = sha(original)
        assertEquals(AzuDirectRecover.Kept.NONE, AzuDirectRecover.stateOf(null, size, want))
        assertEquals(AzuDirectRecover.Kept.OK, AzuDirectRecover.stateOf(f, size, want))
        // 讀不到：打不開（回傳 null、丟例外）、讀到一半出錯——檔還在，不能當成內容不同，更不能當成不在
        assertEquals(AzuDirectRecover.Kept.UNREADABLE, AzuDirectRecover.stateOf(f, size, want) { null })
        assertEquals(AzuDirectRecover.Kept.UNREADABLE, AzuDirectRecover.stateOf(f, size, want) { throw IOException("太多檔案開著") })
        val halfway: (File) -> InputStream? = { file ->
            object : InputStream() {
                val i = file.inputStream()
                var n = 0

                override fun read(): Int = if (n++ < 10) i.read() else throw IOException("讀到一半斷掉")

                override fun close() = i.close()
            }
        }
        assertEquals(AzuDirectRecover.Kept.UNREADABLE, AzuDirectRecover.stateOf(f, size, want, halfway))
        // 內容不同：整份讀得出來、有內容，大小一樣或不一樣都算
        f.writeBytes(ByteArray(original.size) { 9 })
        assertEquals(AzuDirectRecover.Kept.DIFFERENT, AzuDirectRecover.stateOf(f, size, want))
        f.writeBytes(other)
        assertEquals(AzuDirectRecover.Kept.DIFFERENT, AzuDirectRecover.stateOf(f, size, want))
        // 確定沒有東西可救：空的（整份讀得出來、0 個位元組）；紀錄本來就是空檔的不算
        f.writeBytes(ByteArray(0))
        assertEquals(AzuDirectRecover.Kept.GONE, AzuDirectRecover.stateOf(f, size, want))
        assertEquals(AzuDirectRecover.Kept.OK, AzuDirectRecover.stateOf(f, 0L, sha(ByteArray(0))))
        // 確定不存在：上一層列得出來、裡面沒有它
        assertTrue(f.delete())
        assertEquals(AzuDirectRecover.Kept.GONE, AzuDirectRecover.stateOf(f, size, want))
        // 名字在、卻不是一般的檔：讀不到
        assertTrue(f.mkdir())
        assertEquals(AzuDirectRecover.Kept.UNREADABLE, AzuDirectRecover.stateOf(f, size, want))
    }

    @Test
    fun surelyGone_onlyWhenAFolderAboveCanBeListedAndDoesNotHaveIt() {
        val base = tmp.newFolder("app")
        val dir = File(base, "azu_encode").apply { mkdirs() }
        val f = File(dir, "enc1.img")
        assertTrue("上一層在、裡面沒有它", AzuDirectRecover.surelyGone(f))
        f.writeBytes(edited)
        assertFalse(AzuDirectRecover.surelyGone(f))
        // 暫存區被系統清掉：連上一層資料夾一起不見，再上一層（App 自己寫得進去的地方）列得出來、裡面沒有那個資料夾
        assertTrue(f.delete() && dir.delete())
        assertTrue(AzuDirectRecover.surelyGone(f))
        // 往上好幾層都還沒建過（救援資料夾第一次用之前）：一路往上到第一個列得出來的，是 App 寫得進去的地方、裡面沒有往下那一層
        assertTrue(AzuDirectRecover.surelyGone(File(base, "files/azu_rescue/after-enc1.img")))
        assertEquals(AzuDirectRecover.Kept.GONE, AzuDirectRecover.stateOf(File(base, "files/azu_rescue/after-enc1.img"), 80L, "aa"))
        // 記憶卡被拔掉：掛載點整個不見，往上第一個列得出來的是 /storage——App 寫不進去的地方。不能說它不在了
        val storage = object : File(base, "storage") {
            override fun canWrite() = false
        }
        assertTrue(storage.mkdirs() && storage.list()!!.isEmpty())
        val card = under(storage, "1A2B-3C4D", "DCIM", "Camera", ".IMG.1.azusave.tmp")
        assertFalse(AzuDirectRecover.surelyGone(card))
        assertEquals(AzuDirectRecover.Kept.UNREADABLE, AzuDirectRecover.stateOf(card, 80L, "aa"))
        // 只差一層也一樣：上一層列不出來、再上一層 App 寫不進去
        assertFalse(AzuDirectRecover.surelyGone(under(storage, "卡", "x.tmp")))
        // 對照：同樣的路徑，那一層 App 寫得進去就算（差別只在寫不寫得進去）
        val own = File(base, "own").apply { mkdirs() }
        assertTrue(AzuDirectRecover.surelyGone(under(own, "1A2B-3C4D", "DCIM", "Camera", ".IMG.1.azusave.tmp")))
        // 名字在、卻不是一般的檔（這裡是資料夾）：不算不在
        val odd = File(own, "odd.img").apply { mkdirs() }
        assertFalse(AzuDirectRecover.surelyGone(odd))
        assertEquals(AzuDirectRecover.Kept.UNREADABLE, AzuDirectRecover.stateOf(odd, 80L, "aa"))
    }

    /**
     * [top] 底下一層一層往下接的路徑。每一層的「上一層」都回我們給的那個物件（java.io.File 自己的 getParentFile 會另外建一個新的，
     * 那樣 [top] 改過的 canWrite 就不見了）
     */
    private fun under(top: File, vararg names: String): File = names.fold(top) { parent, name ->
        object : File(parent, name) {
            override fun getAbsoluteFile(): File = this

            override fun getParentFile(): File = parent
        }
    }

    /** 寫到一半被砍掉 → 第一次重開：寫入前的版本匯出了、「-編輯後」那份匯不出去，留下「只差這一份」的紀錄。回傳留在救援資料夾的那一份 */
    private fun leaveEditedOnlyRecord(f: File): File {
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val first = relaunch(open = { null }, exportWorks = { !it.name.contains("編輯後") })
        assertEquals(1, first.editedWaiting)
        assertEquals(AzuDirectJournal.EDITED, AzuDirectJournal.all().single().phase)
        return rescue().listFiles()!!.single { it.name.startsWith("after-") }
    }

    @Test
    fun editedOnlyRecord_whoseCopyCannotBeReadRightNow_isKept_notDeleted_andFinishedLater() {
        for (how in listOf("null", "throws")) {
            val f = photo("IMG_$how.jpg")
            val kept = leaveEditedOnlyRecord(f)
            // 這次開 App 那一份剛好讀不到。原本：讀不到跟「內容不同」一樣對待——檔刪掉、紀錄收掉，使用者那次編輯的結果就沒了
            val done = relaunch(openKept = { if (how == "null") null else throw IOException("太多檔案開著") })
            assertTrue("$how：讀不到的不交出去", requests.isEmpty())
            assertEquals(1, done.editedWaiting)
            assertEquals(0, done.edited + done.editedDamaged + done.exported)
            assertTrue("$how：檔還在", kept.isFile)
            assertArrayEquals(edited, kept.readBytes())
            assertEquals("$how：紀錄也還在", AzuDirectJournal.EDITED, AzuDirectJournal.all().single().phase)
            assertTrue(AzuDirectRecover.tell(done).any { it.tell == AzuDirectRecover.Tell.EDITED_WAITING && it.count == 1 })
            // 下次讀得到了：照常交出去，檔名、修改時間都對
            val next = relaunch()
            assertEquals(listOf("IMG_$how-編輯後.jpg"), requests.map { it.name })
            assertEquals(t0 + 1000L, requests[0].time)
            assertEquals(1, next.edited)
            assertArrayEquals(edited, File(exported, "IMG_$how-編輯後.jpg").readBytes())
            assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
        }
    }

    @Test
    fun editedOnlyRecord_whoseCopyNoLongerMatches_isSetAsideUnderAMarkedName_neverJustDeleted() {
        val f = photo()
        val kept = leaveEditedOnlyRecord(f)
        kept.writeBytes(other)
        // 匯不出去：那一份和紀錄都留著（原本：不管匯不匯得出去，直接刪）
        val stuck = relaunch(exportWorks = { false })
        assertEquals(listOf("IMG_K-編輯後-可能不完整.jpg"), requests.map { it.name })
        assertEquals(1, stuck.editedWaiting)
        assertArrayEquals("還在 App 裡，沒被刪", other, kept.readBytes())
        assertEquals(1, AzuDirectJournal.all().size)
        // 匯得出去：照現在的樣子另存，檔名標明，不冒充成編輯的結果；確認過才收掉
        val done = relaunch()
        assertEquals(listOf("IMG_K-編輯後-可能不完整.jpg"), requests.map { it.name })
        assertEquals(1, done.editedDamaged)
        assertEquals(0, done.edited + done.editedWaiting)
        assertTrue(AzuDirectRecover.tell(done).any { it.tell == AzuDirectRecover.Tell.EDITED_DAMAGED && it.count == 1 })
        assertArrayEquals("內容原封不動交出來", other, File(exported, "IMG_K-編輯後-可能不完整.jpg").readBytes())
        assertFalse(File(exported, "IMG_K-編輯後.jpg").exists())
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
    }

    @Test
    fun editedOnlyRecord_isClosedOnlyWhenTheCopyIsSurelyGone() {
        for (how in listOf("gone", "empty", "folderGone")) {
            val f = photo("IMG_$how.jpg")
            val kept = leaveEditedOnlyRecord(f)
            when (how) {
                "gone" -> assertTrue(kept.delete())
                "empty" -> kept.writeBytes(ByteArray(0))
                else -> assertTrue(kept.delete() && rescue().delete())
            }
            val done = relaunch()
            assertTrue("$how：沒有東西可以交", requests.isEmpty())
            assertEquals(0, done.edited + done.editedDamaged + done.exported + done.editedWaiting)
            assertTrue("$how：紀錄收掉", AzuDirectJournal.all().isEmpty())
            assertTrue(rescue().listFiles().isNullOrEmpty())
        }
    }

    @Test
    fun beforeCopyThatCannotBeReadRightNow_isNotCalledLost_andEverythingStays() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val before = rescue().listFiles()!!.single { it.name.startsWith("before-") }
        val staged = stage().listFiles()!!.single()
        // 重開 App：寫入前的版本剛好讀不到（照片也打不開）。原本算成「對不上」→ 標成可能不完整匯出；檔一時看不到的還會說成「找不到」
        val done = relaunch(open = { null }, openKept = { file -> if (file.name.startsWith("before-")) throw IOException("讀不到") else file.inputStream() })
        assertTrue(requests.isEmpty())
        assertEquals(1, done.waiting)
        assertTrue(done.lost.isEmpty())
        assertEquals(0, done.damaged + done.exported + done.edited)
        assertArrayEquals(original, before.readBytes())
        assertArrayEquals(edited, staged.readBytes())
        assertEquals(1, AzuDirectJournal.all().size)
        assertArrayEquals("照片沒被動", edited.copyOf(20), f.readBytes())
        // 下次讀得到了：照常放回原樣
        val next = relaunch()
        assertEquals(1, next.restored)
        assertArrayEquals(original, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun whileRecovering_anEditedCopyThatNoLongerMatches_isSetAside_andOneThatCannotBeRead_keepsTheRecord() {
        // 內容不同：寫入前的版本照常匯出；這次要寫的那一份跟紀錄對不上——原本直接刪，現在標明另存
        val f = photo("IMG_D.jpg")
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val staged = stage().listFiles()!!.single()
        staged.writeBytes(other)
        val done = relaunch(open = { null })
        assertEquals(listOf("IMG_D.jpg", "IMG_D-編輯後-可能不完整.jpg"), requests.map { it.name })
        assertEquals(1, done.exported)
        assertEquals(1, done.editedDamaged)
        assertArrayEquals(other, File(exported, "IMG_D-編輯後-可能不完整.jpg").readBytes())
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertFalse(staged.exists())
        // 讀不到：寫入前的版本匯出了；這次要寫的那一份留著，紀錄改記成只差這一份（原本檔刪掉、紀錄收掉）
        val g = photo("IMG_U.jpg")
        writeAndDie(target(g, open = { killedAfter(g, 20) }))
        val stagedG = stage().listFiles()!!.single()
        val second = relaunch(open = { null }, openKept = { file -> if (file.name.startsWith("before-")) file.inputStream() else null })
        assertEquals(listOf("IMG_U.jpg"), requests.map { it.name })
        assertEquals(1, second.exported)
        assertEquals(1, second.editedWaiting)
        assertEquals(AzuDirectJournal.EDITED, AzuDirectJournal.all().single().phase)
        val keptG = listOf(stagedG, File(rescue(), "after-" + stagedG.name)).single { it.isFile }
        assertArrayEquals(edited, keptG.readBytes())
        val third = relaunch()
        assertEquals(listOf("IMG_U-編輯後.jpg"), requests.map { it.name })
        assertEquals(1, third.edited)
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun onTheSpot_whenTheEditedCopyCannotBeSeenButIsNotSurelyGone_theRecordStays() {
        // 寫壞了、當下放不回去；寫入前的版本匯出的那一下，救援資料夾裡那一份變成「名字在、卻讀不到」（這裡用同名的資料夾模擬）
        AzuSafeWrite.exporter = { request ->
            if (!request.name.contains("編輯後")) {
                rescue().listFiles()!!.filter { it.name.startsWith("after-") }.forEach {
                    assertTrue(it.delete())
                    assertTrue(it.mkdir())
                }
            }
            exportTo(request)
        }
        val f = photo()
        var n = 0
        val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else null }))
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertFalse(r.editedExported)
        // 原本：兩個位置都不是檔案就當成沒有這一份，紀錄直接收掉
        val e = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.EDITED, e.phase)
    }

    @Test
    fun recoveredNotice_hasTheNewLine_inBothLanguages() {
        val temp = code("azu/AzuTempFiles.kt")
        assertTrue(temp.contains("AzuDirectRecover.Tell.EDITED_DAMAGED -> app.getString(R.string.azu_direct_recovered_edited_damaged, line.count, to)"))
        for (lang in listOf("values", "values-zh-rTW")) {
            val xml = File(root, "res/$lang/azu_strings.xml").readText()
            val body = Regex("<string name=\"azu_direct_recovered_edited_damaged\">(.*?)</string>").find(xml)?.groupValues?.get(1)
                ?: throw AssertionError("$lang 沒有字串")
            assertEquals(lang, listOf("%1\$d", "%2\$s"), Regex("%\\d\\$[ds]").findAll(body).map { it.value }.toList().sorted())
            assertTrue("檔名的結尾要說對", body.contains("-可能不完整"))
        }
        assertEquals("IMG_K-編輯後-可能不完整.jpg", AzuRescueCopy.damagedName(AzuRescueCopy.editedName("IMG_K.jpg")))
    }

    // ---------------------------------------------------------------- 抽查 3：新紀錄沒寫成，舊紀錄和它要用的檔都要留著

    @Test
    fun onTheSpot_whenTheEditedOnlyRecordCannotBeWritten_theOldRecordAndBothCopiesStay() {
        var blocker: File? = null
        AzuSafeWrite.exporter = { request ->
            // 寫入前的版本匯出的那一下，空間滿了：之後紀錄再也寫不進去
            if (blocker == null) blocker = blockRecord(AzuDirectJournal.all().single().op)
            if (request.name.contains("編輯後")) null else exportTo(request)
        }
        val f = photo()
        var n = 0
        val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else null }))
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertEquals("Pictures/阿梓相簿救回", r.exportedTo)
        assertFalse(r.editedExported)
        // 原本：改記失敗照樣刪掉寫入前那一份、拿掉舊紀錄——這次編輯的結果就沒有紀錄指著（留在暫存區的之後被清掉）
        val e = AzuDirectJournal.all().single()
        assertFalse("還是舊紀錄（沒有被拿掉，也沒有改記成功）", e.phase == AzuDirectJournal.EDITED)
        val before = File(e.before)
        assertArrayEquals("舊紀錄要用的寫入前那一份還在", original, before.readBytes())
        val after = listOf(File(e.stage), File(rescue(), "after-" + File(e.stage).name)).single { it.isFile }
        assertArrayEquals("這次編輯的結果還在", edited, after.readBytes())
        assertTrue("有紀錄指著：不會被當成殘留清掉", AzuDirectJournal.uses(after) && AzuDirectJournal.uses(before))
        AzuSafeWrite.cleanupDirectStage(stage(), System.currentTimeMillis() + 3 * 60 * 60 * 1000L)
        AzuTempFiles.cleanupCache(cache(), System.currentTimeMillis() + 2 * day)
        assertTrue(after.isFile && before.isFile)
        // 下次開 App（空間有了）：照舊紀錄再做一次——寫入前的版本多匯出一份，這次編輯的結果交出來了
        blocker!!.deleteRecursively()
        val done = relaunch(open = { null })
        assertEquals(listOf("IMG_K.jpg", "IMG_K-編輯後.jpg"), requests.map { it.name })
        assertEquals(1, done.exported)
        assertEquals(1, done.edited)
        assertArrayEquals(edited, File(exported, "IMG_K-編輯後.jpg").readBytes())
        assertArrayEquals("多的那一份也是完整的寫入前版本", original, File(exported, "1-IMG_K.jpg").readBytes())
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
    }

    @Test
    fun whileRecovering_whenTheEditedOnlyRecordCannotBeWritten_theOldRecordAndBothCopiesStay() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val op = AzuDirectJournal.all().single().op
        val blocker = blockRecord(op)
        // 重開 App：放不回去，寫入前的版本匯出了，「-編輯後」匯不出去，改記又寫不進去
        val first = relaunch(open = { null }, exportWorks = { !it.name.contains("編輯後") })
        assertEquals(1, first.exported)
        assertEquals(1, first.editedWaiting)
        val e = AzuDirectJournal.all().single()
        assertFalse(e.phase == AzuDirectJournal.EDITED)
        assertArrayEquals("寫入前那一份沒有被收掉", original, File(e.before).readBytes())
        val after = listOf(File(e.stage), File(rescue(), "after-" + File(e.stage).name)).single { it.isFile }
        assertArrayEquals(edited, after.readBytes())
        // 之後寫得進去了：照舊紀錄再做一次
        blocker.deleteRecursively()
        val done = relaunch(open = { null })
        assertEquals(listOf("IMG_K.jpg", "IMG_K-編輯後.jpg"), requests.map { it.name })
        assertEquals(1, done.edited)
        assertTrue(done.lost.isEmpty())
        assertArrayEquals(edited, File(exported, "IMG_K-編輯後.jpg").readBytes())
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
    }

    // ---------------------------------------------------------------- 抽查 4：整份寫完、關檔才丟例外

    /** 全部寫進去，[at]（"flush"／"close"）的時候才丟例外——內容其實已經完整在檔案裡 */
    private fun throwsAfterWritingAll(f: File, at: String): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)

        override fun write(b: Int) = o.write(b)

        override fun write(b: ByteArray, off: Int, len: Int) = o.write(b, off, len)

        override fun flush() {
            o.flush()
            if (at == "flush") throw IOException("flush 的時候斷線")
        }

        override fun close() {
            o.close()
            if (at == "close") throw IOException("關檔的時候斷線")
        }
    }

    @Test
    fun wholeContentWritten_thenFlushOrCloseThrows_isSaved_notOverwrittenWithTheOldVersion() {
        for (at in listOf("flush", "close")) {
            // 既有的檔。原本：抄的時候一丟例外就當成沒寫成，「是這次要寫的內容的開頭一段（或整份）」成立 → 拿寫入前的版本蓋回去
            val f = photo("IMG_$at.jpg")
            var opened = 0
            val r = write(target(f, open = { opened++; throwsAfterWritingAll(f, at) }))
            assertTrue("$at：整份寫進去了，要算存好", r.ok)
            assertEquals("$at：沒有再打開一次去放回", 1, opened)
            assertArrayEquals("$at：照片是新內容", edited, f.readBytes())
            assertTrue(r.timeKept)
            assertEquals("修改時間照規則：寫入前 + 1 秒", t0 + 1000L, f.lastModified())
            assertTrue("處理中紀錄收掉了", AzuDirectJournal.all().isEmpty())
            assertTrue("寫入前的版本、暫存檔都收掉了", rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
            // 新檔（原本沒有這個檔）。原本：當成寫壞的半份刪掉
            val g = File(tmp.root, "NEW_$at.jpg")
            val r2 = write(target(g, open = { throwsAfterWritingAll(g, at) }))
            assertTrue("$at：新檔也要算存好", r2.ok)
            assertArrayEquals(edited, g.readBytes())
            assertTrue(AzuDirectJournal.all().isEmpty() && stage().listFiles().isNullOrEmpty())
        }
    }

    @Test
    fun closeThrows_andOnlyPartOfItIsThere_isStillPutBack() {
        // 沒有因此放寬：關檔丟例外、而且實際只進去前面一段——讀回來不是整份，照舊放回
        val f = photo()
        var n = 0
        val t = target(f, open = {
            if (n++ == 0) {
                object : OutputStream() {
                    val o = FileOutputStream(f)
                    var wrote = 0

                    override fun write(b: Int) {
                        if (wrote++ < 30) o.write(b)
                    }

                    override fun close() {
                        o.close()
                        throw IOException("關檔的時候斷線")
                    }
                }
            } else {
                FileOutputStream(f)
            }
        })
        val r = write(t)
        assertFalse(r.ok)
        assertTrue("放回原樣了", r.putBack)
        assertArrayEquals(original, f.readBytes())
        assertEquals(t0, f.lastModified())
    }

    @Test
    fun cannotOpenAtAll_isNeverCountedAsSaved_evenIfTheTargetAlreadyHoldsTheSameContent() {
        // 打不開＝這次沒有寫。就算目標剛好已經是同一份內容，也不是這次存成的：照舊回報沒存成、目標不動
        val f = photo(bytes = edited)
        val r = write(target(f, open = { null }))
        assertFalse(r.ok)
        assertArrayEquals(edited, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun commitDirect_withoutARecordedHash_usesTheStagedFileItself() {
        // 舊的呼叫法沒有給紀錄的雜湊：關檔丟例外時拿暫存檔自己算
        val f = photo()
        val stage = File(tmp.newFolder("st"), "s.jpg").apply { writeBytes(edited) }
        val before = AzuSafeWrite.keepBefore(rescue(), f.name, true, read = { f.inputStream() })!!
        val r = AzuSafeWrite.commitDirect(
            stage, throwsAfterWritingAll(f, "close"), before, rescue(),
            read = { f.inputStream() }, reopen = { FileOutputStream(f) },
        )
        assertEquals(AzuSafeWrite.Direct.OK, r)
        assertArrayEquals(edited, f.readBytes())
    }

    @Test
    fun puttingBack_wholeOldVersionWritten_thenCloseThrows_countsAsPutBack_notAsStuck() {
        // 同一類的另一頭：寫壞了、放回寫入前的版本時，整份放回去了、關檔才丟例外。原本算成放不回去——
        // 照片明明完好，卻另外匯出兩份，而且這一張到重開 App 之前都不能再寫
        val got = collectExports()
        val f = photo()
        var n = 0
        val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else throwsAfterWritingAll(f, "close") }))
        assertFalse(r.ok)
        assertTrue("放回原樣了", r.putBack)
        assertArrayEquals(original, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertTrue("沒有東西需要匯出", got.isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
        // 這一張之後照常可以再存
        val again = write(target(f))
        assertTrue(again.ok)
        assertArrayEquals(edited, f.readBytes())
        // 沒有因此放寬：關檔丟例外、而且實際只放回前面一段——讀回來不是寫入前的版本，照舊當成放不回去、兩份都交出來
        val g = photo("IMG_H.jpg")
        var m = 0
        val half = write(target(g, open = {
            if (m++ == 0) {
                breaksAfter(g, 2)
            } else {
                object : OutputStream() {
                    val o = FileOutputStream(g)
                    var wrote = 0

                    override fun write(b: Int) {
                        if (wrote++ < 10) o.write(b)
                    }

                    override fun close() {
                        o.close()
                        throw IOException("關檔的時候斷線")
                    }
                }
            }
        }))
        assertEquals(AzuSafeWrite.Direct.RESCUED, half.direct)
        assertEquals(listOf("IMG_H.jpg", "IMG_H-編輯後.jpg"), got.map { it.name })
    }

    @Test
    fun whileRecovering_wholeOldVersionPutBack_thenCloseThrows_countsAsRestored() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        // 重開 App：放回寫入前的版本，整份寫進去了、關檔才丟例外。原本算成放不回去，兩份都另外匯出
        val done = relaunch(open = { throwsAfterWritingAll(it, "close") })
        assertEquals(1, opens)
        assertEquals(1, done.restored)
        assertEquals(0, done.exported + done.edited + done.waiting + done.editedWaiting)
        assertTrue(requests.isEmpty())
        assertArrayEquals(original, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
    }

    // ---------------------------------------------------------------- 抽查 5：兩份各帶各的拍攝時間

    private val takenOfB = AzuDirectJournal.takenCode(AzuTakenKeep.Taken.Value(t0 - 5000L))
    private val takenOfA = AzuDirectJournal.takenCode(AzuTakenKeep.Taken.Value(t0 - 90L * day))

    private fun collectExports(editedWorks: Boolean = true): ArrayList<AzuRescueCopy.Request> {
        val got = ArrayList<AzuRescueCopy.Request>()
        AzuSafeWrite.exporter = { request ->
            got.add(request)
            if (!editedWorks && request.name.contains("編輯後")) null else exportTo(request)
        }
        return got
    }

    @Test
    fun savingAOverB_theRescuedEditCarriesAsDate_andTheVersionFromBeforeCarriesBs() {
        // 把甲另存、蓋到日期不同的乙上，寫壞了、當下放不回去。乙寫入前的版本帶乙的日期；「-編輯後」的內容是甲的，要帶甲的
        // （原本兩份都帶乙的：Android 8～10 App 會把這個值寫進媒體庫，救回的那一份就排到乙的日期去）
        val got = collectExports()
        val f = photo()
        var n = 0
        val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else null }, takenOf = { takenOfB }, editedTakenOf = { takenOfA }))
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertEquals(listOf("IMG_K.jpg", "IMG_K-編輯後.jpg"), got.map { it.name })
        assertEquals("寫入前的版本：乙的", takenOfB, got[0].taken)
        assertEquals("這次編輯的結果：甲的", takenOfA, got[1].taken)
    }

    @Test
    fun savingAOverB_killedHalfway_theRecordKeepsBothDates_andRecoveryUsesTheRightOneForEachCopy() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }, takenOf = { takenOfB }, editedTakenOf = { takenOfA }))
        // 紀錄從資料夾重新讀進來，兩個日期都在
        AzuDirectJournal.resetForTest(journalDir)
        val e = AzuDirectJournal.all().single()
        assertEquals(takenOfB, e.taken)
        assertEquals(takenOfA, e.editedTaken)
        // 重開 App：放不回去，兩份都匯出
        val done = relaunch(open = { null })
        assertEquals(listOf("IMG_K.jpg", "IMG_K-編輯後.jpg"), requests.map { it.name })
        assertEquals(takenOfB, requests[0].taken)
        assertEquals(takenOfA, requests[1].taken)
        assertEquals(1, done.exported + 0)
        assertEquals(1, done.edited)
    }

    @Test
    fun savingAOverB_theEditedOnlyRecordStillKnowsAsDate() {
        // 「-編輯後」第一次匯不出去（當場、開 App 救回兩條路），之後補的那一次帶的還是甲的日期
        val got = collectExports(editedWorks = false)
        val f = photo("IMG_S.jpg")
        var n = 0
        write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else null }, takenOf = { takenOfB }, editedTakenOf = { takenOfA }))
        assertEquals(listOf(takenOfB, takenOfA), got.map { it.taken })
        relaunch()
        assertEquals(listOf("IMG_S-編輯後.jpg"), requests.map { it.name })
        assertEquals(takenOfA, requests[0].taken)

        val g = photo("IMG_R.jpg")
        writeAndDie(target(g, open = { killedAfter(g, 20) }, takenOf = { takenOfB }, editedTakenOf = { takenOfA }))
        relaunch(open = { null }, exportWorks = { !it.name.contains("編輯後") })
        assertEquals(listOf(takenOfB, takenOfA), requests.map { it.taken })
        relaunch()
        assertEquals(listOf("IMG_R-編輯後.jpg"), requests.map { it.name })
        assertEquals(takenOfA, requests[0].taken)
    }

    @Test
    fun filePathWrites_takeTheEditedDateFromWhatThisOperationRegistered() {
        // 正式的接線：檔案路徑的目標（AzuSafeWrite.fileTarget，編輯、另存、旋轉、縮小都用它）自己去問 AzuTakenKeep 這次登記了什麼
        val got = collectExports()
        val f = photo()
        // 另存：動手前登記「這個路徑寫完之後該有的拍攝時間」＝來源（甲）的
        val op = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(f.path, AzuTakenKeep.Taken.Value(t0 - 90L * day), op, source = File(tmp.root, "甲.jpg").path)
        var n = 0
        val t = AzuSafeWrite.fileTarget(
            f.path,
            exists = { f.exists() },
            open = { if (n++ == 0) breaksAfter(f, 2) else null },
            read = { if (f.isFile) f.inputStream() else null },
            // 目標寫入前媒體庫的值（乙的）
            takenOf = { takenOfB },
        )
        val r = AzuSafeWrite.direct(t, stage(), rescue(), verify = { true }) { it.write(edited); true }
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertEquals(listOf(takenOfB, takenOfA), got.map { it.taken })
        // 沒登記的（或登記的已經是上一個動作寫完的）：照舊兩份都用目標寫入前的值
        assertNull(AzuDirectJournal.plannedTakenCode(File(tmp.root, "沒登記.jpg").path))
        AzuTakenKeep.commit(f.path, op)
        assertNull("已經寫完的登記不算這次的", AzuDirectJournal.plannedTakenCode(f.path))
        // 寫進既有檔那條（AzuSafeWrite.replace → writeInto）用的也是 fileTarget，沒有另外蓋掉這個預設值
        val writeInto = code("azu/AzuSafeWrite.kt").substringAfter("private fun writeInto(").substringBefore("\n    }")
        assertTrue(writeInto.contains("val t = fileTarget("))
        assertFalse(writeInto.contains("editedTakenOf"))
        val recoverTarget = code("azu/AzuDirectRecover.kt").substringAfter("fun Context.azuDirectTarget(").substringBefore("\n)")
        assertTrue(recoverTarget.contains("AzuSafeWrite.fileTarget("))
        assertFalse(recoverTarget.contains("editedTakenOf"))
    }

    @Test
    fun withoutASeparateDate_bothCopiesStillCarryTheDateFromBeforeWriting() {
        // 沒另外登記的寫入（存回別的 App 給的網址、舊紀錄）：照舊，兩份用同一個值
        val got = collectExports()
        val f = photo()
        var n = 0
        write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else null }, takenOf = { takenOfB }))
        assertEquals(listOf(takenOfB, takenOfB), got.map { it.taken })
    }

    @Test
    fun record_keepsTheNewFieldAtTheEnd_andOldRecordsStillRead() {
        val e = AzuDirectJournal.Entry(
            "op-e", "/sdcard/DCIM/a.jpg", false, "a.jpg", "/files/azu_rescue/before-x", 64L, "aa", t0,
            "/cache/azu_encode/enc1.img", false, 80L, "bb", t0 + 1000L, "行程", 5L, taken = takenOfB, editedTaken = takenOfA,
        )
        assertEquals(takenOfA, e.takenForEdited)
        val lines = e.encode().split("\n")
        assertEquals("新欄位是第 20 行，前面 19 行的位置都沒動", 20, lines.size)
        assertEquals(takenOfA, lines[19])
        assertEquals(takenOfB, lines[17])
        assertEquals(e, AzuDirectJournal.Entry.decode(e.encode()))
        // 舊紀錄（第八輪寫的，19 行）：讀得進來，「-編輯後」照舊用寫入前的值；再寫出去還是 19 行
        val old = AzuDirectJournal.Entry.decode(lines.take(19).joinToString("\n"))!!
        assertNull(old.editedTaken)
        assertEquals(takenOfB, old.takenForEdited)
        assertEquals(19, old.encode().split("\n").size)
        assertEquals(old, AzuDirectJournal.Entry.decode(old.encode()))
        // 改記成「只差這一份」：兩個日期都留著。只差修改時間的紀錄不帶拍攝時間
        val only = AzuDirectJournal.editedOnly(e)
        assertEquals(listOf(takenOfB, takenOfA), listOf(only.taken, only.editedTaken))
        assertEquals(only, AzuDirectJournal.Entry.decode(only.encode()))
    }

    @Test
    fun timeOnlyRecords_doNotCarryTheEditedDate() {
        // 內容寫好了、只有修改時間改不上去：留下的紀錄只管修改時間
        val f = photo()
        val t = AzuSafeWrite.DirectTarget(
            file = f, uri = null, name = f.name,
            presence = { AzuSafeWrite.Presence.HAS },
            open = { FileOutputStream(f) }, read = { f.inputStream() },
            timeOf = { f.lastModified() }, setTime = { false },
            takenOf = { takenOfB }, editedTakenOf = { takenOfA },
        )
        val r = write(t)
        assertTrue(r.ok)
        assertFalse(r.timeKept)
        val e = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, e.phase)
        assertEquals(AzuDirectJournal.NO_TAKEN, e.taken)
        assertNull(e.editedTaken)
    }
}
