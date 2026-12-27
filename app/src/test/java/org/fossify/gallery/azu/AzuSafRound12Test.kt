package org.fossify.gallery.azu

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
 * azu27 第十二輪（Codex 抽查第十一輪 A-1）：記憶卡（系統文件介面）上換到一半被砍掉，救回時那次編輯的結果（暫存檔）改名失敗之後的
 * 「下一次啟動」。
 *
 * 第一次啟動把原檔救出來（放回原位、或改成看得到的名字留著），暫存檔改不了名就留在原地、紀錄也留著——到這裡都對，第十一輪也測了。
 * 可是下一次啟動看到的是「目標在、暫存檔也在」，被當成沒用到的暫存檔直接刪掉，連內容都沒看：那次編輯唯一的一份就沒了。
 * 現在目標證明得了就是那次確認過的新內容才刪暫存檔；證明不了的改成看得到的名字留著並告訴使用者，這次改不成就留到下次再試。
 *
 * 寫法照第十一輪：拿真的資料夾當記憶卡整段跑（[AzuSafeWrite.replaceInDocs]、[AzuSafeWrite.recoverSafIn]），每一項都至少開兩次 App。
 */
class AzuSafRound12Test {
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
    private val damaged = "壞掉的".toByteArray()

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

    // 模擬整個程式被砍掉：用 Error，程式裡的 try/catch(Exception) 接不到
    private class Killed : Error()

