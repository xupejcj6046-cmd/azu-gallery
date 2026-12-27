package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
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
 * azu27 第十四輪（Codex 抽查第十三輪的 3 個 A、2 個 B）。
 *
 * - A5：舊版「抄進原檔」紀錄本身壞掉（解不開、目標檔名壞掉、記的暫存檔對不上紀錄自己的檔名）：紀錄不刪，繼續護著暫存檔；
 *   照暫存檔紀錄記的位置把暫存檔另存成「-編輯後-可能不完整」，存好才清。
 * - A3：三個檔都在的時候，目標的內容就算跟新內容一模一樣，也不是這次換上的——不改它的時間、不登記、不重掃，每次開 App 都一樣。
 * - A1：改名救出的「-原圖」，內容跟紀錄記的原檔對得上，就照原檔的值收尾（拍攝時間照原本的、修改時間維持原值）。
 * - B2：紀錄有完整性檢查；對不上、或 newTime 不是 beforeTime＋1 秒的，日期一律不信，只剩暫存檔也不刪。
 * - B1：交換紀錄收尾（settle）完才刪。
 *
 * 寫法照第十三輪：拿真的資料夾當記憶卡整段跑。除了標「對照組」的，每一項在 64a4364b1 上都會失敗。
 */
class AzuSafRound14Test {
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
    private val valueA = Taken.Value(t0)
    private val valueB = Taken.Value(1500000000000L)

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

    // ================================================================================================ A5：舊版「抄」紀錄本身壞掉

    private val edit = ByteArray(9000) { (it * 13 + 5).toByte() }

    /** 舊版留下的現場（同第十三輪）：原檔只剩前 100 個位元組，暫存檔是完整的那次編輯結果，兩筆紀錄都放了兩天 */
    private class Copying(val photo: File, val left: File, val copyRecord: File, val tmpRecord: File)

    private val exportedName = "IMG_K-編輯後-可能不完整.jpg"

