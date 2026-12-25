package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** azu27 審查（Claude 第 4 項）：選取編號 → 位置用對照表查，結果要跟原本的 indexOfFirst 一樣 */
class AzuPositionIndexTest {
    private fun index() = AzuPositionIndex<String?> { it }

    @Test
    fun sameAsIndexOfFirst() {
        val list = arrayListOf<String?>("a", null, "b", "c")
        val index = index()
        listOf("a", "b", "c", "x").forEach { assertEquals(it, list.indexOf(it), index.positionOf(list, it)) }
    }

    @Test
    fun followsInPlaceChanges() {
        val list = arrayListOf<String?>("a", "b", "c", "d")
        val index = index()
        assertEquals(2, index.positionOf(list, "c"))
        // 原地搬動、長度不變（資料夾釘選：removeAt + add）
        list.add(0, list.removeAt(2))
        assertEquals(0, index.positionOf(list, "c"))
        assertEquals(1, index.positionOf(list, "a"))
        assertEquals(2, index.positionOf(list, "b"))
        // 原地刪掉（多選刪除：removeAll）
        list.removeAll(listOf("a"))
        assertEquals(2, index.positionOf(list, "d"))
        assertEquals(-1, index.positionOf(list, "a"))
        // 原地換內容、長度不變，出現新的路徑也找得到，換掉的找不到
        list[1] = "e"
        assertEquals(1, index.positionOf(list, "e"))
        assertEquals(-1, index.positionOf(list, "b"))
        // 整個清單換掉
        val other = arrayListOf<String?>("z", "c")
        assertEquals(1, index.positionOf(other, "c"))
        assertEquals(-1, index.positionOf(other, "d"))
        // 再回到舊清單也對
        assertEquals(0, index.positionOf(list, "c"))
    }

    @Test
    fun invalidateDropsTheOldList() {
        // azu27 第五輪（Codex 第 26 項）：清單換掉時放掉舊清單（大相簿切換後不再拿著上一份）
        val list = arrayListOf<String?>("a", "b")
        val index = index()
        assertEquals(1, index.positionOf(list, "b"))
        assertTrue(index.holds(list))
        index.invalidate()
        assertFalse(index.holds(list))
        assertEquals(1, index.positionOf(list, "b"))
    }

    @Test
    fun lookupsFromTwoThreadsStayCorrect() {
        // azu27 第五輪（Claude 第 9 項）：背景執行緒取選取項目的同時，畫面執行緒用另一份清單查：不能丟例外、結果要對
        val a = (1..2000).map<Int, String?> { "/a/$it.jpg" }
        val b = (1..2000).map<Int, String?> { "/b/$it.jpg" }
        val index = index()
        val wrong = AtomicInteger()
        val threads = listOf(a, b).map { list ->
            Thread {
                try {
                    repeat(300) { i ->
                        val at = (i * 7) % 2000
                        if (index.positionOf(list, list[at]!!) != at) wrong.incrementAndGet()
                    }
                } catch (e: Exception) {
                    wrong.incrementAndGet()
                }
            }.apply { start() }
        }
        threads.forEach { it.join(30_000) }
        assertEquals(0, wrong.get())
    }

    @Test
    fun largeListsAreFast() {
        // 接近真實的量：2 萬張全選（原本的查法要比 2 億次）
        val list = (1..20_000).map<Int, String?> { "/storage/emulated/0/DCIM/Camera/IMG_$it.jpg" }
        val index = index()
        val t = System.nanoTime()
        for (i in 1..20_000) assertEquals(i - 1, index.positionOf(list, "/storage/emulated/0/DCIM/Camera/IMG_$i.jpg"))
        val ms = (System.nanoTime() - t) / 1_000_000
        println("2 萬張查位置：$ms ms")
        assertTrue("太慢：$ms ms", ms < 2_000)
    }
}
