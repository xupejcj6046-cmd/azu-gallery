package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class AzuThumbKeysTest {
    @Before
    fun reset() = AzuThumbKeys.load("")

    @Test
    fun onlyBumpedPathsGetANewKey() {
        assertEquals("", AzuThumbKeys.suffix("/d/1.jpg"))
        AzuThumbKeys.bump(setOf("/d/1.jpg", "/d/3.jpg"))
        assertEquals("-r1", AzuThumbKeys.suffix("/d/1.jpg"))
        assertEquals("-r1", AzuThumbKeys.suffix("/D/3.JPG"))   // 大小寫不同也是同一個檔
        assertEquals("", AzuThumbKeys.suffix("/d/2.jpg"))       // 沒互換的照片縮圖鍵不變（不用重做縮圖）
        AzuThumbKeys.bump(setOf("/d/1.jpg"))
        assertEquals("-r2", AzuThumbKeys.suffix("/d/1.jpg"))    // 再換一次又是新的鍵
    }

    @Test
    fun survivesRestart() {
        AzuThumbKeys.bump(setOf("/d/1.jpg", "/d/資料夾 有空白/3.jpg"))
        AzuThumbKeys.bump(setOf("/d/1.jpg"))
        val saved = AzuThumbKeys.encode()
        AzuThumbKeys.load("")
        assertEquals("", AzuThumbKeys.suffix("/d/1.jpg"))
        AzuThumbKeys.load(saved)
        assertEquals("-r2", AzuThumbKeys.suffix("/d/1.jpg"))
        assertEquals("-r1", AzuThumbKeys.suffix("/d/資料夾 有空白/3.jpg"))
    }

    @Test
    fun brokenSavedTextIsIgnored() {
        AzuThumbKeys.load("亂碼\nno-tab-here\n/d/x.jpg\tnot-a-number\n/d/ok.jpg\t3")
        assertEquals("", AzuThumbKeys.suffix("/d/x.jpg"))
        assertEquals("-r3", AzuThumbKeys.suffix("/d/ok.jpg"))
    }
}
