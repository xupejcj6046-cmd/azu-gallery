package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.fossify.gallery.azu.AzuDocSwap.Seen
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第十一輪（Codex 抽查第十輪）：記憶卡（系統文件介面）上「先寫好再換上」換到一半被砍掉之後的救回。
 *
 * A-2：救回那一步回答「看不出來」（有一個名字查不出在不在）之後，還是走到收紀錄那一行；它只看暫存檔和舊檔，
 * 兩個都不在就把紀錄刪了。新內容已經換上、只是目標那一問沒有回答的時候，修改時間（原本的 + 1 秒）和拍攝時間就再也沒有人補。
 *
 * A-1：救回先換、先刪，之後才比新內容的雜湊。暫存檔在中斷之後壞掉的會被換上、原檔跟著刪掉；原本的位置後來被放了別的檔、
 * 暫存檔又不在的，原檔直接被當成「換下來的舊檔」刪掉。現在先認內容（[AzuDocSwap.Proof]）：證明得了才換上、才刪；
 * 證明不了的一個都不刪，改成看得到的名字留著並告訴使用者。
 *
 * 寫法照第十輪：拿真的資料夾當記憶卡整段跑（[AzuSafeWrite.replaceInDocs]、[AzuSafeWrite.recoverSafIn]），一項測試只看一件事。
 */
