package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.fossify.gallery.azu.AzuDirectJournal.Entry
import org.fossify.gallery.azu.AzuDirectRecover.Tell
import org.fossify.gallery.azu.AzuMediaRow.Fix
import org.fossify.gallery.azu.AzuMediaRow.Now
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
import java.io.OutputStream

/**
 * azu27 第十一輪（Codex 抽查 (i)）：Android 8～10 的系統整卷重掃把媒體庫那一筆改掉之後，開 App 時核對身分、補回去。
 *
 * 檔案的修改時間改不上去的位置（記憶卡、有些裝置的全部位置），「原本 + 1 秒」是 App 補在媒體庫裡的，檔案自己的時間停在存檔當下；
 * App 留一筆「只差修改時間」的紀錄。系統整卷重掃會照檔案把媒體庫那一筆重算：修改時間變回檔案實際的時間（失去 + 1 秒），
 * 拍攝時間照 EXIF 重算（沒有 EXIF 日期的圖變成修改時間）。原本沒有人補。
 *
 * 現在：那筆紀錄多記「這份內容在媒體庫的拍攝時間該是什麼」；開 App 的救回一次查完這些目標在媒體庫現在的樣子，
 * 修改時間不是 App 補的那個值＝被重掃過 → 內容核對過還是記下的那一份才補（修改時間、記得到的拍攝時間），補完讀回確認。
 * 保證不了的（當初沒記到拍攝時間、補不回去）告訴使用者一次。
 *
 * 這裡全部照情境跑（真的檔案、真的紀錄資料夾、假的媒體庫），不比對原始碼；最後幾項才是接線的釘子。
 */
class AzuMediaRescanTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L // 2023-05-14 10:20:30

    /** 檔案實際的修改時間：改不上去，停在存檔當下 */
    private val wrote = t0 + 86_400_000L

    /** 照規則該有的修改時間（原本 + 1 秒） */
    private val want = t0 + 1000L

    private val takenA = "v:1684030830000"
    private val valueA = Taken.Value(1684030830000L)
    private val takenB = "v:1500000000000"
    private val valueB = Taken.Value(1500000000000L)

    private val content = ByteArray(64) { (it * 3).toByte() }
    private val edited = ByteArray(80) { (it * 7 + 1).toByte() }

    private lateinit var journalDir: File

    /** 行程被砍掉（不是一般的錯誤：AzuSafeWrite 不會接住它） */
    private class Killed : Error()

    @Before
    fun setUp() {
        AzuSafeWrite.init(tmp.newFolder("app_files"))
        AzuSafeWrite.resetDirectForTest()
        journalDir = tmp.newFolder("direct_pending")
        AzuDirectJournal.resetForTest(journalDir)
        AzuTakenKeep.clearForTest()
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    private fun photo(name: String = "IMG_M.jpg", bytes: ByteArray = content, time: Long = wrote): File = File(tmp.root, name).apply {
        writeBytes(bytes)
        setLastModified(time)
    }

    /** 一筆別的行程留下的「只差修改時間」紀錄：檔案實際的時間是 [wrote]，該有的是 [want] */
    private fun record(
        f: File,
        op: String = "op-" + f.name,
        mediaTaken: String? = takenA,
        mediaNote: String? = null,
        tries: Int = 0,
        at: Long = System.currentTimeMillis(),
        phase: String = AzuDirectJournal.TIME_NEW,
        isUri: Boolean = false,
        size: Long = f.length(),
    ): Entry {
        val sha = AzuSafeWrite.sha256(f)
        val e = if (phase == AzuDirectJournal.TIME_NEW) {
            Entry(
                op, f.absolutePath, isUri, f.name, "", 0L, "", 0L, "", false, size, sha, want, "old-process", at,
                phase = phase, wroteTime = wrote, tries = tries, mediaTaken = mediaTaken, mediaNote = mediaNote,
            )
        } else {
            Entry(
                op, f.absolutePath, isUri, f.name, "", size, sha, want, "", false, 0L, "", 0L, "old-process", at,
                phase = phase, wroteTime = wrote, tries = tries, mediaTaken = mediaTaken, mediaNote = mediaNote,
            )
        }
        assertTrue(AzuDirectJournal.put(e))
        return e
    }

    // ---------------------------------------------------------------- 假的媒體庫

    /** 路徑 → 媒體庫那一筆現在的樣子 */
    private val rows = HashMap<String, Now>()

    /** 最近一次 [relaunch]：整批查媒體庫問了哪些紀錄（每問一次一項） */
    private val asks = ArrayList<Set<String>>()

    /** 最近一次 [relaunch]：每一次補媒體庫（檔名、要補成的修改時間、要補成的拍攝時間） */
    private val fixes = ArrayList<Triple<String, Long, Taken?>>()

    /** 最近一次 [relaunch]：整份讀了幾次內容、要求把檔案時間改成哪些 */
    private var reads = 0
    private val setTimes = ArrayList<Long>()

    /** 系統整卷重掃過：那一筆照檔案重算（修改時間變回檔案實際的，拍攝時間變成系統算的 [systemTaken]） */
    private fun rescanned(f: File, systemTaken: Taken = valueB) {
        rows[f.absolutePath] = Now(f.lastModified() / 1000L, systemTaken)
    }

    /** App 補過、之後沒被重掃的樣子 */
    private fun asTheAppLeftIt(f: File, taken: Taken = valueA) {
        rows[f.absolutePath] = Now(want / 1000L, taken)
    }

    private companion object {
        /** 假的媒體庫照寫入的動作改拍攝時間（「不用寫」就不動） */
        fun written(now: Taken, action: AzuTakenKeep.Action): Taken = when (action) {
            is AzuTakenKeep.Action.Write -> Taken.Value(action.millis)
            AzuTakenKeep.Action.WriteNull -> Taken.Null
            AzuTakenKeep.Action.None -> now
        }
    }

    /** 對假的媒體庫跑真的補法（[AzuMediaRow.fix]） */
    private fun applyFix(e: Entry, wantMs: Long, taken: Taken?): Fix = AzuMediaRow.fix(
        wantMs, taken,
        read = { rows[e.target] },
        setModified = { ms -> rows[e.target]?.let { rows[e.target] = it.copy(modified = ms / 1000L) } },
        writeTaken = { action ->
            rows[e.target]?.let { rows[e.target] = it.copy(taken = written(it.taken, action)) }
            true
        },
    )

    /** 重開 App：紀錄從資料夾重新讀進來，用新的行程代號救回 */
    private fun relaunch(
        canSetTime: Boolean = false,
        now: Long = System.currentTimeMillis(),
        readable: Boolean = true,
        onRead: (File) -> Unit = {},
        mediaOf: ((List<Entry>) -> Map<String, Now>)? = null,
        fix: (Entry, Long, Taken?) -> Fix = { e, w, t -> applyFix(e, w, t) },
    ): AzuDirectRecover.Done {
        AzuDirectJournal.resetForTest(journalDir)
        asks.clear()
        fixes.clear()
        reads = 0
        setTimes.clear()
        val io = AzuDirectRecover.Io(
            read = { e ->
                reads++
                val f = File(e.target)
                onRead(f)
                f.takeIf { readable && it.isFile }?.inputStream()
            },
            open = { e -> FileOutputStream(File(e.target)) },
            discard = { e -> File(e.target).delete() },
            timeOf = { e -> File(e.target).lastModified() },
            setTime = { e, t ->
                setTimes.add(t)
                canSetTime && AzuSafeWrite.setTimeChecked(File(e.target), t)
            },
            export = { null },
            exists = { e -> File(e.target).exists() },
            mediaOf = mediaOf ?: { list ->
                asks.add(list.map { it.op }.toSet())
                list.mapNotNull { e -> rows[e.target]?.let { e.op to it } }.toMap()
            },
            fixMedia = { e, w, t ->
                fixes.add(Triple(e.name, w, t))
                fix(e, w, t)
            },
        )
        return AzuDirectRecover.recover(AzuDirectJournal.all(), "next-launch", File(tmp.root, "files/azu_rescue"), io, now)
    }

    private fun told(done: AzuDirectRecover.Done) = AzuDirectRecover.tell(done).associate { it.tell to it.count }

    // ================================================================ 紀錄的格式

    private val sha = "ab".repeat(32)

    private fun entry(editedTaken: String? = null, mediaTaken: String? = null, mediaNote: String? = null) = Entry(
        "op1", "/sdcard/DCIM/a.jpg", false, "a.jpg", "", 0L, "", 0L, "", false, 5L, sha, want, "tok", 123L,
        phase = AzuDirectJournal.TIME_NEW, wroteTime = wrote, tries = 2,
        editedTaken = editedTaken, mediaTaken = mediaTaken, mediaNote = mediaNote,
    )

    /** 這一版以前的紀錄長這樣（19 行） */
    private val oldText = listOf(
        "op1", "/sdcard/DCIM/a.jpg", "false", "a.jpg", "", "0", "", "0", "", "false", "5", sha, want.toString(), "tok", "123",
        "T", wrote.toString(), "-", "2",
    ).joinToString("\n")

    @Test
    fun record_writesTheLibraryFieldsLast_andOnlyWhenThereIsSomethingToWrite() {
        fun lines(e: Entry) = e.encode().split("\n")
        assertEquals("沒有值就不寫：跟這一版以前的紀錄一模一樣", oldText, entry().encode())
        assertEquals(20, lines(entry(editedTaken = takenB)).size)
        val both = lines(entry(mediaTaken = takenA, mediaNote = "u"))
        assertEquals(22, both.size)
        assertEquals("前面沒有值的欄位寫空行佔位", listOf("", takenA, "u"), both.subList(19, 22))
        assertEquals(listOf("", "", "f"), lines(entry(mediaNote = "f")).subList(19, 22))
        val noNote = lines(entry(editedTaken = takenB, mediaTaken = takenA))
        assertEquals("後面沒有值的不寫", 21, noNote.size)
        assertEquals(listOf(takenB, takenA), noNote.subList(19, 21))
    }

    @Test
    fun record_readsTheLibraryFieldsBack_andOldRecordsStillRead() {
        val old = Entry.decode(oldText)!!
        assertEquals("這一版以前的紀錄照舊讀得進來", entry(), old)
        assertNull(old.mediaTaken)
        assertNull(old.mediaNote)
        val e = Entry.decode(oldText + "\n\n" + takenA + "\nu")!!
        assertNull("第 20 行是空的：沒有另外記這次內容的拍攝時間", e.editedTaken)
        assertEquals(takenA, e.mediaTaken)
        assertEquals("u", e.mediaNote)
        val user = Entry.decode(oldText + "\n" + takenB + "\n" + AzuDirectJournal.MEDIA_TAKEN_USER)!!
        assertEquals(takenB, user.editedTaken)
        assertEquals("user", user.mediaTaken)
        assertNull(user.mediaNote)
    }

    @Test
    fun record_readBackAndWrittenAgain_isTheSame() {
        val all = listOf(
            entry(), entry(editedTaken = takenB), entry(mediaTaken = AzuDirectJournal.MEDIA_TAKEN_USER), entry(mediaNote = "f"),
            entry(takenB, takenA, "u"), entry(mediaTaken = "null"),
        )
        for (x in all) {
            val back = Entry.decode(x.encode())
            assertEquals(x, back)
            assertEquals(x.encode(), back!!.encode())
        }
    }

    @Test
    fun mediaCode_keepsOnlyCodesThatSaySomething() {
        assertNull(AzuDirectJournal.mediaCode(null))
        assertNull(AzuDirectJournal.mediaCode(""))
        assertNull("「沒記」不算", AzuDirectJournal.mediaCode(AzuDirectJournal.NO_TAKEN))
        assertEquals(takenA, AzuDirectJournal.mediaCode(takenA))
        assertEquals("null", AzuDirectJournal.mediaCode("null"))
        assertEquals("查過、那時候沒有那一筆也是一種答案", "absent", AzuDirectJournal.mediaCode("absent"))
    }

    @Test
    fun amend_changesARecordThatIsStillThere_andItIsOnStorage() {
        val e = record(photo())
        assertTrue(AzuDirectJournal.amendTimeOnly(e.op) { it.copy(mediaNote = "u") })
        AzuDirectJournal.resetForTest(journalDir)
        assertEquals("u", AzuDirectJournal.get(e.op)!!.mediaNote)
        assertEquals("其他欄位照舊", e.copy(mediaNote = "u"), AzuDirectJournal.get(e.op))
        assertFalse("沒有要改", AzuDirectJournal.amendTimeOnly(e.op) { null })
    }

    @Test
    fun amend_neverBringsBackARecordThatWasDropped() {
        val e = record(photo())
        AzuDirectJournal.remove(e.op)
        var asked = false
        assertFalse(AzuDirectJournal.amendTimeOnly(e.op) { asked = true; it.copy(mediaNote = "f") })
        assertFalse("已經收掉的連問都不問", asked)
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertTrue("紀錄檔沒有被寫回來", journalDir.listFiles()!!.none { it.name.endsWith(".rec") })
    }

    @Test
    fun amend_isOnlyForTimeOnlyRecords_andCannotTurnOneIntoSomethingElse() {
        val f = photo()
        val e = record(f)
        assertFalse("不能換成別的操作編號", AzuDirectJournal.amendTimeOnly(e.op) { it.copy(op = "other") })
        assertNull(AzuDirectJournal.get("other"))
        assertFalse("不能變成不是「只差修改時間」的", AzuDirectJournal.amendTimeOnly(e.op) { it.copy(phase = AzuDirectJournal.EDITED, stage = "x") })
        assertEquals(e, AzuDirectJournal.get(e.op))
        // 正在寫的紀錄（不是「只差修改時間」）不歸它改
        val writing = Entry("w1", f.absolutePath, false, f.name, "b", 3L, sha, t0, "s", false, 5L, sha, want, "tok", 1L)
        assertTrue(AzuDirectJournal.put(writing))
        var asked = false
        assertFalse(AzuDirectJournal.amendTimeOnly("w1") { asked = true; it.copy(phase = AzuDirectJournal.TIME_NEW, tries = 9) })
        assertFalse("不是「只差修改時間」的連問都不問", asked)
        assertEquals(writing, AzuDirectJournal.get("w1"))
    }

    @Test
    fun userWhoFixesTheDate_marksOnlyTheTimeOnlyRecordsOfThosePhotos() {
        val a = photo("A.jpg")
        val b = photo("B.jpg")
        val ea = record(a)
        val older = record(a, op = "op-A-older", phase = AzuDirectJournal.TIME_BEFORE, mediaTaken = null)
        val eb = record(b)
        val uri = record(photo("U.jpg"), isUri = true)
        val writing = Entry("w1", a.absolutePath, false, a.name, "b", 3L, sha, t0, "s", false, 5L, sha, want, "tok", 1L)
        assertTrue(AzuDirectJournal.put(writing))
        AzuDirectJournal.userSetTaken(listOf(a.absolutePath, uri.target, "/not/there.jpg"))
        AzuDirectJournal.resetForTest(journalDir)
        assertEquals(AzuDirectJournal.MEDIA_TAKEN_USER, AzuDirectJournal.get(ea.op)!!.mediaTaken)
        assertEquals("同一張的每一筆都要", AzuDirectJournal.MEDIA_TAKEN_USER, AzuDirectJournal.get(older.op)!!.mediaTaken)
        assertEquals("沒選到的不動", takenA, AzuDirectJournal.get(eb.op)!!.mediaTaken)
        assertEquals("網址目標的不動", takenA, AzuDirectJournal.get(uri.op)!!.mediaTaken)
        assertNull("不是「只差修改時間」的不動", AzuDirectJournal.get("w1")!!.mediaTaken)
        assertEquals("別的欄位不動", ea.copy(mediaTaken = AzuDirectJournal.MEDIA_TAKEN_USER), AzuDirectJournal.get(ea.op))
    }

    // ================================================================ 留紀錄的每一個地方都要記「媒體庫該有的拍攝時間」

    /** 修改時間改不上去的新檔位置 */
    private fun stuckNewFile(name: String) = object : File(tmp.root, name) {
        override fun setLastModified(time: Long): Boolean = false
    }

    private fun saveNew(target: File) = AzuSafeWrite.replace(target, verify = { true }, newFileTime = want) {
        it.write(edited)
        true
    }

    @Test
    fun saveByRename_whoseTimeCannotBeSet_recordsWhatTheLibrarySaysForThatPlace() {
        var probed = 0
        AzuSafeWrite.takenProbe = { probed++; takenB }
        assertEquals(AzuSafeWrite.Result.OK, saveNew(stuckNewFile("NEW_1.jpg")))
        val rec = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, rec.phase)
        assertEquals(want, rec.wantTime)
        assertEquals("沒有登記的：這個位置現在在媒體庫的值", takenB, rec.mediaTaken)
        assertNull(rec.mediaNote)
        assertEquals(1, probed)
    }

    @Test
    fun saveByRename_whoseTimeCannotBeSet_recordsTheDateRegisteredForThisSave() {
        var probed = 0
        AzuSafeWrite.takenProbe = { probed++; takenB }
        val n = stuckNewFile("NEW_2.jpg")
        AzuTakenKeep.keep(n.absolutePath, valueA, AzuTakenKeep.newOp())
        assertEquals(AzuSafeWrite.Result.OK, saveNew(n))
        assertEquals("這次操作登記的值（另存蓋到別張上時是來源那張的）優先", takenA, AzuDirectJournal.all().single().mediaTaken)
        assertEquals("有登記就不查媒體庫", 0, probed)
    }

    @Test
    fun saveByRename_whoseTimeIsSet_leavesNoRecord_andNeverAsksTheLibrary() {
        var probed = 0
        AzuSafeWrite.takenProbe = { probed++; takenB }
        val n = File(tmp.root, "NEW_3.jpg")
        assertEquals(AzuSafeWrite.Result.OK, saveNew(n))
        assertEquals(want, n.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals("時間改成了就不用留紀錄，也就不用查", 0, probed)
    }

    @Test
    fun saveByRename_whenTheLibraryCannotBeAsked_stillLeavesTheRecord_withoutADate() {
        AzuSafeWrite.takenProbe = { throw IllegalStateException("媒體庫查不到") }
        assertEquals(AzuSafeWrite.Result.OK, saveNew(stuckNewFile("NEW_4.jpg")))
        val rec = AzuDirectJournal.all().single()
        assertEquals(want, rec.wantTime)
        assertNull(rec.mediaTaken)
        // 沒有地方可以問的（單元測試、還沒設定）也一樣
        AzuSafeWrite.takenProbe = null
        assertEquals(AzuSafeWrite.Result.OK, saveNew(stuckNewFile("NEW_5.jpg")))
        assertNull(AzuDirectJournal.all().single { it.name == "NEW_5.jpg" }.mediaTaken)
    }

    private fun stage() = File(tmp.root, "cache/azu_direct")

    private fun rescue() = File(tmp.root, "files/azu_rescue")

    private fun target(
        f: File,
        open: () -> OutputStream?,
        setTime: (Long) -> Boolean = { false },
        takenOf: () -> String = { takenB },
        editedTakenOf: () -> String? = { null },
    ) = AzuSafeWrite.DirectTarget(
        file = f, uri = null, name = f.name,
        presence = { if (f.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE },
        open = open, read = { if (f.isFile) f.inputStream() else null },
        timeOf = { f.lastModified() }, setTime = setTime, discard = { f.delete() }, takenOf = takenOf,
        editedTakenOf = editedTakenOf,
    )

    private fun write(t: AzuSafeWrite.DirectTarget) = AzuSafeWrite.direct(t, stage(), rescue(), verify = { true }) { it.write(edited); true }

    private fun writeAndDie(t: AzuSafeWrite.DirectTarget) {
        try {
            write(t)
        } catch (e: Killed) {
            return
        }
        throw AssertionError("應該在寫的中途被砍掉")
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

    /** 寫進 [limit] 個位元組之後行程就被砍掉 */
    private fun killedAfter(f: File, limit: Int): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0

        override fun write(b: Int) {
            if (n++ < limit) {
                o.write(b)
            } else {
                o.flush()
                throw Killed()
            }
        }

        override fun close() = o.close()
    }

    @Test
    fun directWrite_whoseTimeCannotBeSet_recordsTheDateOfTheNewContent() {
        // 另存、蓋到別張上：這個位置寫入前是乙的拍攝時間，這次寫進去的內容該是甲的
        val f = photo(time = t0)
        val r = write(target(f, open = { FileOutputStream(f) }, editedTakenOf = { takenA }))
        assertTrue(r.ok)
        assertFalse(r.timeKept)
        val rec = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, rec.phase)
        assertEquals(t0 + 1000L, rec.wantTime)
        assertEquals("留著的是新內容：記新內容該有的", takenA, rec.mediaTaken)
        assertNull(rec.mediaNote)
        // 沒有另外登記的（原地編輯）：就是這個位置寫入前的
        val g = photo("IMG_G.jpg", time = t0)
        assertTrue(write(target(g, open = { FileOutputStream(g) })).ok)
        assertEquals(takenB, AzuDirectJournal.all().single { it.name == g.name }.mediaTaken)
    }

    @Test
    fun directWrite_thatFailsAndIsPutBack_recordsTheDateOfTheOldContent() {
        val f = photo(time = t0)
        var n = 0
        val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else FileOutputStream(f) }, editedTakenOf = { takenA }))
        assertEquals(AzuSafeWrite.Direct.FAILED, r.direct)
        assertFalse("內容放回了、修改時間放不回去", r.timeKept)
        assertArrayEquals(content, f.readBytes())
        val rec = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_BEFORE, rec.phase)
        assertEquals(t0, rec.wantTime)
        assertEquals("留著的是寫入前的版本：記它寫入前的，不是這次要寫的內容的", takenB, rec.mediaTaken)
    }

    @Test
    fun recoveredWrite_whoseTimeCannotBeSet_recordsTheDateOfWhatWasKept() {
        // 寫完、改修改時間的那一刻被砍掉；重開之後還是改不上去：留著的是新內容
        val f = photo(time = t0)
        writeAndDie(target(f, open = { FileOutputStream(f) }, setTime = { throw Killed() }, editedTakenOf = { takenA }))
        relaunch()
        val kept = AzuDirectJournal.all().single()
        assertArrayEquals(edited, f.readBytes())
        assertEquals(AzuDirectJournal.TIME_NEW, kept.phase)
        assertEquals("新內容該有的", takenA, kept.mediaTaken)
        AzuDirectJournal.remove(kept.op)
        // 寫到一半被砍掉；重開之後放回寫入前的版本、修改時間放不回去：留著的是寫入前的版本
        val g = photo("IMG_G.jpg", time = t0)
        writeAndDie(target(g, open = { killedAfter(g, 20) }, editedTakenOf = { takenA }))
        relaunch()
        val back = AzuDirectJournal.all().single()
        assertArrayEquals(content, g.readBytes())
        assertEquals(AzuDirectJournal.TIME_BEFORE, back.phase)
        assertEquals("寫入前那一張的", takenB, back.mediaTaken)
    }

    // ================================================================ 開 App：被重掃過的補回去

    @Test
    fun rescannedRow_isPutBack_whenTheContentIsStillTheOneRecorded() {
        val f = photo()
        val e = record(f)
        rescanned(f)
        val done = relaunch()
        assertEquals(listOf(Triple(f.name, want, valueA as Taken?)), fixes)
        assertEquals("修改時間補回原本 + 1 秒、拍攝時間補回記下的", Now(want / 1000L, valueA), rows[f.absolutePath])
        assertEquals(1, done.mediaFixed)
        assertTrue(done.mediaUnsure.isEmpty() && done.mediaFailed.isEmpty())
        assertTrue("補好了、拍攝時間也有記：不用說", told(done).isEmpty())
        val left = AzuDirectJournal.all().single()
        assertEquals("紀錄留著（檔案的時間還是改不上去）", e.copy(tries = 1), left)
        assertEquals(1, done.timePending)
        assertEquals("照片本身沒動", wrote, f.lastModified())
        assertArrayEquals(content, f.readBytes())
        assertEquals("媒體庫只整批查一次", listOf(setOf(e.op)), asks)
    }

    @Test
    fun rowThatStillHasTheTimeTheAppPutThere_isLeftAlone_evenWhenItsDateTakenDiffers() {
        // 沒被重掃過（修改時間還是 App 補的值）：拍攝時間跟記的不一樣是使用者自己改的，不能蓋
        val f = photo()
        record(f)
        asTheAppLeftIt(f, taken = valueB)
        val done = relaunch()
        assertTrue(fixes.isEmpty())
        assertEquals(Now(want / 1000L, valueB), rows[f.absolutePath])
        assertEquals(0, done.mediaFixed)
        assertTrue(told(done).isEmpty())
    }

    @Test
    fun targetWithoutARowInTheLibrary_isNotTouched() {
        val f = photo()
        record(f)
        val done = relaunch()
        assertTrue(fixes.isEmpty())
        assertEquals(0, done.mediaFixed)
        assertEquals(1, done.timePending)
    }

    @Test
    fun timeThatIsSetThisTime_stillPutsTheRowBack() {
        // 檔案的時間這次改成了：媒體庫那一筆不會自己跟著改，拍攝時間也要補
        val f = photo()
        record(f)
        rescanned(f)
        val done = relaunch(canSetTime = true)
        assertEquals(1, done.timeFixed)
        assertEquals(want, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals(listOf(Triple(f.name, want, valueA as Taken?)), fixes)
        assertEquals(Now(want / 1000L, valueA), rows[f.absolutePath])
        assertEquals(1, done.mediaFixed)
    }

    @Test
    fun afterManyTries_aRescannedRowIsStillPutBack_afterReadingTheContentOnce() {
        val f = photo()
        val e = record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        rescanned(f)
        val done = relaunch()
        assertEquals("發現被重掃過才整份讀一次核對", 1, reads)
        assertEquals(listOf(Triple(f.name, want, valueA as Taken?)), fixes)
        assertEquals(Now(want / 1000L, valueA), rows[f.absolutePath])
        assertEquals(1, done.mediaFixed)
        assertTrue("試過很多次的不再試改檔案時間", setTimes.isEmpty())
        assertEquals(e, AzuDirectJournal.all().single())
        assertEquals(1, done.timePending)
        // 下次開 App：沒有再被重掃，不讀、不補
        val again = relaunch()
        assertEquals(0, reads)
        assertTrue(fixes.isEmpty())
        assertEquals(0, again.mediaFixed)
        assertEquals(1, again.timePending)
    }

    @Test
    fun afterManyTries_aRescannedRowOfAFileThatWasChanged_isNotTouched_andTheRecordIsDropped() {
        val f = photo()
        record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        // 別的 App 換成一樣大的另一份內容，修改時間也剛好一樣
        f.writeBytes(ByteArray(content.size) { 9 })
        f.setLastModified(wrote)
        rescanned(f)
        val done = relaunch()
        assertEquals(1, reads)
        assertTrue("不是記下的那一份：不補", fixes.isEmpty())
        assertEquals(Now(wrote / 1000L, valueB), rows[f.absolutePath])
        assertTrue("紀錄作廢", AzuDirectJournal.all().isEmpty())
        assertEquals(0, done.timePending)
        assertEquals(0, done.mediaFixed)
    }

    @Test
    fun afterManyTries_aFileThatIsBeingChangedWhileItIsRead_isNotTouched() {
        val f = photo()
        record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        rescanned(f)
        relaunch(onRead = { it.setLastModified(wrote + 60_000L) })
        assertTrue("讀的時候有人動它：不補", fixes.isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun afterManyTries_theSizeReadWithTheContentMustMatchTheRecord() {
        // 雜湊對得上、但整份讀到的大小跟記的不一樣：記的不是同一次讀取的結果，證明不了——不補，紀錄作廢
        val f = photo()
        record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES, size = f.length() + 1L)
        rescanned(f)
        relaunch()
        assertEquals(1, reads)
        assertTrue(fixes.isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun afterManyTries_contentThatCannotBeReadNow_isLeftForNextTime() {
        val f = photo()
        val e = record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        rescanned(f)
        val done = relaunch(readable = false)
        assertTrue(fixes.isEmpty())
        assertEquals("紀錄留著，下次再看", e, AzuDirectJournal.all().single())
        assertEquals(1, done.timePending)
        assertTrue(told(done).isEmpty())
    }

    @Test
    fun recordAboutToExpire_isPutBackOneLastTime() {
        val longAgo = System.currentTimeMillis() - AzuDirectRecover.TIME_ONLY_KEEP_MS - 60_000L
        // 試過很多次的
        val f = photo()
        record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES, at = longAgo)
        rescanned(f)
        val done = relaunch()
        assertEquals(1, fixes.size)
        assertEquals(Now(want / 1000L, valueA), rows[f.absolutePath])
        assertEquals(1, done.mediaFixed)
        assertTrue("過期了：補完最後一次才收掉", AzuDirectJournal.all().isEmpty())
        // 還在試的
        val g = photo("IMG_G.jpg")
        record(g, at = longAgo)
        rescanned(g)
        val done2 = relaunch()
        assertEquals(listOf(Triple(g.name, want, valueA as Taken?)), fixes)
        assertEquals(1, done2.mediaFixed)
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    // ================================================================ 保證不了的要明講（每一筆只說一次）

    @Test
    fun unknownDateTaken_onlyTheModifiedTimeIsPutBack_andTheUserIsToldOnce() {
        // 這一版以前留下的紀錄：沒記媒體庫該有的拍攝時間
        val f = photo()
        record(f, mediaTaken = null)
        rescanned(f)
        val done = relaunch()
        assertEquals(listOf(Triple(f.name, want, null as Taken?)), fixes)
        assertEquals("修改時間補了；拍攝時間不知道原本是什麼，不寫任何值", Now(want / 1000L, valueB), rows[f.absolutePath])
        assertEquals(1, done.mediaFixed)
        assertEquals(listOf(f.name), done.mediaUnsure)
        assertEquals(mapOf(Tell.MEDIA_UNSURE to 1), told(done))
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.MEDIA_TOLD_UNSURE, left.mediaNote)
        assertEquals("次數照加，記號也要留著（不能被整筆蓋掉）", 1, left.tries)
        // 之後又被重掃：照樣補，但不再說
        rescanned(f)
        val again = relaunch()
        assertEquals(1, fixes.size)
        assertEquals(1, again.mediaFixed)
        assertTrue(again.mediaUnsure.isEmpty())
        assertTrue(told(again).isEmpty())
        val later = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.MEDIA_TOLD_UNSURE, later.mediaNote)
        assertEquals(2, later.tries)
    }

    @Test
    fun dateTakenThatCouldNotBeLearned_isNeverWritten() {
        // 當時查詢失敗、查到的是 0（壞資料）：不知道原本是什麼——只補修改時間，說一次
        for ((i, code) in listOf("failed", "zero", "看不懂的字").withIndex()) {
            val f = photo("IMG_$i.jpg")
            record(f, mediaTaken = code)
            rescanned(f)
        }
        val done = relaunch()
        assertEquals(3, fixes.size)
        assertTrue("都不帶拍攝時間", fixes.all { it.third == null })
        assertEquals(3, done.mediaUnsure.size)
        assertEquals(mapOf(Tell.MEDIA_UNSURE to 3), told(done))
    }

    @Test
    fun placeThatHadNoRowWhenItWasSaved_hasNothingToGuarantee() {
        // 當時媒體庫沒有那一筆（新檔、隱藏資料夾裡系統不算拍攝時間的那種）：沒有「原本的拍攝時間」可言——只補修改時間，不用說
        val f = photo()
        record(f, mediaTaken = "absent")
        rescanned(f)
        val done = relaunch()
        assertEquals(listOf(Triple(f.name, want, null as Taken?)), fixes)
        assertEquals(Now(want / 1000L, valueB), rows[f.absolutePath])
        assertTrue(done.mediaUnsure.isEmpty())
        assertTrue(told(done).isEmpty())
        assertNull(AzuDirectJournal.all().single().mediaNote)
    }

    @Test
    fun dateTakenThatWasEmpty_isPutBackEmpty() {
        val f = photo()
        record(f, mediaTaken = "null")
        rescanned(f)
        val done = relaunch()
        assertEquals(listOf(Triple(f.name, want, Taken.Null as Taken?)), fixes)
        assertEquals("原本就是空的：補回空的", Now(want / 1000L, Taken.Null), rows[f.absolutePath])
        assertTrue(told(done).isEmpty())
    }

    @Test
    fun userWhoSetTheDateThemselves_isNotOverruled_andNotTold() {
        val f = photo()
        val e = record(f)
        AzuDirectJournal.userSetTaken(listOf(f.absolutePath))
        rescanned(f, systemTaken = valueB)
        val done = relaunch()
        assertEquals("只補修改時間：記的拍攝時間已經作廢", listOf(Triple(f.name, want, null as Taken?)), fixes)
        assertEquals(Now(want / 1000L, valueB), rows[f.absolutePath])
        assertEquals(1, done.mediaFixed)
        assertTrue(done.mediaUnsure.isEmpty())
        assertTrue(told(done).isEmpty())
        assertEquals(e.copy(mediaTaken = AzuDirectJournal.MEDIA_TAKEN_USER, tries = 1), AzuDirectJournal.all().single())
    }

    @Test
    fun fixThatFails_isToldOnce_andTriedAgainWhileTheContentIsBeingReadAnyway() {
        val f = photo()
        record(f)
        rescanned(f)
        val done = relaunch(fix = { _, _, _ -> Fix.FAILED })
        assertEquals(0, done.mediaFixed)
        assertEquals(listOf(f.name), done.mediaFailed)
        assertEquals(mapOf(Tell.MEDIA_FAILED to 1), told(done))
        assertEquals(AzuDirectJournal.MEDIA_TOLD_FAILED, AzuDirectJournal.all().single().mediaNote)
        // 下次開 App：再試一次（這次本來就整份讀過內容），還是不行——不再說
        val again = relaunch(fix = { _, _, _ -> Fix.FAILED })
        assertEquals(1, fixes.size)
        assertTrue(again.mediaFailed.isEmpty())
        assertTrue(told(again).isEmpty())
        assertEquals(AzuDirectJournal.MEDIA_TOLD_FAILED, AzuDirectJournal.all().single().mediaNote)
        // 之後補成了：記號拿掉，不用說
        val ok = relaunch()
        assertEquals(1, ok.mediaFixed)
        assertEquals(Now(want / 1000L, valueA), rows[f.absolutePath])
        assertTrue(told(ok).isEmpty())
        val left = AzuDirectJournal.all().single()
        assertNull(left.mediaNote)
        assertEquals(3, left.tries)
    }

    @Test
    fun fixThatThrows_countsAsFailed_andTheRestGoesOn() {
        val f = photo()
        val g = photo("IMG_G.jpg")
        record(f)
        record(g)
        rescanned(f)
        rescanned(g)
        val done = relaunch(fix = { e, w, t -> if (e.name == f.name) throw IOException("媒體庫壞了") else applyFix(e, w, t) })
        assertEquals(listOf(f.name), done.mediaFailed)
        assertEquals(1, done.mediaFixed)
        assertEquals(Now(want / 1000L, valueA), rows[g.absolutePath])
        assertEquals(2, done.timePending)
        assertEquals(mapOf(Tell.MEDIA_FAILED to 1), told(done))
    }

    @Test
    fun afterManyTries_aRowThatCouldNotBeFixed_isNotReadAgainEveryLaunch() {
        val f = photo()
        val e = record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES, mediaNote = AzuDirectJournal.MEDIA_TOLD_FAILED)
        rescanned(f)
        val done = relaunch()
        assertEquals("說過補不回去的，不再每次開 App 都為它整份讀一次", 0, reads)
        assertTrue(fixes.isEmpty())
        assertEquals(e, AzuDirectJournal.all().single())
        assertTrue(told(done).isEmpty())
    }

    @Test
    fun afterManyTries_aFixThatFails_isToldOnce() {
        val f = photo()
        record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        rescanned(f)
        val done = relaunch(fix = { _, _, _ -> Fix.FAILED })
        assertEquals(listOf(f.name), done.mediaFailed)
        assertEquals(mapOf(Tell.MEDIA_FAILED to 1), told(done))
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.MEDIA_TOLD_FAILED, left.mediaNote)
        assertEquals(AzuDirectRecover.TIME_ONLY_START_TRIES, left.tries)
    }

    @Test
    fun timeSetThisTime_withADateThatWasNeverRecorded_stillTellsOnce() {
        val f = photo()
        record(f, mediaTaken = null)
        rescanned(f)
        val done = relaunch(canSetTime = true)
        assertEquals(1, done.timeFixed)
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals(listOf(f.name), done.mediaUnsure)
        assertEquals(mapOf(Tell.MEDIA_UNSURE to 1), told(done))
    }

    // ================================================================ 不該碰的、查詢的次數

    @Test
    fun addressTargets_areNeverAskedAbout_andNeverFixed() {
        val f = photo()
        val u = record(f, op = "op-uri", isUri = true)
        val g = photo("IMG_G.jpg")
        val e = record(g)
        rescanned(f)
        rescanned(g)
        relaunch()
        assertEquals("網址目標不查媒體庫", listOf(setOf(e.op)), asks)
        assertEquals(listOf(g.name), fixes.map { it.first })
        // 就算查到了它的那一筆，也不補（照路徑改媒體庫只適用路徑目標）
        rescanned(g)
        relaunch(mediaOf = { _ -> mapOf(u.op to rows.getValue(f.absolutePath), e.op to rows.getValue(g.absolutePath)) })
        assertEquals(listOf(g.name), fixes.map { it.first })
        assertEquals(Now(wrote / 1000L, valueB), rows[f.absolutePath])
    }

    @Test
    fun theLibraryIsAskedOnce_forAllTheRecordsTogether() {
        val files = (1..7).map { photo("IMG_$it.jpg") }
        val ops = files.map { record(it).op }.toSet()
        files.forEach { rescanned(it) }
        val done = relaunch()
        assertEquals("不是每一筆查一次", listOf(ops), asks)
        assertEquals(7, done.mediaFixed)
        assertEquals(7, fixes.size)
    }

    @Test
    fun withNoTimeOnlyRecords_theLibraryIsNotAsked() {
        relaunch()
        assertTrue(asks.isEmpty())
        record(photo(), isUri = true)
        relaunch()
        assertTrue("只有網址目標的也不用查", asks.isEmpty())
    }

    @Test
    fun libraryThatCannotBeAsked_stopsNothingElse() {
        val f = photo()
        record(f)
        rescanned(f)
        val done = relaunch(canSetTime = true, mediaOf = { throw IOException("媒體庫沒回應") })
        assertTrue(fixes.isEmpty())
        assertEquals("修改時間照樣補", 1, done.timeFixed)
        assertEquals(want, f.lastModified())
        assertEquals(0, done.mediaFixed)
    }

    // ================================================================ 補完之後記什麼、說什麼（對照表）

    @Test
    fun afterTheFix_whatIsNotedAndWhatIsTold() {
        val unsure = AzuDirectJournal.MEDIA_TOLD_UNSURE
        val failed = AzuDirectJournal.MEDIA_TOLD_FAILED
        fun after(result: Fix, takenSettled: Boolean, note: String?) = AzuDirectRecover.afterMediaFix(result, takenSettled, note)
        // 沒有東西要補：照舊
        assertEquals(Pair<String?, Tell?>(null, null), after(Fix.NOT_NEEDED, true, null))
        assertEquals(Pair<String?, Tell?>(unsure, null), after(Fix.NOT_NEEDED, false, unsure))
        assertEquals(Pair<String?, Tell?>(failed, null), after(Fix.NOT_NEEDED, true, failed))
        // 沒補成：說一次
        assertEquals(Pair<String?, Tell?>(failed, Tell.MEDIA_FAILED), after(Fix.FAILED, true, null))
        assertEquals(Pair<String?, Tell?>(failed, Tell.MEDIA_FAILED), after(Fix.FAILED, false, unsure))
        assertEquals(Pair<String?, Tell?>(failed, null), after(Fix.FAILED, true, failed))
        // 補好了、拍攝時間不用擔心：不用說，之前記的拿掉
        assertEquals(Pair<String?, Tell?>(null, null), after(Fix.DONE, true, null))
        assertEquals(Pair<String?, Tell?>(null, null), after(Fix.DONE, true, failed))
        assertEquals(Pair<String?, Tell?>(null, null), after(Fix.DONE, true, unsure))
        // 補好了、拍攝時間當初沒記到：說一次（之前說過補不回去的也算說過）
        assertEquals(Pair<String?, Tell?>(unsure, Tell.MEDIA_UNSURE), after(Fix.DONE, false, null))
        assertEquals(Pair<String?, Tell?>(unsure, null), after(Fix.DONE, false, unsure))
        assertEquals(Pair<String?, Tell?>(unsure, null), after(Fix.DONE, false, failed))
    }

    @Test
    fun whatIsTold_hasALineForEachOfTheTwo() {
        val done = AzuDirectRecover.Done(mediaFixed = 5, mediaUnsure = listOf("a.jpg", "b.jpg"), mediaFailed = listOf("c.jpg"))
        assertEquals(listOf(Tell.MEDIA_UNSURE to 2, Tell.MEDIA_FAILED to 1), AzuDirectRecover.tell(done).map { it.tell to it.count })
        assertTrue("補好了的不用說", AzuDirectRecover.tell(AzuDirectRecover.Done(mediaFixed = 5)).isEmpty())
    }

    // ================================================================ 補媒體庫那一筆的做法（AzuMediaRow.fix）

    /** 假的一筆：[now] 是它現在的樣子；每一步照順序記在 [steps] */
    private class Row(var now: Now?) {
        val steps = ArrayList<Any>()
        var modifiedSticks = true
        var takenWrites = true
        var takenSticks = true
        var goneAfterWriting = false

        fun fix(wantMs: Long, taken: Taken?) = AzuMediaRow.fix(
            wantMs, taken,
            read = {
                steps.add("讀")
                now
            },
            setModified = { ms ->
                steps.add(ms)
                if (modifiedSticks) now = now?.copy(modified = ms / 1000L)
                if (goneAfterWriting) now = null
            },
            writeTaken = { action ->
                steps.add(action)
                if (takenWrites && takenSticks) now = now?.copy(taken = written(now!!.taken, action))
                takenWrites
            },
        )
    }

    @Test
    fun fix_doesNothing_whenThereIsNoRow_orTheModifiedTimeIsAlreadyRight() {
        val none = Row(null)
        assertEquals(Fix.NOT_NEEDED, none.fix(want, valueA))
        assertEquals(listOf<Any>("讀"), none.steps)
        // 修改時間本來就對：拍攝時間不一樣也不動（沒被重掃過的話，那是使用者自己改的）
        val right = Row(Now(want / 1000L, valueB))
        assertEquals(Fix.NOT_NEEDED, right.fix(want, valueA))
        assertEquals(listOf<Any>("讀"), right.steps)
        assertEquals(Now(want / 1000L, valueB), right.now)
    }

    @Test
    fun fix_putsBackTheDateTakenFirst_andTheModifiedTimeLast_thenReadsBack() {
        val row = Row(Now(wrote / 1000L, valueB))
        assertEquals(Fix.DONE, row.fix(want, valueA))
        assertEquals(listOf("讀", AzuTakenKeep.Action.Write(valueA.millis), want, "讀"), row.steps)
        assertEquals(Now(want / 1000L, valueA), row.now)
    }

    @Test
    fun fix_doesNotWriteADateTakenThatIsAlreadyRight() {
        val row = Row(Now(wrote / 1000L, valueA))
        assertEquals(Fix.DONE, row.fix(want, valueA))
        assertEquals(listOf<Any>("讀", want, "讀"), row.steps)
        val empty = Row(Now(wrote / 1000L, Taken.Null))
        assertEquals(Fix.DONE, empty.fix(want, Taken.Null))
        assertEquals(listOf<Any>("讀", want, "讀"), empty.steps)
    }

    @Test
    fun fix_withoutAKnownDate_onlyTouchesTheModifiedTime() {
        val row = Row(Now(wrote / 1000L, valueB))
        assertEquals(Fix.DONE, row.fix(want, null))
        assertEquals(listOf<Any>("讀", want, "讀"), row.steps)
        assertEquals(Now(want / 1000L, valueB), row.now)
    }

    @Test
    fun fix_writesBackAnEmptyDate_asEmpty() {
        val row = Row(Now(wrote / 1000L, valueB))
        assertEquals(Fix.DONE, row.fix(want, Taken.Null))
        assertEquals(listOf("讀", AzuTakenKeep.Action.WriteNull, want, "讀"), row.steps)
        assertEquals(Now(want / 1000L, Taken.Null), row.now)
    }

    @Test
    fun fix_whenTheDateTakenCannotBeWritten_leavesTheModifiedTimeAlone_soItIsTriedAgain() {
        val row = Row(Now(wrote / 1000L, valueB)).apply { takenWrites = false }
        assertEquals(Fix.FAILED, row.fix(want, valueA))
        assertEquals("拍攝時間沒寫成就不改修改時間", listOf("讀", AzuTakenKeep.Action.Write(valueA.millis)), row.steps)
        assertEquals("下次還看得出這一筆沒補好", Now(wrote / 1000L, valueB), row.now)
    }

    @Test
    fun fix_isOnlyDone_whenBothReadBackRight() {
        val modified = Row(Now(wrote / 1000L, valueA)).apply { modifiedSticks = false }
        assertEquals("修改時間沒改成", Fix.FAILED, modified.fix(want, valueA))
        val taken = Row(Now(wrote / 1000L, valueB)).apply { takenSticks = false }
        assertEquals("拍攝時間說寫成了、讀回來不是", Fix.FAILED, taken.fix(want, valueA))
        val gone = Row(Now(wrote / 1000L, valueB)).apply { goneAfterWriting = true }
        assertEquals("補完那一筆不見了", Fix.FAILED, gone.fix(want, valueA))
        // 不知道拍攝時間的：只看修改時間
        val unknown = Row(Now(wrote / 1000L, valueB)).apply { takenSticks = false }
        assertEquals(Fix.DONE, unknown.fix(want, null))
    }

    // ================================================================ 接線的釘子

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    private fun res(rel: String) = File(root, "res/$rel").readText().replace("\r\n", "\n")

    @Test
    fun app_touchesTheLibraryOnlyOnTheVersionsWhereItMay_andOnlyForPaths() {
        val run = code("azu/AzuDirectRecover.kt").substringAfter("    fun run(context: Context): Done {").substringBefore("\n    }\n")
        // Android 11 以上（App 不能改媒體庫的拍攝時間，修改時間也一律跟著檔案）：不查、不補
        assertTrue(
            run.contains(
                "            mediaOf = { list ->\n" +
                    "                if (!AzuTakenKeep.mayWriteTaken()) {\n" +
                    "                    emptyMap()\n" +
                    "                } else {\n" +
                    "                    val rows = AzuMediaRow.query(app, list.filter { !it.isUri }.map { it.target })\n"
            )
        )
        assertTrue(
            run.contains(
                "            fixMedia = { e, want, taken ->\n" +
                    "                if (e.isUri || !AzuTakenKeep.mayWriteTaken()) AzuMediaRow.Fix.NOT_NEEDED else AzuMediaRow.fix(app, e.target, want, taken)\n"
            )
        )
        assertEquals(2, Regex("""AzuTakenKeep\.mayWriteTaken\(\)""").findAll(run.substringAfter("mediaOf = { list ->").substringBefore("        )\n")).count())
    }

    @Test
    fun app_fixesTheRowByPath_withTheFileIdentityTakenBeforeItStarts() {
        val row = code("azu/AzuMediaRow.kt")
        val real = row.substringAfter("    fun fix(context: Context, path: String, wantMs: Long, taken: AzuTakenKeep.Taken?): Fix {")
        assertTrue(real.indexOf("val id = AzuTakenKeep.fileId(path)") in 0 until real.indexOf("return fix("))
        assertTrue(real.contains("read = { query(context, listOf(path))[path] },"))
        assertTrue(real.contains("setModified = { context.updateLastModified(path, it) },"))
        assertTrue(real.contains("writeTaken = { action -> AzuTakenKeep.write(context, path, action, expectId = id) },"))
        // 查詢：照路徑、一批一個查詢
        val query = row.substringAfter("    fun query(context: Context, paths: Collection<String>): Map<String, Now> {").substringBefore("\n    }\n")
        assertTrue(query.contains("val uri = MediaStore.Files.getContentUri(\"external\")"))
        assertTrue(query.contains("paths.distinct().chunked(CHUNK).forEach { chunk ->"))
        assertEquals(200, AzuMediaRow.CHUNK)
    }

    @Test
    fun manualFixOfTheDate_tellsTheRecords() {
        val act = code("extensions/Activity.kt")
        val manual = act.substringAfter("fun AppCompatActivity.fixDateTakenByUser(").substringBefore("for (path in paths)")
        val forget = manual.indexOf("org.fossify.commons.helpers.AzuTakenKeep.forget(paths)")
        val mark = manual.indexOf("org.fossify.gallery.azu.AzuDirectJournal.userSetTaken(paths)")
        assertTrue(forget >= 0)
        assertTrue("使用者手動修正拍攝日期時，紀錄裡記的值要作廢", mark > forget)
    }

    @Test
    fun notice_namesAPhoto_andSaysThePhotoItselfWasNotTouched() {
        val temp = code("azu/AzuTempFiles.kt")
        assertTrue(temp.contains("AzuDirectRecover.Tell.MEDIA_UNSURE -> app.getString(R.string.azu_direct_media_unsure, line.count, done.mediaUnsure.firstOrNull() ?: \"\")"))
        assertTrue(temp.contains("AzuDirectRecover.Tell.MEDIA_FAILED -> app.getString(R.string.azu_direct_media_failed, line.count, done.mediaFailed.firstOrNull() ?: \"\")"))
        fun text(xml: String, name: String) = Regex("<string name=\"$name\">(.*?)</string>").find(xml)?.groupValues?.get(1)
            ?: throw AssertionError("沒有字串 $name")
        val zh = res("values-zh-rTW/azu_strings.xml")
        val en = res("values/azu_strings.xml")
        for (name in listOf("azu_direct_media_unsure", "azu_direct_media_failed")) {
            for (xml in listOf(zh, en)) {
                val body = text(xml, name)
                assertTrue("$name 要有張數和一個檔名", body.contains("%1\$d") && body.contains("%2\$s"))
            }
            assertTrue(name, text(zh, name).contains("照片檔本身沒有動") && text(zh, name).contains("被系統重新掃描過"))
            assertTrue(name, text(en, name).contains("The photo files themselves are unchanged"))
        }
        assertTrue(text(zh, "azu_direct_media_unsure").let { it.contains("修改時間 App 已經補回去") && it.contains("沒辦法確認") })
        assertTrue(text(zh, "azu_direct_media_failed").contains("沒能把它改回去"))
    }
}
