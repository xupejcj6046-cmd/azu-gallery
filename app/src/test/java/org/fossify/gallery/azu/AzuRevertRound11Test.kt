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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * azu27 第十一輪（Codex 抽查 (a) 的決定）：復原停手之後，可以把留著的原圖另存一份。
 *
 * 第十輪守住的角落：照片放在隱藏資料夾時留的原圖（備份時媒體庫沒有它的拍攝時間），之後被另一張另存蓋過，取消隱藏後這個路徑
 * 在媒體庫裡是另一張的日期。原圖當初的日期沒記到、現在的值是別張的，Android 8～10 寫回原圖就得替它選一個拍攝時間——選不出來，
 * 所以停手（AzuOriginals.Reverted.DateUnsure）。原本停手只跳一句提示：使用者的原圖留在 App 裡拿不出來。
 *
 * 現在停手之後問要不要把原圖另存一份（AzuOriginals.saveOriginalCopy）：
 * - 抄的是留著的那一份，一個位元組都不變；檔名「原檔名-原圖」，修改時間照留著的那一份（就是原圖的）。
 * - 不帶拍攝時間：另存的那一份交給系統掃描，不借現在這張的值、不寫成空的。
 * - 現在這張、留著的原圖和它的紀錄都不動（之後還能再按復原）。
 * - 留著的原圖壞了不存；存不出去照實說。整段在這張的操作鎖裡。
 * - 照片放在隱藏的位置（AzuOriginals.inHiddenPlace）：按下去之前多提醒「另存的那一份別的 App 看得到」。
 *
 * 跟 AzuRevertRound10Test 一樣照情境跑：真的檔案、真的寫入、真的登記、真的復原流程；假的只有媒體庫和偏好設定（幾張表）。
 * 真的建檔（不重名、逐位元組驗證）是 AzuRescueExport／AzuRescueCopy 原有的，另有 AzuRescueCopyTest，這裡只看交給它的請求對不對。
 */
