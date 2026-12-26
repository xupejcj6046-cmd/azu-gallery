package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第九輪補修（Android 8.0 模擬器、虛擬記憶卡實測）：只改修改時間的媒體庫更新，不准連帶改到拍攝時間。
 * Android 8 的媒體庫用「圖片／影片」網址更新、只帶修改時間時，會自己把拍攝時間改成「修改時間 × 1000」；
 * 走「檔案」網址（同一張表、同一個編號）不會。commons 那邊的判斷和 updateLastModified 見 AzuModifiedOnlyTest。
 * 這裡是 App 自己寫修改時間的兩處（AzuKeepDates）。
 */
class AzuModifiedOnlyUriTest {
    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private val writesModified = Regex("""(put|contentValuesOf)\([^)]*DATE_MODIFIED|"date_modified"""")

    private fun placesWritingModified(): Map<String, List<String>> = File(root, "kotlin").walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .map { f -> f.name to f.readLines().filter { writesModified.containsMatchIn(it) }.map { it.trim() } }
        .filter { it.second.isNotEmpty() }
        .toMap()

    // ---------------------------------------------------------------- 換成「檔案」的那一筆

    @Test
    fun onAndroid8To10_anImageOrVideoRowBecomesTheSameRowOfTheFilesTable() {
        // 實測的那一筆：content://media/external/images/media/576 → content://media/external/file/576
        assertEquals(listOf("external", "file", "576"), AzuKeepDates.filesItemSegments(listOf("external", "images", "media", "576"), 26))
        assertEquals(listOf("external", "file", "576"), AzuKeepDates.filesItemSegments(listOf("external", "images", "media", "576"), 28))
        assertEquals(listOf("external", "file", "41"), AzuKeepDates.filesItemSegments(listOf("external", "video", "media", "41"), 28))
        // Android 10 的儲存區名字不只 external
        assertEquals(listOf("external_primary", "file", "7"), AzuKeepDates.filesItemSegments(listOf("external_primary", "images", "media", "7"), 29))
        assertEquals(listOf("1a2b-3c4d", "file", "9000000001"), AzuKeepDates.filesItemSegments(listOf("1a2b-3c4d", "video", "media", "9000000001"), 29))
    }

    @Test
    fun onAndroid11AndUp_nothingIsChanged() {
        for (sdk in listOf(30, 31, 34, 36)) {
            assertNull("API $sdk", AzuKeepDates.filesItemSegments(listOf("external", "images", "media", "576"), sdk))
            assertNull("API $sdk", AzuKeepDates.filesItemSegments(listOf("external", "video", "media", "41"), sdk))
        }
    }

    @Test
    fun onlyImageAndVideoRowsAreMapped() {
        // 音樂沒有這個問題（系統只對圖片、影片這樣改），不動
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "audio", "media", "12"), 26))
        // 已經是「檔案」的、下載、縮圖：不動
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "file", "576"), 26))
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "downloads", "media", "576"), 26))
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "images", "thumbnails", "576"), 26))
        // 整張表（沒有編號）、多一段、少一段：不動
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "images", "media"), 26))
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "images", "media", "576", "x"), 26))
        assertNull(AzuKeepDates.filesItemSegments(listOf("images", "media", "576"), 26))
        assertNull(AzuKeepDates.filesItemSegments(emptyList(), 26))
    }

    @Test
    fun theRowNumberHasToBeARealOne() {
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "images", "media", "0"), 26))
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "images", "media", "-5"), 26))
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "images", "media", "abc"), 26))
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "images", "media", ""), 26))
        assertNull(AzuKeepDates.filesItemSegments(listOf("external", "images", "media", "12 OR 1=1"), 26))
        // 前面有 0 的照數字寫回去
        assertEquals(listOf("external", "file", "42"), AzuKeepDates.filesItemSegments(listOf("external", "images", "media", "0042"), 26))
    }

    // ---------------------------------------------------------------- 接線

    @Test
    fun modifiedOnlyUri_keepsEverythingButThePath() {
        val fn = code("azu/AzuKeepDates.kt").substringAfter("fun modifiedOnlyUri(uri: Uri): Uri {").substringBefore("\n    }\n")
        assertTrue(fn.length in 80..600)
        // 認不得的原樣回傳；認得的只換路徑（儲存區、查詢參數照舊）
        assertTrue(fn.contains("val segments = filesItemSegments(uri.pathSegments) ?: return uri"))
        assertTrue(fn.contains("return uri.buildUpon().path(segments.joinToString(\"/\", prefix = \"/\")).build()"))
    }

    @Test
    fun restoreContentUri_writesTheModifiedTimeThroughTheMappedRow() {
        val fn = code("azu/AzuKeepDates.kt").substringAfter("fun restoreContentUri(context: Context, uri: Uri, time: Long) {").substringBefore("\n    }\n")
        assertTrue(fn.length in 300..1500)
        assertTrue(fn.contains("val values = ContentValues().apply { put(MediaStore.MediaColumns.DATE_MODIFIED, time / 1000) }"))
        assertTrue(
            "別的 App 給的媒體庫網址常常就是「圖片」的那一筆：要先換成「檔案」的同一筆才更新",
            fn.contains("context.contentResolver.update(modifiedOnlyUri(uri), values, null, null)")
        )
        assertFalse(fn.contains("contentResolver.update(uri,"))
        assertEquals(1, Regex("""contentResolver\.update\(""").findAll(fn).count())
    }

    @Test
    fun everyPlaceInTheAppThatWritesTheModifiedTime_isOneOfTheKnownOnes() {
        val places = placesWritingModified()
        assertEquals(
            "App 主程式裡寫媒體庫修改時間的地方變了：新的那一處也要走「檔案」網址（或經過 commons 的 updateLastModified），確認過再加進這份清單",
            setOf("AzuKeepDates.kt"), places.keys
        )
        assertEquals(places.toString(), 2, places.getValue("AzuKeepDates.kt").size)
        val keep = code("azu/AzuKeepDates.kt")
        // 第一處：回收桶還原、掃描完補媒體庫的修改時間——直接寫「檔案」網址
        val restore = keep.substringAfter("fun afterRestoreRescan(context: Context, path: String, time: Long) {").substringBefore("\n    }\n")
        assertTrue(restore.contains("put(MediaStore.MediaColumns.DATE_MODIFIED, modified / 1000)"))
        assertTrue(restore.contains("context.contentResolver.update(MediaStore.Files.getContentUri(\"external\"), values, "))
        assertEquals(1, Regex("""contentResolver\.update\(""").findAll(restore).count())
        // 第二處：restoreContentUri（上一項）。其他要補修改時間的（存檔、旋轉、復原）都經過 commons 的 updateLastModified
        for (fn in listOf("fun restore(context: Context, path: String, time: Long): Boolean {", "fun afterRescan(context: Context, path: String, time: Long) {")) {
            val body = keep.substringAfter(fn).substringBefore("\n    }\n")
            assertTrue(fn, body.contains("context.updateLastModified(path, time)"))
            assertFalse(fn, body.contains("contentResolver"))
        }
    }
}
