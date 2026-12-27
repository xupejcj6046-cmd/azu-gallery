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
 * azu27 第十輪（Codex 抽查 (a)）：照片放在隱藏資料夾時建的原圖備份，取消隱藏後「復原成原始照片」把拍攝時間清空。
 *
 * 隱藏資料夾裡的照片，媒體庫沒有它的拍攝時間（那一筆不是圖片，系統沒替它算）；那時建的備份記到的是「沒有這一筆」。
 * 第六輪把「沒有這一筆」跟「0」一樣當成「原圖本來就沒有拍攝日期」、復原時放回 NULL——為的是不借到別張的日期
 * （另一張另存蓋過來之後，這個路徑現在的值是那一張的）。結果取消隱藏、系統掃出日期之後復原，這張自己的日期也被寫成空的。
 *
 * 這兩種情況在紀錄上本來一模一樣（備份時沒有這一筆、現在有值）。現在身分紀錄多記一項：App 寫進這個路徑的每一份，
 * 是不是都是照這張自己編輯出來的（own；各個寫入動作登記拍攝時間時說明，見 commons 的 AzuTakenOwnTest）。
 * - 備份時確定記到的值（有值、第十輪起記的 NULL、0 改放 NULL）：照舊放回。
 * - 不知道原圖當初是什麼（沒有這一筆、查詢失敗、舊版記的 NULL、紀錄作廢）：沿用現在的值，但 Android 8～10 要 own 才沿用；
 *   不是 own 就停手（什麼都不寫、原圖留著）。現在的值本身是「沒有這一筆」或 0 的不會寫，照做。Android 11 以上本來就不寫，照做。
 *
 * 跟 AzuRevertProofTest 一樣照情境順序跑：真的檔案、真的寫入（AzuSafeWrite）、真的登記（AzuTakenKeep）、真的復原流程
 * （AzuOriginals.revert）。假的只有媒體庫（一張表）和偏好設定（幾張表）。這裡的寫入照正式流程的順序：先登記、寫、寫好才提交。
 */
