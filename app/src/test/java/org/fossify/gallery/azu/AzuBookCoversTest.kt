package org.fossify.gallery.azu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 漫畫封面：取哪一張、zip 直接讀第一張、沒有圖的壓縮檔、自訂封面跟著改名走、快取超量時清哪些 */
class AzuBookCoversTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun zip(name: String, entries: List<Pair<String, ByteArray>>): File {
        val file = tmp.newFile(name)
        ZipOutputStream(file.outputStream()).use { out ->
            entries.forEach { (entry, bytes) ->
                out.putNextEntry(ZipEntry(entry))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    @Test
    fun firstPageUsesNaturalOrderAndSkipsJunk() {
        val names = listOf("__MACOSX/._001.jpg", "ch1/10.jpg", ".hidden.jpg", "readme.txt", "ch1/2.jpg", "ch10/1.jpg", "ch2/1.jpg")
        assertEquals("ch1/2.jpg", AzuBookArchive.firstPageName(names))
        // 最外層的檔（封面）排在章節資料夾前面
        assertEquals("cover.png", AzuBookArchive.firstPageName(names + "cover.png"))
        assertNull(AzuBookArchive.firstPageName(listOf("a.txt", "__MACOSX/1.jpg", "b/.x.jpg")))
    }

    @Test
    fun zipFirstPageReadsOnlyThatEntry() {
        val cover = ByteArray(3000) { (it % 7).toByte() }
        val file = zip("book.cbz", listOf("p10.jpg" to ByteArray(10), "p2.jpg" to cover, "info.txt" to ByteArray(5)))
        val result = AzuBookArchive.firstPage(file, deadlineNanos = System.nanoTime() + 5_000_000_000L)
        assertTrue(result is AzuBookArchive.FirstPage.Found)
        result as AzuBookArchive.FirstPage.Found
        assertEquals("p2.jpg", result.name)
        assertArrayEquals(cover, result.bytes)
    }

    @Test
    fun zipWithoutImagesIsNotABook() {
        val file = zip("backup.zip", listOf("a.txt" to ByteArray(10), "b/c.doc" to ByteArray(10)))
        assertEquals(AzuBookArchive.FirstPage.NoImages, AzuBookArchive.firstPage(file, System.nanoTime() + 5_000_000_000L))
    }

    @Test
    fun brokenFileFails() {
        val file = tmp.newFile("broken.cbz").apply { writeBytes(ByteArray(100) { 0x50 }) }
        assertEquals(AzuBookArchive.FirstPage.Failed, AzuBookArchive.firstPage(file, System.nanoTime() + 5_000_000_000L))
    }

    @Test
    fun hugeFirstPageFails() {
        val file = zip("big.cbz", listOf("1.jpg" to ByteArray(2000)))
        assertEquals(AzuBookArchive.FirstPage.Failed, AzuBookArchive.firstPage(file, System.nanoTime() + 5_000_000_000L, maxPageBytes = 1000))
    }

    @Test
    fun customCoverKeysFollowFolderRename() {
        assertEquals("/s/新/a.cbz", AzuBookCovers.movedKey("/s/舊/a.cbz", "/s/舊", "/s/新"))
        assertEquals("/s/新/x/b.zip", AzuBookCovers.movedKey("/s/舊/x/b.zip", "/s/舊", "/s/新"))
        assertEquals("/s/新", AzuBookCovers.movedKey("/s/舊", "/s/舊", "/s/新"))
        // 名字開頭一樣但不是同一個資料夾：不動
        assertNull(AzuBookCovers.movedKey("/s/舊2/a.cbz", "/s/舊", "/s/新"))
        assertNull(AzuBookCovers.movedKey("content://x/舊/a.cbz", "/s/舊", "/s/新"))
    }

    @Test
    fun trimDeletesLeastRecentlyUsedOverLimit() {
        val entries = listOf(
            AzuBookCovers.CacheEntry("a", 10, lastUsed = 5),
            AzuBookCovers.CacheEntry("b", 10, lastUsed = 1),
            AzuBookCovers.CacheEntry("c", 10, lastUsed = 9),
            AzuBookCovers.CacheEntry("d", 10, lastUsed = 3),
        )
        assertEquals(listOf("b", "d"), AzuBookCovers.toTrim(entries, limit = 20))
        assertEquals(emptyList<String>(), AzuBookCovers.toTrim(entries, limit = 40))
    }

    @Test
    fun cacheNameChangesWhenFileChanges() {
        val a = AzuBookCovers.cacheName("/s/a.cbz", 100, 1)
        assertEquals(a, AzuBookCovers.cacheName("/s/a.cbz", 100, 1))
        assertTrue(a != AzuBookCovers.cacheName("/s/a.cbz", 101, 1))
        assertTrue(a != AzuBookCovers.cacheName("/s/a.cbz", 100, 2))
        assertTrue(a != AzuBookCovers.cacheName("/s/b.cbz", 100, 1))
    }

    @Test
    fun fiveHundredZipsFirstPageQuickly() {
        val page = ByteArray(20_000) { (it % 13).toByte() }
        val files = (1..500).map { n -> zip("b$n.cbz", (1..30).map { "p%02d.jpg".format(it) to page }) }
        val start = System.nanoTime()
        files.forEach { assertTrue(AzuBookArchive.firstPage(it, System.nanoTime() + 5_000_000_000L) is AzuBookArchive.FirstPage.Found) }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("500 本讀第一頁花了 $ms ms", ms < 10_000)
    }
}
