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
 *
 * 二、手動「修復拍攝日期」一開始就把選到的每一張之前登記的拍攝時間全部作廢（Codex 抽查 A4），在檔案最後一段。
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

    // ================================================================ 二、手動「修復拍攝日期」（Codex 抽查 A4）
    // 原本一按下去，就把選到的每一張之前登記的拍攝時間（AzuTakenKeep）全部作廢——那時候一張都還沒改成。
    // 沒有 EXIF 日期、算不出來、寫不進去的那幾張，之後的掃描也就放不回原本的拍攝時間。
    // 現在一張一張做（AzuDateTaken.fixOne）：媒體庫那一筆真的改成了，登記的值換成修好的值；只改到 App 自己的表的才作廢；
    // 什麼都沒改成的原樣留著。這裡用真的 AzuTakenKeep 照情境跑，最後五項才是 fixDateTakenByUser 接線的釘子。

    private val shot = "/storage/emulated/0/DCIM/azu27g_fix.jpg"

    /** 之前的動作（旋轉、編輯……）替這張登記的「原本的拍攝時間」 */
    private val before = AzuTakenKeep.Taken.Value(1_500_000_000_000L)

    /** 照 EXIF 算出來的 */
    private val exif = 1_684_030_830_000L

    private fun registered(path: String = shot) = AzuTakenKeep.keepCommitted(path, before, id = id)

    /** 之後晚到的掃描會拿去放回的值（沒有可用的登記是 null） */
    private fun wouldPutBack(path: String = shot): AzuTakenKeep.Taken? = AzuTakenKeep.peekForTest(path, System.currentTimeMillis(), id).second

    /** 照 fixDateTakenByUser 的接法修一張；[steps] 記下實際做了哪些事、順序 */
    private fun fix(
        steps: ArrayList<String> = ArrayList(),
        path: String = shot,
        stamp: () -> Long? = { exif },
        missing: Boolean = false,
        store: ((Long) -> Boolean)? = { true },
        app: (Long) -> Unit = {},
    ): AzuDateTaken.Fixed? = AzuDateTaken.fixOne(
        stamp = {
            steps.add("stamp")
            stamp()
        },
        missing = {
            steps.add("missing")
            missing
        },
        writeStore = store?.let { s ->
            { t: Long ->
                steps.add("store")
                s(t)
            }
        },
        writeApp = { t ->
            steps.add("app")
            app(t)
        },
        replace = { t ->
            steps.add("replace")
            AzuTakenKeep.keepCommitted(path, AzuTakenKeep.Taken.Value(t), id = id)
        },
        forget = {
            steps.add("forget")
            AzuTakenKeep.forget(listOf(path))
        },
    )

    private fun failing(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalStateException) {
            return
        }
        throw AssertionError("應該把錯誤丟出去（這一張算沒修）")
    }

    @Test
    fun manualFix_ofAPhotoWithNoDate_changesNothing_andItsRegisteredDateStays() {
        registered()
        val steps = ArrayList<String>()
        assertNull(fix(steps, stamp = { null }))
        assertEquals("算不出日期：什麼都不問、不寫", listOf("stamp"), steps)
        assertEquals("之前登記的拍攝時間照舊有效（原本一開始就被作廢）", before, wouldPutBack())
    }

    @Test
    fun manualFix_ofSeveralPhotos_onlyTouchesTheOnesItFixed() {
        // Codex 抽查 A4 的情境：一次選三張——甲修好了，乙沒有 EXIF 日期，丙寫媒體庫時出錯
        val a = "/storage/emulated/0/DCIM/azu27g_a.jpg"
        val b = "/storage/emulated/0/DCIM/azu27g_b.jpg"
        val c = "/storage/emulated/0/DCIM/azu27g_c.jpg"
        listOf(a, b, c).forEach { registered(it) }
        assertEquals(exif, fix(path = a)!!.taken)
        assertNull(fix(path = b, stamp = { null }))
        failing { fix(path = c, store = { throw IllegalStateException("媒體庫沒回應") }) }
        assertEquals("修好的那一張：登記的值換成修好的", AzuTakenKeep.Taken.Value(exif), wouldPutBack(a))
        assertEquals("沒有日期的那一張：保護還在", before, wouldPutBack(b))
        assertEquals("寫不進去的那一張：保護還在", before, wouldPutBack(c))
    }

    @Test
    fun manualFix_thatChangesTheLibraryRow_registersTheFixedDate_inThisOrder() {
        registered()
        val steps = ArrayList<String>()
        val fixed = fix(steps)!!
        assertEquals(exif, fixed.taken)
        assertFalse(fixed.missing)
        assertEquals(listOf("stamp", "missing", "store", "replace", "app"), steps)
        assertEquals(AzuTakenKeep.Taken.Value(exif), wouldPutBack())
    }

    @Test
    fun lateScan_afterAManualFix_putsBackTheFixedDate_notTheOldOne() {
        registered()
        fix()
        val (found, wanted) = AzuTakenKeep.takeForTest(shot, System.currentTimeMillis(), id)
        assertTrue("修好的值登記著，晚到的掃描用得到", found)
        // 掃描照 EXIF 又算成別的值（沒寫時區的差 8 小時）：放回的是使用者修好的，不是更早登記的舊值
        val rescanned = AzuTakenKeep.Taken.Value(exif - 8 * 3_600_000L)
        assertEquals(AzuTakenKeep.Action.Write(exif), AzuTakenKeep.decide(wanted!!, rescanned))
        assertEquals("掃描出來就是修好的值：不用寫", AzuTakenKeep.Action.None, AzuTakenKeep.decide(wanted, AzuTakenKeep.Taken.Value(exif)))
    }

    @Test
    fun manualFix_whenTheLibraryHasNoRowForThePhoto_dropsTheRegisteredDate() {
        // 媒體庫沒有那一筆（更新了 0 筆）：只改到 App 自己的表。登記的舊值作廢（跟原本一樣），也不登記媒體庫裡根本沒有的值
        registered()
        fix(store = { false })
        assertNull(AzuTakenKeep.entryForTest(shot))
    }

    @Test
    fun manualFix_whenTheLibraryHasNoRowForThePhoto_goesInThisOrder() {
        registered()
        val steps = ArrayList<String>()
        val fixed = fix(steps, missing = true, store = { false })!!
        assertTrue("改之前媒體庫沒有值：呼叫的人要請系統重新掃描、掃完再修一次", fixed.missing)
        assertEquals(listOf("stamp", "missing", "store", "app", "forget"), steps)
    }

    @Test
    fun manualFix_onAndroid11_neverRegistersADateTheLibraryWasNotGiven() {
        // Android 11 以上不寫媒體庫（writeStore 是 null）：沒有「修好的值」可以登記
        registered()
        val steps = ArrayList<String>()
        assertEquals(exif, fix(steps, store = null)!!.taken)
        assertFalse(steps.contains("store") || steps.contains("replace"))
        assertTrue(steps.contains("app"))
    }

    @Test
    fun manualFix_onAndroid11_goesInThisOrder_andDropsTheRegisteredDate() {
        registered()
        val steps = ArrayList<String>()
        fix(steps, store = null)
        assertEquals(listOf("stamp", "missing", "app", "forget"), steps)
        assertNull(AzuTakenKeep.entryForTest(shot))
    }

    @Test
    fun manualFix_whenWritingTheLibraryFails_leavesTheRegisteredDateAlone() {
        registered()
        val steps = ArrayList<String>()
        failing { fix(steps, store = { throw IllegalStateException("媒體庫沒回應") }) }
        assertEquals(listOf("stamp", "missing", "store"), steps)
        assertEquals("什麼都沒改成：登記的值原樣", before, wouldPutBack())
    }

    @Test
    fun manualFix_whenTheAppsTableFails_theRegisteredDateAlreadyFollowsTheLibrary() {
        // 媒體庫那一筆已經改成了，接著 App 自己的表寫不進去：登記的值要已經是修好的（不然晚到的掃描會把舊值放回媒體庫）
        registered()
        failing { fix(app = { throw IllegalStateException("資料庫寫不進去") }) }
        assertEquals(AzuTakenKeep.Taken.Value(exif), wouldPutBack())
    }

    @Test
    fun manualFix_onAndroid11_whenTheAppsTableFails_keepsTheRegisteredDate() {
        // 只改 App 自己的表（Android 11 以上）卻寫不進去：什麼都沒改成，登記的值不能先作廢
        registered()
        failing { fix(store = null, app = { throw IllegalStateException("資料庫寫不進去") }) }
        assertEquals(before, wouldPutBack())
    }

    @Test
    fun manualFix_withNoRowInTheLibrary_whenTheAppsTableFails_keepsTheRegisteredDate() {
        // 媒體庫沒有那一筆（更新了 0 筆）、App 自己的表也寫不進去：一樣什麼都沒改成
        registered()
        failing { fix(store = { false }, app = { throw IllegalStateException("資料庫寫不進去") }) }
        assertEquals(before, wouldPutBack())
    }

    @Test
    fun manualFix_asksWhetherTheDateWasMissing_beforeItWritesAnything() {
        var stored = 0L // 假的媒體庫那一筆的拍攝時間（0＝沒有）
        val fixed = AzuDateTaken.fixOne(
            stamp = { exif },
            missing = { stored == 0L },
            writeStore = { t ->
                stored = t
                true
            },
            writeApp = {},
            replace = {},
            forget = {},
        )!!
        assertEquals(exif, stored)
        assertTrue("改之前沒有值（原本有幾張是寫完才看，永遠看到有值）", fixed.missing)
    }

    private fun manualFix() = code("extensions/Activity.kt")
        .substringAfter("fun AppCompatActivity.fixDateTakenByUser(")
        .substringBefore("\nfun BaseSimpleActivity.saveRotatedImageToFile(")

    /** 修一張的那一段：整個在這張照片的操作鎖裡 */
    private fun lockedPart() = manualFix().substringAfter("val fixed = AzuPhotoOp.run(path) {\n").substringBefore("\n                    } ?: continue")

    @Test
    fun manualFix_touchesNoRegisteredDate_beforeItHasFixedAPhoto() {
        val fn = manualFix()
        assertTrue(fn.length > 1500)
        val head = fn.substringBefore("for (path in paths) {")
        assertTrue(head.contains("val writeStore = org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken()"))
        assertFalse("迴圈之前不准碰之前登記的拍攝時間（原本這裡一口氣作廢全部）", head.contains("AzuTakenKeep.forget") || head.contains("AzuTakenKeep.keep"))
        assertEquals(1, Regex("""AzuTakenKeep\.forget\(""").findAll(fn).count())
        assertEquals(1, Regex("""AzuTakenKeep\.keep""").findAll(fn).count())
        assertFalse(fn.contains("userSetTaken"))
    }

    @Test
    fun manualFix_fixesEachPhoto_underThatPhotosOperationLock() {
        val fn = manualFix()
        assertEquals(1, Regex("""AzuPhotoOp\.run\(""").findAll(fn).count())
        val locked = lockedPart()
        assertTrue(locked.trimStart().startsWith("org.fossify.gallery.azu.AzuDateTaken.fixOne(\n"))
        assertTrue(locked.trimEnd().endsWith(")"))
        // 讀 EXIF、看媒體庫原本的值、兩個寫入、動登記的值，全部在鎖裡面，而且整個函式只有這一份
        for (inside in listOf(
            "ExifInterface(path)", "getFileDateTaken(path)", "store.takeIf {", "mediaDB.updateFavoriteDateTaken(",
            "AzuTakenKeep.keepCommitted(", "AzuTakenKeep.forget(",
        )) {
            assertEquals(inside, 1, fn.split(inside).size - 1)
            assertTrue(inside, locked.contains(inside))
        }
    }

    @Test
    fun manualFix_writesTheLibraryOnlyThroughTheEntryThatAndroid11Closes() {
        val fn = manualFix()
        assertEquals(1, Regex("""Images\.Media\.DATE_TAKEN""").findAll(fn).count())
        assertEquals(1, Regex("""contentResolver\.update\(""").findAll(fn).count())
        val store = fn.substringAfter("val store: (Long) -> Boolean = { taken ->\n").substringBefore("\n                    }\n")
        assertEquals(
            "                        val values = ContentValues().apply { put(Images.Media.DATE_TAKEN, taken) }\n" +
                "                        contentResolver.update(getFileUri(path), values, \"\${Images.Media.DATA} = ?\", arrayOf(path)) > 0",
            store,
        )
        assertEquals("store 只交給 writeStore 把關的那一個入口", 2, Regex("""\bstore\b""").findAll(fn).count())
        assertTrue(lockedPart().contains("                            writeStore = store.takeIf { writeStore },\n"))
        assertFalse(fn.contains("applyBatch") || fn.contains("ContentProviderOperation"))
    }

    @Test
    fun manualFix_wiresTheRegisteredDate_toTheFixedValueOrToNothing() {
        val locked = lockedPart()
        assertTrue(
            locked.contains(
                "                            replace = { taken ->\n" +
                    "                                org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(path, org.fossify.commons.helpers.AzuTakenKeep.Taken.Value(taken))\n" +
                    "                            },\n"
            )
        )
        assertTrue(locked.contains("                            forget = { org.fossify.commons.helpers.AzuTakenKeep.forget(listOf(path)) },\n"))
        assertTrue(locked.contains("                            writeApp = { taken -> mediaDB.updateFavoriteDateTaken(path, taken) },\n"))
    }

    @Test
    fun manualFix_countsOnlyThePhotosItFixed() {
        val fn = manualFix()
        assertTrue(lockedPart().contains("                            missing = { !hasRescanned && getFileDateTaken(path) == 0L },\n"))
        // 修好的才算數：有沒有修到、App 的日期表、要不要重新掃描，都在 fixOne 回傳之後、拿它回傳的值
        val after = fn.substringAfter("\n                    } ?: continue\n").substringBefore("\n                } catch (e: Exception) {")
        assertTrue(after.trimStart().startsWith("didUpdateFile = true\n"))
        assertEquals(1, Regex("""didUpdateFile = true""").findAll(fn).count())
        assertTrue(after.contains("                        fixed.taken,\n"))
        assertTrue(after.contains("                    if (fixed.missing) {\n                        pathsToRescan.add(path)\n                    }"))
        assertEquals(1, Regex("""pathsToRescan\.add\(""").findAll(fn).count())
        assertEquals(1, Regex("""dateTakens\.add\(""").findAll(fn).count())
    }
}
