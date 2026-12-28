package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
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
import java.io.File

/**
 * azu27 第七輪（Codex 第 11 項；第八節 P0「同一天拍攝的 A 覆蓋 B，再復原 B → 不借用 A 的日期」
 * 「兩張都沒有 EXIF，只有 A 有 MediaStore 日期 → 不借用 A 的日期」）。
 *
 * 「復原成原始照片」照情境順序跑的行為測試：真的檔案、真的寫入（AzuSafeWrite 的交易）、真的拍攝時間登記（AzuTakenKeep）、
 * 真的復原流程（AzuOriginals.revert，看圖頁叫的就是它）。假的只有 App 外面的東西：媒體庫（一張表）、偏好設定（幾張表）、
 * 匯出（抄到一個資料夾）、媒體庫重新掃描。
 *
 * 原本靠「拍攝日期接不接近」認照片（同一天拍的兩張分不出來、兩張都沒有 EXIF 就直接收下現在的日期、備份有記日期的根本不核對）。
 * 現在只認內容：備份時記原圖的雜湊，App 每次寫那張都記「最後寫進去的是哪一份」；現在這張就是那一份才把原圖寫回原位。
 * 證明不了：照片、修改時間、媒體庫的拍攝時間、App 日期表全部不碰，原圖另存一份。
 */
class AzuRevertProofTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val takenB = 1684058400000L          // B：2023-05-14 10:00 拍的
    private val takenA = takenB + 10 * 60_000L   // A：同一天，晚 10 分鐘
    private val y2025 = 1735689600000L
    private val fileTimeB = takenB + 4000L
    private val fileTimeA = takenA + 4000L

    private val b0 = ByteArray(6000) { (it * 31).toByte() }      // B 的原圖
    private val e1 = ByteArray(7000) { (it * 7 + 1).toByte() }   // B 第一次編輯後
    private val e2 = ByteArray(6500) { (it * 13 + 5).toByte() }  // B 第二次編輯後
    private val a0 = ByteArray(5000) { (it * 17 + 3).toByte() }  // 另一張照片 A

    private lateinit var files: File
    private lateinit var originals: File
    private lateinit var dcim: File
    private val exported by lazy { File(tmp.root, "Pictures/阿梓相簿救回") }

    /** 假的媒體庫：路徑 → 拍攝時間（不在表裡 = 沒有這一筆）；[storeFails] = 查詢失敗 */
    private val store = HashMap<String, Taken>()
    private var storeFails = false

    /** 假的偏好設定：路徑 → 留著的原圖；備份檔名 → 身分紀錄、備份時記的日期 */
    private val backupOf = HashMap<String, File>()
    private val marksOf = HashMap<String, String>()
    private val datesOf = HashMap<String, String>()

    private val requests = ArrayList<AzuRescueCopy.Request>()
    private var askedStore = 0
    private val appDates = ArrayList<AzuOriginals.Dates?>()

    @Before
    fun setUp() {
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
        files = tmp.newFolder("app_files")
        AzuSafeWrite.init(files)
        AzuDirectJournal.resetForTest(tmp.newFolder("direct_pending"))
        originals = tmp.newFolder("azu_originals")
        dcim = tmp.newFolder("DCIM")
        // 跟 AzuTempFiles 接的一樣：有留原圖的路徑，App 每次把它的內容換好，都更新「最後寫進去的是哪一份」
        AzuSafeWrite.tracked = { path -> backupOf.containsKey(path) }
        AzuSafeWrite.onWritten = { path, before, wrote ->
            backupOf[path]?.let { b ->
                // azu27 第十輪（Codex 抽查 (a)）：身分紀錄多記「寫進來的是不是照這張自己編輯的」。這個檔的 appSaves 都是覆蓋原檔的編輯、
                // 復原寫回去的也是這個路徑自己的原圖，所以一律是；另存蓋到別張上、照登記分辨的情境在 AzuRevertRound10Test
                AzuOriginals.notedMarks(marksOf[b.name], before, wrote, own = true) { AzuOriginals.hashOf(File(path)) }?.let { marksOf[b.name] = it }
            }
        }
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    // ---------------------------------------------------------------- 情境用的動作

    private fun photo(name: String, bytes: ByteArray, time: Long, taken: Taken?): File = File(dcim, name).apply {
        writeBytes(bytes)
        setLastModified(time)
        if (taken != null) store[absolutePath] = taken else store.remove(absolutePath)
    }

    /**
     * 編輯前留原圖（AzuOriginals.backupOrWhy 做的事，偏好設定換成假的）：抄一份、記下原圖的雜湊和當下的拍攝日期。
     * [azu26] = 上一版留下的備份：那時候還沒有記日期、也沒有身分紀錄
     */
    private fun keepOriginal(p: File, azu26: Boolean = false): File {
        var hash: AzuHash.Copied? = null
        val b = AzuOriginals.copyOriginal(p, originals) { hash = it }!!
        if (!azu26) {
            datesOf[b.name] = AzuOriginals.encodeDates(AzuOriginals.Dates(store[p.absolutePath] ?: Taken.Absent, null, appKnown = true))
            marksOf[b.name] = AzuOriginals.encodeMarks(AzuOriginals.Marks(hash!!, hash!!))
        }
        backupOf[p.absolutePath] = b
        return b
    }

    /** App 編輯後按「儲存」（覆蓋原檔）：真的走 AzuSafeWrite.replace */
    private fun appSaves(p: File, bytes: ByteArray) {
        assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replace(p, verify = { true }) { it.write(bytes); true })
    }

    /** 別的程式（檔案管理員、同步工具）把另一張蓋到這個路徑上：內容、修改時間、媒體庫的拍攝時間都變成那一張的 */
    private fun overwrittenBy(p: File, bytes: ByteArray, time: Long, taken: Taken?) {
        p.writeBytes(bytes)
        p.setLastModified(time)
        if (taken != null) store[p.absolutePath] = taken else store.remove(p.absolutePath)
    }

    private fun dropBackup(path: String) {
        backupOf.remove(path)?.let { b ->
            b.delete()
            marksOf.remove(b.name)
            datesOf.remove(b.name)
        }
    }

    private fun io(
        p: File,
        backup: File,
        sdk: Int = 28,
        exportWorks: Boolean = true,
        dates: () -> AzuOriginals.Dates? = { AzuOriginals.decodeDates(datesOf[backup.name]) },
        write: (File, File, AzuSafeWrite.Stamp, AzuHash.Copied?) -> AzuSafeWrite.Result = { b, t, s, e -> AzuOriginals.writeBack(b, t, s, e) },
        viaSaf: (AzuSafeWrite.Stamp, AzuHash.Copied?) -> AzuSafeWrite.Result = { _, _ -> AzuSafeWrite.Result.NO_DIRECT_ACCESS },
    ) = AzuOriginals.RevertIo(
        marks = { AzuOriginals.decodeMarks(marksOf[backup.name]) },
        dates = dates,
        takenNow = {
            askedStore++
            if (storeFails) Taken.Failed else store[p.absolutePath] ?: Taken.Absent
        },
        export = { request ->
            requests.add(request)
            if (!exportWorks) {
                null
            } else {
                exported.mkdirs()
                val dst = File(exported, request.name)
                request.file.copyTo(dst)
                if (request.time > 0L) dst.setLastModified(request.time)
                AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
            }
        },
        viaSaf = viaSaf,
        restoreAppDate = { appDates.add(it) },
        settleExported = { dropBackup(p.absolutePath) },
        forgetBackup = { dropBackup(p.absolutePath) },
        sdk = sdk,
        write = write,
    )

    /** 看圖頁先核對：決定要問使用者哪一句 */
    private fun plan(p: File): AzuOriginals.Revert {
        val b = backupOf.getValue(p.absolutePath)
        return AzuOriginals.planRevert(AzuOriginals.decodeMarks(marksOf[b.name]), AzuOriginals.hashOf(b), AzuOriginals.hashOf(p))
    }

    /** 使用者按「復原成原始照片」、看到問句、按確定 */
    private fun revert(p: File, sdk: Int = 28, exportWorks: Boolean = true): AzuOriginals.Reverted {
        val b = backupOf.getValue(p.absolutePath)
        return AzuOriginals.revert(p.absolutePath, b, plan(p), io(p, b, sdk, exportWorks))
    }

    /**
     * 媒體庫重新掃描這個路徑（照檔案重填拍攝時間：[scanned]），然後 App 照登記的放回——有提交過的登記才比、才寫
     * （AzuTakenKeep.afterScan 做的事，Android 8～10）
     */
    private fun rescan(p: File, scanned: Taken) {
        store[p.absolutePath] = scanned
        val (has, kept) = AzuTakenKeep.takeForTest(p.absolutePath, System.currentTimeMillis(), null)
        if (!has || kept == null) return
        when (val action = AzuTakenKeep.decide(kept, scanned)) {
            is AzuTakenKeep.Action.Write -> store[p.absolutePath] = Taken.Value(action.millis)
            AzuTakenKeep.Action.WriteNull -> store[p.absolutePath] = Taken.Null
            AzuTakenKeep.Action.None -> {}
        }
    }

    private fun assertNoAppLeftovers() {
        assertTrue("照片資料夾裡沒有暫存檔", dcim.listFiles()!!.none { it.name.endsWith(".azusave.tmp") })
        assertTrue("App 裡沒有留著寫入前的版本", File(files, AzuSafeWrite.RESCUE_DIR).listFiles().isNullOrEmpty())
        assertTrue("沒有處理中紀錄", AzuDirectJournal.all().isEmpty())
    }

    /** 照片這個位置完全沒被碰：內容、修改時間、媒體庫的拍攝時間都還是原樣；沒有登記任何要放回的拍攝時間；App 日期表沒動 */
    private fun assertLeftAlone(p: File, bytes: ByteArray, time: Long, taken: Taken?) {
        assertArrayEquals("內容不動", bytes, p.readBytes())
        assertEquals("修改時間不動", time, p.lastModified())
        assertEquals("媒體庫的拍攝時間不動", taken, store[p.absolutePath])
        assertNull("沒有登記任何要放回的拍攝時間（提交、沒提交的都沒有）", AzuTakenKeep.entryForTest(p.absolutePath))
        assertTrue("App 日期表沒動", appDates.isEmpty())
        assertNoAppLeftovers()
        // 之後媒體庫重新掃描，也不會有任何值被「放回」到這張上
        val scanned = Taken.Value(time)
        rescan(p, scanned)
        assertEquals(scanned, store[p.absolutePath])
    }

    private fun savedOriginal(name: String) = File(exported, name)

    // ---------------------------------------------------------------- P0：同一天拍攝的 A 覆蓋 B，再復原 B

    @Test
    fun sameDayPhotoOverwritesB_oldBackup_revertDoesNotBorrowAsDate() {
        // 上一版留下的備份（沒有記日期）。原本：比拍攝日期，差不到 2 天就當成同一張 → 把原圖寫回去，
        // 並且把「現在這張」（其實是 A）的拍攝時間登記成要放回的值：B 的原圖拿到 A 的日期，A 的內容被蓋掉
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b, azu26 = true)
        appSaves(b, e1)
        overwrittenBy(b, a0, fileTimeA, Taken.Value(takenA))

        assertEquals("問的是「要不要把原圖另存一份」", AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.OLD_BACKUP), plan(b))
        val r = revert(b)
        assertTrue("$r", r is AzuOriginals.Reverted.CopySaved)
        assertEquals("沒問過媒體庫現在的拍攝時間（不拿它來用）", 0, askedStore)
        assertLeftAlone(b, a0, fileTimeA, Taken.Value(takenA))
        // 原圖沒有丟：另存成「B-原圖.jpg」，內容、修改時間是原圖的，不帶 A 的拍攝時間
        assertArrayEquals(b0, savedOriginal("B-原圖.jpg").readBytes())
        assertEquals(fileTimeB, savedOriginal("B-原圖.jpg").lastModified())
        assertEquals("舊版備份沒記日期：另存的那一份讓媒體庫自己照檔案填，不塞 A 的", AzuDirectJournal.NO_TAKEN, requests.single().taken)
        assertEquals("B-原圖.jpg", (r as AzuOriginals.Reverted.CopySaved).saved.name)
        assertFalse("確認存好之後 App 裡那一份才拿掉", backup.exists())
        assertFalse(backupOf.containsKey(b.absolutePath))
    }

    @Test
    fun sameDayPhotoOverwritesB_backupWithDates_revertDoesNotTouchAsPhoto() {
        // Codex 第 11 項情境三：備份有記日期的，原本「有記就直接用」，根本不核對現在這個路徑還是不是那一張——
        // A 的內容會被 B 的原圖蓋掉。現在：現在這張不是 App 最後寫進去的那一份 → 不碰
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        overwrittenBy(b, a0, fileTimeA, Taken.Value(takenA))

        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), plan(b))
        val r = revert(b)
        assertTrue("$r", r is AzuOriginals.Reverted.CopySaved)
        assertEquals(0, askedStore)
        assertLeftAlone(b, a0, fileTimeA, Taken.Value(takenA))
        assertArrayEquals(b0, savedOriginal("B-原圖.jpg").readBytes())
        assertEquals(fileTimeB, savedOriginal("B-原圖.jpg").lastModified())
        assertEquals("另存的那一份帶的是備份當下記的 B 的拍攝時間", AzuDirectJournal.takenCode(Taken.Value(takenB)), requests.single().taken)
        assertFalse(backup.exists())
    }

    // ---------------------------------------------------------------- P0：兩張都沒有 EXIF，只有 A 有 MediaStore 日期

    @Test
    fun neitherHasExif_onlyAHasAStoreDate_oldBackup_revertDoesNotBorrowIt() {
        // B 是截圖：沒有拍攝時間（媒體庫是 NULL）。A 也沒有 EXIF，但媒體庫記了 2025 年的日期。
        // 原本：「兩張都沒有 EXIF 拍攝日期」就算同一張，收下現在這個路徑的 2025 年 → B 的原圖變成 2025 年拍的
        val b = photo("B.png", b0, fileTimeB, Taken.Null)
        keepOriginal(b, azu26 = true)
        appSaves(b, e1)
        overwrittenBy(b, a0, fileTimeA, Taken.Value(y2025))

        val r = revert(b)
        assertTrue("$r", r is AzuOriginals.Reverted.CopySaved)
        assertEquals(0, askedStore)
        assertLeftAlone(b, a0, fileTimeA, Taken.Value(y2025))
        assertArrayEquals(b0, savedOriginal("B-原圖.png").readBytes())
        assertEquals("另存的原圖不帶 A 的 2025 年", AzuDirectJournal.NO_TAKEN, requests.single().taken)
    }

    @Test
    fun neitherHasExif_onlyAHasAStoreDate_backupWithDates_revertDoesNotBorrowIt() {
        val b = photo("B.png", b0, fileTimeB, Taken.Null)
        keepOriginal(b)
        appSaves(b, e1)
        overwrittenBy(b, a0, fileTimeA, Taken.Value(y2025))

        val r = revert(b)
        assertTrue("$r", r is AzuOriginals.Reverted.CopySaved)
        assertLeftAlone(b, a0, fileTimeA, Taken.Value(y2025))
        assertEquals("另存的原圖帶的是備份當下記的「沒有拍攝時間」，不是 A 的 2025 年", AzuDirectJournal.takenCode(Taken.Null), requests.single().taken)
    }

    @Test
    fun oldBackup_evenWhenNobodyElseTouchedThePhoto_isSavedAsACopy() {
        // 上一版留下的備份沒有記「App 最後寫進去的是哪一份」：就算其實沒有人動過，也證明不了，一樣不蓋、另存。
        // （日期接近、大小一樣、修改時間對得上都不算證明）
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        keepOriginal(b, azu26 = true)
        appSaves(b, e1)
        val edited = b.lastModified()
        store[b.absolutePath] = Taken.Value(takenB)

        assertTrue(revert(b) is AzuOriginals.Reverted.CopySaved)
        assertLeftAlone(b, e1, edited, Taken.Value(takenB))
        assertArrayEquals(b0, savedOriginal("B-原圖.jpg").readBytes())
    }

    // ---------------------------------------------------------------- 證明得了：寫回原位，日期是備份當下記的

    @Test
    fun editedByTheApp_revertsInPlace_withTheDatesRecordedAtBackupTime() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        val edited = b.lastModified()
        assertEquals(fileTimeB + 1000L, edited)
        // 編輯後媒體庫重新掃描過，拍攝時間已經不是原本的了
        store[b.absolutePath] = Taken.Value(edited)

        assertEquals(AzuOriginals.Revert.InPlace, plan(b))
        val r = revert(b)
        assertTrue("$r", r is AzuOriginals.Reverted.Restored)
        assertArrayEquals("原圖寫回原位，一個位元都不差", b0, b.readBytes())
        assertEquals("修改時間：復原前的 + 1 秒（不是改回原圖的）", edited + 1000L, b.lastModified())
        val stamp = (r as AzuOriginals.Reverted.Restored).stamp
        assertEquals(edited + 1000L, stamp.time)
        assertTrue(stamp.applied)
        assertEquals("有記日期就不用問現在的", 0, askedStore)
        val entry = AzuTakenKeep.entryForTest(b.absolutePath)
        assertNotNull("登記了要放回的拍攝時間", entry)
        assertEquals("是備份當下記的值，不是復原前這張的", Taken.Value(takenB), entry!!.second)
        assertTrue("寫好了才提交", entry.third)
        assertEquals("App 日期表放回備份時的樣子", 1, appDates.size)
        assertEquals(Taken.Value(takenB), appDates[0]!!.store)
        assertTrue("留著的原圖這時候還在（畫面收尾才拿掉）", backup.isFile)
        assertTrue("沒有另存", requests.isEmpty())
        assertNoAppLeftovers()
        // 媒體庫重新掃描（照檔案時間重填）之後，App 把備份時記的值放回去
        rescan(b, Taken.Value(edited + 1000L))
        assertEquals(Taken.Value(takenB), store[b.absolutePath])
    }

    @Test
    fun editedTwiceByTheApp_theChainHolds_revertsInPlace() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        assertEquals("第一次存完，記的是 e1", AzuOriginals.hashOf(b), AzuOriginals.decodeMarks(marksOf[backup.name])!!.last)
        appSaves(b, e2)
        assertEquals("第二次存完，接到 e2", AzuOriginals.hashOf(b), AzuOriginals.decodeMarks(marksOf[backup.name])!!.last)
        assertEquals("原圖的雜湊不變", AzuOriginals.hashOf(backup), AzuOriginals.decodeMarks(marksOf[backup.name])!!.original)

        assertTrue(revert(b) is AzuOriginals.Reverted.Restored)
        assertArrayEquals(b0, b.readBytes())
        assertEquals(fileTimeB + 3000L, b.lastModified())
    }

    @Test
    fun changedOutsideTheAppBetweenTwoEdits_theChainIsBroken_evenIfTheAppWroteLast() {
        // App 存了 e1 → 別的程式把這個路徑換成 A → 使用者又用 App 編輯（編的其實是 A）存成 e2。
        // 現在這張確實是 App 最後寫的，但它是照 A 編出來的，不是照留著的那份原圖：不能把 B 的原圖蓋回去
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        overwrittenBy(b, a0, fileTimeA, Taken.Value(takenA))
        appSaves(b, e2)
        val edited = b.lastModified()
        assertNull("寫入前不是上次記的那一份：記成接不上了", AzuOriginals.decodeMarks(marksOf[backup.name])!!.last)

        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), plan(b))
        assertTrue(revert(b) is AzuOriginals.Reverted.CopySaved)
        assertLeftAlone(b, e2, edited, Taken.Value(takenA))
        assertArrayEquals(b0, savedOriginal("B-原圖.jpg").readBytes())
    }

    @Test
    fun brokenChain_staysBroken_afterLaterEdits() {
        // 接不上了之後 App 再存幾次也不會自己接回去
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        overwrittenBy(b, a0, fileTimeA, Taken.Value(takenA))
        appSaves(b, e2)
        appSaves(b, e1)
        assertNull(AzuOriginals.decodeMarks(marksOf[backup.name])!!.last)
        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), plan(b))
    }

    // ---------------------------------------------------------------- 不用寫、不能寫的

    @Test
    fun contentAlreadyEqualsTheOriginal_nothingIsWritten() {
        // 上一次存檔沒寫成（照片還是原圖）但原圖備份留著：按復原不會再寫一次、不會動修改時間和日期
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)

        assertEquals(AzuOriginals.Revert.AlreadyOriginal, plan(b))
        assertEquals(AzuOriginals.Reverted.Already, revert(b))
        assertFalse("留著的那一份拿掉", backup.exists())
        assertLeftAlone(b, b0, fileTimeB, Taken.Value(takenB))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun backupNoLongerMatchesWhatWasRecorded_nothingIsDone() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        val edited = b.lastModified()
        // 留著的原圖壞了（少了後半）
        backup.writeBytes(b0.copyOf(3000))

        assertEquals(AzuOriginals.Revert.BackupDamaged, plan(b))
        assertEquals(AzuOriginals.Reverted.BackupDamaged, revert(b))
        assertLeftAlone(b, e1, edited, Taken.Value(takenB))
        assertTrue("壞掉的那一份不另存、也不刪", requests.isEmpty() && backup.isFile)
    }

    @Test
    fun photoChangedAfterTheUserConfirmed_nothingIsDone() {
        // 問句跳出來的時候證明得了（問「要不要復原」），使用者按確定之前照片被換掉：不能照舊把原圖蓋上去，也不改問別的就直接做
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        val confirmed = plan(b)
        assertEquals(AzuOriginals.Revert.InPlace, confirmed)
        overwrittenBy(b, a0, fileTimeA, Taken.Value(takenA))

        assertEquals(AzuOriginals.Reverted.Changed, AzuOriginals.revert(b.absolutePath, backup, confirmed, io(b, backup)))
        assertLeftAlone(b, a0, fileTimeA, Taken.Value(takenA))
        assertTrue("原圖還留著，沒有另存", backup.isFile && requests.isEmpty())
    }

    @Test
    fun photoChangedBetweenTheCheckAndTheWrite_isNotOverwritten() {
        // 鎖裡核對過了、正要寫的那一刻被別的程式換掉（別的程式不拿 App 的鎖）：打開之前存下來的寫入前版本不是核對過的那一份 → 不寫
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        val io = io(b, backup, dates = {
            overwrittenBy(b, a0, fileTimeA, Taken.Value(takenA))
            AzuOriginals.decodeDates(datesOf[backup.name])
        })
        val r = AzuOriginals.revert(b.absolutePath, backup, AzuOriginals.Revert.InPlace, io)
        assertTrue("$r", r is AzuOriginals.Reverted.WriteFailed)
        assertEquals("說得出原因", AzuSafeWrite.Why.CHANGED, (r as AzuOriginals.Reverted.WriteFailed).stamp.direct?.why)
        assertLeftAlone(b, a0, fileTimeA, Taken.Value(takenA))
        assertTrue(backup.isFile)
    }

    @Test
    fun exportFails_theOriginalStaysInTheApp_andCanBeSavedLater() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b, azu26 = true)
        appSaves(b, e1)
        val edited = b.lastModified()

        assertEquals(AzuOriginals.Reverted.CopyFailed, revert(b, exportWorks = false))
        assertTrue("存不出去：App 裡那一份不能刪", backup.isFile && backupOf.containsKey(b.absolutePath))
        assertArrayEquals(e1, b.readBytes())
        assertEquals(edited, b.lastModified())
        // 之後再按一次，存得出去了
        assertTrue(revert(b) is AzuOriginals.Reverted.CopySaved)
        assertArrayEquals(b0, savedOriginal("B-原圖.jpg").readBytes())
        assertFalse(backup.exists())
    }

    // ---------------------------------------------------------------- 備份時沒記到日期（照理不會發生；記到的值讀不懂時）

    @Test
    fun noRecordedDate_android9_keepsTheCurrentValue_orStopsWhenItCannotBeRead() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        val edited = b.lastModified()
        datesOf.remove(backup.name)
        store[b.absolutePath] = Taken.Value(edited)
        // 查不到現在的拍攝時間：Android 8～10 不寫（寫了就放不回去）
        storeFails = true
        assertEquals(AzuOriginals.Reverted.DateUnsure, revert(b, sdk = 28))
        assertEquals(1, askedStore)
        assertArrayEquals(e1, b.readBytes())
        assertEquals(edited, b.lastModified())
        assertNull(AzuTakenKeep.entryForTest(b.absolutePath))
        // 查得到：這張已經用內容證明是照這份原圖編輯出來的，保留它現在的值
        storeFails = false
        assertTrue(revert(b, sdk = 28) is AzuOriginals.Reverted.Restored)
        assertEquals(2, askedStore)
        assertArrayEquals(b0, b.readBytes())
        val entry = AzuTakenKeep.entryForTest(b.absolutePath)!!
        assertEquals("保留的是這張現在的值", Taken.Value(edited), entry.second)
        assertTrue(entry.third)
        assertEquals("沒有備份時記的 App 日期：交給收尾的也是「沒有」（不動 App 日期表）", listOf<AzuOriginals.Dates?>(null), appDates)
    }

    // ---------------------------------------------------------------- 不能直接寫的位置（記憶卡）

    @Test
    fun cannotWriteDirectly_sdCardPathWorks_commitsTheDate() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        val expectSeen = ArrayList<AzuHash.Copied?>()
        val io = io(
            b, backup,
            write = { _, _, _, _ -> AzuSafeWrite.Result.NO_DIRECT_ACCESS },
            viaSaf = { _, expect ->
                expectSeen.add(expect)
                b.writeBytes(backup.readBytes())
                AzuSafeWrite.Result.OK
            },
        )
        val e1Hash = AzuHash.Copied(e1.size.toLong(), AzuHash.sha256(e1))
        assertTrue(AzuOriginals.revert(b.absolutePath, backup, AzuOriginals.Revert.InPlace, io) is AzuOriginals.Reverted.Restored)
        assertEquals("記憶卡那條路也拿到「要蓋掉的應該是哪一份」", listOf<AzuHash.Copied?>(e1Hash), expectSeen)
        assertArrayEquals(b0, b.readBytes())
        assertEquals(Taken.Value(takenB) to true, AzuTakenKeep.entryForTest(b.absolutePath)!!.let { it.second to it.third })
        assertEquals(1, appDates.size)
    }

    @Test
    fun cannotWriteDirectly_sdCardPathFails_forgetsOnlyItsOwnDate() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        val edited = b.lastModified()
        val io = io(b, backup, write = { _, _, _, _ -> AzuSafeWrite.Result.NO_DIRECT_ACCESS }, viaSaf = { _, _ -> AzuSafeWrite.Result.FAILED })
        assertTrue(AzuOriginals.revert(b.absolutePath, backup, AzuOriginals.Revert.InPlace, io) is AzuOriginals.Reverted.WriteFailed)
        assertArrayEquals(e1, b.readBytes())
        assertEquals(edited, b.lastModified())
        assertNull("沒寫成：登記的拍攝時間拿掉", AzuTakenKeep.entryForTest(b.absolutePath))
        assertTrue(appDates.isEmpty() && backup.isFile)
    }

    @Test
    fun sdCardPathCannotConfirm_isPending_keepsTheBackupAndDoesNotFallBack() {
        // azu27 第十六輪（Codex 抽查第十五輪 A1）：記憶卡那條路換上了卻核對不了（待確認）——不算復原成功（留著的原圖不拿掉、
        // App 日期表不動、拍攝時間不提交），也不可以交給「直接寫」再寫一次。結果比名字：PENDING、WritePending 是這輪才有的
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appSaves(b, e1)
        val pending = AzuSafeWrite.Result.valueOf("PENDING")
        val io = io(b, backup, write = { _, _, _, _ -> AzuSafeWrite.Result.NO_DIRECT_ACCESS }, viaSaf = { _, _ -> pending })
        val r = AzuOriginals.revert(b.absolutePath, backup, AzuOriginals.Revert.InPlace, io)
        assertEquals("WritePending", r::class.simpleName)
        assertNull("登記的拍攝時間拿掉（之後由救回照紀錄寫）", AzuTakenKeep.entryForTest(b.absolutePath))
        assertTrue("留著的原圖還在、App 日期表沒動", appDates.isEmpty() && backup.isFile)
    }

    @Test
    fun onlyTheAskFirstDirectWriteIsLeft_handsOverWithTheDateStillPending() {
        // 改名換不上、記憶卡那條路也不行（或出錯）：只剩要先問授權的直接寫，交給畫面。登記的拍攝時間還沒提交，交接時要帶著
        for (viaSaf in listOf<(AzuSafeWrite.Stamp, AzuHash.Copied?) -> AzuSafeWrite.Result>(
            { _, _ -> AzuSafeWrite.Result.NO_DIRECT_ACCESS },
            { _, _ -> throw IllegalStateException("記憶卡被拔掉") },
        )) {
            AzuTakenKeep.clearForTest()
            val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
            val backup = keepOriginal(b)
            appSaves(b, e1)
            val before = AzuPhotoOp.versionOf(b.absolutePath)
            val io = io(b, backup, write = { _, _, _, _ -> AzuSafeWrite.Result.NO_DIRECT_ACCESS }, viaSaf = viaSaf)
            val r = AzuOriginals.revert(b.absolutePath, backup, AzuOriginals.Revert.InPlace, io)
            assertTrue("$r", r is AzuOriginals.Reverted.NeedsDirect)
            r as AzuOriginals.Reverted.NeedsDirect
            assertArrayEquals("還沒寫", e1, b.readBytes())
            assertEquals("等授權之前看到的版本（回來要再比）", before, r.seen)
            assertEquals("要蓋掉的應該是哪一份", AzuHash.Copied(e1.size.toLong(), AzuHash.sha256(e1)), r.expect)
            assertEquals(Taken.Value(takenB), r.dates!!.store)
            val entry = AzuTakenKeep.entryForTest(b.absolutePath)!!
            assertEquals("登記的就是交接出去的那一筆", r.takenOp, entry.first)
            assertEquals(Taken.Value(takenB), entry.second)
            assertFalse("還沒寫成，不能先提交", entry.third)
            assertTrue(appDates.isEmpty())
            dropBackup(b.absolutePath)
        }
    }

    // ---------------------------------------------------------------- 身分紀錄本身

    @Test
    fun marks_roundTrip_andRejectGarbage() {
        val h1 = AzuHash.Copied(6000L, AzuHash.sha256(b0))
        val h2 = AzuHash.Copied(7000L, AzuHash.sha256(e1))
        for (m in listOf(AzuOriginals.Marks(h1, h1), AzuOriginals.Marks(h1, h2), AzuOriginals.Marks(h1, null))) {
            assertEquals(m, AzuOriginals.decodeMarks(AzuOriginals.encodeMarks(m)))
        }
        // 沒有記（舊版備份）、讀不懂：一律當成沒有紀錄（之後只會另存，不會蓋錯）
        val good = AzuOriginals.encodeMarks(AzuOriginals.Marks(h1, h2))
        listOf(
            null, 123L, "", "o:1:abc|l:-", good.replace("o:", "x:"), good.substringBefore('|'), "$good|extra",
            good.replace(h1.sha, h1.sha.uppercase()), good.replace(h1.sha, h1.sha.dropLast(1)), good.replace("o:6000", "o:-1"),
            good.replace("l:7000", "l:seven"),
        ).forEach { assertNull("$it", AzuOriginals.decodeMarks(it)) }
        // azu27 第十輪（Codex 抽查 (a)）：多一段「App 寫進來的每一份是不是都是照這張自己編輯的」。是、不是都存得回來；
        // 第七～九輪記的（只有前兩段）照樣讀得進來，但那一項當成「不是」（證明不了）；上面的 "$good|extra" 現在是四段，一樣不認
        for (m in listOf(AzuOriginals.Marks(h1, h2, own = false), AzuOriginals.Marks(h1, null, own = false), AzuOriginals.Marks(h1, h2, own = true))) {
            assertEquals(m, AzuOriginals.decodeMarks(AzuOriginals.encodeMarks(m)))
        }
        assertTrue(good.endsWith("|self:1"))
        assertEquals(AzuOriginals.Marks(h1, h2, own = false), AzuOriginals.decodeMarks(good.removeSuffix("|self:1")))
    }

    @Test
    fun marks_onlyAdvanceWhenTheAppSawItsOwnLastWrite() {
        val o = AzuHash.Copied(6000L, AzuHash.sha256(b0))
        val x = AzuHash.Copied(7000L, AzuHash.sha256(e1))
        val y = AzuHash.Copied(6500L, AzuHash.sha256(e2))
        val fresh = AzuOriginals.Marks(o, o)
        // azu27 第十輪：nextMarks 多一個必填的 own（這次寫的是不是照這張自己編輯的）。這裡都是覆蓋原檔的編輯（own = true），
        // 斷言沒有變；own 那一項自己的規則在 AzuRevertRound10Test
        assertEquals(AzuOriginals.Marks(o, x), AzuOriginals.nextMarks(fresh, before = o, wrote = x, own = true))
        assertEquals(AzuOriginals.Marks(o, y), AzuOriginals.nextMarks(AzuOriginals.Marks(o, x), before = x, wrote = y, own = true))
        // 寫入前不是上次記的那一份、沒看到寫入前的內容、不知道寫了什麼：接不上
        assertEquals(AzuOriginals.Marks(o, null), AzuOriginals.nextMarks(AzuOriginals.Marks(o, x), before = o, wrote = y, own = true))
        assertEquals(AzuOriginals.Marks(o, null), AzuOriginals.nextMarks(AzuOriginals.Marks(o, x), before = null, wrote = y, own = true))
        assertEquals(AzuOriginals.Marks(o, null), AzuOriginals.nextMarks(AzuOriginals.Marks(o, x), before = x, wrote = null, own = true))
        // 已經接不上的不會自己接回去
        assertEquals(AzuOriginals.Marks(o, null), AzuOriginals.nextMarks(AzuOriginals.Marks(o, null), before = x, wrote = y, own = true))
    }

    @Test
    fun notedMarks_usesTheFileWhenTheWriterDidNotHashWhatItWrote() {
        val o = AzuHash.Copied(6000L, AzuHash.sha256(b0))
        val x = AzuHash.Copied(7000L, AzuHash.sha256(e1))
        val raw = AzuOriginals.encodeMarks(AzuOriginals.Marks(o, o))
        // 改名換上的那條不另外算寫了什麼（wrote = null）：讀照片現在的內容
        // azu27 第十輪：notedMarks 多一個必填的 own（同上，這裡都是 own = true，斷言沒有變）
        assertEquals(AzuOriginals.encodeMarks(AzuOriginals.Marks(o, x)), AzuOriginals.notedMarks(raw, before = o, wrote = null, own = true) { x })
        assertEquals("讀不到就記成接不上", AzuOriginals.encodeMarks(AzuOriginals.Marks(o, null)), AzuOriginals.notedMarks(raw, before = o, wrote = null, own = true) { null })
        var read = 0
        assertEquals(AzuOriginals.encodeMarks(AzuOriginals.Marks(o, x)), AzuOriginals.notedMarks(raw, before = o, wrote = x, own = true) { read++; null })
        assertEquals("知道寫了什麼就不用再讀一次檔", 0, read)
        assertNull("舊版備份沒有紀錄：不會憑空生出一筆", AzuOriginals.notedMarks(null, before = o, wrote = x, own = true) { x })
        assertNull("沒有變就不用重寫", AzuOriginals.notedMarks(AzuOriginals.encodeMarks(AzuOriginals.Marks(o, null)), before = o, wrote = x, own = true) { x })
    }

    @Test
    fun planRevert_onlyContentCounts() {
        val o = AzuHash.Copied(6000L, AzuHash.sha256(b0))
        val x = AzuHash.Copied(7000L, AzuHash.sha256(e1))
        val z = AzuHash.Copied(5000L, AzuHash.sha256(a0))
        val sameSizeAsX = AzuHash.Copied(7000L, AzuHash.sha256(e2))
        val proven = AzuOriginals.Marks(o, x)
        assertEquals(AzuOriginals.Revert.InPlace, AzuOriginals.planRevert(proven, backup = o, current = x))
        assertEquals("大小一樣、內容不同不算", AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), AzuOriginals.planRevert(proven, o, sameSizeAsX))
        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), AzuOriginals.planRevert(proven, o, z))
        assertEquals("照片讀不到", AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), AzuOriginals.planRevert(proven, o, null))
        assertEquals("接不上了", AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), AzuOriginals.planRevert(AzuOriginals.Marks(o, null), o, x))
        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.OLD_BACKUP), AzuOriginals.planRevert(null, o, x))
        assertEquals(AzuOriginals.Revert.AlreadyOriginal, AzuOriginals.planRevert(proven, o, o))
        assertEquals("舊版備份也一樣：內容已經是原圖就不用寫", AzuOriginals.Revert.AlreadyOriginal, AzuOriginals.planRevert(null, o, o))
        assertEquals("備份讀不到", AzuOriginals.Revert.BackupDamaged, AzuOriginals.planRevert(proven, null, x))
        assertEquals("備份跟當初記的不一樣", AzuOriginals.Revert.BackupDamaged, AzuOriginals.planRevert(proven, z, x))
        assertEquals("備份壞了優先（就算照片剛好等於壞掉的那一份）", AzuOriginals.Revert.BackupDamaged, AzuOriginals.planRevert(proven, z, z))
    }

    @Test
    fun copyOriginal_reportsTheHashItVerified() {
        val src = photo("S.jpg", b0, fileTimeB, null)
        var hash: AzuHash.Copied? = null
        val b = AzuOriginals.copyOriginal(src, originals) { hash = it }!!
        assertArrayEquals(b0, b.readBytes())
        assertEquals(AzuHash.Copied(b0.size.toLong(), AzuHash.sha256(b0)), hash)
        assertEquals(fileTimeB, b.lastModified())
        assertTrue(b.name.endsWith(".jpg"))
        // 抄不成不留半份、也不回報雜湊
        hash = null
        assertNull(AzuOriginals.copyOriginal(File(dcim, "沒有這張.jpg"), originals) { hash = it })
        assertNull(hash)
        assertEquals(1, originals.listFiles()!!.size)
    }
}