    /**
     * 拿真的資料夾當記憶卡（內容、修改時間都是真的檔案）。[killAtRename]：第幾次改名的時候整個程式被砍掉（那一次還沒改）；
     * [unreadable]：這個名字打不開；[refuse]：這個名字改不了名
     */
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
        assertEquals("暫存檔、舊檔名各一個", 2, card.list()!!.size)
        return f
    }

    private fun safDir() = File(appFiles, "azu_safe_write_saf")

    private fun records(): List<File> = safDir().listFiles()?.toList() ?: emptyList()

    private fun tmpFile(): File = card.listFiles()!!.single { it.name.endsWith(".azusave.tmp") }

    private fun oldFile(): File = card.listFiles()!!.single { it.name.endsWith(".azuold.tmp") }

    private fun names() = card.list()!!.toSet()

    /** 救回時說「那次編輯的結果改名留著」的每一次：資料夾、原本的檔名、它現在的名字、原檔是不是不在了 */
    private val toldEdited = ArrayList<List<Any>>()

    /** 救回時說「原檔改名留著」的每一次：資料夾、原本的檔名、原檔現在的名字、那次編輯的結果現在的名字 */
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

    /** 暫存檔改不了名的那一次啟動 */
    private fun launchWhileTheTempCannotBeRenamed() = launch(DirDocs(card).apply { refuse = { it.endsWith(".azusave.tmp") } })

    private fun itemOf(items: List<AzuDirectRecover.Item>, name: String): AzuDirectRecover.Item = items.single { File(it.path).name == name }

    /** 只重新掃描：不補時間、不登記、不比對（證明不了是完整新內容的那一份用） */
    private fun assertOnlyRescanned(what: String, item: AzuDirectRecover.Item) {
        assertEquals(what, 0L, item.time)
        assertNull(what, item.plan.keep)
        assertNull(what, item.plan.check)
        assertTrue(what, item.plan.scan)
    }

    /**
     * azu27 第十三輪（Codex 抽查第十二輪 A1）：證明得了是完整新內容的那一份照那次登記的收尾——媒體庫的修改時間＝原本＋1 秒、
     * 拍攝時間照那次編輯登記的（甲的）登記並核對、要重掃、算確認過內容
     */
    private fun assertDated(what: String, item: AzuDirectRecover.Item) {
        assertEquals(what, t0 + 1000L, item.time)
        assertEquals(what, valueA, item.plan.keep)
        assertEquals(what, valueA, item.plan.check)
        assertTrue(what, item.plan.scan)
        assertTrue(what, item.confirmed)
    }

    // ================================================================ 暫存檔壞了：第一次啟動原檔放回原位、暫存檔改不了名

    /** 第一次啟動做完的樣子（第十一輪測過，這裡只確認起點）：原檔在原位、暫存檔沒動、沒說它改好了、紀錄留著 */
    private fun firstLaunchPutTheOriginalBack_butCouldNotRenameTheDamagedTemp(): File {
        val f = killedBetweenTheRenames()
        tmpFile().writeBytes(damaged)
        launchWhileTheTempCannotBeRenamed()
        assertArrayEquals(old, f.readBytes())
        assertArrayEquals(damaged, tmpFile().readBytes())
        assertEquals(2, card.list()!!.size)
        assertTrue(toldEdited.isEmpty())
        assertEquals(1, records().size)
        return f
    }

    @Test
    fun nextLaunch_doesNotDeleteTheTemp_itGetsAVisibleName() {
        val f = firstLaunchPutTheOriginalBack_butCouldNotRenameTheDamagedTemp()
        launch()
        assertEquals(setOf("乙.jpg", asideDamaged), names())
        assertArrayEquals("那次編輯唯一的一份還在", damaged, File(card, asideDamaged).readBytes())
        assertArrayEquals(old, f.readBytes())
    }

    @Test
    fun nextLaunch_tellsTheUserOnce() {
        firstLaunchPutTheOriginalBack_butCouldNotRenameTheDamagedTemp()
        launch()
        assertEquals(listOf(listOf<Any>(card.path, "乙.jpg", asideDamaged, false)), toldEdited)
        assertTrue("原檔沒有改名，不說「原檔改名留著」", toldOriginal.isEmpty())
        // 再開一次：已經收好了，不會再說
        launch()
        assertEquals(1, toldEdited.size)
    }

    @Test
    fun nextLaunch_closesTheRecord_onlyAfterTheTempIsSafe() {
        firstLaunchPutTheOriginalBack_butCouldNotRenameTheDamagedTemp()
        launch()
        assertTrue(records().isEmpty())
    }

    @Test
    fun nextLaunch_onlyTheKeptCopyIsRescanned_theOriginalItDidNotTouchIsNot() {
        // 第十二輪收尾（Claude，Android 8 模擬器記憶卡實測）：原本這一項要求原檔也重新掃描一次（理由是第一次啟動已經對過它的日期）。
        // 可是這一次救回根本沒碰原檔；Android 8～10 的記憶卡改不了檔案時間，重新掃描會照檔案重算——第一次啟動、之前存檔時
        // App 對好的修改時間，和沒有 EXIF 的拍攝時間，就這樣被洗掉（實測：拍攝時間從 1798243200000 變成檔案時間 1798362099000）。
        // 跟直接寫那條一樣（真的動到目標的才收尾，第八輪 Codex 第 16 項）：沒動到的不叫系統重新掃描
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）改嚴：改名留著的那一份證明不了（可能不完整），原本只重新掃描它，
        // 現在連它也不重掃——這一次什麼都不交出去
        val f = firstLaunchPutTheOriginalBack_butCouldNotRenameTheDamagedTemp()
        val items = launch()
        assertTrue(items.isEmpty())
        assertTrue(File(card, asideDamaged).isFile)
        assertEquals("原檔的修改時間沒動", t0, f.lastModified())
    }

    @Test
    fun nextLaunch_thatStillCannotRename_deletesNothing_saysNothing_andKeepsTheRecord() {
        val f = firstLaunchPutTheOriginalBack_butCouldNotRenameTheDamagedTemp()
        val docs = DirDocs(card).apply { refuse = { it.endsWith(".azusave.tmp") } }
        launch(docs)
        assertArrayEquals(damaged, tmpFile().readBytes())
        assertArrayEquals(old, f.readBytes())
        assertTrue("一個都沒刪", docs.deleted.isEmpty())
        assertTrue("沒改成就不能說改好了", toldEdited.isEmpty())
        assertEquals("暫存檔還在：紀錄留著", 1, records().size)
    }

    @Test
    fun nextLaunch_thatStillCannotRename_asksForNoRescanAtAll() {
        // 第十二輪收尾：這一次什麼都沒改成（暫存檔沒改成名字、原檔沒碰）——不叫系統重新掃描原檔。
        // 原本每開一次 App 就照舊重掃一次：Android 8～10 的記憶卡上，每次都把媒體庫的日期洗回照檔案算的
        firstLaunchPutTheOriginalBack_butCouldNotRenameTheDamagedTemp()
        val items = launchWhileTheTempCannotBeRenamed()
        assertTrue(items.map { it.path }.toString(), items.isEmpty())
        assertEquals("暫存檔還在：紀錄留著", 1, records().size)
    }

    @Test
    fun thirdLaunch_finishesWhatTheSecondCouldNot() {
        firstLaunchPutTheOriginalBack_butCouldNotRenameTheDamagedTemp()
        launchWhileTheTempCannotBeRenamed()
        launch()
        assertEquals(setOf("乙.jpg", asideDamaged), names())
        assertArrayEquals(damaged, File(card, asideDamaged).readBytes())
        assertEquals(listOf(listOf<Any>(card.path, "乙.jpg", asideDamaged, false)), toldEdited)
        assertTrue(records().isEmpty())
    }

    // ================================================================ 原本的位置被放了別的檔：第一次啟動原檔改名留著、暫存檔改不了名

    @Test
    fun placeTaken_theNextLaunchKeepsTheEditToo_andLeavesTheOtherFileAlone() {
        val f = killedBetweenTheRenames()
        f.writeBytes(theirs)
        f.setLastModified(t9)
        launchWhileTheTempCannotBeRenamed()
        // 第一次啟動：原檔改名留著、說了；那次編輯的結果還在暫存檔名上
        assertEquals(listOf(listOf<String?>(card.path, "乙.jpg", asideOriginal, null)), toldOriginal)
        assertArrayEquals(new, tmpFile().readBytes())
        assertEquals(1, records().size)
        launch()
        assertEquals(setOf("乙.jpg", asideOriginal, asideEdited), names())
        assertArrayEquals("認得出是確認過的那一份：檔名不標可能不完整", new, File(card, asideEdited).readBytes())
        assertArrayEquals("別人放的不動", theirs, f.readBytes())
        assertEquals(t9, f.lastModified())
        assertArrayEquals(old, File(card, asideOriginal).readBytes())
        assertEquals(listOf(listOf<Any>(card.path, "乙.jpg", asideEdited, false)), toldEdited)
        assertEquals("原檔那一句不重複說", 1, toldOriginal.size)
        assertTrue(records().isEmpty())
    }

    // ================================================================ 暫存檔是確認過的新內容，可是換不上

    @Test
    fun verifiedTempThatCouldNotBeSwappedIn_isKeptAsTheEdit_onTheNextLaunch() {
        val f = killedBetweenTheRenames()
        launchWhileTheTempCannotBeRenamed()
        assertArrayEquals("換不上：原檔放回原位", old, f.readBytes())
        assertArrayEquals(new, tmpFile().readBytes())
        launch()
        assertEquals(setOf("乙.jpg", asideEdited), names())
        assertArrayEquals(new, File(card, asideEdited).readBytes())
        assertArrayEquals("原檔沒有被換掉", old, f.readBytes())
        assertEquals(listOf(listOf<Any>(card.path, "乙.jpg", asideEdited, false)), toldEdited)
        assertTrue(records().isEmpty())
    }

    // ================================================================ 還沒開始換就被砍掉（目標是沒動過的原檔）

    @Test
    fun killedBeforeTheSwapBegan_theFinishedEditIsKept_andTheOriginalIsUntouched() {
        // 原本：目標在、暫存檔在 → 暫存檔直接刪掉（那次編輯就這樣不見，也沒有說）
        val f = photo()
        killedAtRename(f, 1)
        assertArrayEquals(old, f.readBytes())
        assertArrayEquals(new, tmpFile().readBytes())
        val docs = DirDocs(card)
        launch(docs)
        assertEquals(setOf("乙.jpg", asideEdited), names())
        assertArrayEquals(new, File(card, asideEdited).readBytes())
        assertArrayEquals(old, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertTrue(docs.deleted.isEmpty())
        assertEquals(listOf(listOf<Any>(card.path, "乙.jpg", asideEdited, false)), toldEdited)
        assertTrue(records().isEmpty())
    }

    @Test
    fun killedBeforeTheSwapBegan_onlyTheKeptEditIsRescanned_withItsDates_notTheUntouchedOriginal() {
        // 第十二輪收尾（Claude，Android 8 模擬器記憶卡實測）：原檔這一次完全沒碰，不叫系統重新掃描它——記憶卡改不了檔案時間，
        // 重掃會把之前 App 對好的修改時間、沒有 EXIF 的拍攝時間洗成照檔案算的。只有改名留著的那一份要讓相簿看得到
        // azu27 第十三輪（Codex 抽查第十二輪 A1）：原本這裡要求改名留著的那一份「只重新掃描、時間 0、不登記」——這個預期是錯的：
        // 它就是那次確認過的完整新內容（檔名沒有「-可能不完整」），重掃時拍攝時間會被算成存檔那一刻。改成要求照那次登記的日期收尾
        val f = photo()
        killedAtRename(f, 1)
        val items = launch()
        assertEquals(listOf(asideEdited), items.map { File(it.path).name })
        assertDated("改名留著的那次編輯", itemOf(items, asideEdited))
        assertEquals("檔案的修改時間也是原本的＋1 秒", t0 + 1000L, File(card, asideEdited).lastModified())
        assertArrayEquals(old, f.readBytes())
        assertEquals(t0, f.lastModified())
    }

    // ================================================================ 目標已經是那次的新內容：暫存檔才是多的

    /** 兩次改名中間被砍掉之後，同一份新內容由別的路寫進了原本的位置、舊檔也收掉了，只有暫存檔沒收成 */
    private fun targetHoldsTheNewContent_andTheTempIsSpare(): File {
        val f = killedBetweenTheRenames()
        f.writeBytes(new)
        assertTrue(oldFile().delete())
        return f
    }

    @Test
    fun targetIsTheNewContent_theTempIsStillKept_andTheTargetIsNotTouched() {
        // 原本：目標證明得了是那次的新內容，暫存檔是多的一份，刪掉、不說。
        // azu27 第十五輪（Codex 抽查第十四輪 A3，規則 (b)）改嚴：目標和暫存檔都在＝目標不是這次換上的（就是這裡「別的路寫進來的」），
        // 內容一樣也不能拿它當成另一份——暫存檔改成看得到的名字留著、告訴使用者；目標不碰、不改日期
        val f = targetHoldsTheNewContent_andTheTempIsSpare()
        val before = f.lastModified()
        val docs = DirDocs(card)
        val items = launch(docs)
        assertEquals(setOf("乙.jpg", asideEdited), names())
        assertArrayEquals(new, f.readBytes())
        assertArrayEquals(new, File(card, asideEdited).readBytes())
        assertTrue(docs.deleted.isEmpty())
        assertEquals(1, toldEdited.size)
        assertTrue(toldOriginal.isEmpty())
        assertEquals("目標的修改時間沒動", before, f.lastModified())
        assertTrue("目標不收尾", items.none { File(it.path) == f })
        assertTrue(records().isEmpty())
    }

    @Test
    fun targetThatCannotBeReadNow_provesNothing_soTheTempIsNotDeleted() {
        val f = targetHoldsTheNewContent_andTheTempIsSpare()
        val docs = DirDocs(card).apply { unreadable = { it == "乙.jpg" } }
        val items = launch(docs)
        assertTrue("讀不到目標就證明不了它是新內容：暫存檔不能刪", docs.deleted.isEmpty())
        assertArrayEquals(new, File(card, asideEdited).readBytes())
        assertArrayEquals(new, f.readBytes())
        // azu27 第十五輪（Codex 抽查第十四輪 A3）：原本紀錄留著、下次讀得到再看目標是不是新內容（是的話照新內容收尾）。
        // 現在目標和暫存檔都在＝目標一律不是這次換上的，讀不讀得到都不收尾它，沒有要等的——紀錄收掉、目標永遠不收尾
        assertTrue("目標不收尾", items.none { File(it.path) == f })
        assertTrue(records().isEmpty())
    }

    // ================================================================ 通知的文字

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun text(file: String, name: String): String =
        Regex("<string name=\"$name\">(.*?)</string>").find(File(root, "res/$file").readText())?.groupValues?.get(1) ?: throw AssertionError("$file 沒有 $name")

    // 「那次編輯的結果改名留著、原檔沒有不見」這一句，現在下一次啟動也會用到——那時原本的位置可能是別人的檔（原檔第一次啟動已經改名留著），
    // 那次編輯的結果也可能是完整的。原本的句子寫死「確認不了是完整的」「原本的照片還在原位」，在這些情況是錯的

    @Test
    fun notice_forAnEditKeptAside_claimsOnlyWhatIsTrueInEveryCase() {
        val zh = text("values-zh-rTW/azu_strings.xml", "azu_direct_saf_edited_aside")
        assertFalse(zh, zh.contains("還在原位"))
        assertFalse(zh, zh.contains("確認不了那次編輯的結果是完整的"))
        assertTrue(zh, zh.contains("沒有換上") && zh.contains("沒有被蓋掉") && zh.contains("沒有刪"))
        assertTrue(zh, listOf("%1\$s", "%2\$s", "%3\$s").all { zh.contains(it) })
    }

    @Test
    fun notice_forAnEditKeptAside_inEnglish_claimsOnlyWhatIsTrueInEveryCase() {
        val en = text("values/azu_strings.xml", "azu_direct_saf_edited_aside")
        assertFalse(en, en.contains("still where it was"))
        assertFalse(en, en.contains("confirm the result of that edit is complete"))
        assertTrue(en, en.contains("was not put in place") && en.contains("was not overwritten") && en.contains("was not deleted"))
        assertTrue(en, listOf("%1\$s", "%2\$s", "%3\$s").all { en.contains(it) })
    }
}
