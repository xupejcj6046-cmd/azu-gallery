package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * azu27 第五輪（Codex 第 12、18 項）：批次刪檔的結果每張只算一次、全部回來才結算；授權回呼被新的換掉時要回報。
 */
class AzuBatchDoneTest {
    @Test
    fun waitsForEveryItemEvenWhenTheLastOneAnswersFirst() {
        // 原本「最後一張」先回來就結算了，前面的還沒刪完
        val calls = ArrayList<List<String>>()
        val done = AzuBatchDone(listOf("a", "b", "c")) { calls.add(it) }
        done.report(2, "c", true)
        assertTrue("還有兩張沒回來", calls.isEmpty())
        done.report(0, "a", false)
        assertTrue(calls.isEmpty())
        done.report(1, "b", true)
        assertEquals(listOf(listOf("a")), calls)
    }

    @Test
    fun sameItemTwiceCountsOnce() {
        // 掃描逾時和掃描完成都回報（同一張回呼兩次）：不能把別張還沒回來的也算完
        val calls = ArrayList<List<String>>()
        val done = AzuBatchDone(listOf("a", "b")) { calls.add(it) }
        done.report(0, "a", true)
        done.report(0, "a", true)
        assertTrue("b 還沒回來", calls.isEmpty())
        done.report(1, "b", true)
        done.report(1, "b", false)
        assertEquals("只結算一次，第二次回報不算", listOf(emptyList<String>()), calls)
    }

    @Test
    fun successOnlyWhenEveryItemSucceeded() {
        // 原本有一張刪掉就回報成功
        var failed: List<String>? = null
        val done = AzuBatchDone(listOf("a", "b", "c")) { failed = it }
        done.report(0, "a", true)
        done.report(1, "b", false)
        done.report(2, "c", false)
        assertEquals(listOf("b", "c"), failed)
    }

    @Test
    fun emptyBatchFinishesRightAway() {
        var failed: List<String>? = null
        AzuBatchDone(emptyList<String>()) { failed = it }
        assertEquals(emptyList<String>(), failed)
    }

    @Test
    fun manyThreadsFinishExactlyOnce() {
        val n = 500
        val items = (0 until n).map { "f$it" }
        val finished = AtomicInteger()
        val failedCount = AtomicInteger(-1)
        val done = AzuBatchDone(items) { finished.incrementAndGet(); failedCount.set(it.size) }
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        items.forEachIndexed { i, item ->
            // 每張回報兩次（模擬重複回呼），偶數張失敗
            repeat(2) { pool.execute { start.await(); done.report(i, item, i % 2 == 1) } }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS))
        assertEquals(1, finished.get())
        assertEquals(n / 2, failedCount.get())
    }

    @Test
    fun replacedCallbackIsToldItDidNotHappen() {
        val got = ArrayList<Boolean>()
        val old: (Boolean) -> Unit = { got.add(it) }
        val new: (Boolean) -> Unit = { got.add(!it) }
        AzuCallbackSlot.abandon(null, new)
        assertTrue("沒有舊的就不叫", got.isEmpty())
        AzuCallbackSlot.abandon(old, old)
        assertTrue("同一個重新登記不算被換掉", got.isEmpty())
        AzuCallbackSlot.abandon(old, new)
        assertEquals("被換掉的回報一次「沒成」", listOf(false), got)
    }
}
