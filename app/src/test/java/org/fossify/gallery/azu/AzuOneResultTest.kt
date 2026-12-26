package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * azu27 第七輪（Codex 第 28 項）：批次縮小「等一張的結果」。
 * 原本每張一個 CountDownLatch、await() 沒有結束條件：回呼裡丟例外就數不到；結果一直不來（要先問授權，畫面卻已經關掉）
 * 就永遠等下去，那條背景執行緒和整批都卡住。這裡用真的執行緒照情境跑。
 */
class AzuOneResultTest {
    private fun later(ms: Long, block: () -> Unit) = Thread {
        Thread.sleep(ms)
        block()
    }.apply {
        isDaemon = true
        start()
    }

    @Test
    fun waitsForTheResult_andDeliversItBeforeAwaitReturns() {
        val got = ArrayList<Boolean>()
        val one = AzuOneResult<Boolean>(onResult = { got.add(it) })
        val started = System.currentTimeMillis()
        later(200) { one.finish(true) }
        assertTrue(one.await(gone = { false }, stepMs = 20))
        assertTrue("結果來之前不能先回來", System.currentTimeMillis() - started >= 150)
        assertEquals("回來的時候結果已經收進去了（下一張才不會跟這一張撞在一起）", listOf(true), got)
    }

    @Test
    fun resultThatCameBeforeWeStartedWaiting_isNotMissed() {
        val got = ArrayList<Boolean>()
        val one = AzuOneResult<Boolean>(onResult = { got.add(it) })
        one.finish(false)
        assertTrue(one.await(gone = { true }, stepMs = 20))
        assertEquals(listOf(false), got)
    }

    @Test
    fun callbackThatThrows_stillCountsAsFinished() {
        // 原本：回呼丟例外 → countDown 沒跑到 → 永遠等下去
        val one = AzuOneResult<Boolean>(onResult = { throw IllegalStateException("收結果的時候出錯") })
        later(50) { one.finish(true) }
        var asked = 0
        assertTrue(one.await(gone = { asked++ > 100 }, stepMs = 20))
        assertTrue("不是等到放棄才回來的", asked < 50)
    }

    @Test
    fun onlyTheFirstResultCounts() {
        val got = ArrayList<Int>()
        val late = ArrayList<Int>()
        val one = AzuOneResult<Int>(onResult = { got.add(it) }, onLate = { late.add(it) })
        one.finish(1)
        one.finish(2)
        assertTrue(one.await(gone = { false }, stepMs = 20))
        one.finish(3)
        assertEquals(listOf(1), got)
        assertTrue(late.isEmpty())
    }

    @Test
    fun screenGoneWithNoResult_givesUp_andALateResultIsHandledSeparately() {
        // 畫面關掉了、結果還沒來：不等了（呼叫的人整批停，不會這一張還在背景寫、下一張又開始）。
        // 之後才到的結果不能丟（那一張可能真的寫成了，要補掃描），也不能再去動已經收掉的批次清單
        val got = ArrayList<Boolean>()
        val late = ArrayList<Boolean>()
        val one = AzuOneResult<Boolean>(onResult = { got.add(it) }, onLate = { late.add(it) })
        var asked = 0
        assertFalse(one.await(gone = { ++asked >= 3 }, stepMs = 20))
        assertEquals("每隔一小段問一次畫面還在不在", 3, asked)
        one.finish(true)
        one.finish(true)
        assertTrue("放棄之後才到的不算這一批的結果", got.isEmpty())
        assertEquals("晚到的只收一次", listOf(true), late)
    }

    @Test
    fun goneCheckThatThrows_isTreatedAsStillThere() {
        val got = ArrayList<Boolean>()
        val one = AzuOneResult<Boolean>(onResult = { got.add(it) })
        later(150) { one.finish(true) }
        assertTrue(one.await(gone = { throw IllegalStateException("畫面查不到") }, stepMs = 20))
        assertEquals(listOf(true), got)
    }

    @Test
    fun resultArrivingJustAsWeGiveUp_isDeliveredExactlyOnce() {
        // 剛好在「不等了」的那一刻來：不是算這一批的（await 回傳 true），就是算晚到的（回傳 false），兩邊加起來剛好一次
        repeat(400) { i ->
            val normal = AtomicInteger()
            val late = AtomicInteger()
            val one = AzuOneResult<Int>(onResult = { normal.incrementAndGet() }, onLate = { late.incrementAndGet() })
            val go = CountDownLatch(1)
            val finisher = Thread {
                go.await()
                if (i % 3 == 0) Thread.sleep(1) else if (i % 3 == 1) Thread.yield()
                one.finish(i)
            }.apply {
                isDaemon = true
                start()
            }
            go.countDown()
            val waited = one.await(gone = { true }, stepMs = 1)
            finisher.join(TimeUnit.SECONDS.toMillis(10))
            assertFalse("第 $i 次", finisher.isAlive)
            assertEquals("第 $i 次：剛好一次", 1, normal.get() + late.get())
            assertEquals("第 $i 次：回傳值跟結果算在哪一邊要一致", waited, normal.get() == 1)
        }
    }

    // ---------------------------------------------------------------- 批次縮小有沒有照這個用（畫面的程式，讀原始碼確認）

    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    @Test
    fun batchResize_stopsWhenTheScreenIsGone_orPermissionIsDenied() {
        // 註解先去掉（說明裡會提到原本的寫法）
        val code = File(root, "dialogs/ResizeMultipleImagesDialog.kt").readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")
        val loop = code.substringAfter("for (i in imagePaths.indices) {").substringBefore("val failureCount = ")
        assertTrue(loop.length > 500)
        assertFalse("不能再用沒有結束條件的等法", loop.contains("CountDownLatch") || loop.contains(".await()"))
        assertTrue(loop.contains("val one = org.fossify.gallery.azu.AzuOneResult<Boolean>("))
        // 每一張的結果、例外都交給它（例外也算一個結果）
        assertTrue(loop.contains("resizeImage(path, path, size, quiet = true, stamp = stamp) { one.finish(it) }"))
        assertEquals(2, Regex("one\\.finish\\(false\\)").findAll(loop).count())
        // 畫面關掉了還沒結果：整批停，不開始下一張
        assertTrue(loop.contains("if (!one.await(gone = { isDestroyed || isFinishing })) break"))
        // 使用者拒絕授權：後面每一張都會再問一次，整批停
        assertTrue(loop.contains("if (stamp.direct?.why == org.fossify.gallery.azu.AzuSafeWrite.Why.DENIED) break"))
        assertTrue(loop.indexOf("one.await(") in 0 until loop.indexOf("Why.DENIED) break"))
        // 晚到的成功結果自己補掃描（不去動已經收掉的批次清單）
        assertTrue(loop.contains("onLate = { ok -> if (ok) rescanPathsAndUpdateLastModified(arrayListOf(path), mapOf(path to stamp)) {} },"))
    }
}
