package org.fossify.commons.helpers

import org.fossify.commons.helpers.AzuSystemAsk.Answer
import org.fossify.commons.helpers.AzuSystemAsk.Kind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * azu27 第六輪（原則 1；Codex 第 1、3、14 項，Claude 必修 1）：系統確認排隊的行為測試。
 * 用假的「畫面」（任意物件）和假的系統回呼模擬兩個確認框疊在一起、回呼晚到、畫面被關掉、結果丟了。
 * 取代上一輪 AzuBatchDoneTest.replacedCallbackIsToldItDidNotHappen（它把「被換掉＝沒發生」鎖成正確行為，那正是必修 1 的起因）。
 */
class AzuSystemAskTest {
    /** 假的系統：記下哪些要求打開了確認框（start 被叫、而且送出了） */
    private class FakeSystem {
        val shown = ArrayList<String>()
        val answers = HashMap<String, Answer>()
        val asks = HashMap<String, AzuSystemAsk.Ask>()

        fun submit(owner: Any, name: String, kind: Kind = Kind.DELETE, send: Boolean = true): AzuSystemAsk.Ask =
            AzuSystemAsk.submit(owner, kind, { ask ->
                asks[name] = ask
                shown.add(name)
                if (send) AzuSystemAsk.markSent(ask)
            }) { answers[name] = it }
    }

    private val activityA = Any()
    private val activityB = Any()

    @Before
    fun setUp() = AzuSystemAsk.resetForTest()

    @After
    fun tearDown() = AzuSystemAsk.resetForTest()

    @Test
    fun twoAsksStack_onlyTheFirstIsShownUntilItHasAnAnswer() {
        val sys = FakeSystem()
        sys.submit(activityA, "刪除照片B")
        sys.submit(activityA, "刪除大影片")
        assertEquals("同一時間只有一個確認框", listOf("刪除照片B"), sys.shown)
        assertTrue("還沒有人拿到結果", sys.answers.isEmpty())

        assertTrue(AzuSystemAsk.answer(activityA, setOf(Kind.DELETE), Answer.YES))
        assertEquals(Answer.YES, sys.answers["刪除照片B"])
        assertEquals("前一個有結果了才送下一個", listOf("刪除照片B", "刪除大影片"), sys.shown)
        assertNull(sys.answers["刪除大影片"])
    }

    /**
     * 必修 1 的情境：B 的確認框還開著，另一個操作送出新的要求。原本 B 會被通知「沒刪」→ 回收桶那份被撤回刪掉，
     * 使用者之後按允許，原檔也沒了。現在新的要求只能排隊，B 一直等到真正的結果。
     */
    @Test
    fun newRequestWhileDeleteDialogOpen_neverTellsTheWaitingOneItFailed() {
        val sys = FakeSystem()
        sys.submit(activityA, "刪除照片B")
        sys.submit(activityA, "資料夾授權", Kind.SAF_SDK30)
        sys.submit(activityB, "另一個畫面的刪除")
        assertTrue("B 沒有被提早結算", sys.answers.isEmpty())
        assertEquals(listOf("刪除照片B"), sys.shown)

        // 授權的結果不能被當成刪除的結果（種類對不上就不算）
        assertFalse(AzuSystemAsk.answer(activityA, setOf(Kind.SAF_SDK30), Answer.YES))
        assertTrue(sys.answers.isEmpty())

        // 使用者這時候才按「允許」
        AzuSystemAsk.answer(activityA, setOf(Kind.DELETE), Answer.YES)
        assertEquals(Answer.YES, sys.answers["刪除照片B"])
        assertEquals(listOf("刪除照片B", "資料夾授權"), sys.shown)
    }

    @Test
    fun ownerDestroyedWhileDialogSent_isUnknownNotNo_andItsQueuedAsksAreCancelled() {
        val sys = FakeSystem()
        sys.submit(activityA, "刪除A1")
        sys.submit(activityA, "刪除A2")
        sys.submit(activityB, "刪除B1")
        AzuSystemAsk.ownerGone(activityA)
        assertEquals("已經送出、收不到結果：不知道刪了沒", Answer.UNKNOWN, sys.answers["刪除A1"])
        assertEquals("還沒送出就取消：確定沒做", Answer.NO, sys.answers["刪除A2"])
        assertEquals("別的畫面的接著送", listOf("刪除A1", "刪除B1"), sys.shown)

        // 畫面重建後系統才把結果送到（新的畫面是另一個物件）：對不上，不會再叫一次 A1 的回呼
        assertFalse(AzuSystemAsk.answer(Any(), setOf(Kind.DELETE), Answer.YES))
        assertEquals(Answer.UNKNOWN, sys.answers["刪除A1"])
    }

    @Test
    fun ownerDestroyedBeforeSending_isNo() {
        val sys = FakeSystem()
        sys.submit(activityA, "授權說明框", Kind.SAF, send = false)
        AzuSystemAsk.ownerGone(activityA)
        assertEquals("說明框還沒打開系統畫面：確定沒授權", Answer.NO, sys.answers["授權說明框"])
    }

