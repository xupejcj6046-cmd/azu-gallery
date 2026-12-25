package org.fossify.gallery.azu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun trimNeverDeletesCoversInUse() {
        // 實機 12/25 C：平板 1761 本的封面約 48 MB > 30 MB，原本清掉最舊的 → 那幾本重做 → 又清掉別本，一直循環
        val inUse = (1..1274).map { AzuBookCovers.CacheEntry("book$it.jpg", 27_000, lastUsed = it.toLong()) }
        val others = (1..5).map { AzuBookCovers.CacheEntry("old$it.jpg", 1_000_000, lastUsed = 0) }
        val keep = inUse.map { it.name }.toSet()
        val trimmed = AzuBookCovers.toTrim(inUse + others, limit = 30L * 1024 * 1024, keep = keep)
        // 正在用的一張都不刪；其他的 5 MB 不到 30 MB（正在用的不算進總量），也不刪
        assertEquals(emptyList<String>(), trimmed)
        // 其他的超過上限：只從其他的裡面、最久沒用的開始刪
        val big = (1..4).map { AzuBookCovers.CacheEntry("x$it.jpg", 10, lastUsed = it.toLong()) }
        assertEquals(listOf("x1.jpg", "x2.jpg"), AzuBookCovers.toTrim(big + inUse, limit = 20, keep = keep))
    }

    @Test
    fun trimWithoutKeepIsUnchanged() {
        val entries = listOf(AzuBookCovers.CacheEntry("a", 10, 1), AzuBookCovers.CacheEntry("b", 10, 2))
        assertEquals(AzuBookCovers.toTrim(entries, 10), AzuBookCovers.toTrim(entries, 10, emptySet()))
        assertEquals(listOf("a"), AzuBookCovers.toTrim(entries, 10))
    }

    @Test
    fun coverNamesIncludeThePlaceholder() {
        assertEquals(listOf("abc.jpg", "abc.icon.jpg"), AzuBookCovers.coverNames("abc"))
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

    /** code review 抓到：很長的條漫第一頁不能整張解碼（會記憶體不足當掉），只解上面一段、照寬度縮 */
    @Test
    fun thumbPlanDecodesOnlyTopOfTallStrips() {
        val tall = AzuBookCovers.thumbPlan(1000, 100000)
        assertEquals(4, tall.sample)
        assertEquals(1600, tall.cropHeight)
        val normal = AzuBookCovers.thumbPlan(800, 1200)
        assertEquals(2, normal.sample)
        assertEquals(1200, normal.cropHeight)
        assertEquals(1, AzuBookCovers.thumbPlan(200, 300).sample)
        val wide = AzuBookCovers.thumbPlan(100000, 1000)
        assertTrue(100000 / wide.sample >= AzuBookCovers.WIDTH)
        assertTrue(100000 / (wide.sample * 2) < AzuBookCovers.WIDTH)
        assertEquals(1000, wide.cropHeight)
    }

    /** 太慢做不出來的隔一天再試；打不開、不是漫畫的記號 30 天後清掉（原檔早就不在的不會一直留著） */
    @Test
    fun markersExpire() {
        val day = 86_400_000L
        assertTrue(AzuBookCovers.markerExpired("x.slow", 0, day + 1))
        assertFalse(AzuBookCovers.markerExpired("x.slow", 0, day - 1))
        assertFalse(AzuBookCovers.markerExpired("x.fail", 0, day * 2))
        assertTrue(AzuBookCovers.markerExpired("x.fail", 0, day * 31))
        assertTrue(AzuBookCovers.markerExpired("x.none", 0, day * 31))
        assertFalse(AzuBookCovers.markerExpired("x.jpg", 0, day * 100))
    }

    @Test
    fun beforeTheComicsScanTheSizeRuleStillApplies() {
        // azu27 審查第 14 項：還沒掃過漫畫檔時也照 30 MB 規則清（原本完全不清，快取一直長）；這次開 App 之後用過的留著
        val start = 1_000_000L
        val old = (1..2000).map { AzuBookCovers.CacheEntry("old$it.jpg", 27_000, lastUsed = it.toLong()) } // 約 54 MB，上次以前的
        val shown = (1..40).map { AzuBookCovers.CacheEntry("shown$it.jpg", 27_000, lastUsed = start + it) }
        val keep = AzuBookCovers.keepWhenUnknown(old + shown, start)
        assertEquals(shown.map { it.name }.toSet(), keep)
        val trimmed = AzuBookCovers.toTrim(old + shown, limit = 30L * 1024 * 1024, keep = keep)
        assertTrue(trimmed.isNotEmpty())
        assertTrue(trimmed.none { it.startsWith("shown") })
        // 清完剩下的舊封面不超過 30 MB，先清最久沒用的
        assertTrue((old.size - trimmed.size) * 27_000L <= 30L * 1024 * 1024)
        assertEquals("old1.jpg", trimmed.first())
        // 原始碼：還沒掃過時不再直接 return（不清）
        val code = listOf(File("src/main/kotlin/org/fossify/gallery/azu/AzuBookCovers.kt"), File("app/src/main/kotlin/org/fossify/gallery/azu/AzuBookCovers.kt"))
            .first { it.isFile }.readText()
        assertFalse(code.contains("val keep = inUse ?: return"))
        assertTrue(code.contains("val keep = inUse ?: keepWhenUnknown(entries, sessionStart)"))
    }
}
