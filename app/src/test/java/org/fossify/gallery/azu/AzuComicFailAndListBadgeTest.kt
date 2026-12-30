package org.fossify.gallery.azu

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/30 兩台實機走查 第 8 項：壞漫畫檔提示被截斷、清單檢視 GIF 標記
 * 畫面上的東西這裡跑不起來（沒有 Android 畫面），能抽成純規則的測規則，其他釘住接法；實機結果寫在決策紀錄。
 */
class AzuComicFailAndListBadgeTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(main, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")
    private fun res(rel: String) = File(main, "res/$rel").readText().replace("\r\n", "\n")

    @Test
    fun item8_comicFailure_isADialogNotAToast() {
        val reader = code("azu/ComicReaderActivity.kt")
        // Android 12 以上 toast 只顯示兩行
        assertFalse(reader.contains("toast(result.message"))
        assertFalse(reader.contains("toast(R.string.azu_book_open_failed)"))
        assertTrue(reader.contains("is AzuBookArchive.Result.Failed -> azuShowFailedAndFinish(result.message)"))
        val show = reader.substringAfter("private fun azuShowFailedAndFinish(message: String) {").substringBefore("\n    }\n")
        assertTrue(show.contains(".setMessage(message)"))
        assertTrue(show.contains(".setOnDismissListener { if (!isFinishing) finish() }"))
    }

    @Test
    fun item8_listView_fileTypeBadgeSitsOnTheThumbnail() {
        val layout = res("layout/photo_item_list.xml")
        val badge = layout.substringAfter("android:id=\"@+id/file_type\"").substringBefore("/>")
        assertTrue(badge.contains("android:layout_alignStart=\"@id/medium_thumbnail\""))
        assertTrue(badge.contains("android:layout_alignTop=\"@id/medium_thumbnail\""))
        assertFalse(badge.contains("layout_alignParentEnd"))
        assertFalse(badge.contains("layout_alignParentBottom"))
    }
}
