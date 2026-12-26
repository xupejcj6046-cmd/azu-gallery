package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第九輪補修（Android 8.0 模擬器、虛擬記憶卡實測）：只改修改時間的媒體庫更新，不准連帶改到拍攝時間。
 *
 * 實測（對自己的測試圖，寫進去的修改時間跟原本同一個值）：
 *   content update --uri content://media/external/file         --bind date_modified:i:1798309816 …  → datetaken 還是 1625735411000
 *   content update --uri content://media/external/images/media --bind date_modified:i:1798309816 …  → datetaken 變成 1798309816000
 * 相簿自己踩到的：記憶卡上的照片旋轉存檔後，媒體庫的拍攝時間從 1684059630000 變成 1798309817000（寫入前的修改時間 +1 秒）。
 * 記憶卡上檔案時間改不了，掃描完還要再補一次媒體庫的修改時間（AzuKeepDates.afterRescan → updateLastModified），
 * 那一次用的是「圖片」網址，之後沒有人再把拍攝時間放回去。
 *
 * 沒有 Robolectric：判斷用哪個網址是純函式，接到系統的那幾行用讀原始碼釘住。
 */
class AzuModifiedOnlyTest {
    private val root = listOf(File("src/main/kotlin"), File("commons/src/main/kotlin"), File("commons/commons/src/main/kotlin")).first { it.isDirectory }

    private fun src(rel: String): String = File(root, rel).readText().replace("\r\n", "\n")

    /** 「把修改時間放進要寫進媒體庫的值」的寫法：put(…DATE_MODIFIED…)、contentValuesOf(…DATE_MODIFIED…)、直接寫欄位名 */
    private val writesModified = Regex("""(put|contentValuesOf)\([^)]*DATE_MODIFIED|"date_modified"""")

    /** commons 主程式裡每一個這樣寫的檔 → 那幾行 */
    private fun placesWritingModified(): Map<String, List<String>> = root.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .map { f -> f.name to f.readLines().filter { writesModified.containsMatchIn(it) }.map { it.trim() } }
        .filter { it.second.isNotEmpty() }
        .toMap()

    @Test
    fun android8To10_goThroughTheFilesTable_android11AndUpStayAsTheyWere() {
        for (sdk in listOf(26, 27, 28, 29)) assertTrue("Android API $sdk：只改修改時間要走「檔案」網址", AzuTakenKeep.modifiedOnlyViaFiles(sdk))
        for (sdk in listOf(30, 31, 33, 34, 36)) assertFalse("Android API $sdk：照舊照類型選", AzuTakenKeep.modifiedOnlyViaFiles(sdk))
        // 跟「App 可以寫拍攝時間」是同一條線（Android 8～10 的舊媒體庫）：兩邊不能各改各的
        for (sdk in 21..40) assertEquals("API $sdk", AzuTakenKeep.mayWriteTaken(sdk), AzuTakenKeep.modifiedOnlyViaFiles(sdk))
    }

    @Test
    fun updateLastModified_picksTheFilesTableWhereTheTypedOneWouldRewriteTheTakenDate() {
        val fn = src("org/fossify/commons/extensions/Context-storage.kt")
            .substringAfter("fun Context.updateLastModified(path: String, lastModified: Long) {").substringBefore("\n}\n")
        assertTrue(fn.length in 200..1500)
        // 這個函式只帶修改時間、不帶拍攝時間：所以用哪個網址才要緊
        assertTrue(fn.contains("put(MediaColumns.DATE_MODIFIED, lastModified / 1000)"))
        assertFalse(fn.contains("DATE_TAKEN"))
        assertTrue(
            "Android 8～10 要走「檔案」網址（照 AzuTakenKeep.modifiedOnlyViaFiles），其他才照類型選",
            fn.contains("val uri = if (AzuTakenKeep.modifiedOnlyViaFiles()) Files.getContentUri(\"external\") else getFileUri(path)")
        )
        assertTrue(fn.contains("contentResolver.update(uri, values, selection, selectionArgs)"))
        // 只有這一個網址、只更新這一次（沒有另外再用類型網址補一次）
        assertEquals(1, Regex("val uri = ").findAll(fn).count())
        assertEquals(1, Regex("""contentResolver\.update\(""").findAll(fn).count())
    }

    @Test
    fun everyPlaceInCommonsThatWritesTheModifiedTime_isOneOfTheKnownOnes() {
        val places = placesWritingModified()
        assertEquals(
            "commons 主程式裡寫媒體庫修改時間的地方變了：新的那一處也要走「檔案」網址（或照 AzuTakenKeep.modifiedOnlyViaFiles 選），確認過再加進這份清單",
            setOf("Activity-sdk30.kt", "Context-storage.kt", "CopyMoveTask.kt"), places.keys
        )
        places.forEach { (name, lines) -> assertEquals("$name：$lines", 1, lines.size) }
        // 複製、搬移抄原檔時間的兩處：查和寫都是「檔案」網址，而且修改時間自己一次寫（不跟拍攝時間擠在同一次）
        for (rel in listOf("org/fossify/commons/asynctasks/CopyMoveTask.kt", "org/fossify/commons/extensions/Activity-sdk30.kt")) {
            val fn = src(rel).substringAfter("copyOldLastModified(sourcePath: String, destinationPath: String) {").substringBefore("DATE_TAKEN, dateTaken)")
            assertTrue(rel, fn.length in 500..2500)
            assertTrue(rel, fn.contains("val uri = MediaStore.Files.getContentUri(\"external\")"))
            assertEquals(rel, 1, Regex("val uri = ").findAll(fn).count())
            assertTrue(rel, fn.contains("val modified = ContentValues().apply { put(MediaStore.Images.Media.DATE_MODIFIED, dateModified) }"))
            assertTrue(rel, fn.contains("contentResolver.update(uri, modified, selection, selectionArgs)"))
        }
    }
}
