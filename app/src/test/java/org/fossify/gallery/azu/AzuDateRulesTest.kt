package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.fossify.gallery.models.DateTaken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 審查（12/25 第四輪）拍攝日期規則：
 * - Codex 第 3 項：復原成原始照片放回「備份原圖當下」記的日期，不是復原前那張的。
 * - Codex 第 7 項：Android 8～10 查不到原本的拍攝時間（重試過），會覆蓋、搬走、刪掉原檔的動作停手。
 * - Codex 第 15 項：旋轉、縮小另存時 App 日期表跟著原圖。
 * - Claude 第 1 項：複製、搬移前先讀好來源的 App 日期紀錄。
 * - Codex 第 2 項：手動「修正拍攝日期」在 Android 11 以上不送出改媒體庫的請求。
 */
class AzuDateRulesTest {
    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n")

    private val a2020 = 1577836800000L
    private val b2025 = 1735689600000L

    @After
    fun clear() = AzuTakenKeep.clearForTest()

    // ---------------- Codex 第 3 項：備份時記的日期 ----------------

    @Test
    fun backupDates_roundTripAllKinds() {
        val cases = listOf(
            AzuOriginals.Dates(Taken.Value(a2020), a2020, appKnown = true),
            AzuOriginals.Dates(Taken.Null, null, appKnown = true),      // 原本媒體庫 NULL、App 表沒有紀錄
            AzuOriginals.Dates(null, b2025, appKnown = true),           // 媒體庫不知道、App 表有
            AzuOriginals.Dates(Taken.Value(a2020), null, appKnown = false), // App 表查失敗
            AzuOriginals.Dates(null, null, appKnown = false),
        )
        cases.forEach { d -> assertEquals(d.toString(), d, AzuOriginals.decodeDates(AzuOriginals.encodeDates(d))) }
        // 查詢失敗、沒有這一筆、0 都記成「不知道」（不會記成 1970）
        listOf(Taken.Failed, Taken.Absent, Taken.Zero).forEach { t ->
            assertNull(AzuOriginals.decodeDates(AzuOriginals.encodeDates(AzuOriginals.Dates(t, null, appKnown = true)))!!.store)
        }
        // 舊版備份沒有記、壞資料：回傳 null（復原時照舊）
        assertNull(AzuOriginals.decodeDates(null))
        assertNull(AzuOriginals.decodeDates("v:123"))
        assertNull(AzuOriginals.decodeDates(123L))
        assertNull(AzuOriginals.decodeDates("s:v:1"))
    }

    @Test
    fun revert_putsBackTheBackupTimeValue_notTheEditedPhotos() {
        // A（2020）的備份；B（2025）另存蓋過 A；復原時要放回 2020，不能是現在（B 的）2025
        val p = "/sdcard/DCIM/A.jpg"
        val dates = AzuOriginals.Dates(Taken.Value(a2020), a2020, appKnown = true)
        val op = AzuOriginals.keepForRevert(p, dates, sdk = 28) { Taken.Value(b2025) }
        assertNotNull(op)
        val t = System.currentTimeMillis()
        assertTrue(AzuTakenKeep.commit(p, op!!, id = null, now = t))
        assertEquals(true to Taken.Value(a2020), AzuTakenKeep.peekForTest(p, t + 1, null))
        // 備份時原本是 NULL：維持 NULL
        val q = "/sdcard/DCIM/Q.jpg"
        val nullOp = AzuOriginals.keepForRevert(q, AzuOriginals.Dates(Taken.Null, null, appKnown = true), sdk = 28) { Taken.Value(b2025) }!!
        assertTrue(AzuTakenKeep.commit(q, nullOp, id = null, now = t))
        assertEquals(true to Taken.Null, AzuTakenKeep.peekForTest(q, t + 1, null))
    }

    @Test
    fun revert_unknownBackupValue_putsBackNothing() {
        // 備份時不知道原本的值：不放回任何值（現在的值可能是別張蓋過來的），也不查現在的
        val p = "/sdcard/DCIM/A.jpg"
        val t = System.currentTimeMillis()
        AzuTakenKeep.keepCommitted(p, Taken.Value(b2025), id = null, now = t)
        assertEquals(true to Taken.Value(b2025), AzuTakenKeep.peekForTest(p, t + 1, null))
        var asked = false
        val op = AzuOriginals.keepForRevert(p, AzuOriginals.Dates(null, null, appKnown = false), sdk = 28) { asked = true; Taken.Value(b2025) }
        assertEquals(0L, op)
        assertFalse(asked)
        assertEquals(false to null, AzuTakenKeep.peekForTest(p, t + 2, null))
    }

