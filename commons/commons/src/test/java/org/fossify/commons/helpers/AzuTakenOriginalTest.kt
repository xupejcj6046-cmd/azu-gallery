package org.fossify.commons.helpers

import org.fossify.commons.helpers.AzuTakenKeep.Action
import org.fossify.commons.helpers.AzuTakenKeep.FileId
import org.fossify.commons.helpers.AzuTakenKeep.Row
import org.fossify.commons.helpers.AzuTakenKeep.Rows
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第九輪補修三（Android 8.0 模擬器實測）：媒體庫裡「不是圖片／影片」的那一筆，空的拍攝時間不是這張照片原本的值。
 *
 * 實測到的兩種（系統紀錄裡都有 `AzuTakenKeep: 寫回成功：… → NULL`）：
 * 1. 帶 .nomedia 的資料夾裡的照片，媒體庫那一筆是 media_type=0、datetaken=NULL。在看圖頁「複製」到一般資料夾：
 *    新檔被掃成圖片（media_type=1）、系統照 EXIF 算出拍攝時間，接著被 App 寫回 NULL（_ID 633）。
 * 2. 記憶卡存檔換到一半、系統重掃過整張卡：暫存檔名（.azu27g_9.jpg.f3bbb.azuold.tmp，檔名用 . 開頭）被登記成
 *    media_type=0、datetaken=NULL 的一筆（_ID 636）。開 App 救回時文件提供者改名，連那一筆一起搬到 azu27g_9.jpg 底下；
 *    掃描前記下「原本是空的」，掃描後系統算出值，又被寫回 NULL。那張原本的拍攝時間是 1641092645000。
 *
 * 修法：要當成「原本的值」記下來的地方改讀 Rows.original（非媒體的空值＝沒有這一筆，掃描後不寫回）；
 * 動作後讀回的地方照舊讀 Rows.taken（那一筆現在是什麼就是什麼）。
 * 沒有 Robolectric：判斷是純函式，接到各個動作的那幾行用讀原始碼釘住。
 */
class AzuTakenOriginalTest {
    private val root = listOf(File("src/main/kotlin"), File("commons/src/main/kotlin"), File("commons/commons/src/main/kotlin")).first { it.isDirectory }

    private fun src(rel: String): String = File(root, rel).readText().replace("\r\n", "\n")

    private val p = "/storage/4A35-0A00/Pictures/azu27g/azu27g_9.jpg"
    private val original = 1641092645000L // 那張原本的拍攝時間
    private val id = FileId(1L, 74L, 28766L)

    // 媒體庫 media_type 的值：0 非媒體、1 圖片、2 音樂、3 影片、4 播放清單、5 字幕、6 文件
    private fun row(taken: Taken, mediaType: Int, size: Long = 28766L) = Row(636L, taken, size, mediaType)

    private fun rows(taken: Taken, mediaType: Int, size: Long = 28766L) = Rows(mapOf(p to row(taken, mediaType, size)), emptySet())

    // ---------------------------------------------------------------- 原本的值：Rows.original

    @Test
    fun anEmptyRowThatIsNotAPhotoOrVideo_saysNothingAboutTheOriginal() {
        // 實測的那一筆：media_type=0、datetaken=NULL
        assertEquals(Taken.Absent, rows(Taken.Null, 0).original(p))
        assertTrue(AzuTakenKeep.saysNothing(row(Taken.Null, 0)))
        // 其他不是圖片／影片的類型一樣（音樂、播放清單、字幕、文件，還有認不得的）
        for (type in listOf(2, 4, 5, 6, 7, -1, 99)) assertEquals("media_type=$type", Taken.Absent, rows(Taken.Null, type).original(p))
    }

    @Test
    fun anEmptyPhotoRow_isStillARealEmptyOriginal() {
        // 圖片的那一筆原本就是空的（Android 10 沒有 EXIF 日期的照片）：照舊是「原本 NULL」，掃描後維持 NULL
        assertEquals(Taken.Null, rows(Taken.Null, 1).original(p))
        assertFalse(AzuTakenKeep.saysNothing(row(Taken.Null, 1)))
        assertEquals(Action.WriteNull, AzuTakenKeep.decide(rows(Taken.Null, 1).original(p), Taken.Value(original)))
    }

