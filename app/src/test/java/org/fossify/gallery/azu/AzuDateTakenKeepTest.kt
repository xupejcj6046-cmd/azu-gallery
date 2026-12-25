package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Action
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.fossify.gallery.azu.AzuDateTakenKeep.AppEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone

/**
 * 12/25 實機（Fire 平板，Android 9）：EXIF 拍攝時間沒寫時區，存檔覆蓋後媒體庫的拍攝時間少 8 小時。
 * Android 9 的系統掃描把沒寫時區的 EXIF 當 UTC；存檔後原本的 fixDateTaken 用手機時區（UTC+8）重算寫回。
 * azu27 審查（第三輪）：另存蓋掉別的檔記原圖的值；App 日期表的舊紀錄不能留給同路徑的別張照片。
 */
class AzuDateTakenKeepTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val exif = "2023:05:14 10:20:30" // 沒有 OffsetTimeOriginal
    private val taipei = TimeZone.getTimeZone("Asia/Taipei")
    private val utc = TimeZone.getTimeZone("UTC")

    @Test
    fun noOffsetExifIsReadDifferentlyBySystemAndFixDateTaken() {
        // 平板實測的兩個值：存檔前 1684059630000（系統掃描，當 UTC），存檔後 1684030830000（fixDateTaken，當 UTC+8）
        val system = AzuDateTaken.parse(exif, null, utc)
        val fixed = AzuDateTaken.parse(exif, null, taipei)
        assertEquals(1684059630000L, system)
        assertEquals(1684030830000L, fixed)
        assertEquals(8 * 3600_000L, system!! - fixed!!)
        // 覆蓋後不管掃描或 fixDateTaken 算出什麼，都寫回存檔前的值；realme 修改時間差很遠時掃描給 NULL，一樣寫回
        assertEquals(Action.Write(system), AzuTakenKeep.decide(Taken.Value(system), Taken.Value(fixed)))
        assertEquals(Action.Write(system), AzuTakenKeep.decide(Taken.Value(system), Taken.Null))
    }

    @Test
    fun saveAsRecordsTheOriginalsValueEvenOverAnExistingFile() {
        // 覆蓋原圖：記原圖自己的
        assertEquals("/sdcard/DCIM/P.jpg", AzuDateTakenKeep.snapshotFrom("/sdcard/DCIM/P.jpg", "/sdcard/DCIM/P.jpg"))
        assertEquals("/sdcard/DCIM/p.JPG", AzuDateTakenKeep.snapshotFrom("/sdcard/DCIM/P.jpg", "/sdcard/DCIM/p.JPG")) // 只差大小寫是同一個檔
        // 另存成已經存在的 Q：內容和 EXIF 是 P 的，記 P 的值（原本記成 Q 自己的）
        assertEquals("/sdcard/DCIM/P.jpg", AzuDateTakenKeep.snapshotFrom("/sdcard/DCIM/P.jpg", "/sdcard/DCIM/Q.jpg"))
        // azu27 第五輪（Codex 第 8 項）：別的 App 傳來的網址（沒有路徑）：不能拿目的檔自己的值（另存蓋掉 Q 時那是 Q 的日期）
        assertNull(AzuDateTakenKeep.snapshotFrom(null, "/sdcard/DCIM/Q.jpg"))
    }

    @Test
    fun unknownSourceIsNeverTheTargetItself() {
        // azu27 第五輪（Codex 第 8 項）：外部分享的 A（只有網址）另存蓋掉相簿裡的 B：B 以前的 App 日期紀錄要刪掉，不能當成同一張留著
        val snap = AzuDateTakenKeep.Snapshot(Taken.Absent, null, from = null)
        assertFalse(snap.sameAs("/sdcard/DCIM/B.jpg"))
        assertEquals(AppEntry.Delete, AzuDateTakenKeep.appEntryFor(snap.app, snap.sameAs("/sdcard/DCIM/B.jpg")))
        // 真的覆蓋原圖（路徑一樣，只差大小寫也算）：App 表不動
        val own = AzuDateTakenKeep.Snapshot(Taken.Value(1684030830000L), 1684030830000L, from = "/sdcard/DCIM/P.jpg")
        assertTrue(own.sameAs("/sdcard/DCIM/p.JPG"))
        assertEquals(AppEntry.Keep, AzuDateTakenKeep.appEntryFor(own.app, own.sameAs("/sdcard/DCIM/P.jpg")))
        // 另存成別的路徑：抄原圖的
        assertEquals(AppEntry.Put(1684030830000L), AzuDateTakenKeep.appEntryFor(own.app, own.sameAs("/sdcard/DCIM/Q.jpg")))
        // snapshot()：原圖路徑不知道時，絕不查目標檔
        val code = listOf(
            File("src/main/kotlin/org/fossify/gallery/azu/AzuDateTakenKeep.kt"),
            File("app/src/main/kotlin/org/fossify/gallery/azu/AzuDateTakenKeep.kt"),
        ).first { it.isFile }.readText().replace("\r\n", "\n")
        val fn = code.substringAfter("fun snapshot(context: Context").substringBefore("\n    /**")
        assertFalse(fn.contains("from ?: targetPath"))
        assertTrue(fn.contains("if (from != null) AzuTakenKeep.before(context, from)"))
        assertTrue(code.substringAfter("fun restore(context: Context, targetPath: String, snapshot: Snapshot)").substringBefore("\n    }").contains("snapshot.sameAs(targetPath)"))
    }

    @Test
    fun appTableNeverKeepsAnotherPhotosEntry() {
        // 覆蓋原檔：紀錄就是自己的，不動
        assertEquals(AppEntry.Keep, AzuDateTakenKeep.appEntryFor(1684030830000L, sameFile = true))
        assertEquals(AppEntry.Keep, AzuDateTakenKeep.appEntryFor(null, sameFile = true))
        // 寫到別的路徑：來源有值就寫入（REPLACE），沒有就刪掉目的路徑以前那張的紀錄
        assertEquals(AppEntry.Put(1684030830000L), AzuDateTakenKeep.appEntryFor(1684030830000L, sameFile = false))
        assertEquals(AppEntry.Delete, AzuDateTakenKeep.appEntryFor(null, sameFile = false))
        assertEquals(AppEntry.Delete, AzuDateTakenKeep.appEntryFor(0L, sameFile = false))
    }

    @Test
    fun keepBothResultsAreUsedAsIs() {
        // 「保留兩者」：實際目的是 A (1).jpg；直接用交回來的路徑，不用「目的資料夾/原檔名」猜
        val dst = File(tmp.newFolder("b"), "A(1).jpg").apply { writeText("x") }
        val results = listOf("/sdcard/DCIM/A.jpg" to dst.absolutePath)
        assertEquals(results, AzuDateTakenKeep.expand(results))
        // 整個資料夾直接改名搬過去的：展開成每個檔，來源是對應的檔
        val folder = tmp.newFolder("moved")
        File(folder, "x.jpg").writeText("1")
        File(folder, "sub").mkdirs()
        File(folder, "sub/y.jpg").writeText("2")
        val expanded = AzuDateTakenKeep.expand(listOf("/sdcard/Old" to folder.absolutePath)).toSet()
        assertEquals(
            setOf("/sdcard/Old/x.jpg" to File(folder, "x.jpg").absolutePath, "/sdcard/Old/sub/y.jpg" to File(folder, "sub/y.jpg").absolutePath),
            expanded
        )
    }

    @Test
    fun fiftyFilesKeepTheirOwnValues() {
        // 一次複製 50 張：每張各自記、各自用，互不影響（同一次操作第二次掃描也拿得到）
        AzuTakenKeep.clearForTest()
        val now = 4_000_000_000L
        val base = 1684059630000L
        repeat(50) { i ->
            val id = AzuTakenKeep.FileId(1L, 1000L + i, 95366L)
            AzuTakenKeep.keepCommitted("/sdcard/Pictures/b/p$i.jpg", Taken.Value(base + i * 1000L), source = "/sdcard/DCIM/p$i.jpg", id = id, now = now)
        }
        repeat(50) { i ->
            val id = AzuTakenKeep.FileId(1L, 1000L + i, 95366L)
            assertEquals(true to Taken.Value(base + i * 1000L), AzuTakenKeep.takeForTest("/sdcard/Pictures/b/p$i.jpg", now + 5_000, id))
            assertEquals(true to Taken.Value(base + i * 1000L), AzuTakenKeep.takeForTest("/sdcard/Pictures/b/p$i.jpg", now + 20_000, id))
        }
        AzuTakenKeep.clearForTest()
    }

    @Test
    fun editorRegistersBeforeWritingAndCommitsAfter() {
        val code = listOf(
            File("src/main/kotlin/org/fossify/gallery/activities/EditActivity.kt"),
            File("app/src/main/kotlin/org/fossify/gallery/activities/EditActivity.kt"),
        ).first { it.isFile }.readText().replace("\r\n", "\n")
        val save = code.substringAfter("private fun saveBitmapToPath(").substringBefore("private fun azuCompressTo(")
        // 要在寫檔（AzuSafeWrite.replace）之前記下來：Android 11 以上寫完檔系統就會自己重新掃描
        assertTrue(save.indexOf("AzuDateTakenKeep.snapshot(") in 0 until save.indexOf("AzuSafeWrite.replace("))
        assertTrue(save.indexOf("AzuTakenKeep.keep(") in 0 until save.indexOf("AzuSafeWrite.replace("))
        // 不再用「目的檔存不存在」決定記誰的（另存蓋掉別張時會記錯）
        assertFalse(save.contains("azuTakenBefore = if (file.exists())"))
        val scan = code.substringAfter("private fun scanFinalPath(").substringBefore("// ===== Azu 相簿")
        assertTrue(scan.indexOf("AzuTakenKeep.commit(path, job.takenOp)") in 0 until scan.indexOf("rescanPaths(paths)"))
        assertTrue(scan.contains("AzuDateTakenKeep.restore(this, path, takenBefore)"))
        assertTrue(scan.contains("if (!isCropIntent && takenBefore != null)"))
        assertFalse(code.contains("fixDateTaken("))
    }
}
