package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * azu27 第七輪（Codex 第 17 項；原則 5「所有會截斷既有照片的路徑都走同一套交易」）。
 *
 * AzuSafeWrite.replace() 寫進既有檔那條，原本自己記一筆「抄」的紀錄就清空原檔抄進去：沒有寫入前的版本，
 * 抄到一半被砍掉下次只會「補抄完」，原檔變成亂碼也照樣蓋，紀錄寫不進去就改用改名換上。現在走直接寫的交易（AzuSafeWrite.direct）。
 * 這裡全部是照情境順序跑的行為測試：用真的 replace() 寫真的檔，換掉「打開目標」這一步模擬斷掉、被砍掉，
 * 再像重開 App 一樣救回（AzuDirectRecover），最後比位元組、修改時間、App 裡有沒有殘留。
 * 後半（Codex 第 15 項）：別的 App 指定、已經有內容的輸出位置，讀不到修改時間就不寫。
 */
class AzuReplaceInPlaceTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L
    private val original = ByteArray(5000) { (it * 31).toByte() }
    private val edit1 = ByteArray(7000) { (it * 7 + 1).toByte() }
    private val edit2 = ByteArray(6500) { (it * 13 + 5).toByte() }

    /** 別的 App 寫進去的內容 */
    private val other = ByteArray(3000) { 42 }

    /** 行程被砍掉（不是一般的錯誤：交易不會接住它、不會放回） */
    private class Killed : Error()

    private lateinit var files: File
    private lateinit var journalDir: File
    private lateinit var dir: File
    private val exported by lazy { File(tmp.root, "Pictures/阿梓相簿救回") }

    @Before
    fun setUp() {
        AzuSafeWrite.resetDirectForTest()
        files = tmp.newFolder("app_files")
        journalDir = tmp.newFolder("direct_pending")
        dir = tmp.newFolder("DCIM")
        AzuSafeWrite.init(files)
        AzuDirectJournal.resetForTest(journalDir)
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
    }

    private fun rescue() = File(files, AzuSafeWrite.RESCUE_DIR)

    private fun photo(name: String = "photo.jpg", bytes: ByteArray = original): File = File(dir, name).apply {
        writeBytes(bytes)
        setLastModified(t0)
    }

    private fun leftovers() = dir.listFiles()!!.filter { it.name.endsWith(".azusave.tmp") }

    private fun save(f: File, bytes: ByteArray, stamp: AzuSafeWrite.Stamp? = null, expect: AzuHash.Copied? = null) =
        AzuSafeWrite.replace(f, verify = { true }, stamp = stamp, expect = expect) { it.write(bytes); true }

    /** 寫進 [limit] 個位元組之後行程就被砍掉 */
    private fun killedAfter(f: File, limit: Int): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0
        override fun write(b: Int) {
            if (n++ >= limit) {
                o.flush()
                throw Killed()
            }
            o.write(b)
        }

        override fun close() = o.close()
    }

    /** 寫進 [limit] 個位元組就斷掉（一般的錯誤：交易會接住、想辦法放回） */
    private fun breaksAfter(f: File, limit: Int): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0
        override fun write(b: Int) {
            if (n++ < limit) o.write(b) else throw IOException("記憶卡被拔掉")
        }

        override fun close() = o.close()
    }

    /** 模擬寫到一半行程被砍掉：replace() 自己回不來（測試裡它把 Killed 當成失敗回傳），紀錄、暫存檔、半張照片都留在原地 */
    private fun saveAndDie(f: File, bytes: ByteArray, after: Int = 20) {
        AzuSafeWrite.openTargetForTest = { killedAfter(it, after) }
        try {
            save(f, bytes)
        } catch (e: Killed) {
        }
        AzuSafeWrite.openTargetForTest = null
        assertEquals("照片只剩新內容的開頭一段", after.toLong(), f.length())
        assertEquals("處理中紀錄還在", 1, AzuDirectJournal.all().size)
    }

    private val requests = ArrayList<AzuRescueCopy.Request>()

    private fun export(request: AzuRescueCopy.Request): AzuRescueCopy.Result {
        requests.add(request)
        exported.mkdirs()
        var dst = File(exported, request.name)
        var i = 1
        while (dst.exists()) dst = File(exported, "${i++}-${request.name}")
        request.file.copyTo(dst)
        if (request.time > 0L) dst.setLastModified(request.time)
        return AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
    }

    /** 重開 App：紀錄從資料夾重新讀進來，用新的行程代號救回 */
    private fun relaunch(): AzuDirectRecover.Done {
        AzuDirectJournal.resetForTest(journalDir)
        val io = AzuDirectRecover.Io(
            read = { e -> File(e.target).takeIf { it.isFile }?.inputStream() },
            open = { e -> FileOutputStream(File(e.target)) },
            discard = { e -> File(e.target).delete() },
            timeOf = { e -> File(e.target).lastModified() },
            setTime = { e, t -> AzuSafeWrite.setTimeChecked(File(e.target), t) },
            export = { request -> export(request) },
        )
        return AzuDirectRecover.recover(AzuDirectJournal.all(), "next-launch", rescue(), io, System.currentTimeMillis())
    }

    private fun assertNothingLeftInTheApp() {
        assertTrue("照片資料夾裡沒有暫存檔", leftovers().isEmpty())
        assertTrue("App 裡沒有留著寫入前的版本", rescue().listFiles().isNullOrEmpty())
        assertTrue("沒有處理中紀錄", AzuDirectJournal.all().isEmpty())
        assertTrue("不再寫舊的「抄」紀錄", File(files, "azu_safe_write_copy").listFiles().isNullOrEmpty())
    }

    // ---------------------------------------------------------------- 正常存檔

    @Test
    fun overwrite_isOneTransaction_sameFile_plusOneSecond_nothingLeft() {
        val f = photo()
        // 同一個檔案的第二個名字（硬連結）：寫進原本那個檔，兩個名字都看到新內容
        val link = File(tmp.newFolder("links"), "same.jpg")
        java.nio.file.Files.createLink(link.toPath(), f.toPath())
        val stamp = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(f, edit1, stamp))
        assertArrayEquals(edit1, f.readBytes())
        assertArrayEquals("要寫進原本那個檔，不是換一個新檔上去", edit1, link.readBytes())
        assertEquals("內容換過：寫入前的修改時間 + 1 秒", t0 + 1000L, f.lastModified())
        assertTrue("走的是直接寫的交易，結果記在 stamp", stamp.direct?.ok == true)
        assertEquals(t0 + 1000L, stamp.time)
        assertTrue(stamp.applied)
        assertNothingLeftInTheApp()
        assertTrue(File(files, "azu_safe_write").listFiles().isNullOrEmpty())
    }

    // ---------------------------------------------------------------- 寫到一半被砍掉（Codex 第八節 P0）

    @Test
    fun killedHalfway_nextLaunchPutsBackThePreviousEdit() {
        // P0「既有檔覆寫中被殺掉 → 還原上一次編輯後版本」：原本下次開 App 是把這次的內容「補抄完」，沒有寫入前的版本可以放回
        val f = photo()
        assertEquals(AzuSafeWrite.Result.OK, save(f, edit1))
        val afterFirst = f.lastModified()
        saveAndDie(f, edit2)
        val done = relaunch()
        assertEquals(1, done.restored)
        assertArrayEquals("放回上一次編輯後的版本（不是原圖，也不是半張）", edit1, f.readBytes())
        assertEquals("修改時間也放回那次寫入前的", afterFirst, f.lastModified())
        assertFalse("放得回去就不用匯出", exported.exists())
        assertNothingLeftInTheApp()
    }

    @Test
    fun killedHalfway_thenChangedByAnotherApp_isNotOverwritten_bothVersionsAreExported() {
        // 被砍掉之後、下次開 App 之前，別的 App 存了別的內容進來：不能拿舊內容蓋回去（原則 4），寫入前的版本和這次編輯的結果都另存
        val f = photo()
        saveAndDie(f, edit1)
        f.writeBytes(other)
        f.setLastModified(System.currentTimeMillis() + 3_600_000L)
        val done = relaunch()
        assertEquals(0, done.restored + done.restoredNoTime)
        assertEquals(1, done.exported)
        assertArrayEquals("別的 App 的內容留著", other, f.readBytes())
        assertArrayEquals("寫入前的版本在看得到的資料夾", original, File(exported, "photo.jpg").readBytes())
        assertEquals("帶寫入前的修改時間", t0, File(exported, "photo.jpg").lastModified())
        assertArrayEquals("這次編輯的結果也存了一份", edit1, File(exported, AzuRescueCopy.editedName("photo.jpg")).readBytes())
        assertNothingLeftInTheApp()
    }

    @Test
    fun cleanup_neverDeletesTheTempFileAPendingWriteStillNeeds() {
        // 被砍掉之後留在照片資料夾裡的暫存檔是「這次編輯的結果」唯一完整的一份，救回時要拿它核對、匯出：
        // 開 App 清殘留暫存檔的那一步不能先把它刪了（就算它的清理紀錄已經放很久）
        val f = photo()
        saveAndDie(f, edit1)
        val left = leftovers().single()
        File(files, "azu_safe_write").listFiles()?.forEach { it.setLastModified(System.currentTimeMillis() - 600_000L) }
        AzuSafeWrite.cleanupLeftovers(verify = { true })
        assertTrue("處理中紀錄還指著它", left.isFile)
        assertArrayEquals(edit1, left.readBytes())
        assertEquals(1, relaunch().restored)
        assertArrayEquals(original, f.readBytes())
        assertNothingLeftInTheApp()
    }

    @Test
    fun leftoverTempFileOfAnOverwrite_isExportedWithThePhotosExtension() {
        // 寫進既有檔的暫存檔叫「.原檔名.計數.azusave.tmp」，搬進救援資料夾之後前面多「after-」。沒有紀錄指著它的時候（紀錄壞了）
        // 匯出的檔名要用照片的副檔名、標「編輯後」——照舊的算法副檔名會是 tmp，相簿和媒體庫都不認得
        val t = 1700000000000L
        val day = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date(t))
        assertEquals("阿梓相簿救回-$day-編輯後.jpg", AzuRescueCopy.orphanName("after-.IMG_0001.jpg.1f.azusave.tmp", t))
        assertEquals("阿梓相簿救回-$day-編輯後.png", AzuRescueCopy.orphanName("after-.照片 (1).png.a.azusave.tmp", t))
        assertEquals("阿梓相簿救回-$day-編輯後.webp", AzuRescueCopy.orphanName("after-3f2a.webp", t))
        assertEquals("阿梓相簿救回-$day.jpg", AzuRescueCopy.orphanName("before-3f2a.jpg", t))
        // 真的寫一次、被砍掉：留在照片資料夾裡的暫存檔就是這個樣子
        val f = photo()
        saveAndDie(f, edit1)
        val left = leftovers().single()
        assertEquals("阿梓相簿救回-$day-編輯後.jpg", AzuRescueCopy.orphanName("after-" + left.name, t))
        assertEquals(1, relaunch().restored)
        assertNothingLeftInTheApp()
    }

    // ---------------------------------------------------------------- 行程還活著、寫壞了

    @Test
    fun writeBreaksHalfway_isPutBack_andTheReasonIsReported() {
        val f = photo()
        var first = true
        AzuSafeWrite.openTargetForTest = { file ->
            if (first) {
                first = false
                breaksAfter(file, 20)
            } else {
                FileOutputStream(file)
            }
        }
        val stamp = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.FAILED, save(f, edit1, stamp))
        assertArrayEquals("內容放回寫入前的樣子", original, f.readBytes())
        assertEquals("修改時間也放回", t0, f.lastModified())
        val r = stamp.direct
        assertNotNull("沒寫成的原因要交給上層（原本只有一個 FAILED）", r)
        assertTrue(r!!.putBack && r.timeKept)
        assertNothingLeftInTheApp()
    }

    @Test
    fun writeBreaks_andCannotBePutBack_exportsBothVersions_andStopsWritingThatPhoto() {
        val f = photo()
        AzuSafeWrite.openTargetForTest = { file -> breaksAfter(file, 20) }
        AzuSafeWrite.exporter = { request -> export(request) }
        val told = ArrayList<String>()
        AzuSafeWrite.onRescued = { name, _ -> told.add(name) }
        val stamp = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.FAILED, save(f, edit1, stamp))
        val r = stamp.direct!!
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertEquals("Pictures/阿梓相簿救回", r.exportedTo)
        assertTrue("這次編輯的結果也匯出了", r.editedExported)
        assertArrayEquals("寫入前的版本一個位元都不差", original, File(exported, "photo.jpg").readBytes())
        assertEquals(t0, File(exported, "photo.jpg").lastModified())
        assertArrayEquals(edit1, File(exported, AzuRescueCopy.editedName("photo.jpg")).readBytes())
        assertEquals("放不回去當下要讓使用者確實看到", listOf("photo.jpg"), told)
        assertNothingLeftInTheApp()
        // 這張這次 App 開著的期間不再直接寫
        AzuSafeWrite.openTargetForTest = null
        val again = AzuSafeWrite.Stamp()
        val now = f.readBytes()
        assertEquals(AzuSafeWrite.Result.FAILED, save(f, edit2, again))
        assertEquals(AzuSafeWrite.Why.BLOCKED, again.direct!!.why)
        assertArrayEquals(now, f.readBytes())
    }

    // ---------------------------------------------------------------- 存不下寫入前的版本、記不下紀錄：不寫

    // （處理中紀錄記不下來就不寫：AzuSafeWriteTest.recordCannotBeWritten_refuses_originalNeverTouched）

    @Test
    fun rescueFolderFull_refuses_andThePhotoIsUntouched() {
        AzuSafeWrite.rescueCap = 100L
        val f = photo()
        val stamp = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.FAILED, save(f, edit1, stamp))
        assertEquals(AzuSafeWrite.Why.RESCUE_FULL, stamp.direct!!.why)
        assertArrayEquals(original, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertNothingLeftInTheApp()
    }

    // ---------------------------------------------------------------- 要蓋掉的應該是哪一份（復原原圖用；Codex 第 11 項、原則 3）

    @Test
    fun expect_theFileIsNoLongerTheOneThatWasChecked_refusesBeforeOpening() {
        val f = photo()
        val checked = AzuSafeWrite.hashOf(f)!!
        // 核對完、動手之前，別的 App 改了它
        f.writeBytes(other)
        f.setLastModified(t0 + 5000L)
        var opens = 0
        AzuSafeWrite.openTargetForTest = { file ->
            opens++
            FileOutputStream(file)
        }
        val stamp = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.FAILED, save(f, edit1, stamp, expect = checked))
        assertEquals(AzuSafeWrite.Why.CHANGED, stamp.direct!!.why)
        assertEquals("沒有打開過（打開就清空）", 0, opens)
        assertArrayEquals(other, f.readBytes())
        assertEquals(t0 + 5000L, f.lastModified())
        assertNothingLeftInTheApp()
        // 還是核對過的那一份：照寫
        val g = photo("b.jpg")
        assertEquals(AzuSafeWrite.Result.OK, save(g, edit1, expect = AzuSafeWrite.hashOf(g)))
        assertArrayEquals(edit1, g.readBytes())
    }

    // ---------------------------------------------------------------- 寫好之後通知（原圖備份的身分紀錄用；Codex 第 11 項）

    @Test
    fun onWritten_tellsWhatWasThereBefore_andWhatWasWritten() {
        class Call(val path: String, val before: AzuHash.Copied?, val wrote: AzuHash.Copied?)

        val calls = ArrayList<Call>()
        AzuSafeWrite.tracked = { true }
        AzuSafeWrite.onWritten = { path, before, wrote -> calls.add(Call(path, before, wrote)) }
        val f = photo()
        val before = AzuSafeWrite.hashOf(f)
        assertEquals(AzuSafeWrite.Result.OK, save(f, edit1))
        assertEquals(1, calls.size)
        assertEquals(f.absolutePath, calls[0].path)
        assertEquals("寫入前的內容", before, calls[0].before)
        assertEquals("寫進去的內容", AzuHash.Copied(edit1.size.toLong(), AzuHash.sha256(edit1)), calls[0].wrote)
        // 沒寫成（放回去了）不通知
        var first = true
        AzuSafeWrite.openTargetForTest = { file ->
            if (first) {
                first = false
                breaksAfter(file, 20)
            } else {
                FileOutputStream(file)
            }
        }
        assertEquals(AzuSafeWrite.Result.FAILED, save(f, edit2))
        assertEquals(1, calls.size)
        // 新檔（改名換上）：沒有寫入前的內容
        AzuSafeWrite.openTargetForTest = null
        val fresh = File(dir, "new.jpg")
        assertEquals(AzuSafeWrite.Result.OK, save(fresh, edit2))
        assertEquals(2, calls.size)
        assertNull(calls[1].before)
    }

    // ---------------------------------------------------------------- Codex 第 15 項：別的 App 指定的輸出位置（網址）

    /** 別的 App 的提供者裡的一份文件（只在記憶體裡） */
    private class Doc(var bytes: ByteArray?, var time: Long, val readableTime: Boolean = true) {
        var opens = 0

        fun target(rules: AzuIntentGuard.OutputRules, presence: () -> AzuSafeWrite.Presence) = AzuSafeWrite.DirectTarget(
            file = null, uri = "content://com.example.other.files/crop/1", name = "crop.jpg",
            presence = presence,
            open = {
                opens++
                bytes = ByteArray(0) // "wt"：一打開就清空
                time = 1700000000000L
                object : ByteArrayOutputStream() {
                    override fun close() {
                        super.close()
                        bytes = toByteArray()
                    }
                }
            },
            read = { bytes?.let { ByteArrayInputStream(it) } },
            timeOf = { if (readableTime) time else 0L },
            setTime = { t ->
                if (readableTime) {
                    time = t
                    true
                } else {
                    false
                }
            },
            timeRule = rules.timeRule,
            mustKnowTime = rules.mustKnowTime,
        )
    }

    private fun stage() = File(tmp.root, "cache/" + AzuSafeWrite.DIRECT_STAGE_DIR)

    private fun cropInto(doc: Doc, presence: AzuSafeWrite.Presence): AzuSafeWrite.DirectResult {
        // 編輯頁存回網址的順序：先看有沒有內容 → 決定規則 → 在寫入鎖裡再看一次
        val rules = AzuIntentGuard.outputRules(isCropCommit = true, toSource = false, hasContent = presence == AzuSafeWrite.Presence.HAS)
        val seenNow = { if (doc.bytes.let { it != null && it.isNotEmpty() }) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE }
        val t = doc.target(rules) { AzuIntentGuard.presenceInLock(presence, seenNow()) }
        return AzuSafeWrite.direct(t, stage(), rescue(), verify = { true }) { it.write(edit1); true }
    }

    @Test
    fun cropOutput_existingContent_unreadableTime_isNotOverwritten() {
        // 輸出位置已經有內容、提供者又不報修改時間：算不出「原本 + 1 秒」，不准蓋（原本別的 App 指定的輸出一律照寫、時間不管）
        val doc = Doc(original, t0, readableTime = false)
        val r = cropInto(doc, AzuSafeWrite.Presence.HAS)
        assertFalse(r.ok)
        assertEquals(AzuSafeWrite.Why.TIME_UNKNOWN, r.why)
        assertEquals("沒有打開過", 0, doc.opens)
        assertArrayEquals(original, doc.bytes)
    }

    @Test
    fun cropOutput_existingContent_readableTime_followsTheTimeRule() {
        val doc = Doc(original, t0)
        val r = cropInto(doc, AzuSafeWrite.Presence.HAS)
        assertTrue(r.ok && r.timeKept)
        assertArrayEquals(edit1, doc.bytes)
        assertEquals("既有的內容被換掉：寫入前的修改時間 + 1 秒", t0 + 1000L, doc.time)
    }

    @Test
    fun cropOutput_newEmptyDocument_isWritten() {
        // 對方剛建的空白文件（讀得到、是空的）：照新檔寫，不要求讀得到修改時間
        val doc = Doc(ByteArray(0), 0L, readableTime = false)
        val r = cropInto(doc, AzuSafeWrite.Presence.NONE)
        assertTrue(r.ok)
        assertArrayEquals(edit1, doc.bytes)
    }

    @Test
    fun cropOutput_gotContentAfterTheFirstLook_isNotOverwritten() {
        // 第一次看是空的（照新檔準備：EXIF 日期沒核對、沒有時間規則），進了寫入鎖卻已經有內容：不寫
        val doc = Doc(original, t0)
        val r = cropInto(doc, AzuSafeWrite.Presence.NONE)
        assertFalse(r.ok)
        assertEquals(AzuSafeWrite.Why.TARGET_UNKNOWN, r.why)
        assertEquals(0, doc.opens)
        assertArrayEquals(original, doc.bytes)
        assertEquals(t0, doc.time)
    }
}
