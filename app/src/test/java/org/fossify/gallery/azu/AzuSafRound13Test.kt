package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.fossify.gallery.azu.AzuDocSwap.Seen
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * azu27 第十三輪（Codex 抽查第十二輪的 3 個 A）。
 *
 * - A5：舊版留下的「抄進原檔」紀錄，補抄入口也照三種狀態看暫存檔（看得到／確定不在／看不出來）。看不出來（記憶卡一時讀不到、
 *   大小量不到）什麼都不動，兩筆紀錄和暫存檔都留著；內容跟紀錄對不上的不刪，另存成「-編輯後-可能不完整」。
 * - A1：記憶卡交換救回時改名留著的那次編輯結果，證明得了就是那次確認過的完整新內容（在它現在的名字上重算雜湊），
 *   照那次登記的收尾：修改時間＝原本＋1 秒、拍攝時間照那次登記的。證明不了的照舊只重新掃描。
 * - A3：救回只有真的把檔改名放到目標的名字上（換上新內容、放回原檔）才重掃目標。三個檔都在、目標是別人放的，
 *   只改名留著原檔和編輯結果（或改名失敗什麼都沒動）的，目標一次都不重掃——連續開幾次 App 都一樣。
 *
 * 寫法照第十二輪：拿真的資料夾當記憶卡整段跑（[AzuSafeWrite.replaceInDocs]、[AzuSafeWrite.recoverSafIn]、
 * [AzuSafeWrite.cleanupLeftovers]）。每一項至少有一個在 ff5d89bc2 上會失敗的。
 */