class AzuSafRound11Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L // 2023-05-14 10:20:30
    private lateinit var appFiles: File
    private lateinit var journalDir: File
    private lateinit var card: File

    private val old = "乙 原本的內容".toByteArray()
    private val new = "從甲另存過來的新內容，比較長一點".toByteArray()
    private val theirs = "someone else's".toByteArray()

    /** 被蓋掉那一張（乙）寫入前的拍攝時間、這次寫進去的內容（甲）該有的拍攝時間 */
    private val takenOfB = "v:1500000000000"
    private val takenOfA = "v:1684030830000"
    private val valueB = Taken.Value(1500000000000L)
    private val valueA = Taken.Value(1684030830000L)

    private val notEmpty: (AzuDocSwap.Docs, String) -> Boolean = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) > 0 }

    @Before
    fun setUp() {
        appFiles = tmp.newFolder("app_files")
        AzuSafeWrite.init(appFiles)
        AzuSafeWrite.resetDirectForTest()
        journalDir = tmp.newFolder("direct_pending")
        AzuDirectJournal.resetForTest(journalDir)
        AzuTakenKeep.clearForTest()
        card = tmp.newFolder("card")
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    // 模擬整個程式被砍掉：用 Error，程式裡的 try/catch(Exception) 接不到
    private class Killed : Error()

    /**
     * 拿真的資料夾當記憶卡（內容、修改時間都是真的檔案）。
     * [killAtRename]：第幾次改名的時候整個程式被砍掉（那一次還沒改）；[killOnDelete]：刪這種名字的時候被砍掉；
     * [unreadable]：這個名字打不開；[unseen]：這個名字查不出來在不在
     */
    private class DirDocs(val dir: File) : AzuDocSwap.Docs {
        var killAtRename = -1
        var killOnDelete: (String) -> Boolean = { false }
        var dead = false
        var renames = 0
        var unreadable: (String) -> Boolean = { false }
        var unseen: (String) -> Boolean = { false }
        var refuse: (String) -> Boolean = { false }
        val deleted = ArrayList<String>()
        val renamed = ArrayList<Pair<String, String>>()

        /** 照順序記下做過的事：「讀 名字」「改名 舊>新」「刪 名字」 */
        val log = ArrayList<String>()

        private fun alive() {
            if (dead) throw Killed()
        }

        private fun die(): Nothing {
            dead = true
            throw Killed()
        }

        override fun exists(name: String): Boolean = seen(name) == Seen.YES

        override fun seen(name: String): Seen {
            alive()
            return if (unseen(name)) Seen.UNKNOWN else if (File(dir, name).isFile) Seen.YES else Seen.NO
        }

        override fun create(name: String): OutputStream? {
            alive()
            return if (File(dir, name).exists()) null else FileOutputStream(File(dir, name))
        }

        override fun open(name: String): InputStream? {
            alive()
            log.add("讀 $name")
            return if (unreadable(name)) null else File(dir, name).takeIf { it.isFile }?.inputStream()
        }

        override fun rename(from: String, to: String): Boolean {
            alive()
            if (!File(dir, from).isFile || File(dir, to).exists() || refuse(from)) return false
            renames++
            if (renames == killAtRename) die()
            return File(dir, from).renameTo(File(dir, to)).also {
                if (it) {
                    renamed.add(from to to)
                    log.add("改名 $from>$to")
                }
            }
        }

        override fun delete(name: String): Boolean {
            alive()
            if (killOnDelete(name)) die()
            return File(dir, name).delete().also {
                if (it) {
                    deleted.add(name)
                    log.add("刪 $name")
                }
            }
        }
    }

    private fun write(bytes: ByteArray): (OutputStream) -> Boolean = { it.write(bytes); true }

    private fun photo(name: String = "乙.jpg", bytes: ByteArray = old): File = File(card, name).apply {
        writeBytes(bytes)
        setLastModified(t0)
    }

    /** 存一次（測試的內容不是真的圖：「打得開」換成「不是空的」） */
    private fun save(docs: AzuDocSwap.Docs, target: File, bytes: ByteArray = new, newFileTime: Long = 0L) =
        AzuSafeWrite.replaceInDocs(docs, target, verify = notEmpty, newFileTime = newFileTime, write = write(bytes))

    /** 把甲另存、蓋過記憶卡上的乙：媒體庫裡乙的拍攝時間查得到，這次操作登記的是甲的 */
    private fun savingAOverB(f: File) {
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
    }

    private fun safDir() = File(appFiles, "azu_safe_write_saf")

    private fun records(): List<File> = safDir().listFiles()?.toList() ?: emptyList()

    private fun tmpFile(): File = card.listFiles()!!.single { it.name.endsWith(".azusave.tmp") }

    private fun oldFile(): File = card.listFiles()!!.single { it.name.endsWith(".azuold.tmp") }

    /** 救回時說「那次編輯的結果改名留著」的每一次：資料夾、原本的檔名、它現在的名字、原檔是不是不在了 */
    private val toldEdited = ArrayList<List<Any>>()

    /** 救回時說「原檔改名留著」的每一次：資料夾、原本的檔名、原檔現在的名字、那次編輯的結果現在的名字 */
    private val toldOriginal = ArrayList<List<String?>>()

    /** 下次開 App（紀錄已經放超過 60 秒；上一個行程登記的拍攝時間都不在了） */
    private fun relaunch(docs: DirDocs = DirDocs(card), mayWrite: Boolean = true): List<AzuDirectRecover.Item> {
        records().forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        AzuTakenKeep.clearForTest()
        AzuDirectJournal.resetForTest(journalDir)
        return AzuSafeWrite.recoverSafIn(
            { if (File(it) == card) docs else null }, mayWrite,
            editedAside = { dir, target, edited, gone -> toldEdited.add(listOf(dir, target, edited, gone)) },
            setAside = { dir, target, original, edited -> toldOriginal.add(listOf(dir, target, original, edited)) },
        )
    }

    private fun itemOf(items: List<AzuDirectRecover.Item>, name: String): AzuDirectRecover.Item = items.single { File(it.path).name == name }

    /** 只重新掃描：不補時間、不登記、不比對 */
    private fun assertOnlyRescanned(what: String, item: AzuDirectRecover.Item) {
        assertEquals(what, 0L, item.time)
        assertNull(what, item.plan.keep)
        assertNull(what, item.plan.check)
        assertTrue(what, item.plan.scan)
    }

    /** 存到一半、第 [n] 次改名的時候被砍掉（那一次還沒改） */
    private fun killedAtRename(f: File, n: Int, newFileTime: Long = 0L) {
        try {
            save(DirDocs(card).apply { killAtRename = n }, f, newFileTime = newFileTime)
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
    }

    /** 存到一半、兩次改名中間被砍掉：原檔已經改成舊檔名、新內容還在暫存檔名 */
    private fun killedBetweenTheRenames(f: File) {
        killedAtRename(f, 2)
        assertFalse("原本的位置現在沒有檔", f.exists())
        assertEquals("暫存檔、舊檔名各一個", 2, card.list()!!.size)
    }

    /** 新內容已經換上、舊檔還沒刪的時候被砍掉 */
    private fun killedBeforeDeletingTheOldFile(f: File) {
        try {
            save(DirDocs(card).apply { killOnDelete = { it.endsWith(".azuold.tmp") } }, f)
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
        assertEquals("目標、舊檔名各一個", 2, card.list()!!.size)
    }

    /** 整個換完（兩次改名、刪舊檔都做了），改修改時間的那一刻被砍掉：只剩目標（新內容），紀錄還在 */
    private fun killedWhileSettingTheTime(f: File) {
        val docs = DirDocs(card)
        val dying = object : File(f.path) {
            override fun setLastModified(time: Long): Boolean {
                docs.dead = true
                throw Killed()
            }
        }
        try {
            save(docs, dying)
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
        assertEquals(setOf(f.name), card.list()!!.toSet())
        assertEquals(1, records().size)
    }

    // ================================================================ A-2：看不出來的那一次，紀錄不能收

    /** Codex A-2 的情境：新內容已經換上、暫存檔和舊檔都不在了，重開 App 時目標那一問沒有回答 */
    private fun relaunchedWhileTheTargetCannotBeSeen(): File {
        val f = photo()
        savingAOverB(f)
        killedWhileSettingTheTime(f)
        val items = relaunch(DirDocs(card).apply { unseen = { it == "乙.jpg" } })
        assertTrue("看不出來的這一次什麼都不收尾", items.isEmpty())
        return f
    }

    @Test
    fun targetThatCannotBeSeen_withNothingElseLeft_keepsTheRecord() {
        relaunchedWhileTheTargetCannotBeSeen()
        assertEquals("紀錄要留著：收掉的話修改時間、拍攝時間就再也補不到", 1, records().size)
    }

    @Test
    fun targetThatCannotBeSeen_withNothingElseLeft_isFinishedOnTheNextLaunch() {
        val f = relaunchedWhileTheTargetCannotBeSeen()
        assertNotEquals("這一次沒有補時間", t0 + 1000L, f.lastModified())
        val items = relaunch()
        assertArrayEquals(new, f.readBytes())
        assertEquals("下次答得出來：修改時間補成原本的 + 1 秒", t0 + 1000L, f.lastModified())
        assertEquals(t0 + 1000L, items.single().time)
        assertEquals("拍攝時間照新內容該有的登記", valueA, items.single().plan.keep)
        assertTrue(records().isEmpty())
    }

    @Test
    fun cannotTell_isNeverFollowedByTheCleanupOfTheRecord_whicheverNameIsSilent() {
        // 三個名字裡不管哪一個查不出來，那一次都不收紀錄（暫存檔、舊檔那兩問第九輪就擋了；這裡連目標那一問一起釘住）
        for (quiet in listOf("目標", "暫存檔", "舊檔")) {
            val f = photo()
            savingAOverB(f)
            killedBetweenTheRenames(f)
            val silent = when (quiet) {
                "目標" -> "乙.jpg"
                "暫存檔" -> tmpFile().name
                else -> oldFile().name
            }
            val before = card.list()!!.toSet()
            relaunch(DirDocs(card).apply { unseen = { it == silent } })
            assertEquals("$quiet 查不出來：檔都不動", before, card.list()!!.toSet())
            assertEquals("$quiet 查不出來：紀錄留著", 1, records().size)
            card.listFiles()!!.forEach { it.delete() }
            records().forEach { it.delete() }
        }
    }

    // ================================================================ A-1：認內容（AzuDocSwap.Proof）

    private val sha = AzuHash.sha256(new)
    private val recorded = AzuDocSwap.Meta(t0, t0 + 1000L, takenOfB, takenOfA, new.size.toLong(), sha)

    private fun proofReading(content: AzuHash.Copied?, meta: AzuDocSwap.Meta? = recorded) = AzuDocSwap.Proof(meta) { content }

    @Test
    fun proof_contentThatMatchesTheRecord_isTheNewContent() {
        assertEquals(AzuDocSwap.Match.YES, proofReading(AzuHash.Copied(new.size.toLong(), sha)).of("x"))
    }

    @Test
    fun proof_sameSizeButDifferentContent_isNot() {
        val other = ByteArray(new.size) { 7 }
        assertEquals(AzuDocSwap.Match.NO, proofReading(AzuHash.Copied(other.size.toLong(), AzuHash.sha256(other))).of("x"))
    }

    @Test
    fun proof_sameHashButDifferentSize_isNot() {
        assertEquals(AzuDocSwap.Match.NO, proofReading(AzuHash.Copied(new.size + 1L, sha)).of("x"))
    }

    @Test
    fun proof_contentThatCannotBeRead_isNotTheSameAsDifferentContent() {
        assertEquals("讀不到", AzuDocSwap.Match.UNREADABLE, proofReading(null).of("x"))
        assertEquals("讀的時候出錯", AzuDocSwap.Match.UNREADABLE, AzuDocSwap.Proof(recorded) { throw java.io.IOException("讀卡出錯") }.of("x"))
    }

    @Test
    fun proof_recordsWithoutTheHash_canNeverProve_andNothingIsRead() {
        val never: (String) -> AzuHash.Copied? = { throw AssertionError("沒記雜湊就不用讀") }
        assertEquals("舊紀錄", AzuDocSwap.Match.NOT_RECORDED, AzuDocSwap.Proof(null, never).of("x"))
        assertEquals("還沒記到雜湊", AzuDocSwap.Match.NOT_RECORDED, AzuDocSwap.Proof(recorded.copy(newSize = -1L, newSha = ""), never).of("x"))
    }

    @Test
    fun proof_asksForTheNameItWasGiven() {
        val asked = ArrayList<String>()
        AzuDocSwap.Proof(recorded) { asked.add(it); null }.of(".乙.jpg.1.azusave.tmp")
        assertEquals(listOf(".乙.jpg.1.azusave.tmp"), asked)
    }

    @Test
    fun proof_knowsWhetherAPhotoWasThereBefore_onlyFromTheRecord() {
        assertTrue(AzuDocSwap.Proof(recorded) { null }.hadTarget)
        assertFalse("新檔", AzuDocSwap.Proof(recorded.copy(beforeTime = 0L)) { null }.hadTarget)
        assertFalse("舊紀錄沒記", AzuDocSwap.Proof(null) { null }.hadTarget)
    }

    @Test
    fun editedAsideName_onlyWhatIsProven_isCalledTheEdit() {
        assertEquals("乙-編輯後.jpg", AzuDocSwap.editedAsideName("乙.jpg", AzuDocSwap.Match.YES))
        for (m in listOf(AzuDocSwap.Match.NO, AzuDocSwap.Match.NOT_RECORDED, AzuDocSwap.Match.UNREADABLE)) {
            assertEquals(m.name, "乙-編輯後-可能不完整.jpg", AzuDocSwap.editedAsideName("乙.jpg", m))
        }
    }

    // ================================================================ A-1：原檔在舊檔名、新內容在暫存檔名（目標不在）

    private val damaged = "壞掉的".toByteArray()
    private val asideDamaged = "乙-編輯後-可能不完整.jpg"

    /** Codex A-1 的情境之一：兩次改名中間被砍掉，之後暫存檔壞了（內容變了） */
    private fun relaunchedAfterTheTempWasDamaged(docs: DirDocs = DirDocs(card)): Pair<File, List<AzuDirectRecover.Item>> {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        tmpFile().writeBytes(damaged)
        return f to relaunch(docs)
    }

    @Test
    fun goodTemp_isReadBeforeAnythingIsRenamedOrDeleted() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        val tmpName = tmpFile().name
        val oldName = oldFile().name
        val docs = DirDocs(card)
        relaunch(docs)
        assertArrayEquals(new, f.readBytes())
        val read = docs.log.indexOf("讀 $tmpName")
        val swap = docs.log.indexOf("改名 $tmpName>乙.jpg")
        val drop = docs.log.indexOf("刪 $oldName")
        assertTrue("先讀暫存檔、再換上、最後才刪原檔：${docs.log}", read in 0 until swap && swap < drop)
        assertEquals("第一件動到檔的事就是把認過的暫存檔換上", swap, docs.log.indexOfFirst { !it.startsWith("讀 ") })
    }

    @Test
    fun damagedTemp_isNotSwappedIn_theOriginalIsBackInPlace() {
        val (f, _) = relaunchedAfterTheTempWasDamaged()
        assertArrayEquals("原本的照片放回原位", old, f.readBytes())
        assertEquals("修改時間沒動", t0, f.lastModified())
    }

    @Test
    fun damagedTemp_isKeptUnderAVisibleName_notDeleted() {
        relaunchedAfterTheTempWasDamaged()
        assertEquals(setOf("乙.jpg", asideDamaged), card.list()!!.toSet())
        assertArrayEquals(damaged, File(card, asideDamaged).readBytes())
    }

    @Test
    fun damagedTemp_theUserIsTold_theOriginalIsStillThere() {
        relaunchedAfterTheTempWasDamaged()
        assertEquals(listOf(listOf<Any>(card.path, "乙.jpg", asideDamaged, false)), toldEdited)
        assertTrue("原檔沒有改名，不說「原檔改名留著」", toldOriginal.isEmpty())
    }

    @Test
    fun damagedTemp_theOriginalIsSettledWithItsOwnTimeAndDate() {
        val (_, items) = relaunchedAfterTheTempWasDamaged()
        val item = itemOf(items, "乙.jpg")
        assertEquals(t0, item.time)
        assertEquals(valueB, item.plan.keep)
        assertEquals(valueB, item.plan.check)
    }

    @Test
    fun damagedTemp_theKeptCopyIsOnlyRescanned() {
        val (_, items) = relaunchedAfterTheTempWasDamaged()
        assertEquals(2, items.size)
        assertOnlyRescanned("改名留著的那一份", itemOf(items, asideDamaged))
    }

    @Test
    fun damagedTemp_theRecordIsClosed() {
        relaunchedAfterTheTempWasDamaged()
        assertTrue(records().isEmpty())
    }

    @Test
    fun tempThatCannotBeRead_isNotSwappedIn_andNothingIsLost() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        relaunch(DirDocs(card).apply { unreadable = { it.endsWith(".azusave.tmp") } })
        assertArrayEquals(old, f.readBytes())
        assertArrayEquals("那次編輯的結果還在，檔名標成可能不完整", new, File(card, asideDamaged).readBytes())
        assertEquals(2, card.list()!!.size)
    }

    @Test
    fun damagedTemp_thatCannotBeRenamed_staysWhereItIs_andNothingIsSaidAboutIt() {
        val docs = DirDocs(card).apply { refuse = { it.endsWith(".azusave.tmp") } }
        val (f, _) = relaunchedAfterTheTempWasDamaged(docs)
        assertArrayEquals(old, f.readBytes())
        assertArrayEquals("沒改成名字的暫存檔沒被刪", damaged, tmpFile().readBytes())
        assertTrue("沒改成就不能說改好了", toldEdited.isEmpty())
        assertEquals("暫存檔還在：紀錄留著", 1, records().size)
    }

    // ================================================================ A-1：目標在、舊檔在（暫存檔不在）

    private val t9 = t0 + 86_400_000L
    private val asideOriginal = "乙-原圖.jpg"

    /** Codex A-1 的情境之二：兩次改名中間被砍掉，之後暫存檔不見了、原本的位置被放了別的檔 */
    private fun relaunchedAfterThePlaceWasTakenAndTheTempWasLost(): Pair<File, List<AzuDirectRecover.Item>> {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        tmpFile().delete()
        f.writeBytes(theirs)
        f.setLastModified(t9)
        return f to relaunch()
    }

    @Test
    fun placeTaken_andTheTempLost_theOriginalIsNotDeleted() {
        relaunchedAfterThePlaceWasTakenAndTheTempWasLost()
        assertArrayEquals("原本那張照片唯一的一份還在", old, File(card, asideOriginal).readBytes())
        assertEquals(setOf("乙.jpg", asideOriginal), card.list()!!.toSet())
    }

    @Test
    fun placeTaken_andTheTempLost_theOriginalKeepsItsTime() {
        relaunchedAfterThePlaceWasTakenAndTheTempWasLost()
        assertEquals(t0, File(card, asideOriginal).lastModified())
    }

    @Test
    fun placeTaken_andTheTempLost_theOtherFileIsNotTouched() {
        val (f, _) = relaunchedAfterThePlaceWasTakenAndTheTempWasLost()
        assertArrayEquals(theirs, f.readBytes())
        assertEquals(t9, f.lastModified())
    }

    @Test
    fun placeTaken_andTheTempLost_theUserIsTold() {
        relaunchedAfterThePlaceWasTakenAndTheTempWasLost()
        assertEquals(listOf(listOf<String?>(card.path, "乙.jpg", asideOriginal, null)), toldOriginal)
    }

    @Test
    fun placeTaken_andTheTempLost_nothingIsForcedOnEitherFile() {
        val (_, items) = relaunchedAfterThePlaceWasTakenAndTheTempWasLost()
        assertEquals(2, items.size)
        assertOnlyRescanned("別人放的檔", itemOf(items, "乙.jpg"))
        assertOnlyRescanned("改名留著的原檔", itemOf(items, asideOriginal))
    }

    @Test
    fun placeTaken_andTheTempLost_theRecordIsClosed() {
        relaunchedAfterThePlaceWasTakenAndTheTempWasLost()
        assertTrue(records().isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun alreadySwappedIn_theTargetIsReadBeforeTheOldFileIsDeleted() {
        val f = photo()
        savingAOverB(f)
        killedBeforeDeletingTheOldFile(f)
        val oldName = oldFile().name
        val docs = DirDocs(card)
        relaunch(docs)
        assertEquals(setOf("乙.jpg"), card.list()!!.toSet())
        val read = docs.log.indexOf("讀 乙.jpg")
        val drop = docs.log.indexOf("刪 $oldName")
        assertTrue("先讀目標、才刪原檔：${docs.log}", read in 0 until drop)
        assertEquals("刪原檔之前沒有動過別的檔", drop, docs.log.indexOfFirst { !it.startsWith("讀 ") })
    }

    /** 新內容已經換上、舊檔還沒刪就被砍掉；重開 App 時目標剛好讀不到（證明不了它就是那次的新內容） */
    private fun relaunchedWhileTheSwappedInTargetCannotBeRead(): Pair<File, DirDocs> {
        val f = photo()
        savingAOverB(f)
        killedBeforeDeletingTheOldFile(f)
        val docs = DirDocs(card).apply { unreadable = { it == "乙.jpg" } }
        relaunch(docs)
        return f to docs
    }

    @Test
    fun alreadySwappedIn_butTheTargetCannotBeReadNow_theOldFileIsNotDeleted() {
        val (_, docs) = relaunchedWhileTheSwappedInTargetCannotBeRead()
        assertTrue("證明不了就不刪", docs.deleted.isEmpty())
        assertArrayEquals("換下來的原檔改成看得到的名字留著", old, File(card, asideOriginal).readBytes())
        assertEquals(setOf("乙.jpg", asideOriginal), card.list()!!.toSet())
    }

    @Test
    fun alreadySwappedIn_butTheTargetCannotBeReadNow_theOriginalIsNotLeftUnderAHiddenName() {
        // 不等下次：目標一直讀不到的話，原檔會一直藏在看不到的舊檔名上
        relaunchedWhileTheSwappedInTargetCannotBeRead()
        assertTrue(card.list()!!.none { it.endsWith(".azuold.tmp") })
        assertEquals(listOf(listOf<String?>(card.path, "乙.jpg", asideOriginal, null)), toldOriginal)
    }

    @Test
    fun alreadySwappedIn_butTheTargetCannotBeReadNow_theRecordStays_andTheTimeIsFixedNextTime() {
        val (f, _) = relaunchedWhileTheSwappedInTargetCannotBeRead()
        assertNotEquals("確認不了就不補時間", t0 + 1000L, f.lastModified())
        assertEquals("紀錄留著：之後還要補修改時間、拍攝時間", 1, records().size)
        val items = relaunch()
        assertArrayEquals(new, f.readBytes())
        assertEquals(t0 + 1000L, f.lastModified())
        assertEquals(valueA, items.single().plan.keep)
        assertTrue(records().isEmpty())
        assertArrayEquals("留著的原檔第二次也沒有被動", old, File(card, asideOriginal).readBytes())
    }

    @Test
    fun oldFile_thatCannotBeRenamed_staysWhereItIs_nothingIsSaid_andTheRecordStays() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        tmpFile().delete()
        f.writeBytes(theirs)
        val docs = DirDocs(card).apply { refuse = { it.endsWith(".azuold.tmp") } }
        relaunch(docs)
        assertArrayEquals("改不了名的原檔沒被刪", old, oldFile().readBytes())
        assertTrue(docs.deleted.isEmpty())
        assertTrue("沒改成就不能說改好了", toldOriginal.isEmpty())
        assertEquals(1, records().size)
    }

    // ================================================================ A-1：三個都在（原本的位置有了別的檔）

    @Test
    fun allThree_anEditThatCannotBeProven_isMarkedAsPossiblyIncomplete() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        tmpFile().writeBytes(damaged)
        f.writeBytes(theirs)
        relaunch()
        assertEquals(setOf("乙.jpg", asideOriginal, asideDamaged), card.list()!!.toSet())
        assertEquals(listOf(listOf<String?>(card.path, "乙.jpg", asideOriginal, asideDamaged)), toldOriginal)
    }

    @Test
    fun allThree_aProvenEdit_keepsThePlainName() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        f.writeBytes(theirs)
        relaunch()
        assertEquals(setOf("乙.jpg", asideOriginal, asideEdited), card.list()!!.toSet())
    }

    private val names = AzuDocSwap.Names(target = "a.jpg", tmp = ".a.jpg.1.azusave.tmp", old = ".a.jpg.1.azuold.tmp")

    /** 舊版留下的紀錄（四行，沒記新內容的雜湊）：目標在、舊檔在 */
    private fun relaunchedFromAnOldRecord_withTheTargetAndTheOldFileThere(): List<AzuDirectRecover.Item> {
        File(card, names.target).apply {
            writeBytes(new)
            setLastModified(t9)
        }
        File(card, names.old).apply {
            writeBytes(old)
            setLastModified(t0)
        }
        assertTrue(AzuSafeWrite.writeSafRecord(File(safDir(), "1a.txt"), card.path + "\n" + names.encode()))
        return relaunch()
    }

    @Test
    fun oldRecord_targetAndOldFileThere_theOldFileIsKept_notDeleted() {
        // 舊紀錄沒記新內容的雜湊：證明不了目標就是那次存的結果，換下來的原檔就不能刪
        relaunchedFromAnOldRecord_withTheTargetAndTheOldFileThere()
        assertArrayEquals(old, File(card, "a-原圖.jpg").readBytes())
        assertArrayEquals(new, File(card, "a.jpg").readBytes())
        assertEquals(setOf("a.jpg", "a-原圖.jpg"), card.list()!!.toSet())
        assertEquals(listOf(listOf<String?>(card.path, "a.jpg", "a-原圖.jpg", null)), toldOriginal)
    }

    // ================================================================ A-1（同一個函式順手擋的）：只剩暫存檔

    private val asideEdited = "乙-編輯後.jpg"

    /** 兩次改名中間被砍掉，之後換下來的原檔不見了（被別的程式當暫存檔清掉）：只剩暫存檔 */
    private fun relaunchedWithOnlyTheTempLeft(change: (File) -> Unit = {}): List<AzuDirectRecover.Item> {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        oldFile().delete()
        change(tmpFile())
        return relaunch()
    }

    @Test
    fun onlyTheTempLeft_whereAPhotoUsedToBe_isKeptUnderAVisibleName_notDeleted() {
        relaunchedWithOnlyTheTempLeft()
        assertEquals(setOf(asideEdited), card.list()!!.toSet())
        assertArrayEquals(new, File(card, asideEdited).readBytes())
    }

    @Test
    fun onlyTheTempLeft_whereAPhotoUsedToBe_theUserIsTold_thatTheOriginalIsGone() {
        relaunchedWithOnlyTheTempLeft()
        assertEquals(listOf(listOf<Any>(card.path, "乙.jpg", asideEdited, true)), toldEdited)
    }

    @Test
    fun onlyTheTempLeft_whereAPhotoUsedToBe_theKeptCopyIsRescanned() {
        val items = relaunchedWithOnlyTheTempLeft()
        assertOnlyRescanned("改名留著的那一份", itemOf(items, asideEdited))
    }

    @Test
    fun onlyTheTempLeft_whereAPhotoUsedToBe_theRecordIsClosed() {
        relaunchedWithOnlyTheTempLeft()
        assertTrue(records().isEmpty())
    }

    @Test
    fun onlyTheTempLeft_thatDoesNotMatchTheRecord_isMarkedAsPossiblyIncomplete() {
        relaunchedWithOnlyTheTempLeft { it.writeBytes(damaged) }
        assertEquals(setOf(asideDamaged), card.list()!!.toSet())
    }

    @Test
    fun onlyTheTempLeft_ofANewFile_isStillRemoved_andNothingIsSaid() {
        // 另存成新檔名（原本沒有這個檔）沒存完：照舊刪掉暫存檔
        val f = File(card, "新檔.jpg")
        killedAtRename(f, 1, newFileTime = t0)
        assertEquals("只有暫存檔", 1, card.list()!!.size)
        relaunch()
        assertTrue(card.list()!!.isEmpty())
        assertTrue(toldEdited.isEmpty())
        assertTrue(records().isEmpty())
    }

    // ================================================================ A-1：接線（要 Android 才跑得到的那幾行）

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private fun res(rel: String) = File(root, "res/$rel").readText().replace("\r\n", "\n")

    @Test
    fun app_recoversWithARealProof_andTellsTheUserAboutWhatWasKept() {
        val wrong = ArrayList<String>()
        fun pin(text: String, what: String, wanted: String) {
            if (!text.contains(wanted)) wrong.add(what)
        }
        val safe = code("azu/AzuSafeWrite.kt")
        val recoverIn = safe.substringAfter("    internal fun recoverSafIn(").substringBefore("    /** 資料夾裡這個檔現在的大小和雜湊")
        pin(recoverIn, "救回：認內容是真的去讀資料夾裡那個名字", "val proof = AzuDocSwap.Proof(meta) { name -> hashOfDoc(docs, name) }")
        pin(recoverIn, "救回：把認內容的交給 recover", "val did = AzuDocSwap.recover(\n                            docs, names, proof,")
        pin(recoverIn, "救回：改名留著的編輯結果要重新掃描", "kept = { edited, originalGone ->\n                                // 沒換上、改了名字留著的那次編輯結果：也要讓相簿看得到，並告訴使用者\n                                out.add(item(\"\$parentPath/\$edited\"))")
        pin(recoverIn, "救回：改名留著的編輯結果要告訴使用者", "editedAside(parentPath, names.target, edited, originalGone)")
        val recover = safe.substringAfter("    internal fun recoverSaf(").substringBefore("    internal fun recoverSafIn(")
        pin(recover, "開 App 那一層把通知接下去", "editedAside = editedAside, setAside = setAside,")
        val temp = code("azu/AzuTempFiles.kt")
        pin(temp, "開 App：兩種情況各說各的", "val text = if (originalGone) R.string.azu_direct_saf_edited_only else R.string.azu_direct_saf_edited_aside")
        pin(temp, "開 App：用一定看得到的通知說", "AzuNotice.postImportant(app.getString(text, target, edited, dir))")
        for (file in listOf("values/azu_strings.xml", "values-zh-rTW/azu_strings.xml")) {
            val xml = res(file)
            for (name in listOf("azu_direct_saf_edited_aside", "azu_direct_saf_edited_only", "azu_direct_saf_set_aside")) {
                val line = xml.lineSequence().firstOrNull { it.contains("name=\"$name\"") }
                if (line == null) wrong.add("$file 少了 $name")
                else if (listOf("%1\$s", "%2\$s", "%3\$s").any { !line.contains(it) }) wrong.add("$file 的 $name 少了檔名或資料夾")
            }
        }
        assertTrue("正式程式的接線少了：" + wrong.joinToString("、"), wrong.isEmpty())
    }
}
