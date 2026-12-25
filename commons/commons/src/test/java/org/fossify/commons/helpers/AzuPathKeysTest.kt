package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun keysCanBeLookedUpAndReleased() {
        // azu27 審查（Claude 第 4 項、Codex 第 24 項）
        val keys = AzuPathKeys()
        val a = keys.keyOf("/sdcard/a.jpg")
        val b = keys.keyOf("/sdcard/b.jpg")
        val c = keys.keyOf("/sdcard/c.jpg")
        assertEquals("/sdcard/b.jpg", keys.pathOf(b))
        assertNull(keys.pathOf(999))
        assertEquals(3, keys.sizeForTest()) // 反查不發新號
        // 清單換成只剩 a；c 還被選著
        keys.retain(listOf("/sdcard/a.jpg"), setOf(c))
        assertEquals("/sdcard/a.jpg", keys.pathOf(a))
        assertNull(keys.pathOf(b))
        assertEquals("/sdcard/c.jpg", keys.pathOf(c))
        assertEquals(a, keys.keyOf("/sdcard/a.jpg"))
        assertEquals(c, keys.keyOf("/sdcard/c.jpg"))
        // 收回的號不會再發給別的路徑
        val d = keys.keyOf("/sdcard/d.jpg")
        assertTrue(d != a && d != b && d != c)
        // b 回來了拿新號
        val b2 = keys.keyOf("/sdcard/b.jpg")
        assertTrue(b2 != b && b2 != d && b2 != a && b2 != c)
    }

    @Test
    fun longSessionsDoNotGrowForever() {
        val keys = AzuPathKeys()
        val seen = HashSet<Int>()
        repeat(50) { round ->
            val list = (1..1000).map { "/sdcard/DCIM/r${round}_$it.jpg" }
            list.forEach { assertTrue(seen.add(keys.keyOf(it))) } // 5 萬個路徑也全部不同號
            keys.retain(list, emptySet())
        }
        assertEquals(1000, keys.sizeForTest())
    }
}
