package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** azu27 審查第 13 項：多選的選取編號不能用 hashCode（會撞號，背景重新整理後選取轉到別的資料夾、刪錯） */
class AzuPathKeysTest {
    @Test
    fun collidingHashCodesGetDifferentKeys() {
        // "Aa" 跟 "BB" 的 hashCode 一樣（2112），完整路徑也撞
        assertEquals("Aa".hashCode(), "BB".hashCode())
        assertEquals("/sdcard/Aa".hashCode(), "/sdcard/BB".hashCode())
        val keys = AzuPathKeys()
        val a = keys.keyOf("/sdcard/Aa")
        val b = keys.keyOf("/sdcard/BB")
        assertNotEquals(a, b)
        // 重新整理後同一個路徑還是同一個號（選取保得住），不會變成另一個的號
        assertEquals(a, keys.keyOf("/sdcard/Aa"))
        assertEquals(b, keys.keyOf("/sdcard/BB"))
    }

    @Test
    fun manyPathsAreAllDistinct() {
        val keys = AzuPathKeys()
        val paths = (1..5000).map { "/sdcard/DCIM/IMG_$it.jpg" } + listOf("/sdcard/Aa", "/sdcard/BB")
        assertEquals(paths.size, paths.map { keys.keyOf(it) }.toSet().size)
        // -1 是「沒選」的記號（MediaAdapter 用），編號不會是 -1 或 0
        assertEquals(true, paths.all { keys.keyOf(it) > 0 })
    }
}