class AzuSafRound13Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L // 2023-05-14 10:20:30
    private val t9 = t0 + 86_400_000L
    private lateinit var appFiles: File
    private lateinit var journalDir: File
    private lateinit var card: File

    private val old = "乙 原本的內容".toByteArray()
    private val new = "從甲另存過來的新內容，比較長一點".toByteArray()
    private val theirs = "someone else's".toByteArray()

    private val asideEdited = "乙-編輯後.jpg"
    private val asideDamaged = "乙-編輯後-可能不完整.jpg"
    private val asideOriginal = "乙-原圖.jpg"

    /** 被蓋掉那一張（乙）寫入前的拍攝時間、這次寫進去的內容（甲）該有的拍攝時間 */
    private val takenOfB = "v:1500000000000"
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

    // ================================================================================================ A5：舊版「抄」紀錄

    private val edit = ByteArray(9000) { (it * 13 + 5).toByte() }

    /**
     * 假的記憶卡：真的資料夾。拔掉（[eject]）＝整個搬到別的名字去：卡上的路徑全部看不到、列不出來，上一層列得出來、裡面卻沒有這張卡
     * （真的機器上 /storage 就是這樣）。[insert] 搬回來，檔案一個都沒少。「儲存空間掛著嗎」照真的機器回答（[mountedUnlessRoot]）
     */
    private inner class Sd {
        val dir = File(tmp.root, "sd").apply { mkdirs() }
        private val away = File(tmp.root, "sd-拔掉")
        val out: Boolean get() = !dir.exists() && away.exists()

        fun eject() = assertTrue(dir.renameTo(away))

        fun insert() = assertTrue(away.renameTo(dir))
    }

    /** 卡上的資料夾＝掛著；卡的上一層（等於 /storage 那一層）系統不認得是哪個儲存空間＝沒掛著 */
    private fun mountedUnlessRoot(f: File) = f.absolutePath != tmp.root.absolutePath

    private fun sha256(b: ByteArray) = AzuHash.sha256(b)

    /** 舊版留下的現場：抄進原檔抄到一半被砍掉——原檔只剩前 100 個位元組（修改時間落在那次抄寫期間），暫存檔是完整的那次編輯結果 */
    private class Copying(val photo: File, val left: File, val copyRecord: File, val tmpRecord: File)

    private fun copying(sd: Sd): Copying {
        val folder = File(sd.dir, "DCIM").apply { mkdirs() }
        val photo = File(folder, "IMG_K.jpg")
        val left = File(folder, ".IMG_K.jpg.1.azusave.tmp").apply { writeBytes(edit) }
        val began = System.currentTimeMillis() - 2 * 86_400_000L
        val copyRecord = File(appFiles, "azu_safe_write_copy/" + Integer.toHexString(left.absolutePath.hashCode()) + ".txt").apply {
            parentFile!!.mkdirs()
            writeText(AzuSafeWrite.CopyRecord(left, photo, "previous-run", edit.size.toLong(), sha256(edit), t0).encode())
            setLastModified(began)
        }
        photo.writeBytes(edit.copyOf(100))
        photo.setLastModified(began + 1000L)
        val tmpRecord = File(appFiles, "azu_safe_write/c1.txt").apply {
            parentFile!!.mkdirs()
            writeText(left.absolutePath)
            setLastModified(began)
        }
        return Copying(photo, left, copyRecord, tmpRecord)
    }

    private val told = ArrayList<String>()

    private fun cleanup() = AzuSafeWrite.cleanupLeftovers(verify = { true }, setAside = { told.add(it) })

    private val exportedDir by lazy { File(tmp.root, "Pictures/阿梓相簿救回") }

    /** 假的另存：抄到看得到的資料夾（真的另存怎麼建檔、讀回、公開見 AzuRescueCopyTest） */
    private fun useFakeExporter() {
        AzuSafeWrite.exporter = { request ->
            exportedDir.mkdirs()
            val dst = File(exportedDir, request.name)
            request.file.copyTo(dst)
            if (request.time > 0L) dst.setLastModified(request.time)
            AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
        }
    }

    /** 這一下是補抄那一段（[AzuSafeWrite] 的 recoverCopy）在問的嗎 */
    private fun askedByTheCopyStep() = Throwable().stackTrace.any { it.methodName.startsWith("recoverCopy") }

    /** 下次開 App 卡是好的：補抄完、修改時間＝原本＋1 秒、暫存檔和兩筆紀錄都收掉 */
    private fun assertTheNextLaunchFinishesTheCopy(c: Copying) {
        AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = { true })
        val fixed = cleanup()
        assertArrayEquals("補抄完", edit, c.photo.readBytes())
        assertEquals("修改時間＝原本的＋1 秒", t0 + 1000L, c.photo.lastModified())
        assertEquals(listOf(c.photo.absolutePath), fixed.map { it.path })
        assertFalse("暫存檔、兩筆紀錄都收掉", c.left.exists() || c.copyRecord.exists() || c.tmpRecord.exists())
        assertTrue(told.isEmpty())
    }

    @Test
    fun a5_tmpUnreadableWhenTheCopyStepLooks_readableAgainForTheCleanup_theEditIsNotDeleted() {
        // Codex 的情境：補抄時記憶卡一時讀不到（isFile 是 false）→ 原本先把「抄」紀錄刪掉；
        // 同一次開 App 輪到清理那一段時卡又讀得到 → 已經沒有紀錄護著，暫存檔被當成一般殘留刪掉
        val sd = Sd()
        val c = copying(sd)
        sd.eject()
        AzuSafeWrite.probe = AzuSafeWrite.Probe(
            isFile = { f ->
                if (sd.out && !askedByTheCopyStep()) sd.insert()
                f.isFile
            },
            mounted = ::mountedUnlessRoot,
        )
        assertTrue(cleanup().isEmpty())
        if (sd.out) sd.insert()
        assertTrue("那次編輯唯一完整的一份還在", c.left.isFile)
        assertArrayEquals(edit, c.left.readBytes())
        assertTrue("「抄」紀錄留著", c.copyRecord.isFile)
        assertTrue("記著暫存檔的那筆也留著", c.tmpRecord.isFile)
        assertArrayEquals("原檔沒碰", edit.copyOf(100), c.photo.readBytes())
        assertTrue(told.isEmpty())
        assertTheNextLaunchFinishesTheCopy(c)
    }

    @Test
    fun a5_cardOutForTheWholeLaunch_bothRecordsStay_andTheNextLaunchFinishesTheCopy() {
        val sd = Sd()
        val c = copying(sd)
        AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = ::mountedUnlessRoot)
        sd.eject()
        assertTrue(cleanup().isEmpty())
        sd.insert()
        assertTrue("「抄」紀錄留著", c.copyRecord.isFile)
        assertTrue("記著暫存檔的那筆也留著", c.tmpRecord.isFile)
        assertArrayEquals(edit, c.left.readBytes())
        assertTheNextLaunchFinishesTheCopy(c)
    }

    @Test
    fun a5_tmpSizeUnreadableForAMoment_nothingIsDeleted() {
        // Codex 的另一條：length() 讀不到時回 0，原本直接當成內容不符，暫存檔和紀錄一起刪。
        // JVM 的測試沒辦法讓一個在的檔 length() 回 0：這裡把暫存檔真的清空來代替，同時讓「打開來量大小」這一下讀不到
        // （真的機器上兩個是同一個原因），之後內容回來
        val sd = Sd()
        val c = copying(sd)
        c.left.writeBytes(ByteArray(0))
        // 另存接好：量錯成 0 的話會被當成內容不符、另存成「可能不完整」再刪掉暫存檔——這裡要求連另存都沒有
        useFakeExporter()
        AzuSafeWrite.probe = AzuSafeWrite.Probe(
            mounted = { true },
            size = { f -> if (f == c.left) null else java.io.RandomAccessFile(f, "r").use { it.length() } },
        )
        assertTrue(cleanup().isEmpty())
        assertTrue("暫存檔沒有被刪", c.left.isFile)
        assertTrue("「抄」紀錄留著", c.copyRecord.isFile)
        assertTrue("記著暫存檔的那筆也留著", c.tmpRecord.isFile)
        assertArrayEquals("原檔沒碰", edit.copyOf(100), c.photo.readBytes())
        assertTrue("沒有另存、什麼都沒說", told.isEmpty())
        assertTrue("沒有另存", exportedDir.list().isNullOrEmpty())
        c.left.writeBytes(edit)
        assertTheNextLaunchFinishesTheCopy(c)
    }

    @Test
    fun a5_tmpThatNoLongerMatches_isSavedOutAsPossiblyIncomplete_notDeleted() {
        // 暫存檔跟紀錄記的大小、雜湊對不上（被截短）：原本直接刪掉。原檔可能已經抄壞了，這一份是剩下最接近的——照現況另存
        val sd = Sd()
        val c = copying(sd)
        val damaged = edit.copyOf(5000)
        c.left.writeBytes(damaged)
        useFakeExporter()
        assertTrue(cleanup().isEmpty())
        val name = AzuRescueCopy.damagedName(AzuRescueCopy.editedName("IMG_K.jpg"))
        assertArrayEquals("照現況另存出去", damaged, File(exportedDir, name).readBytes())
        assertEquals("告訴使用者存成什麼", listOf(name), told)
        assertArrayEquals("不拿它蓋原檔", edit.copyOf(100), c.photo.readBytes())
        assertFalse("存好了才收掉暫存檔和兩筆紀錄", c.left.exists() || c.copyRecord.exists() || c.tmpRecord.exists())
    }

    @Test
    fun a5_tmpThatNoLongerMatches_andCannotBeSavedOut_everythingStays() {
        val sd = Sd()
        val c = copying(sd)
        val damaged = edit.copyOf(5000)
        c.left.writeBytes(damaged)
        var asked = 0
        AzuSafeWrite.exporter = {
            asked++
            null
        }
        assertTrue(cleanup().isEmpty())
        assertEquals(1, asked)
        assertArrayEquals("存不出去：暫存檔留著", damaged, c.left.readBytes())
        assertTrue("「抄」紀錄留著，下次再試", c.copyRecord.isFile)
        assertTrue(c.tmpRecord.isFile)
        assertArrayEquals(edit.copyOf(100), c.photo.readBytes())
        assertTrue(told.isEmpty())
    }

    @Test
    fun a5_stillWaitingToBeCopied_butTheTmpIsCertainlyGone_itsTmpRecordIsDropped() {
        // 「抄」紀錄還在（這個行程自己的，補抄那段不碰）、暫存檔確定不在：記著暫存檔的那筆沒有東西要護，照樣收掉。
        // 只有看不出來（讀不到）或暫存檔還在才留（見上面幾項）
        val sd = Sd()
        val c = copying(sd)
        c.copyRecord.writeText(AzuSafeWrite.CopyRecord(c.left, c.photo, AzuSafeWrite.processToken, edit.size.toLong(), sha256(edit), t0).encode())
        assertTrue(c.left.delete())
        assertTrue(cleanup().isEmpty())
        assertTrue("「抄」紀錄是這個行程的：補抄那段不碰", c.copyRecord.isFile)
        assertFalse("暫存檔確定不在：記著它的那筆收掉", c.tmpRecord.exists())
    }

    // ================================================================================================ 記憶卡交換（A1、A3）

    private class Killed : Error()

    /**
     * 拿真的資料夾當記憶卡（同第十二輪）。[killAtRename]：第幾次改名的時候整個程式被砍掉（那一次還沒改）；
     * [unreadable]：這個名字打不開；[refuse]：這個名字改不了名；[afterRename]：改名成功之後馬上發生的事（例如別的程式接著寫進去）
     */
    private class DirDocs(val dir: File) : AzuDocSwap.Docs {
        var killAtRename = -1
        var dead = false
        var renames = 0
        var unreadable: (String) -> Boolean = { false }
        var refuse: (String) -> Boolean = { false }
        var afterRename: (String, String) -> Unit = { _, _ -> }
        val deleted = ArrayList<String>()

        private fun alive() {
            if (dead) throw Killed()
        }

        override fun exists(name: String): Boolean = seen(name) == Seen.YES

        override fun seen(name: String): Seen {
            alive()
            return if (File(dir, name).isFile) Seen.YES else Seen.NO
        }

        override fun create(name: String): OutputStream? {
            alive()
            return if (File(dir, name).exists()) null else FileOutputStream(File(dir, name))
        }

        override fun open(name: String): InputStream? {
            alive()
            return if (unreadable(name)) null else File(dir, name).takeIf { it.isFile }?.inputStream()
        }

        override fun rename(from: String, to: String): Boolean {
            alive()
            if (!File(dir, from).isFile || File(dir, to).exists() || refuse(from)) return false
            renames++
            if (renames == killAtRename) {
                dead = true
                throw Killed()
            }
            return File(dir, from).renameTo(File(dir, to)).also { if (it) afterRename(from, to) }
        }

        override fun delete(name: String): Boolean {
            alive()
            return File(dir, name).delete().also { if (it) deleted.add(name) }
        }
    }

    private fun photo(name: String = "乙.jpg", bytes: ByteArray = old): File = File(card, name).apply {
        writeBytes(bytes)
        setLastModified(t0)
    }

    /** 把甲另存、蓋過記憶卡上的乙，第 [n] 次改名的時候被砍掉（那一次還沒改） */
    private fun killedAtRename(f: File, n: Int) {
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        try {
            AzuSafeWrite.replaceInDocs(DirDocs(card).apply { killAtRename = n }, f, verify = notEmpty, newFileTime = 0L, write = { it.write(new); true })
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
    }

    /** 存到一半、兩次改名中間被砍掉：原檔已經改成舊檔名、新內容還在暫存檔名 */
    private fun killedBetweenTheRenames(): File {
        val f = photo()
        killedAtRename(f, 2)
        assertFalse("原本的位置現在沒有檔", f.exists())
        assertEquals("暫存檔、舊檔名各一個", 2, card.list()!!.size)
        return f
    }

    /** 兩次改名中間被砍掉，之後別人在原本的位置放了別的檔：三個檔都在 */
    private fun threeFiles(): File {
        val f = killedBetweenTheRenames()
        f.writeBytes(theirs)
        f.setLastModified(t9)
        assertEquals(3, card.list()!!.size)
        return f
    }

    private fun safDir() = File(appFiles, "azu_safe_write_saf")

    private fun records(): List<File> = safDir().listFiles()?.toList() ?: emptyList()

    private fun tmpFile(): File = card.listFiles()!!.single { it.name.endsWith(".azusave.tmp") }

    private fun oldFile(): File = card.listFiles()!!.single { it.name.endsWith(".azuold.tmp") }

    private fun names() = card.list()!!.toSet()

    private val toldEdited = ArrayList<List<Any>>()
    private val toldOriginal = ArrayList<List<String?>>()

    /** 開一次 App（紀錄已經放超過 60 秒；上一個行程登記的拍攝時間都不在了） */
    private fun launch(docs: DirDocs = DirDocs(card)): List<AzuDirectRecover.Item> {
        records().forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        AzuTakenKeep.clearForTest()
        AzuDirectJournal.resetForTest(journalDir)
        return AzuSafeWrite.recoverSafIn(
            { if (File(it) == card) docs else null }, true,
            editedAside = { dir, target, edited, gone -> toldEdited.add(listOf(dir, target, edited, gone)) },
            setAside = { dir, target, original, edited -> toldOriginal.add(listOf(dir, target, original, edited)) },
        )
    }

    private fun refusing(suffix: String) = DirDocs(card).apply { refuse = { it.endsWith(suffix) } }

    private fun itemOf(items: List<AzuDirectRecover.Item>, name: String): AzuDirectRecover.Item = items.single { File(it.path).name == name }

    private fun namesOf(items: List<AzuDirectRecover.Item>) = items.map { File(it.path).name }

    /** 只重新掃描：不補時間、不登記、不比對 */
    private fun assertOnlyRescanned(what: String, item: AzuDirectRecover.Item) {
        assertEquals(what, 0L, item.time)
        assertNull(what, item.plan.keep)
        assertNull(what, item.plan.check)
        assertTrue(what, item.plan.scan)
    }

    /** 照那次登記的收尾：媒體庫的修改時間＝原本＋1 秒、拍攝時間照那次編輯登記的（甲的）登記並核對、要重掃、算確認過內容 */
    private fun assertDated(what: String, item: AzuDirectRecover.Item) {
        assertEquals(what, t0 + 1000L, item.time)
        assertEquals(what, valueA, item.plan.keep)
        assertEquals(what, valueA, item.plan.check)
        assertTrue(what, item.plan.scan)
        assertTrue(what, item.confirmed)
    }

    // ---------------------------------------------------------------- A1：救出的完整編輯檔保留日期

    @Test
    fun a1_killedBeforeTheSwapBegan_theCompleteEditKeptAside_keepsItsDates() {
        val f = photo()
        killedAtRename(f, 1)
        val items = launch()
        val kept = File(card, asideEdited)
        assertArrayEquals(new, kept.readBytes())
        assertEquals("修改時間＝原本的＋1 秒（不是寫暫存檔的那一刻）", t0 + 1000L, kept.lastModified())
        assertDated("改名留著的完整編輯結果", itemOf(items, asideEdited))
        assertEquals("原檔沒碰：不重掃", listOf(asideEdited), namesOf(items))
        assertEquals(t0, f.lastModified())
        assertArrayEquals(old, f.readBytes())
    }

    @Test
    fun a1_theEditsTakenWasUnknown_theCompleteEditIsSettledLikeASwappedInOne() {
        // 存檔時媒體庫的拍攝時間查不到（紀錄記「failed」）：改名留著、證明得了的那一份跟換上新內容那條一樣收尾——
        // 修改時間照補，拍攝時間登記成「沒有這一筆」（掃描後不寫任何值，也不讓掃描前那一筆被當成原本的值放回去），不比對
        val f = photo()
        AzuSafeWrite.takenProbe = { "failed" }
        try {
            AzuSafeWrite.replaceInDocs(DirDocs(card).apply { killAtRename = 1 }, f, verify = notEmpty, newFileTime = 0L, write = { it.write(new); true })
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
        val items = launch()
        val item = itemOf(items, asideEdited)
        assertEquals(t0 + 1000L, item.time)
        assertEquals(Taken.Absent, item.plan.keep)
        assertNull(item.plan.check)
        assertTrue(item.plan.scan)
        assertTrue(item.confirmed)
        assertEquals(t0 + 1000L, File(card, asideEdited).lastModified())
    }

    @Test
    fun a1_originalGone_theCompleteEditKeptAside_keepsItsDates() {
        killedBetweenTheRenames()
        assertTrue(oldFile().delete())
        val items = launch()
        assertEquals(setOf(asideEdited), names())
        assertEquals(t0 + 1000L, File(card, asideEdited).lastModified())
        assertDated("原檔不在了，改名留著的完整編輯結果", itemOf(items, asideEdited))
        assertEquals("原本的位置沒有檔、這次也沒放：不重掃", listOf(asideEdited), namesOf(items))
        assertEquals(listOf(listOf<Any>(card.path, "乙.jpg", asideEdited, true)), toldEdited)
        assertTrue(records().isEmpty())
    }

    @Test
    fun a1_placeTaken_theCompleteEditSetAside_keepsItsDates_theOriginalCopyKeepsTheOriginalsDates() {
        threeFiles()
        val items = launch()
        assertEquals(setOf("乙.jpg", asideOriginal, asideEdited), names())
        assertEquals(t0 + 1000L, File(card, asideEdited).lastModified())
        assertDated("改名留著的完整編輯結果", itemOf(items, asideEdited))
        // azu27 第十四輪（Codex 抽查第十三輪 A1）改嚴：原本這裡要求原檔「只重新掃描」——Android 8～10 的記憶卡上，
        // 沒有 EXIF 的原圖拍攝時間就變成照檔案算的。現在內容對得上紀錄記的原檔，就照原檔的值收尾：
        // 媒體庫的修改時間維持原本的（t0）、拍攝時間照乙原本的登記並核對（對不上、讀不到的見 AzuSafRound14Test 的 a1_*）
        val original = itemOf(items, asideOriginal)
        assertEquals("改名留著的原檔：修改時間維持原本的", t0, original.time)
        assertEquals(Taken.Value(1500000000000L), original.plan.keep)
        assertEquals(Taken.Value(1500000000000L), original.plan.check)
        assertTrue(original.plan.scan)
        assertTrue(original.confirmed)
        assertEquals(t0, File(card, asideOriginal).lastModified())
    }

    @Test
    fun a1_theEditCannotBeReadWhenItIsFinished_waits_andItsTimeIsLeftAlone_untilItCanBeProven() {
        // 改名之前證明得了，收尾的時候讀不到。原本：確認不了就只重新掃描（不帶值）。
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）改嚴：證明不了就不重掃、不改時間，延後；下次讀得到、核對過才照那次登記的收尾
        val f = photo()
        killedAtRename(f, 1)
        val wrote = tmpFile().lastModified()
        val items = launch(DirDocs(card).apply { unreadable = { it == asideEdited } })
        assertTrue(items.isEmpty())
        assertEquals("修改時間不動", wrote, File(card, asideEdited).lastModified())
        assertEquals("延後：紀錄留著", 1, records().size)
        val next = launch()
        assertEquals(listOf(asideEdited), namesOf(next))
        assertDated("下次核對過的編輯結果", itemOf(next, asideEdited))
        assertEquals(t0 + 1000L, File(card, asideEdited).lastModified())
        assertTrue(records().isEmpty())
    }

    @Test
    fun a1_anEditThatDoesNotMatch_isNotEvenRescanned_andItsTimeIsLeftAlone() {
        // 原本：對不上的只重新掃描（不帶值）。azu27 第十五輪（規則 (c)）改嚴：連重新掃描都不做
        val f = photo()
        killedAtRename(f, 1)
        tmpFile().writeBytes("壞掉的".toByteArray())
        val wrote = tmpFile().lastModified()
        val items = launch()
        assertTrue(items.isEmpty())
        assertTrue(File(card, asideDamaged).isFile)
        assertEquals(wrote, File(card, asideDamaged).lastModified())
    }

    // ---------------------------------------------------------------- A3：沒碰目標就不重掃目標

    @Test
    fun a3_placeTaken_theOtherFileInThePlace_isNotRescanned() {
        val f = threeFiles()
        val items = launch()
        assertFalse("救回沒碰原本位置上的檔：不重掃", items.any { File(it.path) == f })
        assertEquals(setOf(asideOriginal, asideEdited), namesOf(items).toSet())
        assertArrayEquals(theirs, f.readBytes())
        assertEquals(t9, f.lastModified())
    }

    @Test
    fun a3_placeTaken_theOriginalCannotBeRenamed_nothingIsRescanned_onAnyLaunch() {
        val f = threeFiles()
        repeat(3) { n ->
            val docs = refusing(".azuold.tmp")
            assertEquals("第 ${n + 1} 次開 App", emptyList<String>(), namesOf(launch(docs)))
            assertTrue(docs.deleted.isEmpty())
        }
        assertEquals("三個檔都還在", 3, card.list()!!.size)
        assertEquals("紀錄留著", 1, records().size)
        assertArrayEquals(theirs, f.readBytes())
        assertEquals(t9, f.lastModified())
        assertTrue(toldOriginal.isEmpty() && toldEdited.isEmpty())
    }

    @Test
    fun a3_placeTaken_theEditCannotBeRenamedAtFirst_theOtherFileIsNeverRescanned() {
        val f = threeFiles()
        val first = launch(refusing(".azusave.tmp"))
        assertEquals("第一次：只有改名留著的原檔", listOf(asideOriginal), namesOf(first))
        assertEquals(1, records().size)
        val second = launch()
        assertEquals("第二次：只有改名留著的編輯結果", listOf(asideEdited), namesOf(second))
        assertDated("完整的編輯結果", itemOf(second, asideEdited))
        assertTrue(records().isEmpty())
        assertTrue("再開一次沒有東西", launch().isEmpty())
        assertArrayEquals(theirs, f.readBytes())
        assertEquals(t9, f.lastModified())
    }

    /** 換上新內容、還沒刪舊檔就被砍掉，之後別人把原本的位置換成別的檔：目標（別人的）＋舊檔 */
    private fun anotherFileAndTheOldCopy(): File {
        val f = killedBetweenTheRenames()
        assertTrue(tmpFile().delete())
        f.writeBytes(theirs)
        f.setLastModified(t9)
        return f
    }

    @Test
    fun a3_anotherFileInThePlace_andTheOldCopy_onlyTheOldCopyIsRescanned() {
        val f = anotherFileAndTheOldCopy()
        val items = launch()
        assertEquals(listOf(asideOriginal), namesOf(items))
        assertArrayEquals(old, File(card, asideOriginal).readBytes())
        assertArrayEquals(theirs, f.readBytes())
        assertEquals(t9, f.lastModified())
    }

    @Test
    fun a3_anotherFileInThePlace_andTheOldCopyCannotBeRenamed_nothingIsRescanned_onAnyLaunch() {
        val f = anotherFileAndTheOldCopy()
        repeat(2) { n -> assertEquals("第 ${n + 1} 次開 App", emptyList<String>(), namesOf(launch(refusing(".azuold.tmp")))) }
        assertEquals(1, records().size)
        assertArrayEquals(theirs, f.readBytes())
        assertEquals(t9, f.lastModified())
    }

    @Test
    fun a3_putTheOriginalBack_theTargetIsStillSettledWithItsOwnDates() {
        // 有動到目標的照舊：暫存檔證明不了 → 原檔放回原位（改名到目標的名字上）→ 照原檔登記的收尾
        val f = killedBetweenTheRenames()
        tmpFile().writeBytes("壞掉的".toByteArray())
        val items = launch()
        assertArrayEquals(old, f.readBytes())
        val item = itemOf(items, "乙.jpg")
        assertEquals(t0, item.time)
        assertEquals(Taken.Value(1500000000000L), item.plan.check)
    }

    @Test
    fun a3_theNewContentSwappedIn_butChangedRightAfter_isNotRescanned_andTheOriginalIsKept() {
        // 換上新內容（動到目標了）之後馬上被別的程式改掉，認不出是哪一份。原本：有動到的照舊重新掃描一次（不帶值），換下來的原檔照刪。
        // azu27 第十五輪（Codex 抽查第十四輪 A1、A3，規則 (b)(c)）改嚴：換上之後讀回目標核對不上——原檔不刪；目標證明不了，不重掃。
        // 下次開 App 看到的是「別人的目標＋舊檔」：原檔改名留著、告訴使用者，目標不碰
        val f = killedBetweenTheRenames()
        val docs = DirDocs(card).apply { afterRename = { _, to -> if (to == "乙.jpg") File(card, to).writeBytes(theirs) } }
        val items = launch(docs)
        assertArrayEquals(theirs, f.readBytes())
        assertTrue(items.isEmpty())
        assertEquals("換下來的原檔沒刪", 2, card.list()!!.size)
        assertEquals(1, records().size)
        val next = launch()
        assertEquals(setOf("乙.jpg", asideOriginal), names())
        assertArrayEquals(old, File(card, asideOriginal).readBytes())
        assertArrayEquals(theirs, f.readBytes())
        assertEquals(listOf(asideOriginal), namesOf(next))
        assertTrue(records().isEmpty())
    }

    // ---------------------------------------------------------------- A3：AzuDocSwap.recover 只在改名到目標的名字上時說「動到目標了」

    private val swapNames = AzuDocSwap.Names("乙.jpg", ".乙.jpg.1.azusave.tmp", ".乙.jpg.1.azuold.tmp")

    /** 在一個新的資料夾擺 [files]（名字 → 內容），救回一次：回傳（回傳的字樣, 說了幾次「動到目標了」） */
    private fun recoverIn(files: Map<String, ByteArray>, refuse: (String) -> Boolean = { false }, beforeTime: Long = t0): Pair<String, Int> {
        val dir = tmp.newFolder()
        files.forEach { (n, b) -> File(dir, n).writeBytes(b) }
        val d = DirDocs(dir).apply { this.refuse = refuse }
        var touched = 0
        val proof = AzuDocSwap.Proof(AzuDocSwap.Meta(beforeTime, t0 + 1000L, "-", "-", new.size.toLong(), AzuHash.sha256(new))) { name ->
            d.open(name)?.use { it.readBytes() }?.let { AzuHash.Copied(it.size.toLong(), AzuHash.sha256(it)) }
        }
        val did = AzuDocSwap.recover(d, swapNames, proof, touched = { touched++ })
        return did to touched
    }

    @Test
    fun a3_recover_saysItTouchedTheTarget_onlyWhenItRenamedSomethingOntoIt() {
        val t = swapNames.target
        val n = swapNames.tmp
        val o = swapNames.old
        val never: (String) -> Boolean = { true }
        val cases: List<Triple<String, Pair<String, Int>, Int>> = listOf(
            Triple("換上新內容", recoverIn(mapOf(n to new, o to old)), 1),
            Triple("暫存檔證明不了：放回原檔", recoverIn(mapOf(n to theirs, o to old)), 1),
            Triple("只剩舊檔：放回原檔", recoverIn(mapOf(o to old)), 1),
            Triple("換上新內容改名失敗、放回原檔也失敗", recoverIn(mapOf(n to new, o to old), refuse = never), 0),
            Triple("換上新內容改名失敗、放回原檔成功", recoverIn(mapOf(n to new, o to old), refuse = { it == n }), 1),
            Triple("三個都在", recoverIn(mapOf(t to theirs, n to new, o to old)), 0),
            Triple("三個都在、原檔改名失敗", recoverIn(mapOf(t to theirs, n to new, o to old), refuse = never), 0),
            Triple("目標是新內容＋舊檔：刪舊檔", recoverIn(mapOf(t to new, o to old)), 0),
            Triple("目標是別人的＋舊檔：舊檔改名留著", recoverIn(mapOf(t to theirs, o to old)), 0),
            Triple("目標是別人的＋舊檔、改名失敗", recoverIn(mapOf(t to theirs, o to old), refuse = never), 0),
            // azu27 第十五輪（Codex 抽查第十四輪 A3）：原本刪暫存檔，現在改名留著（目標一律不碰）
            Triple("目標是新內容＋暫存檔：暫存檔改名留著", recoverIn(mapOf(t to new, n to new)), 0),
            Triple("目標是原檔＋暫存檔：暫存檔改名留著", recoverIn(mapOf(t to old, n to new)), 0),
            Triple("目標是原檔＋暫存檔、改名失敗", recoverIn(mapOf(t to old, n to new), refuse = never), 0),
            Triple("只剩暫存檔、原本有檔：改名留著", recoverIn(mapOf(n to new)), 0),
            // azu27 第十五輪（Codex 抽查第十四輪 B2，規則 (b)）改嚴：原本刪掉（沒動到目標）。現在暫存檔就是確認過的新內容、
            // 紀錄記著原本沒有這個檔：把另存做完——改名到目標的名字上，所以算動到目標
            Triple("只剩暫存檔、原本沒有檔：做完另存", recoverIn(mapOf(n to new), beforeTime = 0L), 1),
        )
        val wrong = cases.filter { (_, got, want) -> got.second != want }.map { (what, got, want) -> "$what（${got.first}）：說了 ${got.second} 次，應該 $want 次" }
        assertEquals(emptyList<String>(), wrong)
    }
}