    private fun copying(): Copying {
        val folder = File(tmp.root, "sd/DCIM").apply { mkdirs() }
        val photo = File(folder, "IMG_K.jpg")
        val left = File(folder, ".IMG_K.jpg.1.azusave.tmp").apply { writeBytes(edit) }
        val began = System.currentTimeMillis() - 2 * 86_400_000L
        val copyRecord = File(appFiles, "azu_safe_write_copy/" + Integer.toHexString(left.absolutePath.hashCode()) + ".txt").apply {
            parentFile!!.mkdirs()
            writeText(AzuSafeWrite.CopyRecord(left, photo, "previous-run", edit.size.toLong(), AzuHash.sha256(edit), t0).encode())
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

    /** 把「抄」紀錄改成 [text]（修改時間照舊是兩天前） */
    private fun Copying.breakRecord(text: String) {
        val at = copyRecord.lastModified()
        copyRecord.writeText(text)
        copyRecord.setLastModified(at)
    }

    private fun Copying.goodLines() = AzuSafeWrite.CopyRecord(left, photo, "previous-run", edit.size.toLong(), AzuHash.sha256(edit), t0).encode().lines()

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

    /** 壞掉的「抄」紀錄：那次編輯的結果另存出去、讀得回來，之後才收掉暫存檔和兩筆紀錄；原檔不碰 */
    private fun assertSavedOutThenCleared(c: Copying, what: String) {
        val saved = File(exportedDir, exportedName)
        assertTrue("$what：另存出去了", saved.isFile)
        assertArrayEquals("$what：存的是那次編輯完整的內容", edit, saved.readBytes())
        assertEquals("$what：告訴使用者另存成什麼", listOf(exportedName), told)
        assertFalse("$what：另存好了才收暫存檔", c.left.exists())
        assertFalse("$what：「抄」紀錄收掉", c.copyRecord.exists())
        assertFalse("$what：記著暫存檔的那筆收掉", c.tmpRecord.exists())
        assertArrayEquals("$what：原檔不碰", edit.copyOf(100), c.photo.readBytes())
    }

    /** 什麼都沒刪：暫存檔、兩筆紀錄、原檔都跟原本一樣 */
    private fun assertNothingDeleted(c: Copying, what: String) {
        assertTrue("$what：那次編輯唯一完整的一份還在", c.left.isFile)
        assertArrayEquals(what, edit, c.left.readBytes())
        assertTrue("$what：「抄」紀錄留著", c.copyRecord.exists())
        assertTrue("$what：記著暫存檔的那筆留著", c.tmpRecord.exists())
        assertArrayEquals("$what：原檔不碰", edit.copyOf(100), c.photo.readBytes())
        assertTrue(what, told.isEmpty())
    }

    @Test
    fun a5_aCopyRecordThatCannotBeDecoded_theEditIsSavedOut_beforeAnythingIsCleared() {
        // Codex 的情境：紀錄的數字、雜湊長度壞掉 → 原本解不開就刪紀錄，同一次清理接著把暫存檔當一般殘留刪掉
        val broken = mapOf(
            "大小不是數字" to { l: List<String> -> l.toMutableList().apply { set(3, "九千") } },
            "雜湊少一個字" to { l: List<String> -> l.toMutableList().apply { set(4, get(4).drop(1)) } },
            "修改時間壞掉" to { l: List<String> -> l.toMutableList().apply { set(5, "x") } },
            "少了幾行" to { l: List<String> -> l.take(3) },
        )
        broken.entries.forEachIndexed { i, (what, change) ->
            if (i > 0) {
                // 每一種都從乾淨的現場開始
                tmp.root.listFiles()!!.forEach { it.deleteRecursively() }
                tearDown()
                setUp()
                told.clear()
            }
            useFakeExporter()
            val c = copying()
            c.breakRecord(change(c.goodLines()).joinToString("\n"))
            assertTrue(what, cleanup().isEmpty())
            assertSavedOutThenCleared(c, what)
        }
    }

    @Test
    fun a5_aCopyRecordWithABrokenTargetName_theEditIsSavedOut_andTheOtherFileIsNotTouched() {
        // 目標檔名壞掉：路徑驗證不過（!valid）→ 原本一樣刪紀錄、暫存檔接著被清掉
        useFakeExporter()
        val c = copying()
        val elsewhere = File(c.photo.parentFile, "IMG_Q.jpg").apply { writeBytes(theirs) }
        c.breakRecord(AzuSafeWrite.CopyRecord(c.left, elsewhere, "previous-run", edit.size.toLong(), AzuHash.sha256(edit), t0).encode())
        assertTrue(cleanup().isEmpty())
        assertSavedOutThenCleared(c, "目標檔名壞掉")
        assertArrayEquals("紀錄指到的另一張不碰", theirs, elsewhere.readBytes())
    }

    @Test
    fun a5_aCopyRecordNamingAnotherTmp_isNotTheRecordOfThisOne_theEditIsSavedOut() {
        // 紀錄的檔名是「這個暫存檔路徑」的雜湊，內容記的卻是另一個暫存檔（第一行壞掉）：原本照內容那個（不在）判斷，
        // 收掉紀錄之後，真正那個暫存檔就被當成一般殘留刪掉
        useFakeExporter()
        val c = copying()
        val other = File(c.left.parentFile, ".IMG_K.jpg.2.azusave.tmp")
        c.breakRecord(AzuSafeWrite.CopyRecord(other, c.photo, "previous-run", edit.size.toLong(), AzuHash.sha256(edit), t0).encode())
        assertTrue(cleanup().isEmpty())
        assertSavedOutThenCleared(c, "記的是另一個暫存檔")
    }

    @Test
    fun a5_aBrokenCopyRecord_whenTheEditCannotBeSavedOut_nothingIsDeleted_andTheNextTryWorks() {
        val c = copying()
        c.breakRecord("這不是紀錄")
        AzuSafeWrite.exporter = { null }
        assertTrue(cleanup().isEmpty())
        assertNothingDeleted(c, "存不出去")
        AzuSafeWrite.exporter = { throw java.io.IOException("滿了") }
        assertTrue(cleanup().isEmpty())
        assertNothingDeleted(c, "另存出錯")
        useFakeExporter()
        cleanup()
        assertSavedOutThenCleared(c, "下次存得出去")
    }

    @Test
    fun a5_aBrokenCopyRecord_whenTheTmpCannotBeSeen_nothingIsDeleted() {
        useFakeExporter()
        val c = copying()
        c.breakRecord("這不是紀錄")
        val sd = c.photo.parentFile!!.parentFile!!
        val away = File(tmp.root, "sd-拔掉")
        assertTrue(sd.renameTo(away))
        AzuSafeWrite.probe = AzuSafeWrite.Probe(mounted = { it.absolutePath != tmp.root.absolutePath })
        assertTrue(cleanup().isEmpty())
        assertTrue(away.renameTo(sd))
        assertNothingDeleted(c, "看不出來在不在")
        assertFalse(exportedDir.exists())
    }

    @Test
    fun a5_aBrokenCopyRecord_whenTheTmpIsCertainlyGone_bothRecordsAreDropped() {
        // 對照組：暫存檔確定不在，壞掉的紀錄沒有東西要護，兩筆都收（上面幾項不是靠「一律不刪」過的）
        useFakeExporter()
        val c = copying()
        c.breakRecord("這不是紀錄")
        assertTrue(c.left.delete())
        assertTrue(cleanup().isEmpty())
        assertFalse(c.copyRecord.exists() || c.tmpRecord.exists())
        assertTrue(told.isEmpty())
        assertFalse(exportedDir.exists())
    }

    @Test
    fun a5_aBrokenCopyRecordThatNoTmpRecordNames_isDroppedAsBefore() {
        // 對照組：沒有任何暫存檔紀錄指著它（它護不到任何東西），照舊收掉
        val c = copying()
        assertTrue(c.tmpRecord.delete())
        c.breakRecord("這不是紀錄")
        cleanup()
        assertFalse(c.copyRecord.exists())
        assertTrue("暫存檔沒有紀錄記著，清理也不會去刪它", c.left.isFile)
    }

    @Test
    fun a5_aBrokenCopyRecord_whileAnotherTmpRecordCannotBeRead_isKept() {
        // 有一筆暫存檔紀錄讀不出來（那個位置是資料夾）：不知道它是不是指著這筆，壞掉的「抄」紀錄先留著
        val c = copying()
        assertTrue(c.tmpRecord.delete())
        File(appFiles, "azu_safe_write/c2.txt").apply {
            assertTrue(mkdirs())
            setLastModified(System.currentTimeMillis() - 2 * 86_400_000L)
        }
        c.breakRecord("這不是紀錄")
        cleanup()
        assertTrue(c.copyRecord.exists())
    }

    // ================================================================================================ 記憶卡交換（A3、A1、B2、B1）

    private class Killed : Error()

    /** 拿真的資料夾當記憶卡（同第十三輪）。[killAtRename]：第幾次改名的時候整個程式被砍掉（那一次還沒改）；[refuse]：這個名字改不了名 */
    private class DirDocs(val dir: File) : AzuDocSwap.Docs {
        var killAtRename = -1
        var dead = false
        var renames = 0
        var unreadable: (String) -> Boolean = { false }
        var refuse: (String) -> Boolean = { false }
        val deleted = ArrayList<String>()

        private fun alive() {
            if (dead) throw Killed()
        }

        override fun exists(name: String): Boolean = seen(name) == AzuDocSwap.Seen.YES

        override fun seen(name: String): AzuDocSwap.Seen {
            alive()
            return if (File(dir, name).isFile) AzuDocSwap.Seen.YES else AzuDocSwap.Seen.NO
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
            return File(dir, from).renameTo(File(dir, to))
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
        return f
    }

    /** 兩次改名中間被砍掉，之後別人在原本的位置放了 [bytes]（修改時間 t9）：三個檔都在 */
    private fun threeFiles(bytes: ByteArray = theirs): File {
        val f = killedBetweenTheRenames()
        f.writeBytes(bytes)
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

    /** 開一次 App（紀錄已經放超過 60 秒；上一個行程登記的拍攝時間都不在了）。[settle]：收尾（預設什麼都不做） */
    private fun launch(docs: DirDocs = DirDocs(card), settle: (List<AzuDirectRecover.Item>) -> Unit = {}): List<AzuDirectRecover.Item> {
        records().forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        AzuTakenKeep.clearForTest()
        AzuDirectJournal.resetForTest(journalDir)
        return AzuSafeWrite.recoverSafIn(
            { if (File(it) == card) docs else null }, true,
            settle = settle,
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

    /** 照原檔的值收尾：媒體庫的修改時間維持原本的、拍攝時間照乙原本的登記並核對、要重掃、算確認過內容 */
    private fun assertDatedAsTheOriginal(what: String, item: AzuDirectRecover.Item) {
        assertEquals(what, t0, item.time)
        assertEquals(what, valueB, item.plan.keep)
        assertEquals(what, valueB, item.plan.check)
        assertTrue(what, item.plan.scan)
        assertTrue(what, item.confirmed)
    }

    /** 把紀錄裡的 [from] 換成 [to]（模擬紀錄壞掉；只准剛好出現一次） */
    private fun corruptRecord(from: String, to: String) {
        val r = records().single()
        val text = r.readText()
        assertEquals("「$from」在紀錄裡剛好一次", 1, text.split(from).size - 1)
        r.writeText(text.replace(from, to))
    }

    // ---------------------------------------------------------------- A3：三檔並存、目標內容跟新內容一樣

    @Test
    fun a3_placeTakenByTheSameBytes_withOtherDates_theOriginalCannotBeRenamed_theOtherFileIsNeverTouched() {
        val f = threeFiles(new)
        repeat(3) { n ->
            val docs = refusing(".azuold.tmp")
            assertEquals("第 ${n + 1} 次開 App：什麼都不收尾、不重掃", emptyList<String>(), namesOf(launch(docs)))
            assertTrue(docs.deleted.isEmpty())
            assertEquals("第 ${n + 1} 次開 App：那個檔的修改時間不動", t9, f.lastModified())
        }
        assertArrayEquals(new, f.readBytes())
        assertEquals("三個檔都還在", 3, card.list()!!.size)
        assertEquals("紀錄留著", 1, records().size)
    }

    @Test
    fun a3_placeTakenByTheSameBytes_withOtherDates_bothAreSetAside_theOtherFileIsNotTouched() {
        val f = threeFiles(new)
        val items = launch()
        assertFalse("原本位置上的檔不收尾、不重掃", items.any { File(it.path) == f })
        assertEquals(setOf(asideOriginal, asideEdited), namesOf(items).toSet())
        assertEquals(t9, f.lastModified())
        assertArrayEquals(new, f.readBytes())
    }

    // ---------------------------------------------------------------- A1：改名救出的「-原圖」保留日期

    @Test
    fun a1_placeTaken_theOriginalSetAside_keepsTheOriginalsDates() {
        threeFiles()
        val items = launch()
        assertDatedAsTheOriginal("三個檔都在、改名留著的原檔", itemOf(items, asideOriginal))
        assertEquals("修改時間維持原本的", t0, File(card, asideOriginal).lastModified())
        assertArrayEquals(old, File(card, asideOriginal).readBytes())
    }

    @Test
    fun a1_theTargetIsNotTheNewContent_theOriginalSetAside_keepsTheOriginalsDates() {
        // 另一個改名留著原檔的入口：目標在、舊檔在、暫存檔不在，目標證明不了是新內容
        val f = killedBetweenTheRenames()
        assertTrue(tmpFile().delete())
        f.writeBytes(theirs)
        f.setLastModified(t9)
        val items = launch()
        assertDatedAsTheOriginal("改名留著的原檔", itemOf(items, asideOriginal))
        assertEquals(t0, File(card, asideOriginal).lastModified())
        assertFalse(items.any { File(it.path) == f })
    }

    @Test
    fun a1_theSetAsideOriginalDoesNotMatchTheRecord_isNotEvenRescanned() {
        // 對照組：換下來的原檔中斷之後被改過（對不上），確認不了就照保守的做法
        // azu27 第十五輪（Codex 抽查第十四輪 A1、B2，規則 (c)）改嚴：原本只重新掃描（不帶值）。證明不了的連重新掃描都不做
        // （Android 8～10 的記憶卡上重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）；不可信的紀錄什麼都證明不了，一筆都不發
        threeFiles()
        oldFile().writeBytes("被改過的".toByteArray())
        val wrote = oldFile().lastModified()
        val items = launch()
        assertTrue(items.none { File(it.path).name == asideOriginal })
        assertArrayEquals("被改過的".toByteArray(), File(card, asideOriginal).readBytes())
        assertEquals(wrote, File(card, asideOriginal).lastModified())
    }

    @Test
    fun a1_theSetAsideOriginalCannotBeRead_waits_andIsDatedOnceItCanBeProven() {
        // 對照組：現在讀不到。原本認不了就只重掃（Codex 抽查第十四輪 A1：沒有 EXIF 的原圖拍攝時間會被洗成檔案時間）。
        // azu27 第十五輪（規則 (c)）改嚴：讀不到就不重掃、延後（紀錄留著）；下次讀得到、核對過，照原檔的值收尾
        threeFiles()
        val items = launch(DirDocs(card).apply { unreadable = { it == asideOriginal } })
        assertTrue(items.none { File(it.path).name == asideOriginal })
        assertEquals(t0, File(card, asideOriginal).lastModified())
        assertEquals("延後：紀錄留著", 1, records().size)
        val next = launch()
        assertDatedAsTheOriginal("下次核對過的原檔", itemOf(next, asideOriginal))
        assertTrue("編輯結果上次收尾過了，不重做", next.none { File(it.path).name == asideEdited })
        assertTrue(records().isEmpty())
    }

    @Test
    fun a1_theRecordDidNotRecordTheOriginal_theOriginalIsOnlyRescanned() {
        // 對照組：舊紀錄（第十三輪以前的 m1，沒記原檔的內容）照舊只重掃
        threeFiles()
        val r = records().single()
        val lines = r.readText().split('\n')
        val m = AzuDocSwap.Meta.decode(lines[4])!!
        r.writeText((lines.take(4) + listOf("m1|${m.beforeTime}|${m.newTime}|${m.taken}|${m.editedTaken}|${m.newSize}|${m.newSha}")).joinToString("\n"))
        // azu27 第十五輪（Codex 抽查第十四輪 B2，規則 (a)(c)）改嚴：原本原檔只重掃、新內容照 m1 記的收尾。m1 沒有檢查碼、
        // 整筆不可信：兩份都只保留（改名留著），不重掃、不寫日期
        val edited = tmpFile().lastModified()
        val items = launch()
        assertTrue(items.isEmpty())
        assertEquals(setOf("乙.jpg", asideOriginal, asideDamaged), names())
        assertEquals(t0, File(card, asideOriginal).lastModified())
        assertEquals(edited, File(card, asideDamaged).lastModified())
    }

    // ---------------------------------------------------------------- B2：紀錄壞掉，日期不信

    @Test
    fun b2_theRecordedNewTimeIsBroken_itIsNotWritten() {
        val f = photo()
        killedAtRename(f, 1)
        corruptRecord("|${t0 + 1000L}|", "|${t0 + 5000L}|")
        val wrote = tmpFile().lastModified()
        val items = launch()
        // azu27 第十五輪（Codex 抽查第十四輪 A1、B2，規則 (c)）改嚴：原本只重新掃描（不帶值）。證明不了的連重新掃描都不做
        // （Android 8～10 的記憶卡上重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）；不可信的紀錄什麼都證明不了，一筆都不發
        assertTrue(items.isEmpty())
        val kept = File(card, asideDamaged)
        assertFalse("壞掉的時間沒寫進檔案", kept.lastModified() == t0 + 5000L)
        assertEquals(wrote, kept.lastModified())
        assertArrayEquals(new, kept.readBytes())
    }

    @Test
    fun b2_theRecordedEditsTakenIsBroken_itIsNotRegistered() {
        val f = photo()
        killedAtRename(f, 1)
        corruptRecord("v:$t0", "v:1600000000000")
        // azu27 第十五輪（Codex 抽查第十四輪 A1、B2，規則 (c)）改嚴：原本只重新掃描（不帶值）。證明不了的連重新掃描都不做
        // （Android 8～10 的記憶卡上重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）；不可信的紀錄什麼都證明不了，一筆都不發
        assertTrue(launch().isEmpty())
        assertArrayEquals(new, File(card, asideDamaged).readBytes())
    }

    @Test
    fun b2_anOldRecordWhoseNewTimeIsNotOneSecondAfter_isNotTrusted() {
        // 舊格式（m1，沒有完整性那一行）也檢查：原本有檔的，換上之後的修改時間一定是原本的＋1 秒
        val f = photo()
        killedAtRename(f, 1)
        val r = records().single()
        val lines = r.readText().split('\n')
        val m = AzuDocSwap.Meta.decode(lines[4])!!
        r.writeText((lines.take(4) + listOf("m1|${m.beforeTime}|${t0 + 5000L}|${m.taken}|${m.editedTaken}|${m.newSize}|${m.newSha}")).joinToString("\n"))
        // azu27 第十五輪（Codex 抽查第十四輪 A1、B2，規則 (c)）改嚴：原本只重新掃描（不帶值）。證明不了的連重新掃描都不做
        // （Android 8～10 的記憶卡上重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）；不可信的紀錄什麼都證明不了，一筆都不發
        assertTrue(launch().isEmpty())
        assertArrayEquals(new, File(card, asideDamaged).readBytes())
    }

    @Test
    fun b2_aBrokenRecord_withOnlyTheTmpLeft_theTmpIsKeptAside_notDeleted() {
        // 紀錄的「原本的修改時間」壞成 0（看起來像另存成新檔）、只剩暫存檔：原本當成「沒存完的新檔」刪掉——
        // 原檔已經不在了，那是那次編輯唯一的一份
        val f = photo()
        killedAtRename(f, 1)
        assertTrue(f.delete())
        corruptRecord("|$t0|", "|0|")
        val items = launch()
        assertEquals(setOf(asideDamaged), names())
        assertArrayEquals(new, File(card, asideDamaged).readBytes())
        // azu27 第十五輪（Codex 抽查第十四輪 A1、B2，規則 (c)）改嚴：原本只重新掃描（不帶值）。證明不了的連重新掃描都不做
        // （Android 8～10 的記憶卡上重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）；不可信的紀錄什麼都證明不了，一筆都不發
        assertTrue(items.isEmpty())
        assertEquals(listOf(listOf<Any>(card.path, "乙.jpg", asideDamaged, true)), toldEdited)
    }

    @Test
    fun b2_aRecordWhoseCheckPasses_butWhoseTimesCannotBe_isNotTrusted() {
        // 整筆照格式重寫過（完整性那一行也對得上）、換上之後的修改時間卻不是原本的＋1 秒：規則對不上，一樣不信
        val f = photo()
        killedAtRename(f, 1)
        val r = records().single()
        val rec = AzuDocSwap.Record.decode(r.readText())!!
        r.writeText(AzuDocSwap.Record(rec.parentPath, rec.names, rec.meta!!.copy(newTime = t0 + 5000L)).encode())
        // azu27 第十五輪（Codex 抽查第十四輪 A1、B2，規則 (c)）改嚴：原本只重新掃描（不帶值）。證明不了的連重新掃描都不做
        // （Android 8～10 的記憶卡上重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）；不可信的紀錄什麼都證明不了，一筆都不發
        assertTrue(launch().isEmpty())
        assertArrayEquals(new, File(card, asideDamaged).readBytes())
    }

    @Test
    fun b2_aRecordWhoseExtraLineCannotBeRead_withOnlyTheTmpLeft_theTmpIsKeptAside() {
        // 第五行（原本有沒有檔、時間、雜湊）整行讀不懂、只剩暫存檔：原本當成「沒記」＝原本沒有檔，把暫存檔當成沒存完的新檔刪掉
        val f = photo()
        killedAtRename(f, 1)
        assertTrue(f.delete())
        val r = records().single()
        r.writeText((r.readText().split('\n').take(4) + listOf("m2|這行壞了")).joinToString("\n"))
        val items = launch()
        assertEquals(setOf(asideDamaged), names())
        assertArrayEquals(new, File(card, asideDamaged).readBytes())
        // azu27 第十五輪（Codex 抽查第十四輪 A1、B2，規則 (c)）改嚴：原本只重新掃描（不帶值）。證明不了的連重新掃描都不做
        // （Android 8～10 的記憶卡上重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）；不可信的紀錄什麼都證明不了，一筆都不發
        assertTrue(items.isEmpty())
    }

    // ---------------------------------------------------------------- B1：交換紀錄收尾完才刪

    @Test
    fun b1_killedWhileSettling_theRecordStays_andTheNextLaunchSettlesAgain() {
        // 已經換上、只剩舊檔沒刪的時候被砍掉；下次開 App 刪了舊檔，收尾的時候又被砍掉
        val f = killedBetweenTheRenames()
        assertTrue(tmpFile().renameTo(f))
        try {
            launch(settle = { throw Killed() })
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
        assertEquals("收尾沒做完：紀錄留著", 1, records().size)
        val items = launch()
        assertEquals(listOf("乙.jpg"), namesOf(items))
        assertEquals("下次開 App 照新內容收尾", t0 + 1000L, items.single().time)
        assertEquals(valueA, items.single().plan.keep)
        assertTrue(records().isEmpty())
    }
}