    @Test
    fun screenCameBackWithoutAResult_isUnknown_soTheQueueDoesNotHang() {
        val sys = FakeSystem()
        sys.submit(activityA, "刪除A1")
        sys.submit(activityA, "刪除A2")
        AzuSystemAsk.ownerPaused(activityA) // 系統確認框蓋上來
        AzuSystemAsk.ownerResumed(activityA) // 畫面回來了，卻沒有收到結果（結果一定在回來之前送到）
        assertEquals(Answer.UNKNOWN, sys.answers["刪除A1"])
        assertEquals(listOf("刪除A1", "刪除A2"), sys.shown)
    }

    @Test
    fun resultArrivesBeforeResume_isTheRealAnswer() {
        val sys = FakeSystem()
        sys.submit(activityA, "刪除A1")
        AzuSystemAsk.ownerPaused(activityA)
        AzuSystemAsk.answer(activityA, setOf(Kind.DELETE), Answer.NO) // 使用者按取消
        AzuSystemAsk.ownerResumed(activityA)
        assertEquals(Answer.NO, sys.answers["刪除A1"])
        assertTrue(AzuSystemAsk.isIdle())
    }

    @Test
    fun resumeWithoutEverBeingCovered_keepsWaiting() {
        val sys = FakeSystem()
        sys.submit(activityA, "選資料夾", Kind.SAF)
        // 還沒被蓋住（系統畫面還沒跳出來）就回到前面：繼續等，不當成丟了
        AzuSystemAsk.ownerResumed(activityA)
        assertTrue(sys.answers.isEmpty())
        // 選錯資料夾重開選擇畫面：同一個要求繼續等
        assertTrue(AzuSystemAsk.sending(activityA, setOf(Kind.SAF)))
        AzuSystemAsk.ownerResumed(activityA)
        assertTrue(sys.answers.isEmpty())
        AzuSystemAsk.answer(activityA, setOf(Kind.SAF), Answer.YES)
        assertEquals(Answer.YES, sys.answers["選資料夾"])
    }

    @Test
    fun startThatThrows_isNo_andTheNextOneRuns() {
        val answers = ArrayList<Answer>()
        AzuSystemAsk.submit(activityA, Kind.DELETE, { throw IllegalStateException("確認框跳不出來") }) { answers.add(it) }
        val sys = FakeSystem()
        sys.submit(activityA, "下一個")
        assertEquals(listOf(Answer.NO), answers)
        assertEquals(listOf("下一個"), sys.shown)
    }

    @Test
    fun finishTwice_countsOnce() {
        val answers = ArrayList<Answer>()
        AzuSystemAsk.submit(activityA, Kind.SAF, { ask ->
            AzuSystemAsk.finish(ask, Answer.YES)
            AzuSystemAsk.finish(ask, Answer.NO)
        }) { answers.add(it) }
        assertEquals(listOf(Answer.YES), answers)
        assertTrue(AzuSystemAsk.isIdle())
    }

    @Test
    fun callbackMaySubmitAnotherAsk() {
        val sys = FakeSystem()
        AzuSystemAsk.submit(activityA, Kind.SAF, { ask -> AzuSystemAsk.finish(ask, Answer.YES) }) {
            sys.submit(activityA, "授權後接著刪")
        }
        assertEquals(listOf("授權後接著刪"), sys.shown)
    }

    @Test
    fun manyThreadsSubmitting_onlyOneActiveAtATime() {
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        val done = AtomicInteger()
        val n = 200
        val pool = Executors.newFixedThreadPool(8)
        val go = CountDownLatch(1)
        repeat(n) {
            pool.execute {
                go.await()
                AzuSystemAsk.submit(activityA, Kind.DELETE, { ask ->
                    val now = active.incrementAndGet()
                    maxActive.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                    active.decrementAndGet()
                    AzuSystemAsk.finish(ask, Answer.YES)
                }) { done.incrementAndGet() }
            }
        }
        go.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS))
        assertEquals(n, done.get())
        assertEquals("同一時間最多一個", 1, maxActive.get())
        assertTrue(AzuSystemAsk.isIdle())
    }

    @Test
    fun startFailsBeforeOrAfterSending() {
        // 還沒送出就出錯：確定沒做（NO）；確認框已經送出去之後才出錯：結果不明（UNKNOWN，不能當成沒刪），隊伍照樣往下走
        val answers = HashMap<String, Answer>()
        AzuSystemAsk.submit(activityA, Kind.DELETE, { throw IllegalStateException("還沒送出") }) { answers["前"] = it }
        AzuSystemAsk.submit(activityA, Kind.DELETE, { ask ->
            AzuSystemAsk.markSent(ask)
            throw IllegalStateException("送出之後")
        }) { answers["後"] = it }
        assertEquals(Answer.NO, answers["前"])
        assertEquals(Answer.UNKNOWN, answers["後"])
        assertTrue(AzuSystemAsk.isIdle())
    }
}
