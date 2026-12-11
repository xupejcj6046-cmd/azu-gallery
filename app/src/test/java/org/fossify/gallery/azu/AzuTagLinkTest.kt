package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 標籤認檔案：別的 App 搬檔、改名後，用 MediaStore ID 或「大小＋修改時間」認回來 */
class AzuTagLinkTest {

    private fun item(path: String, id: Long, size: Long, mtime: Long) = AzuTagLink.Item(path, AzuTagLink.Ident(id, size, mtime))

    @Test
    fun sameMediaStoreIdAfterMove() {
        // 檔案管理員用 MediaStore 搬到別的資料夾：ID 不變
        val orphans = mapOf("/sdcard/DCIM/a.jpg" to AzuTagLink.Ident(42, 1000, 1_700_000_000))
        val now = listOf(item("/sdcard/Pictures/Memes/a.jpg", 42, 1000, 1_700_000_000), item("/sdcard/DCIM/b.jpg", 43, 2000, 1_700_000_100))
        assertEquals(mapOf("/sdcard/DCIM/a.jpg" to "/sdcard/Pictures/Memes/a.jpg"), AzuTagLink.relink(orphans, now, emptySet()))
    }

    @Test
    fun renamedWithNewIdMatchesBySizeAndTime() {
        // 用檔案改名後重新掃描：ID 變了，大小和修改時間一樣
        val orphans = mapOf("/sdcard/DCIM/IMG_1.jpg" to AzuTagLink.Ident(10, 5555, 1_700_000_000))
        val now = listOf(item("/sdcard/DCIM/貓.jpg", 99, 5555, 1_700_000_000))
        assertEquals(mapOf("/sdcard/DCIM/IMG_1.jpg" to "/sdcard/DCIM/貓.jpg"), AzuTagLink.relink(orphans, now, emptySet()))
    }

    @Test
    fun oldDataWithoutIdStillMatchesBySizeAndTime() {
        // 舊資料遷移前只有大小和時間（ID 是 0）
        val orphans = mapOf("/sdcard/DCIM/x.png" to AzuTagLink.Ident(0, 321, 1_650_000_000))
        val now = listOf(item("/sdcard/Pictures/x.png", 7, 321, 1_650_000_000))
        assertEquals(mapOf("/sdcard/DCIM/x.png" to "/sdcard/Pictures/x.png"), AzuTagLink.relink(orphans, now, emptySet()))
    }

    @Test
    fun idReusedForDifferentFileIsNotTrusted() {
        // ID 一樣但大小不一樣（MediaStore 把 ID 給了別的檔）：不認
        val orphans = mapOf("/sdcard/DCIM/a.jpg" to AzuTagLink.Ident(42, 1000, 1_700_000_000))
        val now = listOf(item("/sdcard/DCIM/other.jpg", 42, 9999, 1_700_000_500))
        assertTrue(AzuTagLink.relink(orphans, now, emptySet()).isEmpty())
    }

    @Test
    fun ambiguousDuplicatesAreSkipped() {
        // 兩個一模一樣大小和時間的檔、名字也都不同：猜不出來，不亂接
        val orphans = mapOf("/sdcard/DCIM/a.jpg" to AzuTagLink.Ident(0, 1000, 1_700_000_000))
        val now = listOf(item("/sdcard/X/b.jpg", 1, 1000, 1_700_000_000), item("/sdcard/Y/c.jpg", 2, 1000, 1_700_000_000))
        assertTrue(AzuTagLink.relink(orphans, now, emptySet()).isEmpty())
    }

    @Test
    fun duplicatesResolvedBySameFileName() {
        // 一樣大小和時間的有兩個，但只有一個檔名跟原本一樣（搬資料夾）：認那個
        val orphans = mapOf("/sdcard/DCIM/a.jpg" to AzuTagLink.Ident(0, 1000, 1_700_000_000))
        val now = listOf(item("/sdcard/X/a.jpg", 1, 1000, 1_700_000_000), item("/sdcard/Y/c.jpg", 2, 1000, 1_700_000_000))
        assertEquals(mapOf("/sdcard/DCIM/a.jpg" to "/sdcard/X/a.jpg"), AzuTagLink.relink(orphans, now, emptySet()))
    }

    @Test
    fun doesNotMergeIntoAlreadyTaggedFile() {
        // 找到的檔自己已經有標籤（例如是複製出來的另一份）：不把兩邊的標籤混在一起
        val orphans = mapOf("/sdcard/DCIM/a.jpg" to AzuTagLink.Ident(42, 1000, 1_700_000_000))
        val now = listOf(item("/sdcard/X/a.jpg", 42, 1000, 1_700_000_000))
        assertTrue(AzuTagLink.relink(orphans, now, setOf("/sdcard/X/a.jpg")).isEmpty())
    }

    @Test
    fun twoOrphansNeverClaimTheSameFile() {
        val orphans = mapOf(
            "/sdcard/A/a.jpg" to AzuTagLink.Ident(0, 1000, 1_700_000_000),
            "/sdcard/B/a.jpg" to AzuTagLink.Ident(0, 1000, 1_700_000_000),
        )
        val now = listOf(item("/sdcard/C/a.jpg", 5, 1000, 1_700_000_000))
        assertTrue(AzuTagLink.relink(orphans, now, emptySet()).isEmpty())
    }

    @Test
    fun unknownIdentityIsNeverMatched() {
        // 沒有大小（0）的不比：不然所有空檔都會配在一起
        val orphans = mapOf("/sdcard/A/a.jpg" to AzuTagLink.Ident(0, 0, 0))
        val now = listOf(item("/sdcard/C/a.jpg", 5, 0, 0))
        assertTrue(AzuTagLink.relink(orphans, now, emptySet()).isEmpty())
    }

    @Test
    fun identEncodeDecode() {
        val id = AzuTagLink.Ident(123, 456, 789)
        assertEquals(id, AzuTagLink.Ident.decode(id.encode()))
        assertEquals(null, AzuTagLink.Ident.decode("garbage"))
    }
}