class AzuRevertRound11Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private fun line(lang: String, name: String) =
        File(root, "res/$lang/azu_strings.xml").readText().lines().single { it.contains("name=\"$name\"") }

    private val orig by lazy { code("azu/AzuOriginals.kt") }
    private val pager by lazy { code("activities/ViewPagerActivity.kt") }

    private val takenB = 1684058400000L          // B：2023-05-14 10:00 拍的
    private val takenA = takenB + 10 * 60_000L   // 另一張 A：同一天，晚 10 分鐘
    private val fileTimeB = takenB + 4000L

    private val b0 = ByteArray(6000) { (it * 31).toByte() }      // B 的原圖
    private val a1 = ByteArray(5000) { (it * 17 + 3).toByte() }  // 另一張 A 編輯後（另存到 B 的路徑上）

    private lateinit var files: File
    private lateinit var originals: File
    private lateinit var dcim: File
    private val exported by lazy { File(tmp.root, "Pictures/阿梓相簿救回") }

    /** 假的媒體庫：路徑 → 拍攝時間（不在表裡 = 沒有這一筆，例如照片放在隱藏資料夾） */
    private val store = HashMap<String, Taken>()

    private val backupOf = HashMap<String, File>()
    private val marksOf = HashMap<String, String>()
    private val datesOf = HashMap<String, String>()
    private val requests = ArrayList<AzuRescueCopy.Request>()

    private var exportWorks = true
    private var exportThrows = false
    private var heldInExport: Boolean? = null

    @Before
    fun setUp() {
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
        files = tmp.newFolder("app_files")
        AzuSafeWrite.init(files)
        AzuDirectJournal.resetForTest(tmp.newFolder("direct_pending"))
        originals = tmp.newFolder("azu_originals")
        dcim = tmp.newFolder("DCIM")
        AzuSafeWrite.tracked = { path -> backupOf.containsKey(path) }
        AzuSafeWrite.onWritten = { path, before, wrote ->
            backupOf[path]?.let { b ->
                val own = AzuTakenKeep.plannedOwn(path) == true
                AzuOriginals.notedMarks(marksOf[b.name], before, wrote, own) { AzuOriginals.hashOf(File(path)) }?.let { marksOf[b.name] = it }
            }
        }
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    // ---------------------------------------------------------------- 情境用的動作（跟 AzuRevertRound10Test 同一套）

    private fun photo(name: String, bytes: ByteArray, time: Long, taken: Taken?): File = File(dcim, name).apply {
        writeBytes(bytes)
        setLastModified(time)
        if (taken != null) store[absolutePath] = taken else store.remove(absolutePath)
    }

    private fun keepOriginal(p: File): File {
        var hash: AzuHash.Copied? = null
        val b = AzuOriginals.copyOriginal(p, originals) { hash = it }!!
        datesOf[b.name] = AzuOriginals.encodeDates(AzuOriginals.Dates(store[p.absolutePath] ?: Taken.Absent, null, appKnown = true))
        marksOf[b.name] = AzuOriginals.encodeMarks(AzuOriginals.Marks(hash!!, hash!!))
        backupOf[p.absolutePath] = b
        return b
    }

    /** 另一張 A 編輯後另存到 [p] 上（編輯器另存時選了已有的檔名）：登記的來源是 A，不是 [p] 自己 */
    private fun savedOverByAnotherPhoto(p: File) {
        val op = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(p.absolutePath, store[p.absolutePath] ?: Taken.Absent, op, source = File(dcim, "A.jpg").absolutePath, own = false)
        assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replace(p, verify = { true }) { it.write(a1); true })
        assertTrue(AzuTakenKeep.commit(p.absolutePath, op))
        // 過了一陣子：這一筆登記早就用掉了
        AzuTakenKeep.forget(listOf(p.absolutePath))
    }

    private fun plan(p: File): AzuOriginals.Revert {
        val b = backupOf.getValue(p.absolutePath)
        return AzuOriginals.planRevert(AzuOriginals.decodeMarks(marksOf[b.name]), AzuOriginals.hashOf(b), AzuOriginals.hashOf(p))
    }

    /** 使用者按「復原成原始照片」、看到問句、按確定 */
    private fun revert(p: File, sdk: Int): AzuOriginals.Reverted {
        val b = backupOf.getValue(p.absolutePath)
        val io = AzuOriginals.RevertIo(
            marks = { AzuOriginals.decodeMarks(marksOf[b.name]) },
            dates = { AzuOriginals.decodeDates(datesOf[b.name]) },
            takenNow = { store[p.absolutePath] ?: Taken.Absent },
            export = { null },
            sdk = sdk,
        )
        return AzuOriginals.revert(p.absolutePath, b, plan(p), io)
    }

    /** 第十輪停手的那個角落：回傳（照片，留著的原圖） */
    private fun stoppedCorner(): Pair<File, File> {
        val b = photo("B.jpg", b0, fileTimeB, null)           // 放在隱藏資料夾：媒體庫沒有它的拍攝時間
        val backup = keepOriginal(b)
        savedOverByAnotherPhoto(b)
        store[b.absolutePath] = Taken.Value(takenA)           // 取消隱藏，系統照現在的內容（A）掃出日期
        assertEquals(AzuOriginals.Revert.InPlace, plan(b))
        assertEquals("Android 8～10 停手", AzuOriginals.Reverted.DateUnsure, revert(b, sdk = 28))
        assertArrayEquals(a1, b.readBytes())
        return b to backup
    }

    /** 假的另存（正式的是 AzuRescueExport.export）：照請求把檔抄到「救回」資料夾，回報存成的檔名 */
    private fun exportFor(p: File): (AzuRescueCopy.Request) -> AzuRescueCopy.Result? = { request ->
        requests.add(request)
        heldInExport = AzuPhotoOp.holds(listOf(p.absolutePath))
        if (exportThrows) throw java.io.IOException("存不進去")
        if (!exportWorks) {
            null
        } else {
            exported.mkdirs()
            val dst = File(exported, request.name)
            request.file.copyTo(dst, overwrite = false)
            AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
        }
    }

    /** 使用者在停手的問句按「是」 */
    private fun saveCopy(p: File, backup: File = backupOf.getValue(p.absolutePath)): AzuOriginals.ExtraCopy =
        AzuOriginals.saveOriginalCopy(
            p.absolutePath, backup,
            marks = { AzuOriginals.decodeMarks(marksOf[backup.name]) },
            export = exportFor(p),
        )

    // ---------------------------------------------------------------- 另存的內容、檔名、時間、日期

    @Test
    fun stoppedRevert_theOriginalCanBeSavedAsACopy_byteForByte() {
        val (b, backup) = stoppedCorner()
        val r = saveCopy(b)
        assertTrue("$r", r is AzuOriginals.ExtraCopy.Saved)
        val saved = (r as AzuOriginals.ExtraCopy.Saved).saved
        assertEquals("Pictures/阿梓相簿救回", saved.to)
        assertEquals(1, requests.size)
        assertEquals("抄的來源是留著的那一份，不是現在這張", backup.absolutePath, requests[0].file.absolutePath)
        assertArrayEquals("另存的是留著的原圖，一個位元組都沒變（EXIF 就在裡面）", b0, File(exported, saved.name).readBytes())
    }

    @Test
    fun copy_isNamedAfterThePhoto_asItsOriginal() {
        val (b, _) = stoppedCorner()
        val saved = (saveCopy(b) as AzuOriginals.ExtraCopy.Saved).saved
        assertEquals("B-原圖.jpg", requests.single().name)
        assertEquals("B-原圖.jpg", saved.name)
    }

    @Test
    fun copy_carriesNoDateTaken_soTheSystemWorksItOut_andNothingIsBorrowed() {
        val (b, _) = stoppedCorner()
        assertEquals("這個路徑在媒體庫裡現在是另一張的日期", Taken.Value(takenA), store[b.absolutePath])
        saveCopy(b)
        // 不帶：匯出那一段把它讀成「沒記」——不登記、不寫、不比，另存的那一份照系統掃描
        assertEquals(AzuDirectJournal.NO_TAKEN, requests.single().taken)
        assertNull(AzuDirectJournal.takenOf(requests.single().taken))
    }

    @Test
    fun copy_keepsTheModifiedTimeOfTheKeptOriginal_notOfTheCurrentPhoto() {
        val (b, backup) = stoppedCorner()
        assertEquals("留著的那一份的修改時間就是原圖的", fileTimeB, backup.lastModified())
        assertFalse("現在這張（編輯後）的修改時間是另一個值", b.lastModified() == fileTimeB)
        saveCopy(b)
        assertEquals(fileTimeB, requests.single().time)
    }

    // ---------------------------------------------------------------- 其他都不動

    @Test
    fun copy_leavesThePhotoAndTheKeptOriginalAlone() {
        val (b, backup) = stoppedCorner()
        val edited = b.lastModified()
        val marksBefore = marksOf[backup.name]
        val datesBefore = datesOf[backup.name]
        assertTrue(saveCopy(b) is AzuOriginals.ExtraCopy.Saved)
        assertArrayEquals("現在這張沒動", a1, b.readBytes())
        assertEquals(edited, b.lastModified())
        assertTrue("留著的原圖還在", backup.isFile)
        assertArrayEquals(b0, backup.readBytes())
        assertEquals(fileTimeB, backup.lastModified())
        assertEquals(marksBefore, marksOf[backup.name])
        assertEquals(datesBefore, datesOf[backup.name])
        assertEquals("媒體庫沒動", Taken.Value(takenA), store[b.absolutePath])
        assertNull("沒有登記任何要放回的拍攝時間", AzuTakenKeep.entryForTest(b.absolutePath))
        assertTrue("沒有留下處理中紀錄", AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun afterTheCopy_theRevertIsStillThere() {
        val (b, _) = stoppedCorner()
        assertTrue(saveCopy(b) is AzuOriginals.ExtraCopy.Saved)
        assertEquals("還是問「要不要復原」", AzuOriginals.Revert.InPlace, plan(b))
        assertEquals("Android 8～10 照舊停手", AzuOriginals.Reverted.DateUnsure, revert(b, sdk = 28))
        // Android 11 以上 App 本來就不寫拍攝時間：照常復原
        val r = revert(b, sdk = 30)
        assertTrue("$r", r is AzuOriginals.Reverted.Restored)
        assertArrayEquals(b0, b.readBytes())
    }

    // ---------------------------------------------------------------- 不該存的、存不出去的

    @Test
    fun damagedBackup_isNotCopied() {
        val (b, backup) = stoppedCorner()
        backup.writeBytes(ByteArray(6000) { 1 })       // 留著的那一份壞了：跟備份時記的雜湊不一樣
        assertEquals(AzuOriginals.ExtraCopy.BackupDamaged, saveCopy(b))
        assertTrue("壞的不另存", requests.isEmpty())
        assertFalse(exported.exists())
        assertArrayEquals(a1, b.readBytes())
    }

    @Test
    fun backupThatCannotBeRead_isNotCopied() {
        val (b, backup) = stoppedCorner()
        assertTrue(backup.delete())
        assertEquals(AzuOriginals.ExtraCopy.BackupDamaged, saveCopy(b, backup))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun copyThatCannotBeSaved_changesNothing() {
        val (b, backup) = stoppedCorner()
        exportWorks = false
        assertEquals(AzuOriginals.ExtraCopy.Failed, saveCopy(b))
        assertEquals(1, requests.size)
        assertTrue(backup.isFile)
        assertArrayEquals(b0, backup.readBytes())
        assertArrayEquals(a1, b.readBytes())
        // 之後存得出去了：再按一次就好
        exportWorks = true
        assertTrue(saveCopy(b) is AzuOriginals.ExtraCopy.Saved)
    }

    @Test
    fun copyThatThrows_countsAsNotSaved() {
        val (b, backup) = stoppedCorner()
        exportThrows = true
        assertEquals(AzuOriginals.ExtraCopy.Failed, saveCopy(b))
        assertTrue(backup.isFile)
        assertArrayEquals(a1, b.readBytes())
    }

    @Test
    fun copy_checksTheBackupFirst_insideThePhotosOperationLock() {
        val (b, backup) = stoppedCorner()
        var marksHeld: Boolean? = null
        var marksBeforeExport: Boolean? = null
        val r = AzuOriginals.saveOriginalCopy(
            b.absolutePath, backup,
            marks = {
                marksHeld = AzuPhotoOp.holds(listOf(b.absolutePath))
                marksBeforeExport = requests.isEmpty()
                AzuOriginals.decodeMarks(marksOf[backup.name])
            },
            export = exportFor(b),
        )
        assertTrue(r is AzuOriginals.ExtraCopy.Saved)
        assertEquals("核對留著的原圖時拿著這張的操作鎖", true, marksHeld)
        assertEquals("先核對才另存", true, marksBeforeExport)
        assertEquals("另存時也拿著", true, heldInExport)
        assertFalse("做完就放掉", AzuPhotoOp.holds(listOf(b.absolutePath)))
    }

    // ---------------------------------------------------------------- 照片是不是放在隱藏的位置

    private val asked = ArrayList<String>()

    private fun hidden(path: String, noMediaIn: Set<String> = emptySet()): Boolean =
        AzuOriginals.inHiddenPlace(path) { dir ->
            asked.add(dir)
            dir in noMediaIn
        }

    @Test
    fun hiddenPlace_aNameStartingWithADot_anywhereOnThePath() {
        assertTrue("隱藏的檔（檔名前面加點）", hidden("/storage/emulated/0/DCIM/.B.jpg"))
        assertTrue("隱藏的資料夾", hidden("/storage/emulated/0/Pictures/.private/B.jpg"))
        assertTrue("上面某一層是隱藏的資料夾", hidden("/storage/emulated/0/.secret/Trip/B.jpg"))
        assertFalse(hidden("/storage/emulated/0/DCIM/B.jpg"))
        assertFalse("點在名字中間的不算", hidden("/storage/emulated/0/DCIM/a.b/B.v2.jpg"))
    }

    @Test
    fun hiddenPlace_aFolderWithNoMedia_atAnyLevel() {
        assertTrue(hidden("/storage/emulated/0/DCIM/Trip/B.jpg", setOf("/storage/emulated/0/DCIM/Trip")))
        assertTrue("上面某一層有 .nomedia", hidden("/storage/emulated/0/DCIM/Trip/B.jpg", setOf("/storage/emulated/0/DCIM")))
        assertFalse("別的資料夾的不算", hidden("/storage/emulated/0/DCIM/Trip/B.jpg", setOf("/storage/emulated/0/DCIM/Other")))
    }

    @Test
    fun hiddenPlace_asksEachFolderOnThePath_notThePhotoItself() {
        assertFalse(hidden("/storage/emulated/0/DCIM/B.jpg"))
        assertEquals(listOf("/storage", "/storage/emulated", "/storage/emulated/0", "/storage/emulated/0/DCIM"), asked)
    }

    @Test
    fun hiddenPlace_whenItCannotBeChecked_countsAsHidden() {
        // 多提醒一句沒有壞處；少提醒的話，使用者藏起來的照片就不知不覺多了一份別人看得到的
        assertTrue(AzuOriginals.inHiddenPlace("/storage/emulated/0/DCIM/B.jpg") { throw SecurityException("不給看") })
    }

    @Test
    fun realCode_hiddenPlace_looksForTheNoMediaFile() {
        assertTrue(orig.contains("fun inHiddenPlace(path: String, hasNoMedia: (String) -> Boolean = { File(it, \".nomedia\").exists() }): Boolean = try {"))
    }

    // ---------------------------------------------------------------- 看圖頁接的是不是這一套

    @Test
    fun realCode_theStop_saysWhy_thenAsksBeforeSaving() {
        val confirmed = pager.substringAfter("private fun azuRevertConfirmed(").substringBefore("\n    private fun ")
        assertTrue(confirmed.contains("AzuOriginals.Reverted.DateUnsure -> azuOfferOriginalCopy(path)"))
        assertFalse("不再只跳一句提示就結束", confirmed.contains("toast(R.string.azu_revert_date_unsure"))
        val offer = pager.substringAfter("private fun azuOfferOriginalCopy(path: String) {").substringBefore("\n    /**")
        assertTrue(offer.length > 200)
        val ask = offer.indexOf("ConfirmationDialog(")
        assertTrue(ask > 0)
        // 問之前把話湊好：停手的原因、要不要另存（存到哪、日期由系統判斷）、照片在隱藏位置才多一句
        assertTrue(offer.indexOf("getString(R.string.azu_revert_date_unsure),") in 0 until ask)
        assertTrue(offer.indexOf("getString(R.string.azu_revert_keep_copy_ask, org.fossify.gallery.azu.AzuRescueExport.shownPath),") in 0 until ask)
        assertTrue(offer.indexOf("if (AzuOriginals.inHiddenPlace(path)) lines.add(getString(R.string.azu_revert_keep_copy_hidden))") in 0 until ask)
        assertTrue(offer.contains("message = lines.joinToString(\"\\n\\n\"),"))
        // 使用者按了「是」才另存：另存只出現在問句的回呼裡，這個函式自己不存
        assertTrue(offer.indexOf("ensureBackgroundThread { azuSaveOriginalCopy(path) }") > ask)
        assertEquals(1, Regex("azuSaveOriginalCopy\\(").findAll(offer).count())
        assertFalse(offer.contains("AzuOriginals.saveOriginalCopy(") || offer.contains("AzuRescueExport.export("))
        // 畫面已經關了、問不了：原因還是要說
        val closed = offer.substringAfter("if (isFinishing || isDestroyed) {").substringBefore("}")
        assertTrue(closed.contains("toast(R.string.azu_revert_date_unsure, Toast.LENGTH_LONG)"))
    }

    @Test
    fun realCode_theCopy_usesTheSameExport_andKeepsTheBackup() {
        val save = pager.substringAfter("private fun azuSaveOriginalCopy(path: String) {").substringBefore("\n    /**")
        assertTrue(save.length > 200)
        assertTrue(save.contains("val r = AzuOriginals.saveOriginalCopy("))
        assertTrue(save.contains("marks = { AzuOriginals.marksFor(this, backup) },"))
        assertTrue(save.contains("export = { request -> org.fossify.gallery.azu.AzuRescueExport.export(this, request) },"))
        // 留著的原圖和它的紀錄不收
        assertFalse(save.contains("settleExported") || save.contains("AzuOriginals.forget(") || save.contains(".delete()"))
        // 存好了用重要通知說（按確定才算看過）；修改時間沒保住也照實說
        val saved = save.substringAfter("is AzuOriginals.ExtraCopy.Saved -> {").substringBefore("\n            }")
        assertTrue(saved.contains("getString(R.string.azu_revert_keep_copy_done, r.saved.to, r.saved.name)"))
        assertTrue(saved.contains("if (!r.saved.timeKept) lines.add(getString(R.string.azu_direct_export_time_lost, 1))"))
        assertTrue(saved.contains("org.fossify.gallery.azu.AzuNotice.postImportant(lines.joinToString(\"\\n\"))"))
        assertTrue(save.contains("AzuOriginals.ExtraCopy.BackupDamaged -> toast(R.string.azu_revert_keep_copy_damaged, Toast.LENGTH_LONG)"))
        assertTrue(save.contains("toast(getString(R.string.azu_revert_copy_failed, org.fossify.gallery.azu.AzuRescueExport.shownPath), Toast.LENGTH_LONG)"))
        // 流程本身：在這張的操作鎖裡，不碰留著的那一份和任何拍攝時間的登記
        val flow = orig.substringAfter("    fun saveOriginalCopy(").substringBefore("\n    /**")
        assertTrue(flow.contains("): ExtraCopy = AzuPhotoOp.run(path) {"))
        assertFalse(flow.contains("settleExported") || flow.contains("forget") || flow.contains(".delete()") || flow.contains("AzuTakenKeep"))
    }

    @Test
    fun theWords_sayWhereItGoes_thatTheDateMayDiffer_andThatAHiddenPhotoBecomesVisible() {
        val ask = line("values-zh-rTW", "azu_revert_keep_copy_ask")
        assertTrue(ask.contains("「%1\$s」") && ask.contains("都不會動") && ask.contains("日期可能跟原本的不一樣"))
        val hiddenLine = line("values-zh-rTW", "azu_revert_keep_copy_hidden")
        assertTrue(hiddenLine.contains("隱藏") && hiddenLine.contains("其他 App 都看得到"))
        val done = line("values-zh-rTW", "azu_revert_keep_copy_done")
        assertTrue(done.contains("「%1\$s」") && done.contains("「%2\$s」") && done.contains("沒有動") && done.contains("也還在"))
        assertTrue(done.contains("日期可能跟原本的不一樣"))
        assertTrue(line("values-zh-rTW", "azu_revert_keep_copy_damaged").contains("沒有另存"))
        assertTrue(line("values", "azu_revert_keep_copy_ask").contains("may show a different date"))
        assertTrue(line("values", "azu_revert_keep_copy_hidden").contains("other apps can see it"))
        assertTrue(line("values", "azu_revert_keep_copy_done").contains("may show a different date"))
        // 兩個語言都有，用到的參數一樣
        for (name in listOf("azu_revert_keep_copy_ask", "azu_revert_keep_copy_hidden", "azu_revert_keep_copy_done", "azu_revert_keep_copy_damaged")) {
            fun params(lang: String) = Regex("%\\d\\$[sd]").findAll(line(lang, name)).map { it.value }.toSortedSet()
            assertEquals(name, params("values-zh-rTW"), params("values"))
        }
        assertEquals(sortedSetOf("%1\$s"), Regex("%\\d\\$[sd]").findAll(ask).map { it.value }.toSortedSet())
    }
}