    @Test
    fun revert_oldBackupWithoutDates_keepsTheCurrentValue_orStopsOnAndroid8To10() {
        val p = "/sdcard/DCIM/A.jpg"
        val op = AzuOriginals.keepForRevert(p, null, sdk = 28) { Taken.Value(a2020) }!!
        val t = System.currentTimeMillis()
        assertTrue(AzuTakenKeep.commit(p, op, id = null, now = t))
        assertEquals(true to Taken.Value(a2020), AzuTakenKeep.peekForTest(p, t + 1, null))
        // 查不到現在的值：Android 8～10 停手，Android 11 以上照做（本來就不寫）
        assertNull(AzuOriginals.keepForRevert(p, null, sdk = 29) { Taken.Failed })
        assertNotNull(AzuOriginals.keepForRevert(p, null, sdk = 30) { Taken.Failed })
    }

    @Test
    fun revertFlowUsesTheBackupDates() {
        val pager = code("activities/ViewPagerActivity.kt")
        val revert = pager.substringAfter("private fun azuRevertOriginal() {").substringBefore("\n    private fun azuRevertBySaf(")
        // 寫回之前讀備份記的日期、登記；寫好了 commit、放回 App 日期表；舊的 start(path) 不再用
        assertTrue(revert.indexOf("AzuOriginals.datesFor(this, backup)") in 0 until revert.indexOf("AzuOriginals.writeBack("))
        assertTrue(revert.indexOf("AzuOriginals.keepForRevert(path, dates)") in 0 until revert.indexOf("AzuOriginals.writeBack("))
        assertFalse(revert.contains("AzuTakenKeep.start(this, path)"))
        val ok = revert.substringAfter("AzuSafeWrite.Result.OK -> {").substringBefore("}")
        assertTrue(ok.indexOf("AzuTakenKeep.commit(path, takenOp)") < ok.indexOf("AzuOriginals.restoreAppDate(this, path, dates)"))
        val saf = pager.substringAfter("private fun azuRevertBySafWrite(").substringBefore("\n    override fun ")
        assertTrue(saf.indexOf("AzuTakenKeep.commit(path, takenOp)") < saf.indexOf("AzuOriginals.restoreAppDate(this, path, dates)"))
        // 備份時記、刪備份時一起清
        val orig = code("azu/AzuOriginals.kt")
        val backup = orig.substringAfter("fun backup(context: Context, path: String").substringBefore("\n    /**")
        assertTrue(backup.indexOf("readDates()") in 0 until backup.indexOf("copyOriginal("))
        assertTrue(backup.contains("datesPrefs(context).edit().putString(dst.name, encodeDates(dates)).commit()"))
        assertTrue(orig.substringAfter("fun forget(context: Context, path: String)").substringBefore("\n    /**").contains("datesPrefs(context).edit().remove(b.name).commit()"))
        assertTrue(orig.substringAfter("fun cleanup(context: Context)").substringBefore("\n    /**").contains("if (it !in kept) { datesEditor.remove(it)"))
        assertTrue(orig.substringAfter("fun clearAll(context: Context)").contains("datesPrefs(context).edit().clear().commit()"))
        // 手動修正拍攝日期後，備份時記的日期作廢
        val act = code("extensions/Activity.kt")
        val manual = act.substringAfter("fun AppCompatActivity.fixDateTakenByUser(").substringBefore("for (path in paths)")
        assertTrue(manual.contains("AzuOriginals.forgetDates(this, paths)"))
    }

    // ---------------- Codex 第 2 項：手動修正在 Android 11 以上不送出 ----------------

