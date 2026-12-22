package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

/** 「修正拍攝日期」、編輯存檔後重新掃描：EXIF 有時區就照那個時區算，不能用手機現在的時區把拍攝時間改掉 */
class AzuDateTakenTest {
    private val taipei = TimeZone.getTimeZone("GMT+08:00")

    @Test
    fun usesOffsetFromExif() {
        // 在日本拍的 10:00（+09:00）＝ UTC 01:00；手機在台灣也要是這個時間
        assertEquals(1556672400000L, AzuDateTaken.parse("2019:05:01 10:00:00", "+09:00", taipei))
    }

    @Test
    fun noOffset_usesPhoneTimeZone() {
        assertEquals(1556676000000L, AzuDateTaken.parse("2019:05:01 10:00:00", null, taipei))
        assertEquals("看不懂的時區當沒寫", 1556676000000L, AzuDateTaken.parse("2019:05:01 10:00:00", "abc", taipei))
        assertEquals("超出範圍的時區當沒寫（不能變成 GMT）", 1556676000000L, AzuDateTaken.parse("2019:05:01 10:00:00", "+99:99", taipei))
        assertEquals(1556676000000L, AzuDateTaken.parse("2019:05:01 10:00:00", "+08:75", taipei))
    }

    @Test
    fun dashAndTFormat() {
        assertEquals(1556672400000L, AzuDateTaken.parse("2019-05-01T10:00:00", "+09:00", taipei))
        assertEquals(1556704800000L, AzuDateTaken.parse("2019:05:01 10:00:00", "+00:00", taipei))
    }

    @Test
    fun garbage_returnsNull() {
        assertNull(AzuDateTaken.parse("", null, taipei))
        assertNull(AzuDateTaken.parse("not a date at all", "+08:00", taipei))
    }
}
