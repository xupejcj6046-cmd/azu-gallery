package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 點子 12/25 A5：很長的中日文檔名，覆蓋存檔的暫存檔名不能超過 255 位元組 */
class AzuNamesTest {
    private fun utf8(s: String) = s.toByteArray(Charsets.UTF_8).size

    @Test
    fun cutsByBytesNotChars() {
        val name = "字".repeat(85) + ".jpg" // 85 個中文字 = 255 位元組 + 副檔名
        val stem = AzuNames.tmpStem(name)
        assertEquals(150, utf8(stem))
        assertEquals("字".repeat(50), stem)
    }

    @Test
    fun neverSplitsACharacter() {
        assertEquals("ab", AzuNames.fitBytes("ab字", 4)) // 字要 3 個位元組，放不下就不放半個
        assertEquals("ab字", AzuNames.fitBytes("ab字", 5))
        val emoji = "😀😀" // 一個表情 4 位元組、2 個 char
        assertEquals("😀", AzuNames.fitBytes(emoji, 7))
        assertEquals("", AzuNames.fitBytes(emoji, 3))
    }

    @Test
    fun shortNamesStayTheSame() {
        assertEquals("IMG_0001.jpg", AzuNames.tmpStem("IMG_0001.jpg"))
        assertEquals("", AzuNames.fitBytes("abc", 0))
    }

    @Test
    fun tempNamesFitTheFileSystemLimit() {
        val name = "【字幕組】" + "很長的動畫截圖檔名".repeat(12) + "第１０話.png"
        val names = AzuDocSwap.Names.forTarget(name, java.lang.Long.toHexString(Long.MAX_VALUE))
        assertTrue(utf8(names.tmp) <= 255)
        assertTrue(utf8(names.old) <= 255)
        val safeTmp = "." + AzuNames.tmpStem(name) + "." + java.lang.Long.toHexString(Long.MAX_VALUE) + ".azusave.tmp"
        assertTrue(utf8(safeTmp) <= 255)
    }

    @Test
    fun sharedFileNamesAreCleanedUp() {
        assertEquals("shared.jpg", AzuShareNames.safeName(null, "image/jpeg"))
        assertEquals("a_b.png", AzuShareNames.safeName("a:b.png", "image/png"))
        assertEquals("photo.jpg", AzuShareNames.safeName("../../photo.jpg", null))
        assertEquals("IMG_1.webp", AzuShareNames.safeName("IMG_1", "image/webp"))
        val long = AzuShareNames.safeName("字".repeat(200) + ".jpg", "image/jpeg")
        assertTrue(utf8(long) <= 150)
        assertTrue(long.endsWith(".jpg"))
    }
}

/** 點子 12/25 A7：捲大資料夾時，一般路徑不用每格都問檔案系統 */
class AzuEditedLookupTest {
    @Test
    fun plainMediaStorePathsNeedNoFileSystemLookup() {
        assertTrue(AzuEditedLookup.isPlainStoragePath("/storage/emulated/0/DCIM/Camera/IMG_1.jpg"))
        assertTrue(AzuEditedLookup.isPlainStoragePath("/storage/1234-ABCD/DCIM/a.jpg"))
    }

    @Test
    fun oddPathsStillGetResolved() {
        listOf(
            "/sdcard/DCIM/a.jpg",
            "/storage/self/primary/DCIM/a.jpg",
            "/storage/emulated/0/DCIM/../a.jpg",
            "/storage/emulated/0/./a.jpg",
            "/storage/emulated/0//a.jpg",
            "/data/media/0/a.jpg",
        ).forEach { assertTrue(it, !AzuEditedLookup.isPlainStoragePath(it)) }
    }
}