    @Test
    fun manualFixDoesNotSendMediaStoreWritesOnAndroid11() {
        val act = code("extensions/Activity.kt")
        val fix = act.substringAfter("fun AppCompatActivity.fixDateTakenByUser(").substringBefore("\n/** Azu 相簿：[onFailure]")
        assertTrue(fix.contains("val writeStore = org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken()"))
        // 建立 DATE_TAKEN 更新、送出批次都在 writeStore 裡面（迴圈裡的一份、最後剩下的一份）
        val guarded = fix.substringAfter("if (writeStore) {").substringBefore("\n                    }\n")
        assertTrue(guarded.contains("withValue(Images.Media.DATE_TAKEN, timestamp)"))
        assertTrue(guarded.contains("contentResolver.applyBatch(MediaStore.AUTHORITY, operations)"))
        assertTrue(fix.contains("if (writeStore && operations.isNotEmpty()) {\n                contentResolver.applyBatch(MediaStore.AUTHORITY, operations)"))
        assertEquals(1, Regex("""withValue\(Images\.Media\.DATE_TAKEN""").findAll(fix).count())
        assertEquals(2, Regex("""contentResolver\.applyBatch\(""").findAll(fix).count())
        // App 自己的日期表照樣更新（相簿顯示、排序用）
        assertTrue(fix.contains("dateTakensDB.insertAll(dateTakens)"))
    }

    // ---------------- Codex 第 7 項：Android 8～10 查不到就停手 ----------------

