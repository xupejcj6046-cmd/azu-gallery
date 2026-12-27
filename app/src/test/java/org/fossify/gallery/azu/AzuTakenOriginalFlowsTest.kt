package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第九輪補修三（Android 8.0 模擬器實測）：媒體庫裡「不是圖片／影片」的那一筆，空的拍攝時間不是這張照片原本的值。
 * 判斷在 commons 的 AzuTakenKeep.Rows.original（見 commons 的 AzuTakenOriginalTest）。這裡是 App 自己讀「原本的值」的地方：丟進回收桶；
 * 其他動作（旋轉、編輯、複製、改名、原圖備份、救回紀錄）都經過 AzuTakenKeep.before，在 commons 那邊釘住。
 *
 * 實測的那一筆：/storage/emulated/0/Pictures/azu27gh/azu27g_h1.jpg（資料夾帶 .nomedia），media_type=0、datetaken=NULL。
 */
class AzuTakenOriginalFlowsTest {
    private val root = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private val hidden = "/storage/emulated/0/Pictures/azu27gh/azu27g_h1.jpg"
    private val seen = AzuTrashBatch.Stat(28701, 1798313900000L)
    private val fromExif = 1625735411000L // 系統照 EXIF 算出來的

    private fun rows(taken: Taken, mediaType: Int) =
        AzuTakenKeep.Rows(mapOf(hidden to AzuTakenKeep.Row(632L, taken, 28701L, mediaType)), emptySet())

    private fun batch(taken: Taken, mediaType: Int) = AzuTrashTaken.Batch(rows(taken, mediaType), mapOf(hidden to seen))

    @Test
    fun trashingAPhotoFromAHiddenFolder_recordsNoRowInsteadOfAnEmptyDate() {
        val taken = batch(Taken.Null, 0).taken(hidden)
        assertEquals(Taken.Absent, taken)
        // 不是查詢失敗，照樣可以丟
        assertFalse(AzuTakenKeep.mustStop(taken, 28))
        // 記下來的是「沒有這一筆」；還原時不放回任何值（照系統掃描）
        val raw = AzuTrashTaken.encode(AzuTrashTaken.Saved(AzuTrashTaken.storeToSave(taken), null, "op-9"))
        // azu27 第十輪（Codex 抽查 (c)）：現在記的紀錄多一段版本記號，toPutBack 改收整筆紀錄
        // （原本釘的是 "absent|o:op-9"、只給記的值）
        assertEquals("absent|o:op-9|r:2", raw)
        assertNull(AzuTrashTaken.toPutBack(AzuTrashTaken.decode(raw)!!))
    }

    @Test
    fun whatTheOldReadingDid_isTheMeasuredBug() {
        // 修之前記的是 NULL：還原時登記「放回 NULL」，掃描後系統算好的值就被寫回空的
        val old = rows(Taken.Null, 0).taken(hidden)
        assertEquals(Taken.Null, old)
        // azu27 第十輪（Codex 抽查 (c)）：toPutBack 改收整筆紀錄。現在記的 NULL（確定是圖片那一筆、本來就空的）照舊放回 NULL——
        // 所以當初才要改記的方式；修之前就丟進回收桶的，紀錄是舊的（沒有版本記號），那個 NULL 現在不放回（原本這裡只有前一半）
        assertEquals(Taken.Null, AzuTrashTaken.toPutBack(AzuTrashTaken.Saved(AzuTrashTaken.storeToSave(old), null)))
        assertNull(AzuTrashTaken.toPutBack(AzuTrashTaken.decode("null|o:op-9")!!))
        assertEquals(AzuTakenKeep.Action.WriteNull, AzuTakenKeep.decide(Taken.Null, Taken.Value(fromExif)))
        // 現在記的「沒有這一筆」不會寫
        assertEquals(AzuTakenKeep.Action.None, AzuTakenKeep.decide(Taken.Absent, Taken.Value(fromExif)))
    }

