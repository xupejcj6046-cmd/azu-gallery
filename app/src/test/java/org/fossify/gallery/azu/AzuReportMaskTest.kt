package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.security.SecureRandom

/** azu24：回報問題、閃退紀錄裡的圖床金鑰一律遮掉（azk_、Bearer 後面的值、Authorization 那一行） */
class AzuReportMaskTest {
    private fun fakeKey(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val r = SecureRandom()
        return "azk_" + (1..40).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }

    @Test
    fun azk開頭的字串遮掉() {
        val key = fakeKey()
        val out = AzuReport.mask("java.lang.IllegalStateException: bad $key here\n\tat x.y(Z.kt:1)")
        assertFalse(out.contains(key))
        assertFalse(out.contains("azk_"))
        assertEquals("java.lang.IllegalStateException: bad *** here\n\tat x.y(Z.kt:1)", out)
        // 只印了一半也遮
        assertFalse(AzuReport.mask("prefix " + key.take(12)).contains(key.take(12)))
    }

    @Test
    fun Bearer後面的值遮掉() {
        assertEquals("token Bearer *** end", AzuReport.mask("token Bearer abc.def-123 end"))
        assertEquals("bearer ***", AzuReport.mask("bearer xyz"))
    }

    @Test
    fun Authorization那一行整行遮掉() {
        val key = fakeKey()
        val text = "line1\nAuthorization: Bearer $key\nline3\n  header authorization=$key"
        val out = AzuReport.mask(text)
        assertEquals("line1\n***\nline3\n***", out)
    }

    @Test
    fun 一般內容不動() {
        val text = "2026-12-13 10:00:00  1.14.3-azu24 (81)  thread=main\njava.lang.NullPointerException\n\tat org.fossify.gallery.azu.AzuTags.x(AzuTags.kt:12)\n路徑 /storage/emulated/0/DCIM/a.jpg"
        assertEquals(text, AzuReport.mask(text))
    }
}