    @Test
    fun unknownOldDateStopsTheseFlowsOnAndroid8To10() {
        val act = code("extensions/Activity.kt")
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        assertTrue(rotate.contains("AzuTakenKeep.startOrNull(this, newPath"))
        assertFalse(rotate.contains("AzuTakenKeep.start(this"))
        assertTrue(rotate.indexOf("if (takenOp == null) {") in 0 until rotate.indexOf("AzuOriginals.backup("))
        val exif = act.substringAfter("fun Activity.tryRotateByExif(").substringBefore("\nfun ")
        assertTrue(exif.contains("AzuTakenKeep.startOrNull(this, path) ?: return false"))
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.contains("AzuTakenKeep.startOrNull(this, newPath"))
        assertTrue(resize.indexOf("if (takenOp == null) {") in 0 until resize.indexOf("AzuOriginals.backup("))
        // 丟進回收桶：每一張先看，查不到的不丟（原檔不動），最後跳提示
        val trash = act.substringAfter("fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\nfun ")
        val loop = trash.substringAfter("for (source in paths) {")
        assertTrue(loop.indexOf("AzuTakenKeep.mustStop(takenBefore.taken(source))") in 0 until loop.indexOf("AzuTrashLock.withLock"))
        assertTrue(loop.indexOf("unknownTaken++") in 0 until loop.indexOf("AzuTrashLock.withLock"))
        // azu27 第五輪：跟其他沒丟成的原因合成一句提示（數字見 AzuTrashBatchTest）
        val msg = act.substringAfter("private fun android.content.Context.azuTrashKeptMessage(").substringBefore("\n}\n")
        assertTrue(msg.contains("R.string.azu_bin_reason_taken, s.unknownTaken"))
        // 編輯器：先查、查不到就不存（也不先備份）
        val edit = code("activities/EditActivity.kt")
        val save = edit.substringAfter("private fun saveBitmapToPath(").substringBefore("\n    private fun ")
        assertTrue(save.indexOf("AzuTakenKeep.mustStop(snap.store)") in 0 until save.indexOf("AzuOriginals.backup("))
        // 用網址查的也重試
        val keep = code("azu/AzuDateTakenKeep.kt")
        assertTrue(keep.substringAfter("private fun queryUri(").contains("AzuTakenKeep.retry(AzuTakenKeep.QUERY_TRIES)"))
    }

    // ---------------- Codex 第 15 項：旋轉、縮小另存 ----------------

    @Test
    fun rotateAndResizeSaveAsFollowTheSourceAppDate() {
        val act = code("extensions/Activity.kt")
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        // 寫檔前讀原圖的 App 日期紀錄，寫好（commit）之後換掉目的路徑以前那張的
        assertTrue(rotate.indexOf("AzuDateTakenKeep.appTakenOf(this, oldPath)") in 0 until rotate.indexOf("AzuSafeWrite.replace("))
        assertTrue(rotate.indexOf("AzuDateTakenKeep.afterSaveAs(this, oldPath, newPath, sourceApp)") > rotate.indexOf("AzuTakenKeep.commit(newPath, takenOp)"))
        assertTrue(rotate.indexOf("AzuDateTakenKeep.afterSaveAs(") < rotate.indexOf("rescanPaths(arrayListOf(newPath))"))
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.indexOf("AzuDateTakenKeep.appTakenOf(this, oldPath)") in 0 until resize.indexOf("AzuSafeWrite.replace("))
        val done = resize.substringAfter("val done: (Boolean) -> Unit = { ok ->").substringBefore("\n    }\n")
        assertTrue(done.indexOf("AzuTakenKeep.commit(newPath, takenOp)") < done.indexOf("AzuDateTakenKeep.afterSaveAs(this, oldPath, newPath, sourceApp)"))
        // afterSaveAs 跟編輯器同一個規則：原地的不動，另存的來源有就抄、沒有就刪
        val keep = code("azu/AzuDateTakenKeep.kt")
        val fn = keep.substringAfter("fun afterSaveAs(").substringBefore("\n    }")
        assertTrue(fn.contains("if (same) return"))
        assertTrue(fn.contains("applyAppEntry(context, targetPath, appEntryFor(sourceApp, sameFile = false))"))
    }

    // ---------------- Codex 第 12 項：原檔沒刪掉的只算複製 ----------------

    @Test
    fun splitKept_keptSourcesCountAsCopies() {
        val results = listOf("/sdcard/Download/a.jpg" to "/sdcard/DCIM/a.jpg", "/sdcard/Download/b.jpg" to "/sdcard/DCIM/b(1).jpg", "/sdcard/Download/c.jpg" to "/sdcard/DCIM/c.jpg")
        val (moved, copied) = AzuDateTakenKeep.splitKept(results, setOf("/sdcard/Download/b.jpg"))
        assertEquals(listOf(results[0], results[2]), moved)
        assertEquals(listOf(results[1]), copied)
        // 全部按取消：沒有一張算搬走
        val (none, all) = AzuDateTakenKeep.splitKept(results, results.map { it.first }.toSet())
        assertTrue(none.isEmpty())
        assertEquals(results, all)
        // 沒有原檔還在的（含複製）：照舊
        assertEquals(results to emptyList<Pair<String, String>>(), AzuDateTakenKeep.splitKept(results, emptySet()))
    }

    // ---------------- Claude 第 1 項：搬移前先讀好來源的 App 日期 ----------------

    @Test
    fun pickAppDates_matchesPathsIgnoringCase() {
        fun row(path: String, taken: Long) = DateTaken(null, path, path.substringAfterLast('/'), path.substringBeforeLast('/'), taken, 0, 0L)
        val rows = mapOf(
            "/sdcard/DCIM" to listOf(row("/sdcard/DCIM/A.jpg", a2020), row("/sdcard/DCIM/Zero.jpg", 0L)),
            "/sdcard/Other" to emptyList(),
        )
        val got = AzuDateTakenKeep.pickAppDates(listOf("/sdcard/DCIM/a.JPG", "/sdcard/DCIM/B.jpg", "/sdcard/DCIM/Zero.jpg", "/sdcard/Other/C.jpg"), rows)
        assertEquals(a2020, got["/sdcard/DCIM/a.JPG"])
        // 沒有紀錄（或是 0）的也放進去（值是 null）：表示「動作前確定沒有」，做完要刪掉目的路徑的舊紀錄
        assertTrue(got.containsKey("/sdcard/DCIM/B.jpg"))
        assertNull(got["/sdcard/DCIM/B.jpg"])
        assertNull(got["/sdcard/DCIM/Zero.jpg"])
        assertTrue(got.containsKey("/sdcard/Other/C.jpg"))
        assertEquals(4, got.size)
        // 一個資料夾查一次（不是一張查一次）
        val keep = code("azu/AzuDateTakenKeep.kt")
        val read = keep.substringAfter("fun readAppDates(").substringBefore("\n    /**")
        assertTrue(read.contains(".distinct().forEach { folder -> rows[folder] = context.dateTakensDB.getDateTakensFromPath(folder) }"))
        assertFalse(read.contains("getDateTakenOf("))
    }
}