    @Test
    fun realValuesAndRealEmptyPhotoRows_areRecordedAsBefore() {
        // 圖片、影片那一筆原本就是空的：照舊記 NULL、還原放回 NULL
        assertEquals(Taken.Null, batch(Taken.Null, 1).taken(hidden))
        assertEquals(Taken.Null, batch(Taken.Null, 3).taken(hidden))
        assertEquals(Taken.Null, AzuTrashTaken.toPutBack(AzuTrashTaken.Saved(AzuTrashTaken.storeToSave(batch(Taken.Null, 1).taken(hidden)), null)))
        // 隱藏資料夾裡、App 之前把值寫進去的那一筆：照舊記那個值
        assertEquals(Taken.Value(fromExif), batch(Taken.Value(fromExif), 0).taken(hidden))
        assertEquals(Taken.Zero, batch(Taken.Zero, 0).taken(hidden))
        // 查詢失敗照舊（呼叫的地方擋下那一張）
        val failed = AzuTrashTaken.Batch(AzuTakenKeep.Rows(emptyMap(), setOf(hidden)), mapOf(hidden to seen))
        assertEquals(Taken.Failed, failed.taken(hidden))
        assertTrue(AzuTakenKeep.mustStop(failed.taken(hidden), 28))
    }

    @Test
    fun theRequeryOfOnePhoto_readsTheOriginalToo() {
        // 輪到那一張時它被換過（大小、修改時間變了）：只重查那一張，重查到的一樣是「原本的值」
        val b = batch(Taken.Value(fromExif), 1)
        val changed = AzuTrashBatch.Stat(28766, 1798313999000L)
        assertTrue(b.refresh(hidden, changed) { p -> rows(Taken.Null, 0).original(p) })
        assertEquals(Taken.Absent, b.taken(hidden))
        // 真的程式重查的那一行
        val copy = code("extensions/Activity.kt").substringAfter("private fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\n}\n")
        val refresh = copy.substringAfter("val requeried = takenBefore.refresh(source, org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, source, OTGPath)) { p ->")
            .substringBefore("\n            }\n")
        assertEquals("org.fossify.commons.helpers.AzuTakenKeep.queryRows(applicationContext, listOf(p)).original(p)", refresh.trim())
    }

    @Test
    fun everyDirectReadOfARowInTheApp_isAKnownOne() {
        fun linesWith(what: String) = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> f.readLines().filter { it.contains(what) }.map { f.relativeTo(root).invariantSeparatorsPath.removePrefix("org/fossify/gallery/") + ": " + it.trim() } }
            .toList().sorted()
        assertEquals(
            "App 主程式裡讀 .taken( 的地方變了：新的那一處如果是要記下來當原本的值，要讀 original（或經過 AzuTrashTaken.Batch、AzuTakenKeep.before）；確認過再加進這份清單",
            listOf(
                // 三處的 takenBefore 都是 AzuTrashTaken.Batch（它讀的是 original，下面釘住）
                "extensions/Activity.kt: if (org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore.taken(source))) {",
                "extensions/Activity.kt: if (requeried && org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore.taken(source))) {",
                "extensions/Activity.kt: org.fossify.gallery.azu.AzuTrashTaken.storeToSave(takenBefore.taken(source)),",
            ).sorted(),
            linesWith(".taken(")
        )
        assertTrue(code("azu/AzuTrashTaken.kt").contains("fun taken(path: String): Taken = fresh[path] ?: rows.original(path)"))
        assertTrue(
            code("extensions/Activity.kt").contains(
                "val takenBefore = org.fossify.gallery.azu.AzuTrashTaken.Batch(org.fossify.commons.helpers.AzuTakenKeep.queryRows(applicationContext, paths), seenBefore)"
            )
        )
        // 直接問「媒體庫現在的值」的兩處都是動作後的比對（拿紀錄裡記的值去比），不是拿來當原本的值
        assertEquals(
            "App 主程式裡讀 AzuTakenKeep.stored( 的地方變了：它是「現在的值」，要當原本的值記下來的要用 AzuTakenKeep.before",
            listOf(
                "azu/AzuDirectRecover.kt: val action = AzuTakenKeep.decide(taken, AzuTakenKeep.stored(app, item.path))",
                "azu/AzuRescueExport.kt: stored = { AzuTakenKeep.stored(app, p) },",
            ),
            linesWith("AzuTakenKeep.stored(")
        )
    }
}