    @Test
    fun anEmptyVideoRow_isStillARealEmptyOriginal() {
        assertEquals(Taken.Null, rows(Taken.Null, 3).original(p))
        assertFalse(AzuTakenKeep.saysNothing(row(Taken.Null, 3)))
        assertTrue(AzuTakenKeep.isPhotoOrVideo(1))
        assertTrue(AzuTakenKeep.isPhotoOrVideo(3))
        for (type in listOf(0, 2, 4, 5, 6, 7, -1)) assertFalse("media_type=$type", AzuTakenKeep.isPhotoOrVideo(type))
    }

    @Test
    fun aNonMediaRowThatHoldsAValue_keepsIt() {
        // 有日期的照片放進隱藏資料夾時，App 把值寫進那一筆（非媒體）：之後搬出來、取消隱藏，原本的值就是它
        assertEquals(Taken.Value(original), rows(Taken.Value(original), 0).original(p))
        assertFalse(AzuTakenKeep.saysNothing(row(Taken.Value(original), 0)))
        // 搬出來之後系統重算成別的值（EXIF 沒寫時區，差 8 小時）：放回原本的
        val recomputed = Taken.Value(original - 8 * 3600_000L)
        assertEquals(Action.Write(original), AzuTakenKeep.decide(rows(Taken.Value(original), 0).original(p), recomputed))
        // 0（1970 年的壞資料）照實回報（decide 本來就不拿它寫回）
        assertEquals(Taken.Zero, rows(Taken.Zero, 0).original(p))
        assertFalse(AzuTakenKeep.saysNothing(row(Taken.Zero, 0)))
    }

    @Test
    fun noRowAndAFailedQuery_areReportedAsBefore() {
        assertEquals(Taken.Absent, Rows(emptyMap(), emptySet()).original(p))
        // 查詢失敗不能變成「沒有這一筆」：Android 8～10 查不到原本的值要停手（mustStop），不能當成不用放回
        val failed = Rows(emptyMap(), setOf(p))
        assertEquals(Taken.Failed, failed.original(p))
        assertTrue(AzuTakenKeep.mustStop(failed.original(p), 28))
        // 圖片／影片那一筆有值：跟 taken 一樣
        for (type in listOf(1, 3)) assertEquals(Taken.Value(original), rows(Taken.Value(original), type).original(p))
        for (type in listOf(1, 3)) assertEquals(Taken.Zero, rows(Taken.Zero, type).original(p))
    }

    @Test
    fun aFailedQueryWinsOverALeftoverRow() {
        // 同一個路徑查詢失敗、手上又有一筆非媒體的空值（照現在的查法不會同時出現，保險）：還是查詢失敗，要停手
        val both = Rows(mapOf(p to row(Taken.Null, 0)), setOf(p))
        assertEquals(Taken.Failed, both.original(p))
        assertEquals(Taken.Failed, both.taken(p))
    }

    // ---------------------------------------------------------------- 動作後的讀回照舊：Rows.taken

    @Test
    fun readingBackAfterwards_stillReportsWhatTheRowSays() {
        // 動作後的讀回（afterScan、settled、延遲檢查）看的是那一筆現在的樣子：非媒體的空值照實是 NULL。
        // 這樣把有日期的照片複製、搬進隱藏資料夾時，才會把值寫進那一筆（原本有值、現在 NULL → 寫回），之後帶得出來
        val hidden = rows(Taken.Null, 0)
        assertEquals(Taken.Null, hidden.taken(p))
        assertEquals(Action.Write(original), AzuTakenKeep.decide(Taken.Value(original), hidden.taken(p)))
        // 原本就是 NULL 的照片還原到隱藏資料夾：讀回是 NULL，確認得了（不會永遠確認不了、紀錄刪不掉）
        assertEquals(Action.None, AzuTakenKeep.decide(Taken.Null, hidden.taken(p)))
    }

    // ---------------------------------------------------------------- 實測的兩種

