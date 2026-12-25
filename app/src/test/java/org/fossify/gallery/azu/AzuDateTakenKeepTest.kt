package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.TimeZone

/**
 * 12/25 實機（Fire 平板，Android 9）：EXIF 拍攝時間沒寫時區，存檔覆蓋後媒體庫的拍攝時間少 8 小時。
 * Android 9 的系統掃描把沒寫時區的 EXIF 當 UTC；存檔後原本的 fixDateTaken 用手機時區（UTC+8）重算寫回。
 */
class AzuDateTakenKeepTest {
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
    }

    @Test
    fun restoresTheValueFromBeforeSaving() {
        val before = AzuDateTaken.parse(exif, null, utc)
        val afterFix = AzuDateTaken.parse(exif, null, taipei)
        // 覆蓋後不管掃描或 fixDateTaken 算出什麼，都寫回存檔前的值
        assertEquals(before, AzuDateTakenKeep.toRestore(before, afterFix))
        assertEquals(before, AzuDateTakenKeep.toRestore(before, null))
        // 已經一樣就不用寫
        assertNull(AzuDateTakenKeep.toRestore(before, before))
        // 存檔前媒體庫沒有值：不亂填（讓系統照同一份 EXIF 決定）
        assertNull(AzuDateTakenKeep.toRestore(null, afterFix))
        assertNull(AzuDateTakenKeep.toRestore(0L, afterFix))
    }

    @Test
    fun saveAsNewFileCopiesTheOriginalsAppEntry() {
        val snap = AzuDateTakenKeep.Snapshot(store = 1684059630000L, app = 1684030830000L)
        // 另存成新檔：App 表裡原圖記的拍攝時間抄給新檔
        assertEquals(1684030830000L, AzuDateTakenKeep.copyAppEntry(snap, "/sdcard/DCIM/a.jpg", "/sdcard/DCIM/a_1.jpg"))
        // 覆蓋同一個檔：路徑沒變，原本那筆本來就在，不用再寫
        assertNull(AzuDateTakenKeep.copyAppEntry(snap, "/sdcard/DCIM/a.jpg", "/sdcard/DCIM/A.jpg"))
        // 原圖沒有記、或原圖不是檔案（別的 App 傳來的網址）
        assertNull(AzuDateTakenKeep.copyAppEntry(snap.copy(app = null), "/sdcard/DCIM/a.jpg", "/sdcard/DCIM/b.jpg"))
        assertNull(AzuDateTakenKeep.copyAppEntry(snap, null, "/sdcard/DCIM/b.jpg"))
    }

    @Test
    fun editorSnapshotsBeforeWritingAndSkipsFixDateTaken() {
        val code = listOf(
            File("src/main/kotlin/org/fossify/gallery/activities/EditActivity.kt"),
            File("app/src/main/kotlin/org/fossify/gallery/activities/EditActivity.kt"),
        ).first { it.isFile }.readText()
        val save = code.substringAfter("private fun saveBitmapToPath(").substringBefore("private fun azuCompressTo(")
        // 要在寫檔（AzuSafeWrite.replace）之前記下來：Android 11 以上寫完檔系統就會自己重新掃描
        assertTrue(save.indexOf("AzuDateTakenKeep.snapshot(") in 0 until save.indexOf("AzuSafeWrite.replace("))
        val scan = code.substringAfter("private fun scanFinalPath(").substringBefore("// ===== Azu 相簿")
        assertTrue(scan.contains("AzuDateTakenKeep.restore("))
        // 12/25 第二輪：fixDateTaken 連裁切、沒記到的情況都不跑了（rescanPaths 會放回掃描前的值）
        assertTrue(scan.contains("if (!isCropIntent && takenBefore != null)"))
        assertFalse(code.contains("fixDateTaken("))
    }
}
