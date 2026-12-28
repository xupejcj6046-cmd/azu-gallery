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
 * A-4：救回只拿寫入鎖，而且全部紀錄做完、鎖都放掉之後才對媒體庫收尾（登記拍攝時間、重新掃描）。等的那段時間同一個路徑
 * 又被存進別張的話，舊的拍攝時間會登記到新的那一份上。現在一筆紀錄在那張照片的操作鎖裡做完、在鎖裡收尾；
 * 登記綁的是鎖裡看到的那一份（檔案身分、寫入次數、修改時間和大小），之後每次要用之前都再認一次。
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
    fun damagedTemp_theKeptCopyIsNotEvenRescanned() {
        // 原本（第十一輪）：改名留著的那一份只重新掃描（不帶值）。
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）改嚴：證明不了的連重新掃描都不做（Android 8～10 的記憶卡上
        // 重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）；只收放回去的原檔那一筆
        val (_, items) = relaunchedAfterTheTempWasDamaged()
        assertEquals(listOf("乙.jpg"), items.map { File(it.path).name })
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
        val docs = DirDocs(card).apply { unreadable = { it.endsWith(".azusave.tmp") } }
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (a)）改嚴：原本讀不到就當成證明不了，馬上把原檔放回、暫存檔標「可能不完整」改名留著。
        // 現在讀不到先延後（什麼都不動，紀錄留著）；連著延後到上限還是讀不到，才照證明不了處理（跟原本這一項釘的結果一樣）
        repeat(AzuDocSwap.MAX_TRIES) {
            assertTrue(relaunch(docs).isEmpty())
            assertFalse("延後：還沒動", f.exists())
            assertEquals(2, card.list()!!.size)
            assertEquals(1, records().size)
        }
        // 延後到上限這一次：原檔放回原位、內容核對得上紀錄記的原檔，照原檔的值收尾（跟暫存檔對不上時同一條路，
        // 見 damagedTemp_theOriginalIsSettledWithItsOwnTimeAndDate）。暫存檔改名時還讀不到，名字標「可能不完整」；
        // 改名之後讀得到、內容核對得上紀錄記的新內容（這個假記憶卡只有暫存檔名讀不到），才照新內容收尾——有內容證明才寫日期（規則 (c)）
        val last = relaunch(docs)
        assertEquals(setOf("乙.jpg", asideDamaged), last.map { File(it.path).name }.toSet())
        assertEquals(2, last.size)
        val item = itemOf(last, "乙.jpg")
        assertEquals("原檔的修改時間維持原本的", t0, item.time)
        assertEquals(valueB, item.plan.keep)
        assertEquals(valueB, item.plan.check)
        val kept = itemOf(last, asideDamaged)
        assertEquals("核對得上的編輯結果：原本的 + 1 秒", t0 + 1000L, kept.time)
        assertEquals(valueA, kept.plan.keep)
        assertEquals(valueA, kept.plan.check)
        assertArrayEquals(old, f.readBytes())
        assertArrayEquals("那次編輯的結果還在，檔名標成可能不完整", new, File(card, asideDamaged).readBytes())
        assertEquals(2, card.list()!!.size)
        assertTrue("延後到上限：照證明不了處理完，紀錄收掉", records().isEmpty())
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
    fun placeTaken_andTheTempLost_nothingIsForcedOnEitherFile_andTheOtherFileIsNotEvenRescanned() {
        // azu27 第十三輪（Codex 抽查第十二輪 A3）：原本要求別人放的檔「只重新掃描」。這次救回只把原檔改名留著，沒有把任何檔放到
        // 「乙.jpg」這個名字上——別人的檔完全沒碰，連重新掃描都不叫（記憶卡改不了檔案時間，重掃會照檔案重算它的日期）
        val (_, items) = relaunchedAfterThePlaceWasTakenAndTheTempWasLost()
        assertEquals(listOf(asideOriginal), items.map { File(it.path).name })
        // azu27 第十四輪（Codex 抽查第十三輪 A1）改嚴：原本要求改名留著的原檔只重新掃描。現在內容對得上紀錄記的原檔，
        // 照原檔的值收尾——修改時間維持原本的（t0）、拍攝時間照乙原本的登記並核對
        val original = itemOf(items, asideOriginal)
        assertEquals("改名留著的原檔", t0, original.time)
        assertEquals(Taken.Value(1500000000000L), original.plan.keep)
        assertEquals(Taken.Value(1500000000000L), original.plan.check)
        assertTrue(original.plan.scan)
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
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (a)）改嚴：原本這一次就把原檔改名留著（讀不到當成證明不了）。
        // 現在讀不到先延後：不刪、不改名、紀錄留著，下次再看（延後有上限，見下一項）
        val (f, docs) = relaunchedWhileTheSwappedInTargetCannotBeRead()
        assertTrue("證明不了就不刪", docs.deleted.isEmpty())
        assertArrayEquals("換下來的原檔還在", old, oldFile().readBytes())
        assertArrayEquals(new, f.readBytes())
        assertEquals(2, card.list()!!.size)
        assertEquals(1, records().size)
    }

    @Test
    fun alreadySwappedIn_butTheTargetCannotBeReadNow_theOriginalIsNotLeftUnderAHiddenName() {
        // 目標一直讀不到的話，原檔不能一直藏在看不到的舊檔名上。
        // azu27 第十五輪改嚴：原本第一次就改名留著；現在先延後，延後到上限（MAX_TRIES）還是讀不到才改名留著、紀錄收掉
        val (_, docs) = relaunchedWhileTheSwappedInTargetCannotBeRead()
        repeat(AzuDocSwap.MAX_TRIES - 1) { relaunch(docs) }
        assertTrue("還在延後", toldOriginal.isEmpty())
        relaunch(docs)
        assertTrue(card.list()!!.none { it.endsWith(".azuold.tmp") })
        assertArrayEquals("換下來的原檔改成看得到的名字留著", old, File(card, asideOriginal).readBytes())
        assertEquals(listOf(listOf<String?>(card.path, "乙.jpg", asideOriginal, null)), toldOriginal)
        assertTrue("證明不了就不刪", docs.deleted.isEmpty())
        assertTrue(records().isEmpty())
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
        // azu27 第十五輪改嚴：原本第一次就把原檔改名留著、第二次不動它。現在第一次延後，第二次讀回目標核對得上新內容，才刪換下來的原檔
        assertEquals(listOf("乙.jpg"), card.list()!!.toList())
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
        // azu27 第十五輪：紀錄檔名要對得上資料夾和暫存檔名（存檔時就是這樣算的；對不上的整筆不動）。原本手寫 1a.txt
        assertTrue(AzuSafeWrite.writeSafRecord(File(safDir(), AzuSafeWrite.safRecordName(card.path, names.tmp)), card.path + "\n" + names.encode()))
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
    fun onlyTheTempLeft_whereAPhotoUsedToBe_theKeptCopyIsSettledWithItsDates() {
        // azu27 第十三輪（Codex 抽查第十二輪 A1）：原本要求改名留著的那一份「只重新掃描、時間 0、不登記」——預期是錯的：
        // 它的內容對得上紀錄（檔名沒有「-可能不完整」），就是那次確認過的完整新內容，照那次登記的收尾：
        // 修改時間＝原本＋1 秒（檔案和媒體庫都是），拍攝時間照那次編輯登記的（甲的）登記並核對
        val items = relaunchedWithOnlyTheTempLeft()
        assertEquals(listOf(asideEdited), items.map { File(it.path).name })
        val item = itemOf(items, asideEdited)
        assertEquals(t0 + 1000L, item.time)
        assertEquals(valueA, item.plan.keep)
        assertEquals(valueA, item.plan.check)
        assertTrue(item.plan.scan)
        assertTrue(item.confirmed)
        assertEquals("檔案的修改時間也是原本的＋1 秒", t0 + 1000L, File(card, asideEdited).lastModified())
    }

    @Test
    fun onlyTheTempLeft_thatDoesNotMatchTheRecord_isNotEvenRescanned() {
        // 同一個現場、內容對不上（證明不了是那次的完整新內容）：原本只重新掃描，不帶時間、不登記。
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）改嚴：連重新掃描都不做；檔案時間也不動
        val items = relaunchedWithOnlyTheTempLeft { it.writeBytes(damaged) }
        assertTrue(items.isEmpty())
        assertNotEquals(t0 + 1000L, File(card, asideDamaged).lastModified())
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
    fun onlyTheTempLeft_ofANewFile_theConfirmedSaveIsFinished_andNothingIsSaid() {
        // 另存成新檔名（原本沒有這個檔）沒存完：原本照舊刪掉暫存檔。
        // azu27 第十五輪（Codex 抽查第十四輪 B2，規則 (b)）改嚴：只剩暫存檔一律不刪。這裡紀錄完好、暫存檔就是確認過的新內容
        // （被砍在唯一那次改名之前）：把另存做完（換上目標），不用另外告訴使用者
        val f = File(card, "新檔.jpg")
        killedAtRename(f, 1, newFileTime = t0)
        assertEquals("只有暫存檔", 1, card.list()!!.size)
        relaunch()
        assertEquals(listOf("新檔.jpg"), card.list()!!.toList())
        assertArrayEquals(new, f.readBytes())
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
        // azu27 第十四輪（Codex 抽查第十三輪 B）：多帶紀錄完不完整。azu27 第十五輪：寫法、縮排跟著換（紀錄讀不懂的走不到這裡）
        pin(recoverIn, "救回：認內容是真的去讀資料夾裡那個名字", "val proof = AzuDocSwap.Proof(meta, unsure = !record.intact) { name -> hashOfDoc(docs, name) }")
        pin(recoverIn, "救回：把認內容的交給 recover", "val did = AzuDocSwap.recover(\n                        docs, names, proof,")
        // azu27 第十三輪（Codex 抽查第十二輪 A1）：改名留著的那一份交給 keptEdit。
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）換成更嚴的：改名留著的名字記在救回計畫裡，收尾時在它現在的名字上讀回核對，
        // 證明得了才照那次登記的收尾，證明不了的不再重新掃描（行為見 AzuSafRound15Test）
        // azu27 第十九輪（Codex 抽查第十八輪 A1）換成更嚴的：核對包在 provenAt 裡（核對前後檔案身分一樣才算核對得上）
        pin(recoverIn, "救回：改名留著的編輯結果核對得上才收尾", "if (edited != null && !plan.doneEdited && there(edited) &&\n                            provenAt(\"\$parentPath/\$edited\") { sure(proof.of(edited)) }\n")
        pin(recoverIn, "救回：改名留著的編輯結果要告訴使用者", "kept = { edited, originalGone ->\n                            try {\n                                editedAside(parentPath, names.target, edited, originalGone)")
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

    // ================================================================ A-4：在這張照片的操作鎖裡救回、收尾

    /** 重開 App；[settle]：每一筆紀錄交出來收尾的那一刻（還在鎖裡）叫 */
    private fun relaunchSettling(
        docs: DirDocs = DirDocs(card),
        idOf: (String) -> AzuTakenKeep.FileId? = { null },
        settle: (List<AzuDirectRecover.Item>) -> Unit,
    ): List<AzuDirectRecover.Item> {
        records().forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        AzuTakenKeep.clearForTest()
        AzuDirectJournal.resetForTest(journalDir)
        return AzuSafeWrite.recoverSafIn({ if (File(it) == card) docs else null }, mayWrite = true, idOf = idOf, settle = settle)
    }

    private fun halfSwapped(name: String = "乙.jpg"): File {
        val f = photo(name)
        savingAOverB(f)
        killedAtRename(f, 2)
        return f
    }

    @Test
    fun settle_runsWhileTheOperationLockOfThatPhotoIsHeld() {
        val f = halfSwapped()
        val held = ArrayList<Boolean>()
        relaunchSettling { items -> held.add(AzuPhotoOp.holds(items.map { it.path })) }
        assertEquals(listOf(true), held)
        assertFalse("做完就放掉", AzuPhotoOp.holds(listOf(f.path)))
    }

    @Test
    fun settle_getsThePathsThatRecordTouched() {
        val f = halfSwapped()
        val got = ArrayList<List<AzuDirectRecover.Item>>()
        val all = relaunchSettling { got.add(it) }
        assertEquals(listOf(f), got.single().map { File(it.path) })
        assertEquals("回傳的清單就是交出去收尾的那幾筆", all, got.single())
    }

    @Test
    fun settle_doesNotGetTheRenamedFilesThatCannotBeProven() {
        // 原本：改名留著的那一份（可能不完整）也交出去重新掃描。
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）改嚴：證明不了的不交出去（不重掃）；放回去的原檔證明得了，照樣交
        val f = halfSwapped()
        tmpFile().writeBytes(damaged)
        val got = ArrayList<List<AzuDirectRecover.Item>>()
        relaunchSettling { got.add(it) }
        assertEquals(setOf(f.name), got.single().map { File(it.path).name }.toSet())
        assertTrue(File(card, asideDamaged).isFile)
    }

    @Test
    fun settle_isNotCalled_whenTheRecoveryTouchedNothing() {
        halfSwapped()
        val got = ArrayList<List<AzuDirectRecover.Item>>()
        relaunchSettling(DirDocs(card).apply { unseen = { it == "乙.jpg" } }) { got.add(it) }
        assertTrue(got.isEmpty())
    }

    @Test
    fun settle_waits_whenTheContentCannotBeConfirmedYet() {
        // 換上了但讀不到（紀錄留著下次再看）：原本這一次動過的路徑照樣要在鎖裡交出去重新掃描。
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）改嚴：證明不了就不交出去（不重掃），等下次讀得到、核對過再收尾
        val f = halfSwapped()
        val got = ArrayList<List<AzuDirectRecover.Item>>()
        relaunchSettling(DirDocs(card).apply { unreadable = { it == "乙.jpg" } }) { got.add(it) }
        assertTrue(got.isEmpty())
        assertEquals(1, records().size)
        relaunchSettling { got.add(it) }
        assertEquals(listOf(f), got.single().map { File(it.path) })
        assertTrue(records().isEmpty())
    }

    @Test
    fun settle_thatFails_doesNotStopTheRecovery_andIsDoneAgainNextTime() {
        val f = halfSwapped()
        relaunchSettling { throw IllegalStateException("媒體庫查不到") }
        assertArrayEquals(new, f.readBytes())
        // azu27 第十四輪（Codex 抽查第十三輪 B）改嚴：原本要求收尾出錯照樣收紀錄——修改時間和拍攝時間就再也沒有人補。
        // 現在收尾做完才收：紀錄留著，下次開 App 照內容認出新內容、再收尾一次，成功了才收
        assertEquals("收尾沒做完：紀錄留著", 1, records().size)
        val got = ArrayList<List<AzuDirectRecover.Item>>()
        relaunchSettling { got.add(it) }
        assertEquals(listOf(f), got.single().map { File(it.path) })
        assertEquals("下次照新內容收尾", t0 + 1000L, got.single().single().time)
        assertArrayEquals(new, f.readBytes())
        assertTrue(records().isEmpty())
    }

    @Test
    fun eachRecord_isSettledBeforeTheNextOneIsTouched() {
        halfSwapped("乙.jpg")
        halfSwapped("丙.jpg")
        assertEquals("兩張都停在換到一半", 4, card.list()!!.size)
        val hiddenLeft = ArrayList<Int>()
        relaunchSettling { hiddenLeft.add(card.list()!!.count { it.endsWith(".tmp") }) }
        assertEquals("第一張收尾的時候，第二張還沒開始修", listOf(2, 0), hiddenLeft)
    }

    @Test
    fun eachRecord_settlesOnlyItsOwnPaths() {
        // 每一筆在自己那張照片的鎖裡收尾：交出去的只能是這一筆動到的路徑（別筆的鎖這時候沒拿著）
        val b = halfSwapped("乙.jpg")
        val c = halfSwapped("丙.jpg")
        val got = ArrayList<List<File>>()
        relaunchSettling { items -> got.add(items.map { File(it.path) }) }
        assertEquals(setOf(listOf(b), listOf(c)), got.toSet())
        assertEquals(2, got.size)
    }

    /** 收尾的時候另一個執行緒做 [other]；回傳兩件事發生的順序 */
    private fun orderWhenSomethingElseStartsDuringSettle(other: (File) -> Unit): List<String> {
        val f = halfSwapped()
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        var thread: Thread? = null
        relaunchSettling {
            thread = Thread {
                other(f)
                order.add("另一次操作")
            }.apply { start() }
            thread!!.join(300)
            order.add("收尾")
        }
        thread!!.join(5000)
        return order.toList()
    }

    @Test
    fun anotherOperationOnTheSamePhoto_cannotStartUntilTheRecoveryHasSettled() {
        // 例如使用者這時候又編輯、旋轉了同一張：要等救回收尾完
        assertEquals(listOf("收尾", "另一次操作"), orderWhenSomethingElseStartsDuringSettle { f -> AzuPhotoOp.run(f.path) { } })
    }

    @Test
    fun anotherWriteToTheSamePhoto_cannotStartUntilTheRecoveryHasSettled() {
        // 寫入鎖也還拿著（restamp 會拿同一把寫入鎖）
        val stamp = AzuSafeWrite.Stamp().apply {
            time = 1L
            key = "x"
        }
        assertEquals(listOf("收尾", "另一次操作"), orderWhenSomethingElseStartsDuringSettle { f -> AzuSafeWrite.restamp(f.path, stamp) { } })
    }

    @Test
    fun items_carryTheFileIdentitySeenInsideTheLock() {
        val f = halfSwapped()
        val given = HashMap<String, AzuTakenKeep.FileId>()
        var heldWhenAsked = false
        val items = relaunchSettling(idOf = { p ->
            heldWhenAsked = AzuPhotoOp.holds(listOf(p))
            // azu27 第十九輪（Codex 抽查第十八輪 A1）：身分現在在核對內容之前、之後各問一次，兩次一樣才收尾
            // （不一樣＝核對期間檔案被換掉，見 AzuSafRound19Test）。原本這個假的每問一次就給一個新的身分，等於每次都說「檔案換了」：
            // 改成同一個路徑給同一個身分
            given.getOrPut(p) { AzuTakenKeep.FileId(7L, given.size + 1L, File(p).length()) }
        }) { }
        val item = items.single()
        assertEquals(given[item.path], item.id)
        assertEquals("量的時候新內容已經換上了", new.size.toLong(), item.id!!.size)
        assertTrue("是在鎖裡量的", heldWhenAsked)
        assertEquals(f, File(item.path))
    }

    @Test
    fun items_carryTheWriteCountSeenInsideTheLock_soALaterSaveShows() {
        val f = halfSwapped()
        val item = relaunchSettling { }.single()
        assertEquals(AzuSafeWrite.writeGen(f.path), item.gen)
        assertEquals(AzuSafeWrite.Result.OK, save(DirDocs(card), f, "第三份".toByteArray()))
        assertNotEquals("之後又存了一次：寫入次數變了", item.gen, AzuSafeWrite.writeGen(f.path))
    }

    // ================================================================ A-4：還是不是救回當下那一份（stillRecovered）

    private val idA = AzuTakenKeep.FileId(7L, 100L, 5000L)
    private val idB = AzuTakenKeep.FileId(7L, 200L, 5000L)
    private val seenThen = AzuDirectRecover.Seen(t0 + 1000L, 5000L)

    private fun recovered(
        id: AzuTakenKeep.FileId? = idA,
        seen: AzuDirectRecover.Seen = seenThen,
        keep: Taken? = valueA,
        path: String = "/sdcard/DCIM/azu27g_a4.jpg",
    ) = AzuDirectRecover.Item(path, t0 + 1000L, AzuDirectRecover.Plan(keep, true, keep), seen, true, 5L, id)

    @Test
    fun stillRecovered_nothingChanged_isTheSameFile() {
        assertTrue(AzuDirectRecover.stillRecovered(recovered(), AzuDirectRecover.Seen(t0 + 1000L, 5000L), 5L, idA))
    }

    @Test
    fun stillRecovered_theAppWroteItAgain_isNot_evenWithTheSameSizeAndTime() {
        assertFalse(AzuDirectRecover.stillRecovered(recovered(), AzuDirectRecover.Seen(t0 + 1000L, 5000L), 6L, idA))
    }

    @Test
    fun stillRecovered_aDifferentModifiedTime_isNot() {
        assertFalse(AzuDirectRecover.stillRecovered(recovered(), AzuDirectRecover.Seen(t0 + 2000L, 5000L), 5L, idA))
    }

    @Test
    fun stillRecovered_aDifferentSize_isNot() {
        assertFalse(AzuDirectRecover.stillRecovered(recovered(), AzuDirectRecover.Seen(t0 + 1000L, 4999L), 5L, idA))
    }

    @Test
    fun stillRecovered_aFileThatWasNotThereAtRecovery_isNeverTheSame() {
        val gone = AzuDirectRecover.Seen(0L, -1L)
        assertFalse(AzuDirectRecover.stillRecovered(recovered(seen = gone), gone, 5L, idA))
    }

    @Test
    fun stillRecovered_anotherFileAtTheSamePath_isNot_evenWithTheSameSizeAndTime() {
        assertFalse(AzuDirectRecover.stillRecovered(recovered(), AzuDirectRecover.Seen(t0 + 1000L, 5000L), 5L, idB))
    }

    @Test
    fun stillRecovered_anIdentityThatCannotBeReadNow_isNot() {
        assertFalse(AzuDirectRecover.stillRecovered(recovered(), AzuDirectRecover.Seen(t0 + 1000L, 5000L), 5L, null))
    }

    @Test
    fun stillRecovered_withoutAnIdentityAtRecovery_goesByTheRest() {
        assertTrue(AzuDirectRecover.stillRecovered(recovered(id = null), AzuDirectRecover.Seen(t0 + 1000L, 5000L), 5L, idB))
        assertFalse(AzuDirectRecover.stillRecovered(recovered(id = null), AzuDirectRecover.Seen(t0 + 1000L, 5000L), 6L, idB))
    }

    // ================================================================ A-4：登記綁的是鎖裡看到的那一份（registerForScan）

    private val nowMs get() = System.currentTimeMillis()

    @Test
    fun registerForScan_theDateIsUsable_forTheFileSeenInTheLock() {
        val item = recovered()
        AzuDirectRecover.registerForScan(listOf(item)) { { true } }
        assertEquals(true to valueA, AzuTakenKeep.peekForTest(item.path, nowMs, idA))
    }

    @Test
    fun registerForScan_theDateIsNotUsable_forAnotherFileAtThatPath() {
        // 登記綁的是救回當下的身分；單元測試裡「登記那一刻去看檔案」拿不到身分，原本的寫法就會變成不比身分
        val item = recovered()
        AzuDirectRecover.registerForScan(listOf(item)) { { true } }
        assertEquals(false to null, AzuTakenKeep.peekForTest(item.path, nowMs, idB))
    }

    @Test
    fun registerForScan_theDateIsDropped_onceTheFileIsNoLongerTheRecoveredOne() {
        val item = recovered()
        var same = true
        AzuDirectRecover.registerForScan(listOf(item)) { { same } }
        same = false
        assertEquals(false to null, AzuTakenKeep.peekForTest(item.path, nowMs, idA))
        assertNull(AzuTakenKeep.entryForTest(item.path))
    }

    @Test
    fun registerForScan_asksTheConditionOfThatItem() {
        val a = recovered(path = "/sdcard/DCIM/azu27g_a4_1.jpg")
        val b = recovered(path = "/sdcard/DCIM/azu27g_a4_2.jpg")
        AzuDirectRecover.registerForScan(listOf(a, b)) { item -> { item === a } }
        assertEquals(true to valueA, AzuTakenKeep.peekForTest(a.path, nowMs, idA))
        assertEquals(false to null, AzuTakenKeep.peekForTest(b.path, nowMs, idA))
    }

    @Test
    fun registerForScan_registersNothing_whenThePlanKeepsNothing() {
        val item = recovered(keep = null)
        AzuDirectRecover.registerForScan(listOf(item)) { { true } }
        assertNull(AzuTakenKeep.entryForTest(item.path))
    }

    // ================================================================ A-4：接線

    @Test
    fun app_settlesEachRecordInsideTheLocks_andRegistersWhatWasSeenThere() {
        val wrong = ArrayList<String>()
        fun pin(text: String, what: String, wanted: String) {
            if (!text.contains(wanted)) wrong.add(what)
        }
        val safe = code("azu/AzuSafeWrite.kt")
        val recoverIn = safe.substringAfter("    internal fun recoverSafIn(").substringBefore("    /** 資料夾裡這個檔現在的大小和雜湊")
        // azu27 第十九輪（Codex 抽查第十八輪 A1）換成更嚴的：身分是鎖裡、核對內容之前看到的（provenAt 記下來交給 item），
        // 核對完再看一次要一樣；不再是建收尾項目時才去看
        pin(recoverIn, "救回：每一筆記下鎖裡看到的寫入次數和檔案身分", "            writeGen(path), id,\n        )")
        pin(recoverIn, "救回：身分在核對內容之前先記、核對完再比", "                        val before = idOf(at)\n                        if (match() != AzuDocSwap.Match.YES) return false\n                        if (idOf(at) != before) {")
        assertTrue("provenAt 寫在這張照片的鎖裡", recoverIn.indexOf("locked(path) one@{") in 0 until recoverIn.indexOf("fun provenAt(at: String"))
        // azu27 第十五輪換寫法：收尾、收紀錄、延後都寫在鎖裡那一段（locked 只剩「操作鎖在外、寫入鎖在裡」），四根釘子跟著換，
        // 另外要求順序：鎖 → 這一筆的路徑交給收尾 → 收尾沒出錯（而且沒有延後）才收紀錄
        pin(
            recoverIn, "救回：操作鎖在外、寫入鎖在裡",
            "fun locked(path: String, block: () -> Unit) = AzuPhotoOp.run(path) {\n            synchronized(lockFor(path)) { block() }\n",
        )
        pin(
            recoverIn, "救回：放掉鎖之前把這一筆動到的路徑交給收尾",
            "                    val mine = out.subList(from, out.size).toList()\n",
        )
        pin(recoverIn, "救回：一筆紀錄整段在鎖裡", "                locked(path) one@{\n")
        // azu27 第十四輪（Codex 抽查第十三輪 B）：收尾做完（沒出錯）才收紀錄，收紀錄在鎖裡
        pin(
            recoverIn, "救回：收尾之後才收紀錄",
            "                    val settled = mine.isEmpty() || try {\n                        settle(mine)\n                        true\n                    } catch (_: Exception) {\n                        false\n                    }\n",
        )
        run {
            val lock = recoverIn.indexOf("                locked(path) one@{\n")
            val mine = recoverIn.indexOf("                    val mine = out.subList(from, out.size).toList()\n")
            val drop = recoverIn.indexOf("if (AzuDocSwap.settled(docs, names) && (!deferred || final)) {\n                        entry.delete()")
            if (!(lock in 0 until mine && mine < drop)) wrong.add("救回：鎖、收尾、收紀錄的順序不對")
        }
        if (recoverIn.contains("return@forEach\n                        }") || recoverIn.contains("warn = true)\n                            return@forEach")) {
            wrong.add("救回：鎖裡面不能直接跳到下一筆（收尾會被跳過）")
        }
        val recover = safe.substringAfter("    internal fun recoverSaf(").substringBefore("    internal fun recoverSafIn(")
        pin(recover, "開 App 那一層：收尾沒有預設值", "        settle: (List<AzuDirectRecover.Item>) -> Unit,\n")
        pin(recover, "開 App 那一層：把收尾接下去", "settle = settle, editedAside = editedAside, setAside = setAside,")
        val temp = code("azu/AzuTempFiles.kt")
        // azu27 第十五輪（Codex 抽查第十四輪 B1）換成更嚴的：收尾沒做完要讓救回知道（丟例外）
        pin(temp, "開 App：收尾交給跟直接寫救回同一段", "settle = { items -> check(AzuDirectRecover.settleItems(app, items)) { \"收尾沒做完\" } },")
        if (temp.contains("AzuDirectRecover.settleItems(app, fixed)")) wrong.add("開 App：還在全部做完之後才收尾")
        val rec = code("azu/AzuDirectRecover.kt")
        // azu27 第十五輪：收尾回報有沒有做完，開頭跟著換
        val settle = rec.substringAfter("    internal fun settleItems(app: Context, all: List<Item>): Boolean {").substringBefore("    fun recover(")
        pin(
            settle, "收尾：認的是檔案的樣子、寫入次數、身分",
            "val still: (Item) -> Boolean = {\n                stillRecovered(it, seenOf(File(it.path)), AzuSafeWrite.writeGen(it.path), AzuTakenKeep.fileId(it.path))\n            }",
        )
        pin(settle, "收尾：登記時綁身分、附條件", "registerForScan(scans) { item -> { still(item) } }")
        pin(settle, "收尾：掃完先認還是不是那一份", "val item = byPath[path]?.takeIf(still)")
        pin(settle, "收尾：不重掃的直接寫也要認", "!AzuTakenKeep.write(app, item.path, action, expectId = item.id, still = { still(item) })")
        if (settle.contains("AzuTakenKeep.keepCommitted(")) wrong.add("收尾：還在自己登記（沒綁鎖裡看到的身分）")
        pin(
            rec, "登記：身分用救回當下的、附上條件",
            "scans.forEach { item -> item.plan.keep?.let { AzuTakenKeep.keepCommitted(item.path, it, id = item.id, still = stillOf(item)) } }",
        )
        pin(
            rec, "直接寫的救回：每一筆也記鎖裡看到的寫入次數和身分",
            "                        it, times[s.entry.op] ?: 0L, planFor(s, mayWrite), seenOf(File(it)), s.taken != AzuDirectJournal.NO_TAKEN,\n" +
                "                        AzuSafeWrite.writeGen(it), AzuTakenKeep.fileId(it),\n",
        )
        assertTrue("正式程式的接線少了：" + wrong.joinToString("、"), wrong.isEmpty())
    }

    // ================================================================ azu27 第十一輪（Codex 抽查 B (ii)）：大小和雜湊取自同一次內容讀取

    @Test
    fun cardSave_settlesTheLastPendingTime_evenWhenTheFolderReportsAStaleSize() {
        // 有些 Android 8.0 的記憶卡：用資料夾授權改寫過的檔，照路徑問到的大小還是舊的（內容是新的）。
        // 上一次存檔修改時間沒改成、留了紀錄；這次存檔之前要先補上——原本先拿資料夾回報的大小跟紀錄比，對不上就把紀錄作廢
        val f = photo()
        val docs = DirDocs(card)
        // 第一次：修改時間改不上去，留「只差修改時間」的紀錄（該是 t0 + 1 秒）
        val stuck = object : File(f.path) {
            override fun setLastModified(time: Long): Boolean = false
            override fun length(): Long = 3L
        }
        assertEquals(AzuSafeWrite.Result.OK, save(docs, stuck))
        val rec = AzuDirectJournal.all().single()
        assertEquals(t0 + 1000L, rec.wantTime)
        assertEquals("記的大小是讀內容讀到的，不是資料夾回報的", new.size.toLong(), rec.wantSize)
        // 第二次：資料夾回報的大小還是舊的（跟紀錄不一樣），內容沒變。這次時間改得上去
        val stale = object : File(f.path) {
            override fun length(): Long = 3L
        }
        val s = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replaceInDocs(docs, stale, verify = notEmpty, stamp = s, write = write(theirs)))
        assertEquals("先補上次的（t0 + 1 秒），這次是 t0 + 2 秒", t0 + 2000L, s.time)
        assertEquals(t0 + 2000L, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    // ================================================================ azu27 第十二輪（Codex 抽查 A2、A3）：留「只差修改時間」的紀錄時
    // 只記修改時間的事。第十一輪這兩項釘的是「連這份內容在媒體庫該有的拍攝時間一起記」（開 App 時拿去補回媒體庫用）；
    // 自動補回整段拿掉了（見 AzuMediaRescanTest），改釘相反的：記憶卡存檔、記憶卡交換救回留下的那一筆都不再帶那個值，
    // 寫出去只有以前就有的 19 行。換掉的理由：原本的斷言要的正是這輪判定有問題的行為

    /** 這筆紀錄除了修改時間的事什麼都沒多記 */
    private fun assertOnlyAboutTheTime(rec: AzuDirectJournal.Entry) {
        assertNull(rec.mediaNote)
        assertNull(rec.editedTaken)
        assertEquals("只有以前就有的 19 行", 19, rec.encode().split("\n").size)
    }

    @Test
    fun cardSave_whoseTimeCannotBeSet_recordsOnlyTheTime() {
        // 把甲另存、蓋過記憶卡上的乙；記憶卡上檔案時間改不上去
        val f = photo()
        savingAOverB(f)
        val stuck = object : File(f.path) {
            override fun setLastModified(time: Long): Boolean = false
        }
        assertEquals(AzuSafeWrite.Result.OK, save(DirDocs(card), stuck))
        val rec = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, rec.phase)
        assertEquals(t0 + 1000L, rec.wantTime)
        assertOnlyAboutTheTime(rec)
    }

    @Test
    fun cardSwapFinishedOnRelaunch_whoseTimeCannotBeSet_recordsOnlyTheTime() {
        // 換到一半被砍掉，下次開 App 換完；修改時間還是改不上去
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        records().forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        AzuTakenKeep.clearForTest()
        AzuDirectJournal.resetForTest(journalDir)
        val docs = DirDocs(card)
        AzuSafeWrite.recoverSafIn(
            { if (File(it) == card) docs else null }, mayWrite = true,
            fileOf = { path ->
                object : File(path) {
                    override fun setLastModified(time: Long): Boolean = false
                }
            },
        )
        assertArrayEquals(new, f.readBytes())
        val rec = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, rec.phase)
        assertEquals(t0 + 1000L, rec.wantTime)
        assertOnlyAboutTheTime(rec)
    }

    // ================================================================ 第十五輪：上次救回之後，別人在原本的位置放了一模一樣的新內容
    // 窮舉測試只在第一次開 App 之前放別人的檔；這兩項是「救回做到一半（記了計畫、延後），下次開 App 之前才有人放」的情況。
    // 釘的是「之前記下的判斷」（目標不是這次換上的、那次編輯的結果已經改名留著）在下次開 App 時一定要用上（規則：先寫進紀錄再動檔）

    @Test
    fun placeTakenBySameBytes_originalCouldNotBeMoved_thenTheTempIsCleanedAway_theOriginalIsStillNeverDeleted() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        // 別人在空著的原位置放了一份跟那次新內容一模一樣的檔（日期不同）
        f.writeBytes(new)
        f.setLastModified(t9)
        val oldName = oldFile().name
        // 第一次開 App：三個都在，記下「目標不是這次換上的」；原檔改名被拒，什麼都沒動
        assertTrue(relaunch(DirDocs(card).apply { refuse = { it.endsWith(".azuold.tmp") } }).isEmpty())
        assertArrayEquals(old, File(card, oldName).readBytes())
        assertEquals(1, records().size)
        // 之後暫存檔被別的程式清掉了：下次開 App 只看到目標和舊檔
        tmpFile().delete()
        val docs = DirDocs(card)
        val items = relaunch(docs)
        assertFalse("舊檔名上的原檔是唯一的一份，不能當成換下來的舊檔刪掉", docs.deleted.contains(oldName))
        assertArrayEquals("原檔改名留著", old, File(card, asideOriginal).readBytes())
        assertArrayEquals("別人的檔沒動", new, f.readBytes())
        assertEquals("別人的檔沒動", t9, f.lastModified())
        assertTrue("別人的檔不收尾", items.none { File(it.path).name == "乙.jpg" })
        assertEquals(setOf("乙.jpg", asideOriginal), card.list()!!.toSet())
    }

    @Test
    fun keptEditThatCouldNotBeReadYet_thenSomeoneLeavesSameBytesAtTheEmptyPlace_thatFileIsNeverTouched() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        oldFile().delete()
        // 第一次開 App：只剩暫存檔、原本有檔 → 改名「-編輯後」留著；改名之後這次讀不到，收尾延後、紀錄留著
        assertTrue(relaunch(DirDocs(card).apply { unreadable = { it == asideEdited } }).isEmpty())
        assertArrayEquals(new, File(card, asideEdited).readBytes())
        assertEquals(1, records().size)
        // 之後有人在空著的原位置放了一份跟那次新內容一模一樣的檔
        f.writeBytes(new)
        f.setLastModified(t9)
        val items = relaunch()
        assertEquals("別人的檔的修改時間沒動", t9, f.lastModified())
        assertTrue("別人的檔不收尾（那次編輯的結果已經改名留著，目標不會是換上的新內容）", items.none { File(it.path).name == "乙.jpg" })
        val kept = itemOf(items, asideEdited)
        assertEquals("改名留著的編輯結果這次讀得到：照新內容收尾", t0 + 1000L, kept.time)
        assertEquals(valueA, kept.plan.keep)
        assertTrue("收尾做完，紀錄收掉", records().isEmpty())
    }
}