    @Test
    fun copiedOutOfAHiddenFolder_theSystemsValueIsLeftAlone() {
        // 動作前那一筆是非媒體、空的；掃描後是圖片、系統照 EXIF 算出 1625735411000
        val before = rows(Taken.Null, 0).original(p)
        assertEquals(Action.None, AzuTakenKeep.decide(before, Taken.Value(1625735411000L)))
        // 修之前的讀法（直接拿那一筆的空值）算出來是「寫回 NULL」，就是實測看到的
        assertEquals(Action.WriteNull, AzuTakenKeep.decide(rows(Taken.Null, 0).taken(p), Taken.Value(1625735411000L)))
    }

    @Test
    fun recoveredAfterTheCardWasRescanned_theSnapshotDoesNotTrustTheEmptyNonMediaRow() {
        // 掃描前那一筆（暫存檔名搬過來的）非媒體、空的；大小、檔案身分都對得上——還是不能當成原本的值
        val snap = AzuTakenKeep.Snapshot(rows(Taken.Null, 0), mapOf(p to 28766L), mapOf(p to id))
        assertEquals(Taken.Absent, snap.taken(p, id))
        assertEquals(Action.None, AzuTakenKeep.decide(snap.taken(p, id), Taken.Value(original)))
    }

    @Test
    fun theSnapshot_keepsTrustingRealValues() {
        // 圖片那一筆原本就空的、大小和身分對得上：照舊是原本 NULL
        assertEquals(Taken.Null, AzuTakenKeep.Snapshot(rows(Taken.Null, 1), mapOf(p to 28766L), mapOf(p to id)).taken(p, id))
        // 非媒體那一筆有值：照舊用它，大小、身分照舊要對得上
        val hiddenWithValue = AzuTakenKeep.Snapshot(rows(Taken.Value(original), 0), mapOf(p to 28766L), mapOf(p to id))
        assertEquals(Taken.Value(original), hiddenWithValue.taken(p, id))
        assertEquals(Taken.Failed, hiddenWithValue.taken(p, FileId(1L, 75L, 28766L)))
        assertEquals(Taken.Failed, AzuTakenKeep.Snapshot(rows(Taken.Value(original), 0, size = 1L), mapOf(p to 28766L), mapOf(p to id)).taken(p, id))
    }

    // ---------------------------------------------------------------- 接到各個動作的那幾行

    @Test
    fun before_readsTheOriginal() {
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        assertTrue(keep.contains("fun before(context: Context, path: String): Taken = (if (mayWriteTaken()) pendingOriginal(path) else null) ?: original(context, path)"))
        // 旋轉、編輯、縮小登記用的 start、startOrNull 都經過 before，從要查的那個檔（另存時是原圖）查
        val start = keep.substringAfter("fun start(context: Context, path: String, from: String = path): Long {").substringBefore("\n    }\n")
        // azu27 第十輪（Codex 抽查 (a)）：這裡原本釘的是不帶 own 的那一行。換成更嚴的——同一行還要說明「這次要寫的是不是照這個路徑
        // 自己編輯的」（from == path 才是；另存時 from 是原圖，不是）。startOrNull 那一行在 AzuTakenOwnTest 釘住
        assertTrue(start.contains("keep(path, before(context, from), op, source = if (from == path) null else from, own = from == path)"))
        val startOrNull = keep.substringAfter("fun startOrNull(context: Context, path: String, from: String = path): Long? {").substringBefore("\n    }\n")
        assertTrue(startOrNull.contains("val taken = before(context, from)"))
    }

    @Test
    fun theSingleRowQueries_areTwoDifferentReads() {
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        // 原本的值
        assertTrue(keep.contains("fun original(context: Context, path: String): Taken = queryRows(context, listOf(path)).original(path)"))
        // 現在的值（讀回確認、延遲檢查用，照舊）
        assertTrue(keep.contains("fun stored(context: Context, path: String): Taken = queryRows(context, listOf(path)).taken(path)"))
        // 查詢本來就帶 media_type，判斷才有東西可以看
        val query = keep.substringAfter("fun queryRows(context: Context, paths: Collection<String>): Rows {").substringBefore("\n    }\n")
        assertTrue(query.contains("MediaStore.MediaColumns.SIZE, MediaStore.Files.FileColumns.MEDIA_TYPE,"))
        assertTrue(query.contains("part[path] = Row(c.getLong(0), Taken.of(c.isNull(2), c.getLong(2)), c.getLong(3), c.getInt(4))"))
    }