class AzuRevertRound10Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private val orig by lazy { code("azu/AzuOriginals.kt") }

    private val takenB = 1684058400000L          // B：2023-05-14 10:00 拍的
    private val takenA = takenB + 10 * 60_000L   // 另一張 A：同一天，晚 10 分鐘
    private val fileTimeB = takenB + 4000L

    private val b0 = ByteArray(6000) { (it * 31).toByte() }      // B 的原圖
    private val e1 = ByteArray(7000) { (it * 7 + 1).toByte() }   // B 編輯後
    private val e2 = ByteArray(6500) { (it * 13 + 5).toByte() }  // B 再編輯一次
    private val a1 = ByteArray(5000) { (it * 17 + 3).toByte() }  // 另一張 A 編輯後（另存到 B 的路徑上）

    private val o = AzuHash.Copied(6000L, AzuHash.sha256(b0))
    private val x = AzuHash.Copied(7000L, AzuHash.sha256(e1))
    private val y = AzuHash.Copied(6500L, AzuHash.sha256(e2))

    private lateinit var files: File
    private lateinit var originals: File
    private lateinit var dcim: File
    private val exported by lazy { File(tmp.root, "Pictures/阿梓相簿救回") }

    /** 假的媒體庫：路徑 → 拍攝時間（不在表裡 = 沒有這一筆，例如照片放在隱藏資料夾）；[storeFails] = 查詢失敗 */
    private val store = HashMap<String, Taken>()
    private var storeFails = false

    private val backupOf = HashMap<String, File>()
    private val marksOf = HashMap<String, String>()
    private val datesOf = HashMap<String, String>()
    private val requests = ArrayList<AzuRescueCopy.Request>()
    private var askedStore = 0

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
        // 跟正式的 AzuOriginals.noteWritten 同樣兩句（那兩句在 realCode_noteWritten_… 釘住）：
        // 這次寫進來的是不是照這張自己的，看寫之前登記、還沒提交的那一筆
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

    // ---------------------------------------------------------------- 情境用的動作

    private fun photo(name: String, bytes: ByteArray, time: Long, taken: Taken?): File = File(dcim, name).apply {
        writeBytes(bytes)
        setLastModified(time)
        if (taken != null) store[absolutePath] = taken else store.remove(absolutePath)
    }

    /** 編輯前留原圖（AzuOriginals.backupOrWhy 做的事，偏好設定換成假的）：記的日期、身分紀錄都是現在這一版的格式 */
    private fun keepOriginal(p: File): File {
        var hash: AzuHash.Copied? = null
        val b = AzuOriginals.copyOriginal(p, originals) { hash = it }!!
        datesOf[b.name] = AzuOriginals.encodeDates(AzuOriginals.Dates(store[p.absolutePath] ?: Taken.Absent, null, appKnown = true))
        marksOf[b.name] = AzuOriginals.encodeMarks(AzuOriginals.Marks(hash!!, hash!!))
        backupOf[p.absolutePath] = b
        return b
    }

    /**
     * App 改寫 [p] 的內容，照正式流程的順序：先登記拍攝時間（[own] = 寫進去的是不是照 [p] 自己編輯的；null = 這條路沒登記）、
     * 寫（AzuSafeWrite.replace）、寫好了才提交
     */
    private fun appWrites(p: File, bytes: ByteArray, own: Boolean?, source: String? = null) {
        val op = AzuTakenKeep.newOp()
        if (own != null) AzuTakenKeep.keep(p.absolutePath, store[p.absolutePath] ?: Taken.Absent, op, source = source, own = own)
        assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replace(p, verify = { true }) { it.write(bytes); true })
        if (own != null) assertTrue(AzuTakenKeep.commit(p.absolutePath, op))
    }

    /** 另一張 A 編輯後另存到 [p] 上（編輯器另存時選了已有的檔名）：登記的來源是 A，不是 [p] 自己 */
    private fun savedOverByAnotherPhoto(p: File) = appWrites(p, a1, own = false, source = File(dcim, "A.jpg").absolutePath)

    /** 過了一陣子：上一個動作登記的那一筆早就用掉、過期了（之後看到的登記都是復原自己的） */
    private fun settle(p: File) = AzuTakenKeep.forget(listOf(p.absolutePath))

    private fun marks(backup: File) = AzuOriginals.decodeMarks(marksOf[backup.name])!!

    private fun io(p: File, backup: File, sdk: Int) = AzuOriginals.RevertIo(
        marks = { AzuOriginals.decodeMarks(marksOf[backup.name]) },
        dates = { AzuOriginals.decodeDates(datesOf[backup.name]) },
        takenNow = {
            askedStore++
            if (storeFails) Taken.Failed else store[p.absolutePath] ?: Taken.Absent
        },
        export = { request ->
            requests.add(request)
            exported.mkdirs()
            val dst = File(exported, request.name)
            request.file.copyTo(dst, overwrite = true)
            AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
        },
        sdk = sdk,
    )

    private fun plan(p: File): AzuOriginals.Revert {
        val b = backupOf.getValue(p.absolutePath)
        return AzuOriginals.planRevert(AzuOriginals.decodeMarks(marksOf[b.name]), AzuOriginals.hashOf(b), AzuOriginals.hashOf(p))
    }

    /** 使用者按「復原成原始照片」、看到問句、按確定 */
    private fun revert(p: File, sdk: Int): AzuOriginals.Reverted {
        val b = backupOf.getValue(p.absolutePath)
        return AzuOriginals.revert(p.absolutePath, b, plan(p), io(p, b, sdk))
    }

    /** 媒體庫重新掃描這個路徑（系統照檔案重填成 [scanned]），然後 App 照提交過的登記放回（Android 8～10 做的事） */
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

    private fun dates(store: Taken?, trusted: Boolean = true) = AzuOriginals.Dates(store, null, appKnown = true, trusted = trusted)

    /** 第七～九輪記的身分紀錄：只有前兩段 */
    private fun twoParts(original: AzuHash.Copied, last: AzuHash.Copied?) =
        "o:${original.size}:${original.sha}|l:" + (last?.let { "${it.size}:${it.sha}" } ?: "-")

    // ---------------------------------------------------------------- Codex 抽查 (a)：隱藏時備份、取消隱藏後復原

    @Test
    fun backedUpWhileHidden_thenUnhidden_revertKeepsTheDateTheSystemScanned() {
        // 照片放在隱藏資料夾（媒體庫沒有它的拍攝時間）時 App 編輯過、留了原圖；之後取消隱藏，系統掃出拍攝時間。
        // 原本：備份時記的「沒有這一筆」被當成「原圖本來就沒有拍攝日期」，復原時登記「放回空的」→ 掃描後日期被寫成空的
        val b = photo("B.jpg", b0, fileTimeB, null)
        val backup = keepOriginal(b)
        assertEquals("s2:absent|none", datesOf[backup.name])
        appWrites(b, e1, own = true)                       // 在隱藏資料夾裡旋轉、存檔
        settle(b)
        store[b.absolutePath] = Taken.Value(takenB)        // 取消隱藏，系統掃出拍攝時間

        assertEquals(AzuOriginals.Revert.InPlace, plan(b))
        val r = revert(b, sdk = 28)
        assertTrue("$r", r is AzuOriginals.Reverted.Restored)
        assertArrayEquals("原圖寫回原位", b0, b.readBytes())
        assertEquals("備份時沒記到：問現在的值", 1, askedStore)
        val entry = AzuTakenKeep.entryForTest(b.absolutePath)!!
        assertEquals("登記要放回的是取消隱藏後系統掃出來的那個值，不是空的", Taken.Value(takenB), entry.second)
        assertTrue("寫好了才提交", entry.third)
        // 寫回原圖後系統重新掃描（EXIF 沒寫時區的，Android 9 可能重算成差 8 小時的值）：App 放回登記的值
        rescan(b, Taken.Value(takenB - 8 * 3600_000L))
        assertEquals("復原前後拍攝時間一樣，沒有變成空的", Taken.Value(takenB), store[b.absolutePath])
    }

    @Test
    fun backedUpWhileHidden_android11_registersTheCurrentDateToo() {
        // Android 11 以上 App 不寫拍攝時間，登記的值只拿來比對、回報：也要是現在的值（原本登記成空的，會回報成「拍攝時間變了」）
        val b = photo("B.jpg", b0, fileTimeB, null)
        keepOriginal(b)
        appWrites(b, e1, own = true)
        settle(b)
        store[b.absolutePath] = Taken.Value(takenB)

        assertTrue(revert(b, sdk = 30) is AzuOriginals.Reverted.Restored)
        assertEquals(Taken.Value(takenB), AzuTakenKeep.entryForTest(b.absolutePath)!!.second)
    }

    @Test
    fun backedUpWhileHidden_thenAnotherPhotoSavedOverIt_revertStops_onAndroid8To10() {
        // 第六輪守住的情境（Codex 第 11 項），紀錄跟上面一樣是「備份時沒有這一筆」：另一張 A 編輯後另存到 B 的路徑上
        // （App 自己寫的，內容接得上，所以還是問「要不要復原」），這個路徑在媒體庫裡現在是 A 的拍攝時間。
        // B 的原圖當初的日期沒記到、現在的值是 A 的：沒有一個值證明得了是 B 的 → Android 8～10 不寫，原圖留著
        val b = photo("B.jpg", b0, fileTimeB, null)
        val backup = keepOriginal(b)
        savedOverByAnotherPhoto(b)
        settle(b)
        store[b.absolutePath] = Taken.Value(takenA)
        val edited = b.lastModified()
        assertEquals(AzuOriginals.Revert.InPlace, plan(b))
        assertFalse("身分紀錄記下「被別張蓋過」", marks(backup).own)

        assertEquals(AzuOriginals.Reverted.DateUnsure, revert(b, sdk = 28))
        assertArrayEquals("沒寫", a1, b.readBytes())
        assertEquals(edited, b.lastModified())
        assertNull("沒有登記任何要放回的拍攝時間（A 的、空的都沒有）", AzuTakenKeep.entryForTest(b.absolutePath))
        assertEquals(Taken.Value(takenA), store[b.absolutePath])
        assertTrue("原圖還留著", backup.isFile)
        // Android 11 以上本來就不寫拍攝時間：照做
        val r = revert(b, sdk = 30)
        assertTrue("$r", r is AzuOriginals.Reverted.Restored)
        assertArrayEquals(b0, b.readBytes())
    }

    @Test
    fun stillHidden_nothingToBorrow_revertGoesAhead_evenAfterAnotherPhotoWasSavedOverIt() {
        // 還在隱藏資料夾裡（媒體庫現在也沒有這一筆）：沒有任何日期會被寫、被借，復原照做；之後系統掃出什麼就是什麼
        val b = photo("B.jpg", b0, fileTimeB, null)
        keepOriginal(b)
        savedOverByAnotherPhoto(b)
        settle(b)

        val r = revert(b, sdk = 28)
        assertTrue("$r", r is AzuOriginals.Reverted.Restored)
        assertArrayEquals(b0, b.readBytes())
        assertEquals(Taken.Absent, AzuTakenKeep.entryForTest(b.absolutePath)!!.second)
        rescan(b, Taken.Value(takenB))
        assertEquals("取消隱藏後系統掃出來的值留著", Taken.Value(takenB), store[b.absolutePath])
    }

    // ---------------------------------------------------------------- 其他「不知道原圖當初的日期」

    @Test
    fun dateRecordVoided_andAnotherPhotoWasSavedOverIt_stops_onAndroid8To10() {
        // 備份時記的日期作廢了（使用者手動修正過拍攝日期，AzuOriginals.forgetDates）；另一張 A 另存蓋到這個路徑上。
        // 原本 identity 一律成立：收下現在的值（A 的）當成這張原圖的 → B 的原圖拿到 A 的日期
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        savedOverByAnotherPhoto(b)
        settle(b)
        store[b.absolutePath] = Taken.Value(takenA)
        datesOf.remove(backup.name)
        val edited = b.lastModified()

        assertEquals(AzuOriginals.Revert.InPlace, plan(b))
        assertEquals(AzuOriginals.Reverted.DateUnsure, revert(b, sdk = 28))
        assertEquals("問過現在的值，但不能用", 1, askedStore)
        assertArrayEquals(a1, b.readBytes())
        assertEquals(edited, b.lastModified())
        assertNull(AzuTakenKeep.entryForTest(b.absolutePath))
        assertTrue(backup.isFile)
    }

    @Test
    fun dateRecordVoided_butOnlyEverItsOwnEdits_keepsTheCurrentDate() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appWrites(b, e1, own = true)
        settle(b)
        appWrites(b, e2, own = true)
        settle(b)
        val fixed = takenB + 86_400_000L                   // 使用者手動把拍攝日期修成隔天
        store[b.absolutePath] = Taken.Value(fixed)
        datesOf.remove(backup.name)

        assertTrue(marks(backup).own)
        val r = revert(b, sdk = 28)
        assertTrue("$r", r is AzuOriginals.Reverted.Restored)
        assertEquals(Taken.Value(fixed), AzuTakenKeep.entryForTest(b.absolutePath)!!.second)
        rescan(b, Taken.Value(takenB))
        assertEquals("修好的日期還在", Taken.Value(fixed), store[b.absolutePath])
    }

    @Test
    fun anOldRecordsEmptyDate_isNotWrittenBack() {
        // 第九輪以前的版本在隱藏資料夾裡備份時記的是 NULL（s:null）。原本：照記的放回 NULL → 取消隱藏後系統掃出的日期被寫成空的
        val b = photo("B.jpg", b0, fileTimeB, null)
        val backup = keepOriginal(b)
        datesOf[backup.name] = "s:null|none"
        appWrites(b, e1, own = true)
        settle(b)
        store[b.absolutePath] = Taken.Value(takenB)

        val r = revert(b, sdk = 28)
        assertTrue("$r", r is AzuOriginals.Reverted.Restored)
        assertEquals(1, askedStore)
        assertEquals(Taken.Value(takenB), AzuTakenKeep.entryForTest(b.absolutePath)!!.second)
        rescan(b, Taken.Value(takenB + 8 * 3600_000L))
        assertEquals(Taken.Value(takenB), store[b.absolutePath])
    }

    @Test
    fun aNewRecordsEmptyDate_isPutBackEmpty_withoutAsking() {
        // 截圖：圖片那一筆本來就沒有拍攝時間（第十輪起記的 NULL）。復原後系統補了值，照舊寫回空的
        val b = photo("B.png", b0, fileTimeB, Taken.Null)
        val backup = keepOriginal(b)
        assertEquals("s2:null|none", datesOf[backup.name])
        appWrites(b, e1, own = true)
        settle(b)
        store[b.absolutePath] = Taken.Value(fileTimeB + 1000L)

        assertTrue(revert(b, sdk = 28) is AzuOriginals.Reverted.Restored)
        assertEquals("有記到就不用問現在的", 0, askedStore)
        rescan(b, Taken.Value(fileTimeB + 2000L))
        assertEquals(Taken.Null, store[b.absolutePath])
    }

    @Test
    fun aRecordedDate_isPutBack_evenAfterAnotherPhotoWasSavedOverIt() {
        // 備份時有記到這張原圖的日期：不用看現在的值，被別張蓋過也照樣放回原圖自己的（第七輪起的做法，沒有變）
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        keepOriginal(b)
        savedOverByAnotherPhoto(b)
        settle(b)
        store[b.absolutePath] = Taken.Value(takenA)

        val r = revert(b, sdk = 28)
        assertTrue("$r", r is AzuOriginals.Reverted.Restored)
        assertEquals(0, askedStore)
        assertArrayEquals(b0, b.readBytes())
        rescan(b, Taken.Value(takenA))
        assertEquals("原圖自己的日期，不是 A 的", Taken.Value(takenB), store[b.absolutePath])
    }

    @Test
    fun marksFromRounds7To9_cannotProveTheDateIsItsOwn() {
        // 第七～九輪記的身分紀錄只有兩段，沒記「有沒有被別張蓋過」：備份時沒記到日期的，Android 8～10 不沿用現在的值
        val b = photo("B.jpg", b0, fileTimeB, null)
        val backup = keepOriginal(b)
        marksOf[backup.name] = twoParts(o, o)
        appWrites(b, e1, own = true)
        settle(b)
        store[b.absolutePath] = Taken.Value(takenB)
        assertEquals(AzuOriginals.Revert.InPlace, plan(b))
        assertEquals(AzuOriginals.Reverted.DateUnsure, revert(b, sdk = 28))
        assertArrayEquals(e1, b.readBytes())
        // 有記到日期的照樣復原（放回記的值，不用證明現在的值是誰的）
        datesOf[backup.name] = "s:v:$takenB|none"
        assertTrue(revert(b, sdk = 28) is AzuOriginals.Reverted.Restored)
        assertEquals(Taken.Value(takenB), AzuTakenKeep.entryForTest(b.absolutePath)!!.second)
    }

    @Test
    fun savingTheOriginalAsACopy_doesNotCarryAnOldRecordsEmptyDate() {
        // 證明不了（別的程式把這個路徑換成別張）：原圖另存一份，帶備份時記的拍攝時間。舊紀錄記的 NULL 來源不明——
        // 帶了，Android 8～10 會把另存那一份掃出來的日期寫成空的
        val b = photo("B.jpg", b0, fileTimeB, null)
        val backup = keepOriginal(b)
        datesOf[backup.name] = "s:null|none"
        appWrites(b, e1, own = true)
        settle(b)
        b.writeBytes(a1)                                   // 別的程式換掉了
        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), plan(b))
        assertTrue(revert(b, sdk = 28) is AzuOriginals.Reverted.CopySaved)
        assertEquals(AzuDirectJournal.NO_TAKEN, requests.single().taken)
        // 第十輪起記的 NULL（確定本來就沒有）照舊帶著
        requests.clear()
        datesOf[backup.name] = "s2:null|none"
        assertTrue(revert(b, sdk = 28) is AzuOriginals.Reverted.CopySaved)
        assertEquals(AzuDirectJournal.takenCode(Taken.Null), requests.single().taken)
    }

    // ---------------------------------------------------------------- 身分紀錄的 own 跟著每一次寫入走

    @Test
    fun marksFollowWhatEachWriteRegistered() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        assertTrue("剛備份", marks(backup).own)
        appWrites(b, e1, own = true)
        assertTrue("原地編輯", marks(backup).own)
        savedOverByAnotherPhoto(b)
        assertFalse("另一張另存蓋過來", marks(backup).own)
        appWrites(b, e2, own = true)
        assertFalse("之後再原地編輯也不會變回來", marks(backup).own)
        assertEquals("內容一直接得上（都是 App 寫的）", y, marks(backup).last)
    }

    @Test
    fun aWriteThatRegisteredNothing_isNotCountedAsThePathsOwn() {
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appWrites(b, e1, own = null)
        assertFalse(marks(backup).own)
    }

    @Test
    fun aWriteAfterTheLastOneWasCommitted_doesNotInheritIt() {
        // 上一次（原地編輯）登記的那一筆已經提交、還沒過期；接著一個沒登記的寫入不能沾到它
        val b = photo("B.jpg", b0, fileTimeB, Taken.Value(takenB))
        val backup = keepOriginal(b)
        appWrites(b, e1, own = true)
        assertTrue(marks(backup).own)
        appWrites(b, e2, own = null)
        assertFalse(marks(backup).own)
    }

    @Test
    fun writingTheOriginalBack_countsAsThePathsOwnContent() {
        // 復原寫回去的就是這個路徑自己的原圖：身分紀錄不能因此變成「被別張蓋過」（畫面收尾之前備份和紀錄都還在）
        for (recorded in listOf(true, false)) {
            AzuTakenKeep.clearForTest()
            val b = photo("B$recorded.jpg", b0, fileTimeB, Taken.Value(takenB))
            val backup = keepOriginal(b)
            appWrites(b, e1, own = true)
            settle(b)
            if (!recorded) datesOf.remove(backup.name)
            assertTrue(revert(b, sdk = 28) is AzuOriginals.Reverted.Restored)
            assertEquals("備份時有記到日期=$recorded", AzuOriginals.Marks(o, o, own = true), marks(backup))
        }
    }

    // ---------------------------------------------------------------- 復原時要放回什麼（純判斷）

    @Test
    fun recorded_noRowAtBackup_isUnknown_notAnEmptyDate() {
        assertNull(AzuOriginals.recordedForRevert(dates(Taken.Absent)))
        assertNull(AzuOriginals.recordedForRevert(dates(Taken.Absent, trusted = false)))
    }

    @Test
    fun recorded_anOldRecordsEmptyDate_isUnknown() {
        assertNull(AzuOriginals.recordedForRevert(dates(Taken.Null, trusted = false)))
        assertEquals("第十輪起記的 NULL 確定是原圖本來就沒有：照舊放回", Taken.Null, AzuOriginals.recordedForRevert(dates(Taken.Null)))
    }

    @Test
    fun recorded_aRealDate_isPutBack_oldOrNew() {
        assertEquals(Taken.Value(takenB), AzuOriginals.recordedForRevert(dates(Taken.Value(takenB))))
        assertEquals(Taken.Value(takenB), AzuOriginals.recordedForRevert(dates(Taken.Value(takenB), trusted = false)))
    }

    @Test
    fun recorded_zeroIsEmpty_andTheRestIsUnknown() {
        for (trusted in listOf(true, false)) {
            assertEquals("0 放回 NULL（第六輪的規則，沒有變）", Taken.Null, AzuOriginals.recordedForRevert(dates(Taken.Zero, trusted)))
            assertNull(AzuOriginals.recordedForRevert(dates(Taken.Failed, trusted)))
            assertNull(AzuOriginals.recordedForRevert(dates(null, trusted)))
        }
        assertNull(AzuOriginals.recordedForRevert(null))
    }

    @Test
    fun wouldWrite_onlyARealDateOrAnEmptyOne() {
        assertTrue(AzuOriginals.wouldWrite(Taken.Value(takenB)))
        assertTrue(AzuOriginals.wouldWrite(Taken.Null))
        assertFalse(AzuOriginals.wouldWrite(Taken.Absent))
        assertFalse(AzuOriginals.wouldWrite(Taken.Zero))
        assertFalse(AzuOriginals.wouldWrite(Taken.Failed))
        // 跟 AzuTakenKeep.decide 對得上：登記成「原本的值」之後，不管掃描出什麼，會寫的就是這兩種
        val scanned = listOf(Taken.Value(takenA), Taken.Null, Taken.Value(takenB))
        for (now in listOf(Taken.Value(takenB), Taken.Null, Taken.Absent, Taken.Zero, Taken.Failed)) {
            val writes = scanned.any { AzuTakenKeep.decide(now, it) != AzuTakenKeep.Action.None }
            assertEquals("$now", writes, AzuOriginals.wouldWrite(now))
        }
    }

    @Test
    fun unknownAtBackup_nothingThereNow_goesAhead_withoutHavingToBeThisPhotos() {
        // 現在媒體庫沒有這一筆（還在隱藏資料夾）或是 0：登記了也不會寫，沒有借到別張日期的問題——不用確認是不是這張自己的
        for ((i, now) in listOf(Taken.Absent, Taken.Zero).withIndex()) {
            val p = "/sdcard/DCIM/azu27g_n$i.jpg"
            val op = AzuOriginals.keepForRevert(p, dates(Taken.Failed), sdk = 28, identity = { false }) { now }
            assertNotNull("$now", op)
            assertEquals("$now", now, AzuTakenKeep.entryForTest(p)!!.second)
            assertEquals("掃描後系統算出值：不動它", AzuTakenKeep.Action.None, AzuTakenKeep.decide(now, Taken.Value(takenB)))
        }
    }

    @Test
    fun unknownAtBackup_anEmptyDateNow_stillHasToBeThisPhotos() {
        // 現在是空的（圖片那一筆、沒有拍攝時間）：登記了，掃描後系統補值就會被寫回空的——所以要確認這個「空的」是這張自己的
        val p = "/sdcard/DCIM/azu27g_e.jpg"
        assertNull(AzuOriginals.keepForRevert(p, dates(Taken.Failed), sdk = 28, identity = { false }) { Taken.Null })
        assertNull(AzuTakenKeep.entryForTest(p))
        assertNotNull(AzuOriginals.keepForRevert(p, dates(Taken.Failed), sdk = 28, identity = { true }) { Taken.Null })
        assertEquals(Taken.Null, AzuTakenKeep.entryForTest(p)!!.second)
    }

    @Test
    fun revertRegistersTheRecordedDate_asThePathsOwnContent() {
        val p = "/sdcard/DCIM/azu27g_r.jpg"
        assertNotNull(AzuOriginals.keepForRevert(p, dates(Taken.Value(takenB)), sdk = 28) { Taken.Failed })
        assertEquals("寫回去的是這個路徑自己的原圖", true, AzuTakenKeep.plannedOwn(p))
    }

    @Test
    fun revertRegistersTheCurrentDate_asThePathsOwnContent() {
        val p = "/sdcard/DCIM/azu27g_c.jpg"
        assertNotNull(AzuOriginals.keepForRevert(p, null, sdk = 28, identity = { true }) { Taken.Value(takenB) })
        assertEquals(true, AzuTakenKeep.plannedOwn(p))
    }

    // ---------------------------------------------------------------- 原圖另存時帶的拍攝時間

    @Test
    fun copyCode_anOldRecordsEmptyDate_isNotCarried() {
        assertEquals(AzuDirectJournal.NO_TAKEN, AzuOriginals.copyTakenCode(dates(Taken.Null, trusted = false)))
    }

    @Test
    fun copyCode_whatWasReallyRecorded_isCarried() {
        assertEquals(AzuDirectJournal.takenCode(Taken.Null), AzuOriginals.copyTakenCode(dates(Taken.Null)))
        assertEquals(AzuDirectJournal.takenCode(Taken.Value(takenB)), AzuOriginals.copyTakenCode(dates(Taken.Value(takenB))))
        assertEquals(AzuDirectJournal.takenCode(Taken.Value(takenB)), AzuOriginals.copyTakenCode(dates(Taken.Value(takenB), trusted = false)))
        assertEquals(AzuDirectJournal.takenCode(Taken.Absent), AzuOriginals.copyTakenCode(dates(Taken.Absent)))
        assertEquals(AzuDirectJournal.NO_TAKEN, AzuOriginals.copyTakenCode(dates(null)))
        assertEquals(AzuDirectJournal.NO_TAKEN, AzuOriginals.copyTakenCode(null))
        assertFalse(AzuDirectJournal.takenCode(Taken.Null) == AzuDirectJournal.NO_TAKEN)
    }

    // ---------------------------------------------------------------- 身分紀錄的格式

    @Test
    fun marks_fromRounds7To9_twoParts_readAsNotProvenOwn() {
        assertEquals(AzuOriginals.Marks(o, x, own = false), AzuOriginals.decodeMarks(twoParts(o, x)))
        assertEquals(AzuOriginals.Marks(o, null, own = false), AzuOriginals.decodeMarks(twoParts(o, null)))
    }

    @Test
    fun marks_theThirdPart_saysNotOwn() {
        assertEquals(AzuOriginals.Marks(o, x, own = false), AzuOriginals.decodeMarks(twoParts(o, x) + "|self:0"))
        assertEquals(AzuOriginals.Marks(o, x, own = true), AzuOriginals.decodeMarks(twoParts(o, x) + "|self:1"))
    }

    @Test
    fun marks_areWrittenWithTheThirdPart() {
        assertEquals(twoParts(o, x) + "|self:0", AzuOriginals.encodeMarks(AzuOriginals.Marks(o, x, own = false)))
        assertEquals(twoParts(o, x) + "|self:1", AzuOriginals.encodeMarks(AzuOriginals.Marks(o, x)))
        assertEquals(twoParts(o, null) + "|self:0", AzuOriginals.encodeMarks(AzuOriginals.Marks(o, null, own = false)))
    }

    @Test
    fun marks_aThirdPartThatCannotBeRead_isRejected() {
        for (third in listOf("self:2", "self:", "self:true", "own:1", "", "SELF:1", "self:1 ")) {
            assertNull(third, AzuOriginals.decodeMarks(twoParts(o, x) + "|" + third))
        }
    }

    @Test
    fun marks_fourParts_areRejected() {
        assertNull(AzuOriginals.decodeMarks(twoParts(o, x) + "|self:1|self:1"))
        assertNull(AzuOriginals.decodeMarks(twoParts(o, x) + "|self:1|"))
    }

    @Test
    fun marks_turnNotOwn_whenAnotherPhotosContentIsWritten() {
        val next = AzuOriginals.nextMarks(AzuOriginals.Marks(o, o), before = o, wrote = x, own = false)
        assertEquals("內容照樣接得上（是 App 寫的），但記下不是照這張自己的", AzuOriginals.Marks(o, x, own = false), next)
    }

    @Test
    fun marks_stayNotOwn_afterLaterOwnEdits() {
        val covered = AzuOriginals.Marks(o, x, own = false)
        assertEquals(AzuOriginals.Marks(o, y, own = false), AzuOriginals.nextMarks(covered, before = x, wrote = y, own = true))
        assertEquals("接不上的那幾種也一樣", AzuOriginals.Marks(o, null, own = false), AzuOriginals.nextMarks(covered, before = o, wrote = y, own = true))
    }

    @Test
    fun marks_stayOwn_whileEveryWriteIsThePathsOwn() {
        assertEquals(AzuOriginals.Marks(o, x, own = true), AzuOriginals.nextMarks(AzuOriginals.Marks(o, o), before = o, wrote = x, own = true))
        assertEquals("內容接不上不影響這一項", AzuOriginals.Marks(o, null, own = true), AzuOriginals.nextMarks(AzuOriginals.Marks(o, x), before = o, wrote = y, own = true))
    }

    @Test
    fun notedMarks_passesOnWhetherTheWriteWasThePathsOwn() {
        val raw = AzuOriginals.encodeMarks(AzuOriginals.Marks(o, null))
        // 已經接不上的紀錄，內容那一段不會再變；只有「不是照這張自己的」變了也要重寫
        assertEquals(AzuOriginals.encodeMarks(AzuOriginals.Marks(o, null, own = false)), AzuOriginals.notedMarks(raw, before = x, wrote = y, own = false) { y })
        assertNull("都沒變就不用重寫", AzuOriginals.notedMarks(raw, before = x, wrote = y, own = true) { y })
    }

    // ---------------------------------------------------------------- 備份時記的日期的格式

    @Test
    fun dates_newRecords_startWithS2() {
        assertEquals("s2:absent|none", AzuOriginals.encodeDates(dates(Taken.Absent)))
        assertEquals("s2:null|a:$takenB", AzuOriginals.encodeDates(AzuOriginals.Dates(Taken.Null, takenB, appKnown = true)))
        assertEquals("s2:failed|-", AzuOriginals.encodeDates(AzuOriginals.Dates(Taken.Failed, null, appKnown = false)))
    }

    @Test
    fun dates_oldRecords_stayOld_whenWrittenAgain() {
        assertEquals("s:null|none", AzuOriginals.encodeDates(dates(Taken.Null, trusted = false)))
        assertEquals("s:v:$takenB|-", AzuOriginals.encodeDates(AzuOriginals.Dates(Taken.Value(takenB), null, appKnown = false, trusted = false)))
    }

    @Test
    fun dates_theOldPrefix_readsAsOld_theNewOneAsNew() {
        assertEquals(dates(Taken.Null, trusted = false), AzuOriginals.decodeDates("s:null|none"))
        assertEquals(dates(Taken.Absent, trusted = false), AzuOriginals.decodeDates("s:absent|none"))
        assertEquals(dates(Taken.Null, trusted = true), AzuOriginals.decodeDates("s2:null|none"))
        assertEquals(AzuOriginals.Dates(Taken.Value(takenB), takenB, appKnown = true, trusted = false), AzuOriginals.decodeDates("s:v:$takenB|a:$takenB"))
        assertEquals(AzuOriginals.Dates(null, null, appKnown = false, trusted = false), AzuOriginals.decodeDates("s:-|-"))
    }

    @Test
    fun dates_otherPrefixes_areNotRecords() {
        for (raw in listOf("x:null|none", "s3:null|none", "S2:null|none", "2:null|none", "null|none", "s2null|none")) {
            assertNull(raw, AzuOriginals.decodeDates(raw))
        }
        assertNull(AzuOriginals.decodeDates("s2:null"))
        assertNull(AzuOriginals.decodeDates("s2:null|none|x"))
    }

    // ---------------------------------------------------------------- 接到正式流程的那幾行

    @Test
    fun realCode_noteWritten_looksAtWhatThisWriteRegistered() {
        val noted = orig.substringAfter("fun noteWritten(context: Context, path: String").substringBefore("\n    /**")
        assertTrue(noted.contains("val own = AzuTakenKeep.plannedOwn(path) == true\n"))
    }

    @Test
    fun realCode_noteWritten_passesItOn() {
        val noted = orig.substringAfter("fun noteWritten(context: Context, path: String").substringBefore("\n    /**")
        assertTrue(noted.contains("val next = notedMarks(store.getString(name, null), before, wrote, own) { hashOf(File(path)) } ?: return\n"))
    }

    @Test
    fun realCode_revert_theCurrentDateCountsOnlyIfThePathWasNeverCovered() {
        val inPlace = orig.substringAfter("fun revert(path: String, backup: File, confirmed: Revert, io: RevertIo): Reverted = AzuPhotoOp.run(path) {")
            .substringBefore("\n    /** 復原完成後呼叫").substringAfter("Revert.InPlace -> {")
        val write = inPlace.indexOf("io.write(backup, File(path), stamp, expect)")
        assertTrue(inPlace.indexOf("val ownDate = marks?.own == true\n") in 0 until write)
        assertTrue(inPlace.indexOf("keepForRevert(path, dates, io.sdk, identity = { ownDate }, current = io.takenNow) ?: return@run Reverted.DateUnsure") in 0 until write)
        assertFalse(orig.contains("identity = { true }"))
    }

    @Test
    fun realCode_revert_savingACopy_asksCopyTakenCode() {
        val copy = orig.substringAfter("fun revert(path: String, backup: File, confirmed: Revert, io: RevertIo): Reverted = AzuPhotoOp.run(path) {")
            .substringBefore("\n    /** 復原完成後呼叫").substringAfter("is Revert.SaveCopy -> {").substringBefore("Revert.InPlace -> {")
        assertTrue(copy.contains("val taken = copyTakenCode(io.dates())\n"))
        assertFalse(copy.contains("takenCode(it)"))
    }

    @Test
    fun realCode_editor_saysWhetherItOverwritesTheOriginalItself() {
        val edit = code("activities/EditActivity.kt")
        assertTrue(edit.contains("org.fossify.commons.helpers.AzuTakenKeep.keep(file.absolutePath, snap.store, it, source = snap.from, own = snap.sameAs(file.absolutePath))"))
        assertEquals("編輯器只有這一處登記", 1, Regex("""AzuTakenKeep\.keep\(""").findAll(edit).count())
        // sameAs：原圖路徑知道、而且就是這次要寫的檔才算（另存、來源不明都不算）
        val p = "/sdcard/DCIM/azu27g_s.jpg"
        assertTrue(AzuDateTakenKeep.Snapshot(Taken.Value(takenB), null, p).sameAs(p))
        assertFalse("另存蓋到別張上", AzuDateTakenKeep.Snapshot(Taken.Value(takenB), null, "/sdcard/DCIM/azu27g_a.jpg").sameAs(p))
        assertFalse("原圖路徑不知道", AzuDateTakenKeep.Snapshot(Taken.Value(takenB), null, null).sameAs(p))
    }

    @Test
    fun realCode_aNewBackup_startsAsOwn_inTheNewFormats() {
        val backup = orig.substringAfter("fun backupOrWhy(context: Context, path: String").substringBefore("\n    /**")
        assertTrue(backup.contains("datesPrefs(context).edit().putString(dst.name, encodeDates(dates)).commit()"))
        assertTrue(backup.contains("marksPrefs(context).edit().putString(dst.name, encodeMarks(Marks(mark, mark))).commit()"))
        // 「不是第十輪起記的」「證明不了是自己的」只有讀進來的舊紀錄、或照登記算出來的才會是：主程式沒有任何地方自己這樣標
        assertFalse(orig.contains("trusted = false"))
        assertFalse(Regex("""\bown = false""").containsMatchIn(orig))
    }

    @Test
    fun theStopMessage_coversBackupsMadeBeforeTheSystemKnewThePhoto() {
        fun line(lang: String) = File(root, "res/$lang/azu_strings.xml").readText().lines().single { it.contains("name=\"azu_revert_date_unsure\"") }
        val zh = line("values-zh-rTW")
        assertTrue(zh.contains("備份時系統還查不到這張") && zh.contains("原圖還留著"))
        assertFalse("不能只說是舊版備份", zh.contains("這份原圖是舊版備份，"))
        val en = line("values")
        assertTrue(en.contains("the system didn\\'t know this photo when it was backed up") && en.contains("the original is still kept"))
    }
}
