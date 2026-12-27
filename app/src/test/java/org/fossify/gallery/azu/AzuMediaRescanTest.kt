package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.gallery.azu.AzuDirectJournal.Entry
import org.fossify.gallery.azu.AzuDirectRecover.Tell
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
 * 「只差修改時間」的照片，媒體庫那一筆的日期後來不一樣了（azu27 第十一輪加、第十二輪改）。
 *
 * 檔案的修改時間改不上去的位置（記憶卡、有些裝置的全部位置），「原本 + 1 秒」是 App 補在媒體庫裡的，檔案自己的時間停在存檔當下；
 * App 留一筆「只差修改時間」的紀錄。之後媒體庫那一筆可能被改掉：Android 8～10 的系統整卷重掃會照檔案重算（修改時間變回檔案
 * 實際的、拍攝時間照 EXIF 重算）；別的相簿 App 也可能正常改它的日期。
 *
 * 第十一輪：看到修改時間不是 App 補的值就當成被系統重掃，把記下的修改時間、拍攝時間寫回去。
 * 第十二輪（Codex 抽查 A2、A3）：分不出是誰改的（別的 App 改的也會被蓋回舊值、甚至寫成空的），核對內容到寫入之間也綁不住
 * 檔案身分——改成**不寫**：現值一律保留，只告訴使用者一次（每筆紀錄一次，記在紀錄裡）。為了自動補回才記的
 * 「媒體庫該有的拍攝時間」也不記了。
 *
 * 這裡照情境跑（真的檔案、真的紀錄資料夾、假的媒體庫）；最後幾項才是接線的釘子。
 * 這個檔在第十一輪有 52 項，多數在測「補回去」的細節（補什麼值、先後順序、補不成怎麼說）。那個功能整段拿掉了，那些測試換成
 * 下面這些：同樣的情境（被重掃、被別的 App 改、試過很多次、快過期、讀不到、網址目標……）現在要的是「App 沒有任何寫媒體庫的
 * 入口」外加只說一次、記不下來就不說、連續開幾次 App 都不再說——比原本嚴（原本容許寫，現在連寫的入口都不准有）。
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
    private val takenB = "v:1500000000000"

    private val told = AzuDirectJournal.MEDIA_TOLD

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
                phase = phase, wroteTime = wrote, tries = tries, mediaNote = mediaNote,
            )
        } else {
            Entry(
                op, f.absolutePath, isUri, f.name, "", size, sha, want, "", false, 0L, "", 0L, "old-process", at,
                phase = phase, wroteTime = wrote, tries = tries, mediaNote = mediaNote,
            )
        }
        assertTrue(AzuDirectJournal.put(e))
        return e
    }

    // ---------------------------------------------------------------- 假的媒體庫

    /**
     * 路徑 → 媒體庫那一筆現在的樣子。只有測試自己會改它：救回拿到的那組動作裡沒有任何可以寫媒體庫的
     * （見最後的 recovery_hasNoWayToWriteTheLibrary）
     */
    private val rows = HashMap<String, Now>()

    /** 最近一次 [relaunch]：整批查媒體庫問了哪些紀錄（每問一次一項） */
    private val asks = ArrayList<Set<String>>()

    /** 最近一次 [relaunch]：整份讀了幾次內容、要求把檔案時間改成哪些 */
    private var reads = 0
    private val setTimes = ArrayList<Long>()

    /** 系統整卷重掃過：那一筆照檔案重算（修改時間變回檔案實際的） */
    private fun rescanned(f: File) {
        rows[f.absolutePath] = Now(f.lastModified() / 1000L)
    }

    /** 別的相簿 App 改過那一筆的日期（跟檔案實際的、跟 App 補的都不一樣） */
    private val othersTime = 1_600_000_000L

    private fun changedByAnotherApp(f: File) {
        rows[f.absolutePath] = Now(othersTime)
    }

    /** App 補過、之後沒有人動的樣子 */
    private fun asTheAppLeftIt(f: File) {
        rows[f.absolutePath] = Now(want / 1000L)
    }

    /** 重開 App：紀錄從資料夾重新讀進來，用新的行程代號救回 */
    private fun relaunch(
        canSetTime: Boolean = false,
        now: Long = System.currentTimeMillis(),
        readable: Boolean = true,
        onRead: (File) -> Unit = {},
        mediaOf: ((List<Entry>) -> Map<String, Now>)? = null,
        noticeSaved: Boolean = true,
    ): AzuDirectRecover.Done {
        AzuDirectJournal.resetForTest(journalDir)
        asks.clear()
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
        )
        val done = AzuDirectRecover.recover(AzuDirectJournal.all(), "next-launch", File(tmp.root, "files/azu_rescue"), io, now)
        // 跟 AzuTempFiles 一樣：有話要說、而且通知確實存下來（[noticeSaved]）之後，才把那幾筆記成說過了（azu27 第十三輪）
        if (noticeSaved && AzuDirectRecover.tell(done).isNotEmpty()) AzuDirectRecover.told(done)
        return done
    }

    private fun said(done: AzuDirectRecover.Done) = AzuDirectRecover.tell(done).associate { it.tell to it.count }

    /** 存在儲存裝置上的那一筆（重新從資料夾讀） */
    private fun stored(op: String): Entry? {
        AzuDirectJournal.resetForTest(journalDir)
        return AzuDirectJournal.get(op)
    }

    // ================================================================ 紀錄的格式

    private val sha = "ab".repeat(32)

    private fun entry(editedTaken: String? = null, mediaNote: String? = null) = Entry(
        "op1", "/sdcard/DCIM/a.jpg", false, "a.jpg", "", 0L, "", 0L, "", false, 5L, sha, want, "tok", 123L,
        phase = AzuDirectJournal.TIME_NEW, wroteTime = wrote, tries = 2,
        editedTaken = editedTaken, mediaNote = mediaNote,
    )

    /** 第十一輪以前的紀錄長這樣（19 行） */
    private val oldText = listOf(
        "op1", "/sdcard/DCIM/a.jpg", "false", "a.jpg", "", "0", "", "0", "", "false", "5", sha, want.toString(), "tok", "123",
        "T", wrote.toString(), "-", "2",
    ).joinToString("\n")

    @Test
    fun record_writesTheNoteOnLine22_andLeavesLine21Empty() {
        fun lines(e: Entry) = e.encode().split("\n")
        assertEquals("t", told)
        assertEquals("沒有值就不寫：跟以前的紀錄一模一樣", oldText, entry().encode())
        assertEquals(20, lines(entry(editedTaken = takenB)).size)
        val noted = lines(entry(mediaNote = told))
        assertEquals(22, noted.size)
        assertEquals("第 20、21 行寫空行佔位，記號在第 22 行（位置跟第十一輪一樣，不搬）", listOf("", "", "t"), noted.subList(19, 22))
        assertEquals(listOf(takenB, "", "t"), lines(entry(editedTaken = takenB, mediaNote = told)).subList(19, 22))
    }

    @Test
    fun record_readsTheNoteBack_andOldRecordsStillRead() {
        val old = Entry.decode(oldText)!!
        assertEquals("以前的紀錄照舊讀得進來", entry(), old)
        assertNull(old.mediaNote)
        val e = Entry.decode(oldText + "\n\n\nt")!!
        assertNull("第 20 行是空的：沒有另外記這次內容的拍攝時間", e.editedTaken)
        assertEquals(entry(mediaNote = told), e)
    }

    @Test
    fun record_leftByTheRound11TestBuild_isReadWithoutItsLine21() {
        // 第十一輪的測試版在第 21 行記過「媒體庫該有的拍攝時間」（沒有發版，只有測試裝置上有過）：讀到不管它，
        // 再寫出去那一行是空的；那一版的「說過了」記號不一樣，照樣算說過
        val both = Entry.decode(oldText + "\n" + takenB + "\n" + takenA + "\nu")!!
        assertEquals(takenB, both.editedTaken)
        assertEquals("u", both.mediaNote)
        assertEquals(listOf(takenB, "", "u"), both.encode().split("\n").subList(19, 22))
        val onlyLine21 = Entry.decode(oldText + "\n\nuser")!!
        assertEquals("只有第 21 行有東西：讀進來就是一筆普通的紀錄", entry(), onlyLine21)
        assertEquals(oldText, onlyLine21.encode())
    }

    @Test
    fun record_readBackAndWrittenAgain_isTheSame() {
        for (x in listOf(entry(), entry(editedTaken = takenB), entry(mediaNote = told), entry(takenB, told))) {
            val back = Entry.decode(x.encode())
            assertEquals(x, back)
            assertEquals(x.encode(), back!!.encode())
        }
    }

    @Test
    fun amend_changesARecordThatIsStillThere_andItIsOnStorage() {
        val e = record(photo())
        assertTrue(AzuDirectJournal.amendTimeOnly(e.op) { it.copy(mediaNote = told) })
        assertEquals("其他欄位照舊", e.copy(mediaNote = told), stored(e.op))
        assertFalse("沒有要改", AzuDirectJournal.amendTimeOnly(e.op) { null })
    }

    @Test
    fun amend_neverBringsBackARecordThatWasDropped() {
        val e = record(photo())
        AzuDirectJournal.remove(e.op)
        var asked = false
        assertFalse(AzuDirectJournal.amendTimeOnly(e.op) { asked = true; it.copy(mediaNote = told) })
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

    // ================================================================ 留紀錄的每一個地方：只記修改時間的事，不查、不記媒體庫的拍攝時間
    // （第十一輪這一段釘的是「六個地方都要記媒體庫該有的拍攝時間」。那個值是給開 App 自動補回媒體庫用的，整段拿掉了，
    // 所以改釘相反的：一個地方都不准再記，存檔時也不為它多查一次媒體庫）

    /** 這筆紀錄除了修改時間的事什麼都沒多記：寫出去只有以前就有的 19 行 */
    private fun assertOnlyAboutTheTime(rec: Entry) {
        assertNull(rec.mediaNote)
        assertNull(rec.editedTaken)
        assertEquals(19, rec.encode().split("\n").size)
    }

    /** 修改時間改不上去的新檔位置 */
    private fun stuckNewFile(name: String) = object : File(tmp.root, name) {
        override fun setLastModified(time: Long): Boolean = false
    }

    private fun saveNew(target: File) = AzuSafeWrite.replace(target, verify = { true }, newFileTime = want) {
        it.write(edited)
        true
    }

    @Test
    fun saveByRename_whoseTimeCannotBeSet_leavesARecord_withoutAskingTheLibrary() {
        var probed = 0
        AzuSafeWrite.takenProbe = { probed++; takenB }
        assertEquals(AzuSafeWrite.Result.OK, saveNew(stuckNewFile("NEW_1.jpg")))
        val rec = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, rec.phase)
        assertEquals(want, rec.wantTime)
        assertOnlyAboutTheTime(rec)
        assertEquals("留紀錄不用查媒體庫（第十一輪為了記拍攝時間會多查一次）", 0, probed)
    }

    @Test
    fun saveByRename_withADateRegisteredForThisSave_stillRecordsOnlyTheTime() {
        val n = stuckNewFile("NEW_2.jpg")
        AzuTakenKeep.keep(n.absolutePath, AzuTakenKeep.Taken.Value(1684030830000L), AzuTakenKeep.newOp())
        assertEquals(AzuSafeWrite.Result.OK, saveNew(n))
        assertOnlyAboutTheTime(AzuDirectJournal.all().single())
    }

    @Test
    fun saveByRename_whoseTimeIsSet_leavesNoRecord_andNeverAsksTheLibrary() {
        var probed = 0
        AzuSafeWrite.takenProbe = { probed++; takenB }
        val n = File(tmp.root, "NEW_3.jpg")
        assertEquals(AzuSafeWrite.Result.OK, saveNew(n))
        assertEquals(want, n.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals(0, probed)
    }

    @Test
    fun saveByRename_whenTheLibraryCannotBeAsked_leavesTheSameRecord() {
        AzuSafeWrite.takenProbe = { throw IllegalStateException("媒體庫查不到") }
        assertEquals(AzuSafeWrite.Result.OK, saveNew(stuckNewFile("NEW_4.jpg")))
        val rec = AzuDirectJournal.all().single()
        assertEquals(want, rec.wantTime)
        assertOnlyAboutTheTime(rec)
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
    fun directWrite_whoseTimeCannotBeSet_leavesARecordAboutTheTimeOnly() {
        // 另存、蓋到別張上（這個位置寫入前是乙的拍攝時間，這次寫進去的內容該是甲的）：留下的那一筆兩個都不帶
        val f = photo(time = t0)
        val r = write(target(f, open = { FileOutputStream(f) }, editedTakenOf = { takenA }))
        assertTrue(r.ok)
        assertFalse(r.timeKept)
        val rec = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, rec.phase)
        assertEquals(t0 + 1000L, rec.wantTime)
        assertEquals(AzuDirectJournal.NO_TAKEN, rec.taken)
        assertOnlyAboutTheTime(rec)
    }

    @Test
    fun directWrite_thatFailsAndIsPutBack_leavesARecordAboutTheTimeOnly() {
        val f = photo(time = t0)
        var n = 0
        val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else FileOutputStream(f) }, editedTakenOf = { takenA }))
        assertEquals(AzuSafeWrite.Direct.FAILED, r.direct)
        assertFalse("內容放回了、修改時間放不回去", r.timeKept)
        assertArrayEquals(content, f.readBytes())
        val rec = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_BEFORE, rec.phase)
        assertEquals(t0, rec.wantTime)
        assertEquals(AzuDirectJournal.NO_TAKEN, rec.taken)
        assertOnlyAboutTheTime(rec)
    }

    @Test
    fun recoveredWrite_whoseTimeCannotBeSet_leavesARecordAboutTheTimeOnly() {
        // 寫完、改修改時間的那一刻被砍掉；重開之後還是改不上去：留著的是新內容
        val f = photo(time = t0)
        writeAndDie(target(f, open = { FileOutputStream(f) }, setTime = { throw Killed() }, editedTakenOf = { takenA }))
        relaunch()
        val kept = AzuDirectJournal.all().single()
        assertArrayEquals(edited, f.readBytes())
        assertEquals(AzuDirectJournal.TIME_NEW, kept.phase)
        assertOnlyAboutTheTime(kept)
        AzuDirectJournal.remove(kept.op)
        // 寫到一半被砍掉；重開之後放回寫入前的版本、修改時間放不回去：留著的是寫入前的版本
        val g = photo("IMG_G.jpg", time = t0)
        writeAndDie(target(g, open = { killedAfter(g, 20) }, editedTakenOf = { takenA }))
        relaunch()
        val back = AzuDirectJournal.all().single()
        assertArrayEquals(content, g.readBytes())
        assertEquals(AzuDirectJournal.TIME_BEFORE, back.phase)
        assertOnlyAboutTheTime(back)
    }

    // ================================================================ 開 App：媒體庫那一筆不一樣了——不寫，只說一次

    @Test
    fun rowRescannedByTheSystem_isOnlyMentioned_once() {
        val f = photo()
        val e = record(f)
        rescanned(f)
        val done = relaunch()
        assertEquals(listOf(f.name), done.mediaChanged)
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(done))
        assertEquals("媒體庫那一筆還是系統重掃出來的樣子", Now(wrote / 1000L), rows[f.absolutePath])
        val left = AzuDirectJournal.all().single()
        assertEquals("紀錄留著（檔案的時間還是改不上去），多記一個「說過了」", e.copy(tries = 1, mediaNote = told), left)
        assertEquals("記號要真的寫到儲存裝置上", left, stored(e.op))
        assertEquals(1, done.timePending)
        assertEquals("照片本身沒動", wrote, f.lastModified())
        assertArrayEquals(content, f.readBytes())
    }

    @Test
    fun secondLaunch_andEveryLaunchAfter_saysNothingMore() {
        val f = photo()
        val e = record(f)
        rescanned(f)
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(relaunch()))
        // 第二次開 App：那一筆還是不一樣，但已經說過了
        val again = relaunch()
        assertTrue(again.mediaChanged.isEmpty())
        assertTrue(said(again).isEmpty())
        assertEquals("次數照加，記號留著（不能被整筆蓋掉）", e.copy(tries = 2, mediaNote = told), AzuDirectJournal.all().single())
        // 之後又被系統重掃、又被別的 App 改：同一筆紀錄還是不再說
        changedByAnotherApp(f)
        assertTrue(said(relaunch()).isEmpty())
        assertTrue(said(relaunch()).isEmpty())
        assertEquals(e.copy(tries = 4, mediaNote = told), AzuDirectJournal.all().single())
    }

    @Test
    fun rowChangedByAnotherApp_keepsWhatThatAppSet() {
        // Codex 抽查 A2 的情境：別的相簿 App 正常改過這張在媒體庫的日期。第十一輪把它當成被系統重掃，蓋回舊值
        val f = photo()
        record(f)
        changedByAnotherApp(f)
        val done = relaunch()
        assertEquals("別的 App 設的值留著", Now(othersTime), rows[f.absolutePath])
        assertEquals("分不出是誰改的：一樣只說一次", mapOf(Tell.MEDIA_CHANGED to 1), said(done))
        assertTrue(said(relaunch()).isEmpty())
        assertEquals(Now(othersTime), rows[f.absolutePath])
    }

    @Test
    fun rowThatStillHasTheTimeTheAppPutThere_isNotMentioned() {
        val f = photo()
        val e = record(f)
        asTheAppLeftIt(f)
        val done = relaunch()
        assertTrue(done.mediaChanged.isEmpty())
        assertTrue(said(done).isEmpty())
        assertEquals("沒有要說的就不記「說過了」", e.copy(tries = 1), AzuDirectJournal.all().single())
    }

    @Test
    fun targetWithoutARowInTheLibrary_isNotMentioned() {
        val f = photo()
        val e = record(f)
        val done = relaunch()
        assertTrue(said(done).isEmpty())
        assertEquals(e.copy(tries = 1), AzuDirectJournal.all().single())
        assertEquals(1, done.timePending)
    }

    @Test
    fun afterManyTries_aChangedRowIsMentioned_withoutReadingThePhoto() {
        val f = photo()
        record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        rescanned(f)
        val done = relaunch()
        assertEquals("只是提示，不用為它整份讀（第十一輪為了補回去會整份讀一次核對）", 0, reads)
        assertTrue("試過很多次的不再試改檔案時間", setTimes.isEmpty())
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(done))
        assertEquals(1, done.timePending)
    }

    @Test
    fun afterManyTries_theRowIsNotMentionedAgain_onLaterLaunches() {
        val f = photo()
        val e = record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        rescanned(f)
        relaunch()
        assertEquals("次數不變（這種的不再試），多記一個「說過了」", e.copy(mediaNote = told), AzuDirectJournal.all().single())
        // 下次開 App：不讀、不說
        val again = relaunch()
        assertEquals(0, reads)
        assertTrue(said(again).isEmpty())
        assertEquals(1, again.timePending)
        assertEquals(e.copy(mediaNote = told), AzuDirectJournal.all().single())
    }

    @Test
    fun recordThatIsNoLongerAboutThisPhoto_saysNothing() {
        // 還在試的：別的 App 換成一樣大的另一份內容，修改時間也剛好一樣——整份讀過才知道，紀錄作廢，不說
        val f = photo()
        record(f)
        f.writeBytes(ByteArray(content.size) { 9 })
        f.setLastModified(wrote)
        rescanned(f)
        val done = relaunch()
        assertEquals(1, reads)
        assertTrue("不是記下的那一份：這筆紀錄講的已經不是這張照片", said(done).isEmpty())
        assertTrue(done.mediaChanged.isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
        // 試過很多次的（不整份讀）：檔案的修改時間變了就知道不是那一份
        val g = photo("IMG_G.jpg")
        record(g, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        g.setLastModified(wrote + 60_000L)
        rescanned(g)
        val done2 = relaunch()
        assertEquals(0, reads)
        assertTrue(said(done2).isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun photoBeingChangedWhileItIsRead_saysNothing() {
        val f = photo()
        record(f)
        rescanned(f)
        val done = relaunch(onRead = { it.setLastModified(wrote + 60_000L) })
        assertTrue(said(done).isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun sizeReadWithTheContent_mustMatchTheRecord_beforeAnythingIsSaid() {
        // 雜湊對得上、但整份讀到的大小跟記的不一樣：記的不是同一次讀取的結果，證明不了——紀錄作廢，不說
        val f = photo()
        record(f, size = f.length() + 1L)
        rescanned(f)
        val done = relaunch()
        assertEquals(1, reads)
        assertTrue(said(done).isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun contentThatCannotBeReadNow_saysNothingYet_andSaysItOnceItCanBeRead() {
        val f = photo()
        val e = record(f)
        rescanned(f)
        val done = relaunch(readable = false)
        assertTrue("還沒確認這筆紀錄算不算數：先不說", said(done).isEmpty())
        assertEquals("紀錄原樣留著，下次再看", e, AzuDirectJournal.all().single())
        assertEquals(1, done.timePending)
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(relaunch()))
    }

    @Test
    fun whenTheNoteCannotBeSaved_theUserIsNotTold_untilItCan() {
        val f = photo()
        val e = record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        rescanned(f)
        // 「說過了」寫不進紀錄（寫的那一步要用的暫存檔名被一個資料夾佔住）：這次不說——說了卻沒記下來，之後每次開 App 都會再說
        val rec = journalDir.listFiles()!!.single { it.name.endsWith(".rec") }
        val block = File(journalDir, rec.name + ".part")
        val inside = File(block, "x").apply {
            parentFile!!.mkdirs()
            writeText("x")
        }
        val done = relaunch()
        assertTrue(said(done).isEmpty())
        assertTrue(done.mediaChanged.isEmpty())
        assertTrue(block.isDirectory)
        assertEquals("紀錄原樣", e, stored(e.op))
        // 記得下來了：說一次，之後不再說
        assertTrue(inside.delete() && block.delete())
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(relaunch()))
        assertEquals(e.copy(mediaNote = told), stored(e.op))
        assertTrue(said(relaunch()).isEmpty())
    }

    // ---------------------------------------------------------------- 第十三輪（Codex 抽查第十二輪 B (i)）：通知存下來之後才記「說過了」

    private val pending = AzuDirectJournal.MEDIA_PENDING

    @Test
    fun theNoteIsOnlyFinal_afterTheNoticeIsSaved() {
        val f = photo()
        val e = record(f)
        rescanned(f)
        val done = relaunch(noticeSaved = false)
        assertEquals(listOf(f.name), done.mediaChanged)
        assertEquals(listOf(e.op), done.mediaOps)
        assertEquals("先記「要說了」，不是「說過了」", e.copy(tries = 1, mediaNote = pending), stored(e.op))
        AzuDirectRecover.told(done)
        assertEquals("通知存下來之後才記成說過了", e.copy(tries = 1, mediaNote = told), stored(e.op))
    }

    @Test
    fun killedBeforeTheNoticeWasSaved_theNextLaunchSaysItAgain_once() {
        // 原本：救回當下就記「說過了」，通知之後才建——中間被砍掉的話使用者一次都看不到
        val f = photo()
        val e = record(f)
        rescanned(f)
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(relaunch(noticeSaved = false)))
        assertEquals("下次開 App 再說一次", mapOf(Tell.MEDIA_CHANGED to 1), said(relaunch()))
        assertEquals(e.copy(tries = 2, mediaNote = told), stored(e.op))
        assertTrue("說過了就不再說", said(relaunch()).isEmpty())
    }

    @Test
    fun killedBeforeTheNoticeWasSaved_afterManyTries_theNextLaunchSaysItAgain() {
        val f = photo()
        val e = record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES)
        rescanned(f)
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(relaunch(noticeSaved = false)))
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(relaunch()))
        assertEquals(e.copy(mediaNote = told), stored(e.op))
        assertTrue(said(relaunch()).isEmpty())
    }

    @Test
    fun told_onlyChangesRecordsStillWaitingToBeTold() {
        val f = photo()
        val e = record(f)
        rescanned(f)
        val done = relaunch(noticeSaved = false)
        // 通知存下來之前，那一筆的記號被改成別的（例如第十一輪測試版的記號）：不碰
        assertTrue(AzuDirectJournal.amendTimeOnly(e.op) { it.copy(mediaNote = "u") })
        AzuDirectRecover.told(done)
        assertEquals("u", stored(e.op)!!.mediaNote)
        // 那一筆已經被收掉（同一張又存了一次）：不會被寫回來
        AzuDirectJournal.remove(e.op)
        AzuDirectRecover.told(done)
        assertNull(stored(e.op))
    }

    @Test
    fun timeThatIsSetThisTime_stillMentionsTheChangedRow() {
        // 檔案的時間這次改成了：紀錄收掉。媒體庫那一筆不會自己跟著改，App 也不改它——照樣說一次
        val f = photo()
        record(f)
        rescanned(f)
        val done = relaunch(canSetTime = true)
        assertEquals(1, done.timeFixed)
        assertEquals(want, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals(Now(wrote / 1000L), rows[f.absolutePath])
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(done))
        assertTrue("紀錄已經收掉：之後沒有東西會再說", said(relaunch()).isEmpty())
    }

    @Test
    fun timeThatIsSetThisTime_withARowThatWasNotChanged_saysNothing() {
        val f = photo()
        record(f)
        asTheAppLeftIt(f)
        val done = relaunch(canSetTime = true)
        assertEquals(1, done.timeFixed)
        assertTrue(said(done).isEmpty())
    }

    @Test
    fun recordAboutToExpire_isStillMentionedOnce_beforeItGoes() {
        val longAgo = System.currentTimeMillis() - AzuDirectRecover.TIME_ONLY_KEEP_MS - 60_000L
        // 試過很多次的
        val f = photo()
        record(f, tries = AzuDirectRecover.TIME_ONLY_START_TRIES, at = longAgo)
        rescanned(f)
        val done = relaunch()
        assertEquals(mapOf(Tell.MEDIA_CHANGED to 1), said(done))
        assertTrue("過期了：收掉", AzuDirectJournal.all().isEmpty())
        // 還在試的
        val g = photo("IMG_G.jpg")
        record(g, at = longAgo)
        rescanned(g)
        val done2 = relaunch()
        assertEquals(listOf(g.name), done2.mediaChanged)
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals(Now(wrote / 1000L), rows[g.absolutePath])
    }

    @Test
    fun recordMarkedByTheRound11TestBuild_countsAsAlreadyTold() {
        for ((i, note) in listOf("u", "f").withIndex()) {
            val f = photo("IMG_$i.jpg")
            record(f, mediaNote = note)
            rescanned(f)
        }
        val done = relaunch()
        assertTrue(said(done).isEmpty())
        assertEquals("記號照舊，不改寫", setOf("u", "f"), AzuDirectJournal.all().map { it.mediaNote }.toSet())
    }

    // ================================================================ 不該碰的、查詢的次數

    @Test
    fun addressTargets_areNeverAskedAbout_andNeverMentioned() {
        val f = photo()
        val u = record(f, op = "op-uri", isUri = true)
        val g = photo("IMG_G.jpg")
        val e = record(g)
        rescanned(f)
        rescanned(g)
        val done = relaunch()
        assertEquals("網址目標不查媒體庫", listOf(setOf(e.op)), asks)
        assertEquals(listOf(g.name), done.mediaChanged)
        // 就算查到了它的那一筆，也不提（照路徑看媒體庫只適用路徑目標）
        val h = photo("IMG_H.jpg")
        val eh = record(h)
        rescanned(h)
        val done2 = relaunch(mediaOf = { _ -> mapOf(u.op to rows.getValue(f.absolutePath), eh.op to rows.getValue(h.absolutePath)) })
        assertEquals(listOf(h.name), done2.mediaChanged)
        assertNull(stored(u.op)!!.mediaNote)
    }

    @Test
    fun theLibraryIsAskedOnce_forAllTheRecordsTogether() {
        val files = (1..7).map { photo("IMG_$it.jpg") }
        val ops = files.map { record(it).op }.toSet()
        files.forEach { rescanned(it) }
        val done = relaunch()
        assertEquals("不是每一筆查一次", listOf(ops), asks)
        assertEquals(files.map { it.name }.toSet(), done.mediaChanged.toSet())
        assertEquals("七張合成一句", mapOf(Tell.MEDIA_CHANGED to 7), said(done))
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
        assertEquals("修改時間照樣補", 1, done.timeFixed)
        assertEquals(want, f.lastModified())
        assertTrue("查不到就當成沒有那一筆：不說", said(done).isEmpty())
    }

    @Test
    fun whatIsTold_isOneLineWithTheCount() {
        val done = AzuDirectRecover.Done(mediaChanged = listOf("a.jpg", "b.jpg"))
        assertEquals(listOf(Tell.MEDIA_CHANGED to 2), AzuDirectRecover.tell(done).map { it.tell to it.count })
        assertTrue(AzuDirectRecover.tell(AzuDirectRecover.Done()).isEmpty())
    }

    @Test
    fun rowWithoutAModifiedTime_countsAsNotThere() {
        assertNull("空的", AzuMediaRow.known(isNull = true, modified = 0L))
        assertNull("0：看不出來", AzuMediaRow.known(isNull = false, modified = 0L))
        assertNull(AzuMediaRow.known(isNull = false, modified = -5L))
        assertEquals(Now(1684030831L), AzuMediaRow.known(isNull = false, modified = 1684030831L))
    }

    // ================================================================ App 沒有任何寫媒體庫的入口

    /** 類別自己宣告的欄位／函式名（編譯器加的不算） */
    private fun fieldsOf(c: Class<*>) = c.declaredFields.map { it.name }.filter { !it.contains("$") && it != "INSTANCE" }.toSet()

    private fun methodsOf(c: Class<*>) = c.declaredMethods.map { it.name }.filter { !it.contains("$") }.toSet()

    @Test
    fun recovery_hasNoWayToWriteTheLibrary() {
        // 救回拿到的那一組動作裡，跟媒體庫有關的只有「查」（mediaOf）。第十一輪還有一個 fixMedia（照路徑把那一筆補回去）
        assertEquals(
            setOf("read", "open", "discard", "timeOf", "setTime", "export", "exists", "sizeOf", "beatOf", "openKept", "mediaOf"),
            fieldsOf(AzuDirectRecover.Io::class.java),
        )
    }

    @Test
    fun libraryHelper_canOnlyLook() {
        // 看媒體庫的那個小模組只會查（第十一輪還有兩個 fix）；查到的那一筆只有修改時間
        assertEquals(setOf("query", "known"), methodsOf(AzuMediaRow::class.java))
        assertEquals(setOf("CHUNK"), fieldsOf(AzuMediaRow::class.java))
        assertEquals(setOf("modified"), fieldsOf(Now::class.java))
    }

    @Test
    fun record_andResult_haveNoPlaceForALibraryDate() {
        // 紀錄裡沒有地方記「媒體庫該有的拍攝時間」；救回的結果只有「哪幾張不一樣了」，沒有「補了幾張」
        val entry = fieldsOf(Entry::class.java)
        assertTrue(entry.contains("mediaNote") && entry.contains("editedTaken"))
        assertFalse(entry.contains("mediaTaken"))
        // azu27 第十三輪（Codex 抽查第十二輪 B (i)）：多了 mediaOps——說了的那幾筆紀錄的編號（通知存好之後拿去記「說過了」），
        // 不是日期。仍然沒有任何地方記媒體庫該有的日期（mediaTaken 那一行照舊）
        assertEquals(setOf("mediaChanged", "mediaOps"), fieldsOf(AzuDirectRecover.Done::class.java).filter { it.startsWith("media") }.toSet())
        assertEquals(listOf("MEDIA_CHANGED"), Tell.values().map { it.name }.filter { it.startsWith("MEDIA") })
    }

    // ================================================================ 接線的釘子

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    private fun res(rel: String) = File(root, "res/$rel").readText().replace("\r\n", "\n")

    @Test
    fun app_asksTheLibraryOnlyOnAndroid8To10_andOnlyAboutPaths() {
        val recover = code("azu/AzuDirectRecover.kt")
        val run = recover.substringAfter("    fun run(context: Context): Done {").substringBefore("\n    }\n")
        // Android 11 以上（媒體庫的修改時間一律跟著檔案，沒有 App 補的值可以比）：不查；網址目標不查
        assertTrue(
            run.contains(
                "            mediaOf = { list ->\n" +
                    "                if (!AzuTakenKeep.mayWriteTaken()) {\n" +
                    "                    emptyMap()\n" +
                    "                } else {\n" +
                    "                    val rows = AzuMediaRow.query(app, list.filter { !it.isUri }.map { it.target })\n" +
                    "                    list.mapNotNull { e -> rows[e.target]?.let { e.op to it } }.toMap()\n" +
                    "                }\n" +
                    "            },\n"
            )
        )
        assertEquals("整個救回只有這一個地方用到看媒體庫的模組", 1, Regex("""AzuMediaRow\.\w+\(""").findAll(recover).count())
    }

    @Test
    fun libraryHelper_asksByPath_inBatches_andHasNoWriteInItsSource() {
        val row = code("azu/AzuMediaRow.kt")
        assertTrue(row.contains("val uri = MediaStore.Files.getContentUri(\"external\")"))
        assertTrue(row.contains("val projection = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DATE_MODIFIED)"))
        assertTrue(row.contains("paths.distinct().chunked(CHUNK).forEach { chunk ->"))
        assertTrue(row.contains("known(c.isNull(1), c.getLong(1))?.let { out[path] = it }"))
        assertEquals(200, AzuMediaRow.CHUNK)
        for (word in listOf(".update(", ".insert(", ".delete(", "ContentValues", "setLastModified", "updateLastModified", "AzuTakenKeep")) {
            assertFalse(word, row.contains(word))
        }
    }

    @Test
    fun noteMedia_onlyLooksAndRemembers_andRunsWhereTheRecordStillCounts() {
        val recover = code("azu/AzuDirectRecover.kt")
        assertFalse(recover.contains("fixMedia"))
        // 提示的那一步：不一樣、沒說過才記「說過了」，記成了才說；整段沒有別的動作
        // azu27 第十三輪（Codex 抽查第十二輪 B (i)）：「說過了」換成兩段——這裡只記「要說了」（還沒說過、上次記了「要說了」卻沒說成的
        // 照樣再說），記成了才加進要說的清單、記下是哪一筆；通知真的存進檔案之後才改成「說過了」（[AzuDirectRecover.told]，見下面的行為測試）
        val note = recover.substringAfter("    private fun noteMedia(e: AzuDirectJournal.Entry, tally: Tally, seen: AzuMediaRow.Now?) {\n")
            .substringBefore("\n    }")
        assertEquals(
            "        if (seen == null || e.isUri) return\n" +
                "        if (seen.modified == e.wantTime / 1000L) return\n" +
                "        if (e.mediaNote != null && e.mediaNote != AzuDirectJournal.MEDIA_PENDING) return\n" +
                "        if (AzuDirectJournal.amendTimeOnly(e.op) { it.copy(mediaNote = AzuDirectJournal.MEDIA_PENDING) }) {\n" +
                "            tally.mediaChanged.add(e.name)\n" +
                "            tally.mediaOps.add(e.op)\n" +
                "        }",
            note,
        )
        // 查到的那一筆只交給提示的那一步，一共兩個地方
        val timeOnly = recover.substringAfter("    private fun timeOnly(").substringBefore("\n    }\n")
        val call = "noteMedia(e, tally, media)"
        assertEquals(2, recover.split(call).size - 1)
        assertEquals(2, timeOnly.split(call).size - 1)
        assertEquals(3, Regex("""\bmedia\b""").findAll(timeOnly).count())
        // 第一個：試過很多次的那種（不讀檔）。第二個：整份讀過、核對通過之後，改時間（紀錄可能跟著收掉）之前
        val many = timeOnly.indexOf("if (e.tries >= TIME_ONLY_START_TRIES) {")
        val first = timeOnly.indexOf(call)
        val read = timeOnly.indexOf("val shaNow = AzuHash.sha256(")
        val checked = timeOnly.indexOf("if (shaNow != e.wantSha || readSize != e.wantSize || timeOrZero(io, e) != cur) {")
        val second = timeOnly.lastIndexOf(call)
        val set = timeOnly.indexOf("io.setTime(e, want)")
        assertTrue(listOf(many, first, read, checked, second, set).toString(), many in 0 until first && first < read && read < checked && checked < second && second < set)
    }

    @Test
    fun savingNoLongerRecordsADateForTheLibrary() {
        // 留「只差修改時間」紀錄的地方（存檔、記憶卡存檔、記憶卡交換救回）都不再帶別的值
        val safe = code("azu/AzuSafeWrite.kt")
        assertTrue(safe.contains("    private fun notePendingTime(target: File, time: Long, applied: Boolean, beforeTime: Long) {\n"))
        assertTrue(safe.contains("    private fun stampWritten(target: File, time: Long, stamp: Stamp?, beforeTime: Long) {\n"))
        assertEquals(2, safe.split("stampWritten(target, time, stamp, actual)\n").size - 1)
        assertEquals(1, safe.split("stampWritten(fileOf(path), meta.newTime, null, meta.beforeTime)\n").size - 1)
        for (file in listOf("azu/AzuSafeWrite.kt", "azu/AzuDirectRecover.kt", "azu/AzuDirectJournal.kt", "azu/AzuTempFiles.kt", "extensions/Activity.kt")) {
            val text = code(file)
            for (word in listOf("mediaTaken", "mediaCode", "userSetTaken", "MEDIA_TAKEN_USER")) assertFalse("$file 不該再有 $word", text.contains(word))
        }
    }

    @Test
    fun notice_namesAPhoto_saysTheAppWillNotChangeItBack_andClaimsNothingMore() {
        val temp = code("azu/AzuTempFiles.kt")
        assertTrue(
            temp.contains(
                "AzuDirectRecover.Tell.MEDIA_CHANGED -> app.getString(R.string.azu_direct_media_changed, line.count, done.mediaChanged.firstOrNull() ?: \"\")"
            )
        )
        fun text(xml: String, name: String) = Regex("<string name=\"$name\">(.*?)</string>").find(xml)?.groupValues?.get(1)
            ?: throw AssertionError("沒有字串 $name")
        val zh = res("values-zh-rTW/azu_strings.xml")
        val en = res("values/azu_strings.xml")
        for (xml in listOf(zh, en)) {
            val body = text(xml, "azu_direct_media_changed")
            assertTrue("要有張數和一個檔名", body.contains("%1\$d") && body.contains("%2\$s"))
            // 第十一輪那兩句（「App 已經補回去」「沒能把它改回去」）不能留著
            assertFalse(xml.contains("azu_direct_media_unsure") || xml.contains("azu_direct_media_failed"))
        }
        val z = text(zh, "azu_direct_media_changed")
        assertTrue(z.contains("不會自動改回去"))
        assertTrue("兩種可能都要講，不能說死是系統重掃", z.contains("系統重新掃描") && z.contains("別的 App"))
        assertTrue("只說 App 自己做了什麼、沒做什麼", z.contains("也沒有動照片的內容"))
        assertFalse("什麼都沒補，不能說補了", z.contains("補回") || z.contains("已經"))
        val e = text(en, "azu_direct_media_changed")
        assertTrue(e.contains("won\\'t change them back") && e.contains("another app") && e.contains("rescanned"))
        assertFalse(e.contains("put back"))
    }
}
