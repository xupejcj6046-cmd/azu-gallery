package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

/** 試用1205-4 問題 5：插入欄位會黏在一起、打錯的代號不會提醒 */
class AzuRenameTextTest {
    @Test
    fun insertAfterText_addsUnderscore() {
        // 日期＋流水號＋標籤：以前會黏成「20230703_1200001travel」
        var text = ""
        var cursor = 0
        for (token in listOf("%Y%M%D_%h%m%s", "%i", "%t")) {
            val r = AzuRenameText.insert(text, cursor, cursor, token)
            text = r.first
            cursor = r.second
        }
        assertEquals("%Y%M%D_%h%m%s_%i_%t", text)
        assertEquals(text.length, cursor)
    }

    @Test
    fun insertAtStartOrAfterSeparator_noExtraUnderscore() {
        assertEquals("%n" to 2, AzuRenameText.insert("", 0, 0, "%n"))
        assertEquals("旅行_%i" to 5, AzuRenameText.insert("旅行_", 3, 3, "%i"))
        assertEquals("旅行 %i" to 5, AzuRenameText.insert("旅行 ", 3, 3, "%i"))
        assertEquals("旅行-%i" to 5, AzuRenameText.insert("旅行-", 3, 3, "%i"))
    }

    @Test
    fun insertReplacesSelection() {
        assertEquals("a_%i" to 4, AzuRenameText.insert("abc", 1, 3, "%i"))
    }

    @Test
    fun insertInMiddle_keepsTextAfter() {
        assertEquals("ab_%ic" to 5, AzuRenameText.insert("abc", 2, 2, "%i"))
    }

    @Test
    fun unknownCodes_findsTypos() {
        assertEquals(listOf("%q"), AzuRenameText.unknownCodes("%n_%q"))
        assertEquals(listOf("%q", "%z"), AzuRenameText.unknownCodes("%q%z%q"))
        assertEquals(listOf("%"), AzuRenameText.unknownCodes("旅行%"))
        // 「%%n」改名時是單獨一個 % 加上原檔名，提醒的是那個單獨的 %
        assertEquals(listOf("%"), AzuRenameText.unknownCodes("%%n"))
    }

    @Test
    fun unknownCodes_acceptsEveryAppCode() {
        // App 實際的代號：%Y %M %D %h %m %s 日期，%i 流水號，%n 原檔名，%f 資料夾，%x 寬x高，%t 標籤
        assertEquals(emptyList<String>(), AzuRenameText.unknownCodes("%Y%M%D_%h%m%s_%i_%n_%f_%x_%t"))
        assertEquals(emptyList<String>(), AzuRenameText.unknownCodes("沒有代號"))
    }
}
