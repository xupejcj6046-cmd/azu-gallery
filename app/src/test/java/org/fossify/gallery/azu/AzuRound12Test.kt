package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.FileId
import org.fossify.gallery.azu.AzuDirectJournal.Entry
import org.junit.After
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
import java.io.IOException

/**
 * azu27 第十二輪（Codex 抽查第十一輪）。
 *
 * 一、Android 11 以上編輯頁第一次「覆蓋原檔」失敗（第十一輪實測找到的舊問題，Codex 判成 A）。
 * 照片留著一筆「只差修改時間」的紀錄時進編輯頁按儲存：編輯頁先拿到系統的寫入授權，進了存檔流程先記版本，
 * AzuSafeWrite.replace 一開始才把欠的修改時間補上（有授權所以補得成）；改名換不上、退到直接寫的那條，
 * 等授權回來核對版本——把自己補的那一下當成「被別人改過」而拒絕。開圖時記的版本也從此對不上，同一個編輯頁再按幾次都一樣。
 * 現在的順序：核對開圖版本 → 補欠的修改時間 → 才記存檔版本（AzuPhotoOp.baselineForSave）。
 *
 * 這裡照情境跑（真的檔案、真的紀錄資料夾）；最後一項才是接線的釘子（畫面上的流程單元測試跑不到）。
 */
