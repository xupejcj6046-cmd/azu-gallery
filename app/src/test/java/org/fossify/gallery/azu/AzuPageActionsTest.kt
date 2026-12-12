package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 看本「儲存這頁」存出去的檔名：書名_p頁碼.副檔名，頁碼補零，不合法字元換掉 */
class AzuPageActionsTest {
    @Test
    fun nameHasBookTitleAndPaddedPage() {
        assertEquals("Rar Book 6_p005.jpg", AzuPageActions.savedName("Rar Book 6", 4, 11, "jpg"))
        assertEquals("長篇_p0123.png", AzuPageActions.savedName("長篇", 122, 1500, "PNG"))   // 1500 頁：補到 4 位
    }

    @Test
    fun badCharactersAndEmptyTitle() {
        assertEquals("a_b_c_d_.webp", AzuPageActions.savedName("a/b:c?d*", 0, 1, "webp").replace("_p001", ""))
        assertEquals("page_p001.jpg", AzuPageActions.savedName("  ", 0, 1, "jpg"))
        assertEquals("page_p002.jpg", AzuPageActions.savedName("..", 1, 2, ""))           // 沒副檔名當 jpg；只有點的名字不行
    }

    @Test
    fun longTitleIsCut() {
        val name = AzuPageActions.savedName("漫".repeat(300), 0, 1, "jpg")
        assertTrue(name.toByteArray(Charsets.UTF_8).size <= 200)
        assertTrue(name.endsWith("_p001.jpg"))
    }

    @Test
    fun mimeTypeFromExtension() {
        assertEquals("image/jpeg", AzuPageActions.mimeType("JPEG"))
        assertEquals("image/png", AzuPageActions.mimeType("png"))
        assertEquals("image/webp", AzuPageActions.mimeType("webp"))
        assertEquals("image/jpeg", AzuPageActions.mimeType("???"))
    }
}