    @Test
    fun theScanSnapshot_readsTheOriginal() {
        val keep = src("org/fossify/commons/helpers/AzuTakenKeep.kt")
        val snap = keep.substringAfter("class Snapshot(val rows: Rows, val sizes: Map<String, Long>, val ids: Map<String, FileId?> = emptyMap()) {").substringBefore("\n    }\n")
        assertTrue(snap.length in 200..1200)
        assertTrue(snap.contains("val t = rows.original(path)"))
        assertFalse(snap.contains("rows.taken(path)"))
        // 掃描後沒有登記的值才用快照的；掃描後現在的值照舊讀那一筆現在的樣子
        val after = keep.substringAfter("fun afterScan(context: Context, paths: List<String>, snapshot: Snapshot): Map<String, Boolean> {").substringBefore("\n    }\n")
        assertTrue(after.contains("val afterTaken = after.taken(path)"))
        // azu27 第十二輪（Codex 抽查 B）：原本釘 afterScan 裡的 val wanted = entry?.taken ?: snapshot.taken(path, id)
        // （沒有能用的登記就用快照的——登記已經失效的也算在內）。那一行搬到 wantedAfterScan 並收緊：真的沒有登記才用快照的，
        // 登記已經失效的什麼都不放回；afterScan 自己不再看快照
        val wantedFn = keep.substringAfter("internal fun wantedAfterScan(").substringBefore("    /** 掃描完呼叫：")
        assertTrue(wantedFn.contains("Found.None -> Wanted(snapshot.taken(path, id), null)"))
        assertTrue(wantedFn.contains("Found.Stale -> null"))
        assertTrue(after.contains("val wanted = wantedAfterScan(path, snapshot, now, id)"))
        assertFalse(after.contains("snapshot.taken("))
    }

    @Test
    fun movingWithinTheSameStorage_recordsTheOriginal() {
        val base = src("org/fossify/commons/activities/BaseSimpleActivity.kt")
        val fast = base.substringAfter("val updatedPaths = ArrayList<String>(fileDirItems.size)").substringBefore("runOnUiThread {")
        assertTrue(fast.length in 1500..6000)
        assertTrue(fast.contains("newFile.absolutePath, takenBefore.original(oldFileDirItem.path), source = oldFileDirItem.path"))
        assertEquals(1, Regex("""AzuTakenKeep\.keepCommitted\(""").findAll(fast).count())
        assertTrue(fast.contains("val takenBefore = org.fossify.commons.helpers.AzuTakenKeep.queryRows(applicationContext, fileDirItems.map { it.path })"))
    }

    @Test
    fun everyDirectReadOfARowInCommons_isAKnownOne() {
        val calls = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> f.readLines().filter { it.contains(".taken(") }.map { f.name + ": " + it.trim() } }
            .toList().sorted()
        assertEquals(
            "commons 主程式裡直接讀「那一筆現在的值」（.taken(）的地方變了：新的那一處如果是要記下來當原本的值，要改用 original；確認過再加進這份清單",
            listOf(
                // 動作後讀回
                "AzuTakenKeep.kt: fun stored(context: Context, path: String): Taken = queryRows(context, listOf(path)).taken(path)",
                "AzuTakenKeep.kt: val afterTaken = after.taken(path)",
                // 快照自己的 taken（裡面讀的是 original，上一項測試釘住）
                "AzuTakenKeep.kt: Found.None -> Wanted(snapshot.taken(path, id), null)",
                // 只看是不是查詢失敗（兩種讀法在查詢失敗時一樣）
                "BaseSimpleActivity.kt: if (org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore.taken(oldFileDirItem.path))) {",
            ).sorted(),
            calls
        )
    }
}
