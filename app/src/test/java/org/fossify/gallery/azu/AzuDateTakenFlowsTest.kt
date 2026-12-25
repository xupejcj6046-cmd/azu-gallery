package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.TimeZone

/**
 * 12/25 第二輪：除了編輯器存檔，複製、搬移、從回收桶還原、同檔名縮小、旋轉、復原成原始照片也不准跑 fixDateTaken，
 * 拍攝時間由 rescanPaths（commons 的 AzuTakenKeep）放回動作前的值。這裡讀原始碼確認每個流程都有接上。
 * 時區算法（UTC+8、EXIF 沒寫時區、修改時間差很遠）的數字測試在 commons 的 AzuTakenKeepTest 和 AzuDateTakenKeepTest。
 */
class AzuDateTakenFlowsTest {
    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n")

    @Test
    fun fixDateTakenIsOnlyForTheManualMenu() {
        val callers = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""fixDateTaken(ByUser)?\(""").containsMatchIn(it.readText().replace(Regex("""//.*"""), "")) }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
        // 定義（含它自己掃描完再呼叫一次）在 extensions/Activity.kt，唯一的使用者是「修正拍攝日期」選單
        assertEquals(setOf("extensions/Activity.kt", "adapters/MediaAdapter.kt"), callers)
        val act = code("extensions/Activity.kt").replace(Regex("""//.*"""), "")
        assertFalse(act.contains("fixDateTaken("))
        assertEquals(2, Regex("""fixDateTakenByUser\(""").findAll(act).count()) // 定義＋遞迴
        // 手動重算前先讓之前動作記的值作廢，之後的掃描才不會把修好的值放回舊的
        val manual = act.substringAfter("fun AppCompatActivity.fixDateTakenByUser(").substringBefore("for (path in paths)")
        assertTrue(manual.contains("AzuTakenKeep.forget(paths)"))
        val adapter = code("adapters/MediaAdapter.kt")
        assertTrue(adapter.contains("R.id.cab_fix_date_taken -> fixDateTaken()"))
        assertTrue(adapter.substringAfter("private fun fixDateTaken() {").substringBefore("private fun ").contains("activity.fixDateTakenByUser(getSelectedPaths(), true)"))
    }

    @Test
    fun copyAndMoveUseTheKeeper() {
        listOf("activities/ViewPagerActivity.kt", "adapters/DirectoryAdapter.kt", "adapters/MediaAdapter.kt").forEach { f ->
            val c = code(f)
            val copy = c.substringAfter("tryCopyMoveFilesTo(fileDirItems, isCopyOperation) {").substringBefore("\n    }\n")
            assertTrue(f, copy.contains("AzuDateTakenKeep.afterCopyMove("))
        }
    }

    @Test
    fun recycleBinRemembersAndRestores() {
        val act = code("extensions/Activity.kt")
        val trash = act.substringAfter("fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\nfun ")
        // 丟進去之前查（原檔那筆之後會被刪）、每條路（正常、OTG、出錯）都存
        assertTrue(trash.indexOf("AzuTakenKeep.query(") in 0 until trash.indexOf("for (source in paths)"))
        assertEquals(3, Regex("""AzuTrashTaken\.saveAll\(""").findAll(trash).count())
        val restore = act.substringAfter("fun BaseSimpleActivity.restoreRecycleBinPaths(").substringBefore("\nfun ")
        assertTrue(restore.indexOf("AzuTrashTaken.take(") in 0 until restore.indexOf("rescanPaths(newPaths)"))
        assertTrue(restore.contains("AzuTakenKeep.remember(destination, taken)"))
        assertTrue(act.substringAfter("fun BaseSimpleActivity.emptyTheRecycleBin(").substringBefore("\nfun ").contains("AzuTrashTaken.clear("))
        assertTrue(act.substringAfter("private fun BaseSimpleActivity.azuKeepOlderRecycleBinCopy(").substringBefore("\nfun ").contains("AzuTrashTaken.move("))
    }

    @Test
    fun contentChangesRememberBeforeWriting() {
        val act = code("extensions/Activity.kt")
        // 同檔名縮小（單張、多張都走 resizeImage）、旋轉兩條路：寫檔（AzuSafeWrite.replace）之前記
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.indexOf("AzuTakenKeep.rememberNow(") in 0 until resize.indexOf("AzuSafeWrite.replace("))
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        assertTrue(rotate.indexOf("AzuTakenKeep.rememberNow(") in 0 until rotate.indexOf("AzuSafeWrite.replace("))
        val exif = act.substringAfter("fun Activity.tryRotateByExif(").substringBefore("\nfun ")
        assertTrue(exif.indexOf("AzuTakenKeep.rememberNow(") in 0 until exif.indexOf("AzuSafeWrite.replace("))
        val rescanUpdate = act.substringAfter("fun BaseSimpleActivity.rescanPathsAndUpdateLastModified(").substringBefore("\nfun ")
        assertTrue(rescanUpdate.contains("rescanPaths(paths, callback)"))
        // 復原成原始照片
        val pager = code("activities/ViewPagerActivity.kt")
        val revert = pager.substringAfter("ensureBackgroundThread {\n                // Azu 相簿（12/25）：寫回原圖前").substringBefore("when (safe)")
        assertTrue(revert.indexOf("AzuTakenKeep.rememberNow(") in 0 until revert.indexOf("AzuOriginals.writeBack("))
    }

    @Test
    fun directScansKeepTheValueToo() {
        assertFalse(code("App.kt").contains("MediaScannerConnection.scanFile("))
        assertFalse(code("azu/AzuTempFiles.kt").contains("MediaScannerConnection.scanFile("))
    }

    @Test
    fun farModifiedTimeOnAndroid9WouldHaveBeenShifted() {
        // 平板：檔案修改時間 2026-12-25 12:00（跟拍攝時間差很遠）→ 系統掃描當 UTC；fixDateTaken 當手機時區
        val system = AzuDateTaken.parse("2023:05:14 10:20:30", null, TimeZone.getTimeZone("UTC"))!!
        val fixed = AzuDateTaken.parse("2023:05:14 10:20:30", null, TimeZone.getTimeZone("Asia/Taipei"))!!
        assertEquals(8 * 3600_000L, system - fixed)
        // 複製、還原後不管掃描算出什麼，都寫回動作前（系統原本）的值
        assertEquals(system, AzuDateTakenKeep.toRestore(system, fixed))
    }
}