class AzuRound12Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L // 2023-05-14 10:20:30

    /** 檔案實際的修改時間：上一次存檔沒改成，停在存檔當下 */
    private val wrote = t0 + 86_400_000L

    /** 照規則該有的修改時間（原本 + 1 秒）：欠著的 */
    private val want = t0 + 1000L

    private val content = ByteArray(64) { (it * 3).toByte() }
    private val other = ByteArray(90) { (it * 5 + 2).toByte() }

    /** 檔案身分（單元測試拿不到真的，每個測試自己給） */
    private val id = FileId(7L, 42L, 64L)

    private lateinit var journalDir: File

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

    private fun photo(name: String = "IMG_E.jpg", bytes: ByteArray = content, time: Long = wrote): File = File(tmp.root, name).apply {
        writeBytes(bytes)
        setLastModified(time)
    }

    /** 這張欠著修改時間：上一次存檔留下的「只差修改時間」紀錄（檔案實際是 [wrote]，該有的是 [want]） */
    private fun owe(f: File): Entry {
        val e = Entry(
            "op-" + f.name, f.absolutePath, false, f.name, "", 0L, "", 0L, "", false, f.length(), AzuSafeWrite.sha256(f), want,
            "earlier-save", System.currentTimeMillis(), phase = AzuDirectJournal.TIME_NEW, wroteTime = wrote,
        )
        assertTrue(AzuDirectJournal.put(e))
        return e
    }

    /** 同一個檔，但這個位置不讓改修改時間（沒有授權、記憶卡） */
    private fun stuck(f: File): File = object : File(f.path) {
        override fun setLastModified(time: Long): Boolean = false
    }

    private fun now(f: File) = AzuPhotoOp.versionOf(f.absolutePath)

    /** 等授權回來之後的核對（這次沒有登記拍攝時間） */
    private fun passesAfterWait(seen: AzuPhotoOp.Version?, f: File) =
        AzuPhotoOp.mayWriteAfterWait(seen, now(f), 0L, takenHeld = { true }, writesTaken = true)

    // ================================================================ 第一次覆蓋成功

    @Test
    fun editorSave_withAnOwedTime_goesThroughTheFirstTime() {
        val f = photo()
        owe(f)
        val opened = now(f) // 打開編輯器時記的
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, opened, idOf = { id })
        assertNotNull("補的是 App 自己欠的時間，不能當成被別人改過", b)
        assertEquals("欠的修改時間先補上了", want, f.lastModified())
        assertTrue("補上了，紀錄就收掉", AzuDirectJournal.all().isEmpty())
        assertEquals("存檔版本是補完之後才記的", want, b!!.seen.time)
        assertEquals("開圖時記的版本跟著換成補完的", b.seen, b.opened)
        assertEquals(opened.copy(time = want), b.seen)
        // AzuSafeWrite.replace 進去還會再補一次：已經沒有欠的了，版本不會再變
        assertEquals(0L, AzuSafeWrite.settleOwedTime(f))
        assertTrue("改名換不上、退到直接寫，等授權回來的核對過得了", passesAfterWait(b.seen, f))
        // 同一個編輯頁再存一次（這次沒存成、或又改了別的）：開圖版本已經是補完的，一樣過得了
        val again = AzuPhotoOp.baselineForSave(f.absolutePath, b.opened, idOf = { id })
        assertNotNull(again)
        assertEquals(b.seen, again!!.seen)
        assertEquals(b.opened, again.opened)
    }

    @Test
    fun versionRecordedBeforeTheOwedTimeIsSet_isWhatUsedToBeRefused() {
        // 原本的順序：先記版本，AzuSafeWrite.replace 進去才補。等授權回來的核對本來就該拒絕「記完之後變了」的——
        // 這個核對沒有放寬（不能因為差的只有修改時間就放行），改的是記版本的時機
        val f = photo()
        owe(f)
        val tooEarly = now(f)
        assertEquals(want, AzuSafeWrite.settleOwedTime(f))
        assertFalse(AzuPhotoOp.same(tooEarly, now(f)))
        assertFalse(passesAfterWait(tooEarly, f))
    }

    // ================================================================ 補時間失敗

    @Test
    fun owedTimeThatCannotBeSet_changesNothing_andTheSaveStillGoesOn() {
        val f = photo()
        owe(f)
        val opened = now(f)
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, opened, settle = { AzuSafeWrite.settleOwedTime(stuck(it)) }, idOf = { id })
        assertNotNull("補不成不是不能存的理由", b)
        assertEquals("檔案時間沒動", wrote, f.lastModified())
        assertEquals("欠的那一筆留著，下次再試", 1, AzuDirectJournal.all().size)
        assertEquals(opened, b!!.seen)
        assertEquals("沒補成，開圖版本不能動", opened, b.opened)
        assertTrue(passesAfterWait(b.seen, f))
    }

    @Test
    fun settleThatThrows_countsAsNothingSet() {
        val f = photo()
        owe(f)
        val opened = now(f)
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, opened, settle = { throw IOException("讀不到") }, idOf = { id })
        assertNotNull(b)
        assertEquals(opened, b!!.seen)
        assertEquals(opened, b.opened)
        assertEquals(wrote, f.lastModified())
    }

    @Test
    fun nothingOwed_isJustTheVersionNow() {
        val f = photo()
        val opened = now(f)
        var asked = 0
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, opened, settle = { asked++; AzuSafeWrite.settleOwedTime(it) }, idOf = { id })
        assertEquals(1, asked)
        assertEquals(opened, b!!.seen)
        assertEquals(opened, b.opened)
        assertEquals(wrote, f.lastModified())
    }

    // ================================================================ 補完版本有變：證明得了是這次補成的才認

    /** 補的那一段（[settle]）做完，這次存檔還認不認 */
    private fun accepted(name: String, idOf: (String) -> FileId? = { id }, settle: (File) -> Long): Boolean {
        val f = photo(name)
        owe(f)
        return AzuPhotoOp.baselineForSave(f.absolutePath, now(f), settle = settle, idOf = idOf) != null
    }

    @Test
    fun timeSetByTheApp_withEverythingElseTheSame_isAccepted() {
        assertTrue(accepted("OK.jpg") { it.setLastModified(want); want })
    }

    @Test
    fun timeThatChangedWithoutTheAppHavingSetIt_isRefused() {
        // 補的那一段說沒補成，修改時間卻變了：不是 App 補的
        assertFalse(accepted("A.jpg") { it.setLastModified(want); 0L })
    }

    @Test
    fun timeNearZero_whenNothingWasSet_isNotMistakenForTheAppsOwn() {
        // 補的那一段說沒補成（回傳 0），修改時間卻被改到 1970 年附近：「沒補」不能拿去跟現在的時間比成「一樣」
        assertFalse(
            accepted("A0.jpg") {
                assertTrue(it.setLastModified(500L))
                assertTrue(it.lastModified() < 1000L)
                0L
            }
        )
    }

    @Test
    fun timeThatIsNotTheOneTheAppSet_isRefused() {
        // 說補成了 want，現在卻是別的時間：補完之後又被動過
        assertFalse(accepted("B.jpg") { it.setLastModified(want + 5000L); want })
    }

    @Test
    fun sizeThatChangedMeanwhile_isRefused() {
        assertFalse(accepted("C.jpg") { it.appendBytes(byteArrayOf(1, 2, 3)); it.setLastModified(want); want })
    }

    @Test
    fun fileThatBecameAnotherFileMeanwhile_isRefused() {
        // 同一個路徑、大小和時間都對，但已經不是原本那個檔（檔案身分換了）
        var asked = 0
        assertFalse(accepted("D.jpg", idOf = { if (asked++ == 0) id else FileId(7L, 43L, 64L) }) { it.setLastModified(want); want })
        assertEquals("補之前、補之後各量一次", 2, asked)
    }

    @Test
    fun fileThatIsGoneAfterwards_isRefused() {
        // 補完之後身分讀不到了（檔案不見、讀不到）：不是同一個檔
        var asked = 0
        assertFalse(accepted("E.jpg", idOf = { if (asked++ == 0) id else null }) { it.setLastModified(want); want })
    }

    @Test
    fun fileWhoseIdentityCannotBeRead_isNotSettledHere_andTheSaveGoesOnWithTheVersionNow() {
        // 補之前就讀不到檔案身分：補了之後一定證明不了是自己補的，所以這裡不補（證明不了就不碰），版本照現在的記
        val f = photo("E0.jpg")
        owe(f)
        val opened = now(f)
        var asked = 0
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, opened, settle = { asked++; AzuSafeWrite.settleOwedTime(it) }, idOf = { null })
        assertEquals("沒有去補", 0, asked)
        assertNotNull(b)
        assertEquals(opened, b!!.seen)
        assertEquals(opened, b.opened)
        assertEquals(wrote, f.lastModified())
        assertEquals(1, AzuDirectJournal.all().size)
    }

    @Test
    fun timeSetByTheApp_movesTheOpenedVersionToTheSettledOne() {
        val f = photo("OK2.jpg")
        owe(f)
        val opened = now(f)
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, opened, settle = { it.setLastModified(want); want }, idOf = { id })!!
        assertEquals(opened.copy(time = want), b.seen)
        assertEquals("開圖時記的版本跟著換成補完的（不然同一個編輯頁之後每次存都被當成被改過）", b.seen, b.opened)
    }

    @Test
    fun fileTheAppItselfWroteMeanwhile_isRefused() {
        // 大小、時間都對，但 App 寫過它的次數變了（內容換過）
        assertFalse(
            accepted("F.jpg") {
                assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replace(it, verify = { true }) { out -> out.write(content); true })
                it.setLastModified(want)
                want
            }
        )
    }

    // ================================================================ 先核對開圖版本，才補

    @Test
    fun photoChangedSinceTheEditorOpened_isRefused_beforeAnythingIsSettled() {
        val f = photo()
        val opened = now(f)
        // 編輯的期間別的 App 把它換成別張；之後這張又欠了一筆修改時間
        f.writeBytes(other)
        f.setLastModified(wrote)
        owe(f)
        var asked = 0
        assertNull(AzuPhotoOp.baselineForSave(f.absolutePath, opened, settle = { asked++; AzuSafeWrite.settleOwedTime(it) }, idOf = { id }))
        assertEquals("開圖版本對不上就停，連補都不補", 0, asked)
        assertEquals(wrote, f.lastModified())
        assertEquals(1, AzuDirectJournal.all().size)
    }

    @Test
    fun savingOntoAnotherFile_hasNoOpenedVersionToProtect_soTheOwedTimeIsJustSettledFirst() {
        // 另存時蓋到別張上：沒有開圖版本要顧，補完直接記（之後等授權的核對照樣拿它比）
        val f = photo()
        owe(f)
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, null, idOf = { null })
        assertNotNull(b)
        assertEquals(want, b!!.seen.time)
        assertNull(b.opened)
        assertTrue(passesAfterWait(b.seen, f))
    }

    // ================================================================ 等待期間被換檔仍然拒絕

    @Test
    fun fileSwappedWhileWaitingForPermission_isStillRefused() {
        val f = photo()
        owe(f)
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, now(f), idOf = { id })!!
        assertTrue(passesAfterWait(b.seen, f))
        // 等授權的期間，別的 App 把同一個路徑換成別張
        f.writeBytes(other)
        f.setLastModified(want)
        assertFalse("大小變了", passesAfterWait(b.seen, f))
    }

    @Test
    fun timeChangedWhileWaitingForPermission_isStillRefused() {
        // 只差修改時間也一樣拒絕：放行的只有「存檔一開始、App 自己補的那一次」，不是所有的時間差
        val f = photo()
        owe(f)
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, now(f), idOf = { id })!!
        f.setLastModified(want + 60_000L)
        assertFalse(passesAfterWait(b.seen, f))
        f.setLastModified(wrote)
        assertFalse("變回補之前的時間也不是存檔前看到的那一份", passesAfterWait(b.seen, f))
    }

    @Test
    fun fileTheAppWroteWhileWaitingForPermission_isStillRefused() {
        val f = photo()
        owe(f)
        val b = AzuPhotoOp.baselineForSave(f.absolutePath, now(f), idOf = { id })!!
        assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replace(f, verify = { true }) { out -> out.write(content); true })
        f.setLastModified(want)
        assertFalse(passesAfterWait(b.seen, f))
    }

    // ================================================================ 縮小、復原原圖：一樣先補再記

    @Test
    fun versionForWrite_settlesTheOwedTimeFirst() {
        val f = photo()
        owe(f)
        val v = AzuPhotoOp.versionForWrite(f.absolutePath)
        assertEquals(want, v.time)
        assertEquals(want, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals(0L, AzuSafeWrite.settleOwedTime(f))
        assertTrue(passesAfterWait(v, f))
    }

    @Test
    fun versionForWrite_whenTheTimeCannotBeSet_isTheVersionNow() {
        val f = photo()
        owe(f)
        assertEquals(now(f), AzuPhotoOp.versionForWrite(f.absolutePath) { AzuSafeWrite.settleOwedTime(stuck(it)) })
        assertEquals(now(f), AzuPhotoOp.versionForWrite(f.absolutePath) { throw IOException("讀不到") })
        assertEquals(wrote, f.lastModified())
        assertEquals(1, AzuDirectJournal.all().size)
    }

    // ================================================================ 補欠的修改時間：只回報自己補成的

    @Test
    fun settleOwedTime_saysWhatItSet() {
        val f = photo()
        assertEquals("沒有欠的", 0L, AzuSafeWrite.settleOwedTime(f))
        assertEquals(wrote, f.lastModified())
        owe(f)
        assertEquals(want, AzuSafeWrite.settleOwedTime(f))
        assertEquals(want, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun settleOwedTime_thatCannotSetIt_saysNothing_andKeepsTheRecord() {
        val f = photo()
        owe(f)
        assertEquals(0L, AzuSafeWrite.settleOwedTime(stuck(f)))
        assertEquals(wrote, f.lastModified())
        assertEquals(1, AzuDirectJournal.all().size)
    }

    @Test
    fun settleOwedTime_forContentThatIsNoLongerTheOneRecorded_saysNothing_andLeavesTheFileAlone() {
        val f = photo()
        owe(f)
        // 一樣大、時間也一樣，內容不是記下的那一份
        f.writeBytes(ByteArray(64) { 9 })
        f.setLastModified(wrote)
        assertEquals(0L, AzuSafeWrite.settleOwedTime(f))
        assertEquals(wrote, f.lastModified())
        assertTrue("已經不是那一份：紀錄作廢", AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun settleOwedTime_forATargetThatIsGone_doesNothing() {
        val f = photo()
        owe(f)
        assertTrue(f.delete())
        assertEquals(0L, AzuSafeWrite.settleOwedTime(f))
        assertFalse("不會把不在的檔建出來", f.exists())
        assertEquals("紀錄留著（跟改名換上那條遇到目標不在時一樣）", 1, AzuDirectJournal.all().size)
    }

    // ================================================================ 接線的釘子

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    private fun editorSave() = code("activities/EditActivity.kt")
        .substringAfter("    private fun saveBitmapToPath(bitmap: Bitmap, path: String, showSavingToast: Boolean, markCopy: Boolean = false) {")
        .substringBefore("\n    private fun ")

    private val baselineCall =
        "val baseline = org.fossify.gallery.azu.AzuPhotoOp.baselineForSave(file.absolutePath, if (overwritingSource) azuSourceVersion else null)"

    @Test
    fun editor_takesItsSaveVersionFromTheBaseline_beforeItBacksUpOrWrites() {
        val save = editorSave()
        val base = save.indexOf(baselineCall)
        assertTrue(base >= 0)
        // 整段在這張的操作鎖裡
        assertTrue(save.indexOf("if (!org.fossify.gallery.azu.AzuPhotoOp.holds(photos)) {") in 0 until base)
        val refused = save.indexOf("if (baseline == null) {\n                    toast(R.string.azu_edit_source_changed, android.widget.Toast.LENGTH_LONG)\n                    return@ensureBackgroundThread")
        assertTrue(refused > base)
        val seen = save.indexOf("                val seen = baseline.seen\n")
        assertTrue(seen > refused)
        assertFalse("存檔版本只有這一個來源", save.contains("AzuPhotoOp.versionOf("))
        assertTrue(save.indexOf("AzuOriginals.backupOrWhy(") > seen)
        assertTrue(save.indexOf("AzuSafeWrite.replace(") > seen)
        assertTrue(save.contains("azuDirectWrite(path, job.newFileTime, job.stamp, staged = encoded, seen = seen, takenOp = job.takenOp)"))
    }

    @Test
    fun editor_keepsItsOpenedVersionInStepWithWhatTheBaselineSettled() {
        val save = editorSave()
        val synced = save.indexOf("                if (overwritingSource) azuSourceVersion = baseline.opened\n")
        assertTrue(synced > save.indexOf("if (baseline == null) {"))
        assertTrue(synced < save.indexOf("val seen = baseline.seen"))
        // 開圖版本只在兩個地方寫：打開的時候、存檔一開始跟著補完的版本
        val edit = code("activities/EditActivity.kt")
        assertEquals(2, Regex("azuSourceVersion = ").findAll(edit).count())
        assertTrue(edit.contains("    @Volatile\n    private var azuSourceVersion: org.fossify.gallery.azu.AzuPhotoOp.Version? = null\n"))
    }

    @Test
    fun waitForPermission_stillChecksTheVersion() {
        val direct = code("extensions/Activity.kt").substringAfter("fun BaseSimpleActivity.azuDirectWrite(").substringBefore("\n}\n")
        assertTrue(
            direct.contains(
                "                    val unchanged = AzuPhotoOp.mayWriteAfterWait(\n" +
                    "                        seen, AzuPhotoOp.versionOf(path), takenOp,\n"
            )
        )
        assertTrue(direct.contains("val r = if (!unchanged) {"))
        assertTrue(direct.contains("AzuSafeWrite.DirectResult(AzuSafeWrite.Direct.FAILED, AzuSafeWrite.Why.CHANGED)"))
    }

    @Test
    fun resize_recordsItsVersionAfterSettling() {
        val resize = code("extensions/Activity.kt").substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        val at = resize.indexOf("\n    val seen = AzuPhotoOp.versionForWrite(newPath)\n")
        assertTrue(at > resize.indexOf("AzuPhotoOp.holds(photos)"))
        assertTrue(at < resize.indexOf("AzuSafeWrite.replace("))
        assertFalse(resize.contains("AzuPhotoOp.versionOf(newPath)"))
    }

    @Test
    fun revert_recordsItsVersionAfterSettling() {
        val revert = code("azu/AzuOriginals.kt")
            .substringAfter("    fun revert(path: String, backup: File, confirmed: Revert, io: RevertIo): Reverted = AzuPhotoOp.run(path) {\n")
            .substringBefore("\n    }\n")
        assertTrue(revert.trimStart().startsWith("val seen = AzuPhotoOp.versionForWrite(path)\n"))
        assertFalse(revert.contains("AzuPhotoOp.versionOf(path)"))
    }

    @Test
    fun settleOwedTime_isTheSameSettlingAsReplace_underTheWriteLock() {
        // 測試裡拿 settleOwedTime 當「AzuSafeWrite.replace 一開始補的那一下」：兩邊要是同一個呼叫，而且在這張的寫入鎖裡
        val same = "settlePendingTime(target.absolutePath, { target.lastModified() }, { hashOf(target) }) { setTimeChecked(target, it) }"
        val safe = code("azu/AzuSafeWrite.kt")
        assertEquals(3, safe.split(same).size - 1)
        assertEquals(2, safe.split("        if (existed) $same\n").size - 1)
        assertTrue(
            safe.contains(
                "    fun settleOwedTime(target: File): Long = synchronized(lockFor(target.absolutePath)) {\n" +
                    "        $same\n" +
                    "    }\n"
            )
        )
    }
}
