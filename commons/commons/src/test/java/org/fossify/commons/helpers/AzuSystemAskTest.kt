package org.fossify.commons.helpers

import org.fossify.commons.helpers.AzuSystemAsk.Answer
import org.fossify.commons.helpers.AzuSystemAsk.Kind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * azu27 第六輪（原則 1；Codex 第 1、3、14 項，Claude 必修 1）：系統確認排隊的行為測試。
 * 用假的「畫面」（任意物件）和假的系統回呼模擬兩個確認框疊在一起、回呼晚到、畫面被關掉、結果丟了。
 * 取代上一輪 AzuBatchDoneTest.replacedCallbackIsToldItDidNotHappen（它把「被換掉＝沒發生」鎖成正確行為，那正是必修 1 的起因）。
 *
 * azu27 第七輪（原則 2）：結果改成只認編號（原本認「哪個畫面＋哪一種」）。第六輪的 12 個情境全部留著，
 * 回報結果的寫法從 answer(畫面, 種類, 結果) 換成 answer(編號, 結果)／result(畫面, 編號, 結果)，斷言只有更嚴沒有變鬆：
 * - 「種類對不上就不算」→ 現在連「同一種、但不是那一個要求」也不算（見 lateResultOfTheFirstDelete…）；
 * - 「畫面重建後才送到的結果對不上」→ 另外核對它沒有被交給正在進行的另一個要求。
 * 後半是這一輪新加的：晚到的結果、讓位、逾時、編號。
 */
class AzuSystemAskTest {
    /** 假的系統：記下哪些要求打開了確認框（start 被叫、而且送出了） */
    private class FakeSystem {
        val shown = ArrayList<String>()
        val answers = HashMap<String, Answer>()
        val asks = HashMap<String, AzuSystemAsk.Ask>()

        fun submit(owner: Any, name: String, kind: Kind = Kind.DELETE, send: Boolean = true): AzuSystemAsk.Ask =
            AzuSystemAsk.submit(owner, kind, { ask ->
                shown.add(name)
                if (send) AzuSystemAsk.markSent(ask)
            }) { answers[name] = it }.also { asks[name] = it }

        fun id(name: String): Int = asks.getValue(name).id
    }

    /** 假的時鐘 */
    private class FakeClock(var now: Long = 1_000_000L) {
        fun install() {
            AzuSystemAsk.clock = { now }
        }
    }

    private val activityA = Any()
    private val activityB = Any()

    @Before
    fun setUp() = AzuSystemAsk.resetForTest()

    @After
    fun tearDown() = AzuSystemAsk.resetForTest()

    // ───────────────────────── 第六輪的情境（寫法換成編號） ─────────────────────────

    @Test
    fun twoAsksStack_onlyTheFirstIsShownUntilItHasAnAnswer() {
        val sys = FakeSystem()
        sys.submit(activityA, "刪除照片B")
        sys.submit(activityA, "刪除大影片")
        assertEquals("同一時間只有一個確認框", listOf("刪除照片B"), sys.shown)
        assertTrue("還沒有人拿到結果", sys.answers.isEmpty())

        assertTrue(AzuSystemAsk.answer(sys.id("刪除照片B"), Answer.YES))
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

        // 還在排隊的授權要求，它的編號收到結果不算（它根本還沒送出）；更不會變成刪除的結果
        assertFalse(AzuSystemAsk.answer(sys.id("資料夾授權"), Answer.YES))
        assertFalse(AzuSystemAsk.result(activityA, sys.id("資料夾授權"), Answer.YES))
        assertTrue(sys.answers.isEmpty())

        // 使用者這時候才按「允許」
        AzuSystemAsk.answer(sys.id("刪除照片B"), Answer.YES)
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

        // 畫面重建後系統才把結果送到（新的畫面是另一個物件）：對不上，不會再叫一次 A1 的回呼，
        // 也不會交給現在正開著確認框的 B1
        val rebuilt = Any()
        assertFalse(AzuSystemAsk.result(rebuilt, sys.id("刪除A1"), Answer.YES))
        assertEquals(Answer.UNKNOWN, sys.answers["刪除A1"])
        assertNull("B1 的確認框還開著，不能拿到別人的結果", sys.answers["刪除B1"])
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
        assertTrue(AzuSystemAsk.result(activityA, sys.id("刪除A1"), Answer.NO)) // 使用者按取消
        AzuSystemAsk.ownerResumed(activityA)
        assertEquals(Answer.NO, sys.answers["刪除A1"])
        assertTrue(AzuSystemAsk.isIdle())
    }

    @Test
    fun resumeWithoutEverBeingCovered_keepsWaiting() {
        val sys = FakeSystem()
        val ask = sys.submit(activityA, "選資料夾", Kind.SAF)
        // 還沒被蓋住（系統畫面還沒跳出來）就回到前面：繼續等，不當成丟了
        AzuSystemAsk.ownerResumed(activityA)
        assertTrue(sys.answers.isEmpty())
        // 選錯資料夾重開選擇畫面：同一個要求（同一個編號）繼續等
        assertTrue(AzuSystemAsk.sending(ask))
        AzuSystemAsk.ownerResumed(activityA)
        assertTrue(sys.answers.isEmpty())
        AzuSystemAsk.answer(ask.id, Answer.YES)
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

    // ───────────────────────── 第七輪：結果只認編號 ─────────────────────────

    /**
     * Codex 第 2 項（P0）：上一個刪除的結果晚到，下一個刪除已經開始。
     * 同一個畫面連續兩次刪除：第一次被判成結果丟了（UNKNOWN），第二次的確認框開著時，第一次的結果才送到。
     * 原本只比「哪個畫面＋刪除」，第二次會收到第一次的結果、在自己的確認框還開著時就結算。
     */
    @Test
    fun lateResultOfTheFirstDelete_neverReachesTheSecondDelete() {
        val sys = FakeSystem()
        val late = ArrayList<Pair<Int, Answer>>()
        AzuSystemAsk.onLate = { id, answer -> late.add(id to answer) }

        sys.submit(activityA, "第一次刪除")
        AzuSystemAsk.ownerPaused(activityA)
        AzuSystemAsk.ownerResumed(activityA) // 畫面回來了卻沒結果：第一次當成結果不明
        assertEquals(Answer.UNKNOWN, sys.answers["第一次刪除"])

        sys.submit(activityA, "第二次刪除")
        AzuSystemAsk.ownerPaused(activityA) // 第二次的確認框開著
        assertEquals(listOf("第一次刪除", "第二次刪除"), sys.shown)
        assertNotEquals("兩次刪除的編號不一樣", sys.id("第一次刪除"), sys.id("第二次刪除"))

        // 第一次的結果這時候才送到（同一個畫面、同一種）
        assertFalse(AzuSystemAsk.result(activityA, sys.id("第一次刪除"), Answer.YES))
        assertNull("第二次的確認框還開著，不能被結算", sys.answers["第二次刪除"])
        assertEquals("第一次的回呼不會再叫一次", Answer.UNKNOWN, sys.answers["第一次刪除"])
        assertEquals("晚到的結果照編號通知記著那個請求的人", listOf(sys.id("第一次刪除") to Answer.YES), late)

        // 第二次自己的結果
        assertTrue(AzuSystemAsk.result(activityA, sys.id("第二次刪除"), Answer.NO))
        assertEquals(Answer.NO, sys.answers["第二次刪除"])
        assertEquals("自己的結果不算晚到", 1, late.size)
    }

    @Test
    fun resultWithAnIdNobodyIsWaitingOn_callsNoCallback() {
        val sys = FakeSystem()
        val late = ArrayList<Int>()
        AzuSystemAsk.onLate = { id, _ -> late.add(id) }
        sys.submit(activityA, "刪除")
        val other = sys.id("刪除") + 7
        assertFalse(AzuSystemAsk.answer(other, Answer.YES))
        assertFalse(AzuSystemAsk.result(activityA, other, Answer.YES))
        assertTrue(sys.answers.isEmpty())
        assertEquals(listOf(other), late)
    }

    @Test
    fun resultDeliveredToAnotherScreen_isNotItsAnswer() {
        // 編號對，但收到結果的畫面不是送出的那個（不該發生；發生了也不能當成結果）
        val sys = FakeSystem()
        sys.submit(activityA, "刪除")
        assertFalse(AzuSystemAsk.result(activityB, sys.id("刪除"), Answer.YES))
        assertTrue(sys.answers.isEmpty())
        assertTrue(AzuSystemAsk.result(activityA, sys.id("刪除"), Answer.YES))
        assertEquals(Answer.YES, sys.answers["刪除"])
    }

    @Test
    fun aBrokenLateListener_doesNotBreakTheQueue() {
        val sys = FakeSystem()
        AzuSystemAsk.onLate = { _, _ -> throw IllegalStateException("記事的人出錯") }
        sys.submit(activityA, "刪除")
        assertFalse(AzuSystemAsk.result(activityA, 999, Answer.YES))
        assertTrue(AzuSystemAsk.result(activityA, sys.id("刪除"), Answer.YES))
        assertEquals(Answer.YES, sys.answers["刪除"])
    }

    @Test
    fun requestCodesCarryTheId_andStayClearOfTheFixedOnes() {
        for (id in listOf(1, 2, 300, AzuAskCode.MAX_ID)) {
            for (screen in AzuAskCode.Screen.values()) {
                val code = AzuAskCode.make(id, screen)
                assertTrue("請求碼只能用低 16 位元", code in 0x1000..0xFFFF)
                assertTrue(AzuAskCode.isOurs(code))
                assertEquals(id, AzuAskCode.idOf(code))
                assertEquals(screen, AzuAskCode.screenOf(code))
            }
        }
        // App 其他固定的請求碼（選桌布、匯出設定、解鎖…）都在 0x1000 以下，不會被當成排隊的要求
        for (fixed in listOf(1, 2, 3, 100, 300, 304, 1000, 1004, 1005, 1006, 1012, 0x0FFF)) assertFalse(AzuAskCode.isOurs(fixed))
        assertFalse(AzuAskCode.isOurs(0x1000)) // 編號 0 不用
        assertFalse(AzuAskCode.isOurs(0x10000))
        assertFalse(AzuAskCode.isOurs(-1))
    }

    @Test
    fun liveAsksNeverShareAnId_andReservedIdsAreSkipped() {
        // 編號來源故意一直給重複的、還有被別人記著的
        val feed = listOf(5, 5, 5, 6, 7, 7, 8, 9).iterator()
        AzuSystemAsk.numbers = { feed.next() }
        AzuSystemAsk.reserved = { it == 6 } // 回收桶的處理中紀錄還掛著 6 號請求
        val a = AzuSystemAsk.submit(activityA, Kind.DELETE, { AzuSystemAsk.markSent(it) }) {}
        val b = AzuSystemAsk.submit(activityA, Kind.DELETE, { AzuSystemAsk.markSent(it) }) {}
        val c = AzuSystemAsk.submit(activityA, Kind.DELETE, { AzuSystemAsk.markSent(it) }) {}
        assertEquals(5, a.id)
        assertEquals("5 還在用、6 被記著：跳過", 7, b.id)
        assertEquals(8, c.id)
    }

    // ───────────────────────── 第七輪：不在前面的畫面不卡別人 ─────────────────────────

    /**
     * Claude 建議 3、Codex 第 18 項：隊伍第一個屬於退到背景的畫面。原本它佔著位置等自己回到前面，
     * 在前面的畫面也送不出要求。現在它讓位，回到前面時從頭再輪。
     */
    @Test
    fun backgroundScreenGivesWay_theForegroundOneGoesFirst() {
        val starts = ArrayList<String>()
        var aInFront = false
        val answers = HashMap<String, Answer>()
        val a = AzuSystemAsk.submit(activityA, Kind.DELETE, { ask ->
            starts.add("A")
            if (!aInFront) AzuSystemAsk.giveWay(ask) else AzuSystemAsk.markSent(ask)
        }) { answers["A"] = it }
        val b = AzuSystemAsk.submit(activityB, Kind.DELETE, { ask ->
            starts.add("B")
            AzuSystemAsk.markSent(ask)
        }) { answers["B"] = it }
        assertEquals("A 不在前面：讓位，B 先走", listOf("A", "B"), starts)
        assertTrue("讓位不是結束", answers.isEmpty())
        assertFalse(a.isFinished)

        AzuSystemAsk.ownerPaused(activityB) // B 的確認框開著
        assertTrue(AzuSystemAsk.result(activityB, b.id, Answer.YES))
        AzuSystemAsk.ownerResumed(activityB)
        assertEquals("A 的畫面還沒回來：不會被叫起來", listOf("A", "B"), starts)

        aInFront = true
        AzuSystemAsk.ownerResumed(activityA)
        assertEquals("A 回到前面：從頭再輪一次", listOf("A", "B", "A"), starts)
        assertTrue(AzuSystemAsk.result(activityA, a.id, Answer.YES))
        assertEquals(Answer.YES, answers["A"])
        assertTrue(AzuSystemAsk.isIdle())
    }

    /**
     * Codex 第 4 項、Claude 建議 4（P0：比對完切到背景，再回前景，不送出舊的刪除清單）：
     * 送出前的核對做完，畫面卻不在前面了 → 讓位；回來時整個要求從頭再來，核對重做，送出的是新的核對結果。
     */
    @Test
    fun verifiedThenSwitchedAway_isVerifiedAgainBeforeSending() {
        var destinationStillThere = true
        var inFront = false
        val sentLists = ArrayList<List<String>>()
        var checks = 0
        val answers = ArrayList<Answer>()
        val ask = AzuSystemAsk.submit(activityA, Kind.DELETE, { ask ->
            // 送出前一刻的核對：目的檔還在的才送
            checks++
            val list = if (destinationStillThere) listOf("照片1", "照片2") else listOf("照片1")
            if (!inFront) {
                AzuSystemAsk.giveWay(ask) // 核對完發現畫面被切走：這份清單不留
            } else if (AzuSystemAsk.sending(ask)) {
                sentLists.add(list)
            }
        }) { answers.add(it) }
        assertEquals(1, checks)
        assertTrue("切走的期間什麼都沒送出", sentLists.isEmpty())

        destinationStillThere = false // 半小時後，照片2 的目的檔被別的 App 刪了
        inFront = true
        AzuSystemAsk.ownerResumed(activityA)
        assertEquals("回來時重新核對", 2, checks)
        assertEquals("送出的是重新核對的清單，不是半小時前的", listOf(listOf("照片1")), sentLists)
        assertTrue(AzuSystemAsk.result(activityA, ask.id, Answer.YES))
        assertEquals(listOf(Answer.YES), answers)
    }

    @Test
    fun dialogOpenOnOneScreen_doesNotBlockAnotherScreenInFront() {
        val sys = FakeSystem()
        sys.submit(activityA, "A 的刪除")
        AzuSystemAsk.ownerPaused(activityA) // A 的確認框開著（A 被蓋住）
        sys.submit(activityB, "B 的刪除") // 另一個視窗的 B 在前面
        assertEquals("B 不用等 A 的確認框", listOf("A 的刪除", "B 的刪除"), sys.shown)
        // 同一個畫面的下一個還是要等
        sys.submit(activityA, "A 的第二個")
        assertEquals(listOf("A 的刪除", "B 的刪除"), sys.shown)

        // 兩邊的結果各回各的
        assertTrue(AzuSystemAsk.result(activityB, sys.id("B 的刪除"), Answer.NO))
        assertEquals(Answer.NO, sys.answers["B 的刪除"])
        assertNull(sys.answers["A 的刪除"])
        assertTrue(AzuSystemAsk.result(activityA, sys.id("A 的刪除"), Answer.YES))
        assertEquals(Answer.YES, sys.answers["A 的刪除"])
        assertEquals("A 還沒回到前面，它的下一個先不送", listOf("A 的刪除", "B 的刪除"), sys.shown)
        AzuSystemAsk.ownerResumed(activityA)
        assertEquals(listOf("A 的刪除", "B 的刪除", "A 的第二個"), sys.shown)
    }

    @Test
    fun screenClosedWhileItGaveWay_isNo() {
        val answers = ArrayList<Answer>()
        AzuSystemAsk.submit(activityA, Kind.DELETE, { AzuSystemAsk.giveWay(it) }) { answers.add(it) }
        assertTrue(answers.isEmpty())
        AzuSystemAsk.ownerGone(activityA)
        assertEquals("從來沒送出：確定沒做", listOf(Answer.NO), answers)
        assertTrue(AzuSystemAsk.isIdle())
    }

    @Test
    fun aSentAskCannotGiveWay() {
        val sys = FakeSystem()
        val ask = sys.submit(activityA, "刪除")
        AzuSystemAsk.giveWay(ask) // 系統畫面已經開了，不能假裝沒送
        assertEquals(listOf("刪除"), sys.shown)
        assertTrue(AzuSystemAsk.result(activityA, ask.id, Answer.YES))
        assertEquals(Answer.YES, sys.answers["刪除"])
    }

    // ───────────────────────── 第七輪：等太久當成結果不明 ─────────────────────────

    /**
     * Codex 第 18 項：進行中的要求卡住（開始了卻一直不送出也不結束），原本整條隊伍永遠不動。
     * 現在排在後面的等 2 分鐘就當成結果不明；卡住的那個 10 分鐘沒動靜也結束，而且之後它再想送出也送不出去。
     */
    @Test
    fun stuckAsk_theWaitingOnesBecomeUnknown_thenTheStuckOneToo_andNothingIsSentLate() {
        val clock = FakeClock().also { it.install() }
        val answers = HashMap<String, Answer>()
        val stuck = AzuSystemAsk.submit(activityA, Kind.DELETE, { /* 送出前的核對卡住了 */ }) { answers["卡住的"] = it }
        val sys = FakeSystem()
        sys.submit(activityA, "排在後面的")

        clock.now += AzuSystemAsk.QUEUE_TIMEOUT_MS - 1
        AzuSystemAsk.tick()
        assertTrue("還沒到時間", answers.isEmpty() && sys.answers.isEmpty())

        clock.now += 1
        AzuSystemAsk.tick()
        assertEquals("等太久：結果不明（兩份都留），不是「沒刪」", Answer.UNKNOWN, sys.answers["排在後面的"])
        assertTrue("排在後面的從來沒打開系統畫面", sys.shown.isEmpty())
        assertNull(answers["卡住的"])

        // 之後才排進來的也一樣等得到結果
        sys.submit(activityA, "更後面的")
        clock.now += AzuSystemAsk.QUEUE_TIMEOUT_MS
        AzuSystemAsk.tick()
        assertEquals(Answer.UNKNOWN, sys.answers["更後面的"])

        // 卡住的那個：10 分鐘沒動靜就結束，隊伍繼續往下走
        clock.now = 1_000_000L + AzuSystemAsk.STUCK_TIMEOUT_MS
        AzuSystemAsk.tick()
        assertEquals(Answer.UNKNOWN, answers["卡住的"])
        sys.submit(activityA, "隊伍恢復之後的")
        assertEquals(listOf("隊伍恢復之後的"), sys.shown)

        // 卡住的核對這時候才做完，想送出：不行
        assertFalse("已經當成結果不明的要求不能再打開系統畫面", AzuSystemAsk.sending(stuck))
    }

    @Test
    fun aWorkingAskIsNotStuck_andThoseBehindItKeepWaiting() {
        val clock = FakeClock().also { it.install() }
        val answers = HashMap<String, Answer>()
        val working = AzuSystemAsk.submit(activityA, Kind.DELETE, { /* 在背景算大影片的雜湊 */ }) { answers["算雜湊的"] = it }
        val sys = FakeSystem()
        sys.submit(activityA, "排在後面的")
        // 每分鐘回報一次還在做事，做了 30 分鐘
        repeat(30) {
            clock.now += 60_000L
            AzuSystemAsk.beat()
            AzuSystemAsk.tick()
        }
        assertTrue("還在做事：誰都不算逾時", answers.isEmpty() && sys.answers.isEmpty())
        assertTrue(AzuSystemAsk.sending(working))
        assertTrue(AzuSystemAsk.result(activityA, working.id, Answer.YES))
        assertEquals(listOf("排在後面的"), sys.shown)
    }

    /**
     * 畫面不在前面的要求不算等太久（Codex 第 4 項的修法要的是「回到前面再核對」）：使用者切出去半小時，
     * 回來時確認框照樣出現；回來之後才開始算時間。
     */
    @Test
    fun askOfABackgroundScreen_doesNotTimeOut_theClockStartsWhenItComesBack() {
        val clock = FakeClock().also { it.install() }
        var inFront = false
        val answers = ArrayList<Answer>()
        var starts = 0
        AzuSystemAsk.submit(activityA, Kind.DELETE, { ask ->
            starts++
            if (!inFront) AzuSystemAsk.giveWay(ask)
        }) { answers.add(it) }
        clock.now += 30 * 60_000L
        AzuSystemAsk.tick()
        assertTrue("切出去的期間不算逾時", answers.isEmpty())

        inFront = true
        AzuSystemAsk.ownerResumed(activityA)
        assertEquals(2, starts)
        clock.now += AzuSystemAsk.STUCK_TIMEOUT_MS - 1
        AzuSystemAsk.tick()
        assertTrue("回來之後才開始算", answers.isEmpty())
    }

    @Test
    fun sentButTheSystemScreenNeverShowedUp_isUnknown() {
        val clock = FakeClock().also { it.install() }
        val sys = FakeSystem()
        sys.submit(activityA, "刪除A1")
        sys.submit(activityA, "刪除A2")
        clock.now += AzuSystemAsk.SENT_UNCOVERED_TIMEOUT_MS - 1
        AzuSystemAsk.tick()
        assertTrue(sys.answers.isEmpty())
        clock.now += 1
        AzuSystemAsk.tick()
        assertEquals("送出了卻沒被蓋住過：系統畫面沒跳出來，結果不明", Answer.UNKNOWN, sys.answers["刪除A1"])
        assertEquals("隊伍繼續往下走", listOf("刪除A1", "刪除A2"), sys.shown)
    }

    @Test
    fun systemScreenOpen_neverTimesOut() {
        val clock = FakeClock().also { it.install() }
        val sys = FakeSystem()
        sys.submit(activityA, "刪除A1")
        sys.submit(activityA, "刪除A2")
        AzuSystemAsk.ownerPaused(activityA) // 確認框開著，使用者去泡咖啡
        clock.now += 3 * 60 * 60_000L
        AzuSystemAsk.tick()
        assertTrue("確認框還開著：不能自己當成結果不明，後面同一個畫面的也還在等", sys.answers.isEmpty())
        assertTrue(AzuSystemAsk.result(activityA, sys.id("刪除A1"), Answer.YES))
        AzuSystemAsk.ownerResumed(activityA)
        assertEquals(Answer.YES, sys.answers["刪除A1"])
        assertEquals(listOf("刪除A1", "刪除A2"), sys.shown)
        assertNull(sys.answers["刪除A2"])
    }

    @Test
    fun timeoutChecksAreScheduled_forTheNearestDeadline() {
        val clock = FakeClock().also { it.install() }
        val scheduled = ArrayList<Pair<Long, () -> Unit>>()
        AzuSystemAsk.later = { delay, run -> scheduled.add(clock.now + delay to run) }
        val sys = FakeSystem()
        sys.submit(activityA, "刪除A1") // 送出了（沒被蓋住）：20 秒的期限
        assertTrue("有排逾時檢查", scheduled.isNotEmpty())
        val first = scheduled.minOf { it.first }
        assertTrue(first > clock.now + AzuSystemAsk.SENT_UNCOVERED_TIMEOUT_MS - 1 && first <= clock.now + AzuSystemAsk.SENT_UNCOVERED_TIMEOUT_MS + 1_000L)

        // 照排好的時間跑：到期的那一次會把它結束
        clock.now = first
        ArrayList(scheduled).forEach { (at, run) -> if (at <= clock.now) run() }
        assertEquals(Answer.UNKNOWN, sys.answers["刪除A1"])
        assertTrue(AzuSystemAsk.isIdle())
    }

    // ───────────────────────── 只有說明、沒有系統結果的要求（Android/data；第七輪 Claude 小問題 8） ─────────────────────────

    /**
     * 假的說明框，接法照 azuShowAndroidSAFDialog（見下面 androidDataNotice_isWiredLikeTheFakeOne 釘住的原始碼）：
     * 按「打開系統的檔案管理」而且打開了 → 記成已送出；說明框關掉時，沒有打開檔案管理的才算沒拿到授權。
     */
    private class FakeNotice(val ask: AzuSystemAsk.Ask) {
        var opened = false

        fun pressOpenFileManager(launched: Boolean = true) {
            if (launched && AzuSystemAsk.sending(ask)) opened = true
        }

        fun dismissed() {
            if (!opened) AzuSystemAsk.finish(ask, Answer.NO)
        }
    }

    @Test
    fun noticeStillOpen_theNextAskWaitsUntilItIsClosed() {
        val sys = FakeSystem()
        val notice = FakeNotice(sys.submit(activityA, "Android/data 說明", Kind.SAF, send = false))
        sys.submit(activityA, "刪除A1")
        // 原本說明框一顯示就結束這個要求：後面的刪除確認框馬上疊在說明框上
        assertEquals("說明框還開著，後面的不能開始", listOf("Android/data 說明"), sys.shown)
        assertTrue(sys.answers.isEmpty())
        notice.dismissed() // 確定、取消、返回鍵、點外面
        assertEquals("只有說明：算沒拿到授權", Answer.NO, sys.answers["Android/data 說明"])
        assertEquals(listOf("Android/data 說明", "刪除A1"), sys.shown)
        notice.dismissed() // 關掉的通知再來一次：不會再結束一次，也不會把正在進行的下一個要求弄掉
        assertEquals(Answer.NO, sys.answers["Android/data 說明"])
        assertNull(sys.answers["刪除A1"])
        assertTrue(AzuSystemAsk.activeForTest() === sys.asks["刪除A1"])
    }

    @Test
    fun noticeOpensTheSystemFileManager_theNextAskWaitsUntilTheUserIsBack() {
        val sys = FakeSystem()
        val notice = FakeNotice(sys.submit(activityA, "Android/data 說明", Kind.SAF, send = false))
        sys.submit(activityA, "刪除A1")
        notice.pressOpenFileManager()
        notice.dismissed() // 說明框跟著關掉：不能在這裡結束——檔案管理正要蓋上來，下一個確認框會跟它疊在一起
        assertTrue(sys.answers.isEmpty())
        assertEquals(listOf("Android/data 說明"), sys.shown)
        AzuSystemAsk.ownerPaused(activityA) // 系統的檔案管理蓋上來
        assertEquals(listOf("Android/data 說明"), sys.shown)
        AzuSystemAsk.ownerResumed(activityA) // 使用者回來了
        assertEquals("沒有系統結果會回來：結果不明（呼叫端一樣當成沒拿到授權）", Answer.UNKNOWN, sys.answers["Android/data 說明"])
        assertEquals("回來了才輪下一個", listOf("Android/data 說明", "刪除A1"), sys.shown)
    }

    @Test
    fun noticeCannotOpenTheFileManager_endsWhenTheNoticeCloses() {
        val sys = FakeSystem()
        val notice = FakeNotice(sys.submit(activityA, "Android/data 說明", Kind.SAF, send = false))
        sys.submit(activityA, "刪除A1")
        notice.pressOpenFileManager(launched = false) // 沒有可以開的檔案管理
        assertFalse("沒打開就不能記成已送出（不然要等到逾時才輪下一個）", notice.ask.wasSent)
        notice.dismissed()
        assertEquals(Answer.NO, sys.answers["Android/data 說明"])
        assertEquals(listOf("Android/data 說明", "刪除A1"), sys.shown)
    }

    @Test
    fun noticeLeftOpenTooLong_isUnknown_andPressingItLaterChangesNothing() {
        val clock = FakeClock().also { it.install() }
        val sys = FakeSystem()
        val notice = FakeNotice(sys.submit(activityA, "Android/data 說明", Kind.SAF, send = false))
        sys.submit(activityA, "刪除A1")
        clock.now += AzuSystemAsk.STUCK_TIMEOUT_MS
        AzuSystemAsk.tick()
        assertEquals(Answer.UNKNOWN, sys.answers["Android/data 說明"])
        // 排在後面的那個等的時間早就超過排隊上限，同一次檢查一起當成結果不明（不會在說明框還開著時送出去）
        assertEquals(Answer.UNKNOWN, sys.answers["刪除A1"])
        assertEquals(listOf("Android/data 說明"), sys.shown)
        // 之後使用者才按：這個要求已經結束，記不成已送出；關掉也不會再叫一次回呼
        notice.pressOpenFileManager()
        assertFalse(notice.opened)
        notice.dismissed()
        assertEquals(Answer.UNKNOWN, sys.answers["Android/data 說明"])
        assertTrue(AzuSystemAsk.isIdle())
    }

    @Test
    fun noticeScreenClosed_isNo_andTheLateDismissChangesNothing() {
        val sys = FakeSystem()
        val notice = FakeNotice(sys.submit(activityA, "Android/data 說明", Kind.SAF, send = false))
        AzuSystemAsk.ownerGone(activityA) // 畫面關掉，說明框跟著被關
        assertEquals("還沒送出任何系統畫面：確定沒做", Answer.NO, sys.answers["Android/data 說明"])
        notice.dismissed()
        assertEquals(Answer.NO, sys.answers["Android/data 說明"])
        assertTrue(AzuSystemAsk.isIdle())
    }

    private fun code(rel: String): String =
        listOf(File("src/main/kotlin/$rel"), File("commons/src/main/kotlin/$rel"), File("commons/commons/src/main/kotlin/$rel"))
            .first { it.isFile }.readText().replace("\r\n", "\n")

    @Test
    fun androidDataNotice_isWiredLikeTheFakeOne() {
        // 排隊的地方：把這個要求交給說明框，不能顯示完馬上結束
        val base = code("org/fossify/commons/activities/BaseSimpleActivity.kt")
        val handle = base.substringAfter("fun handleAndroidSAFDialog(").substringBefore("\n    fun ")
        assertTrue(handle.contains("if (azuNeedsAndroidSAFDialog(path)) azuShowAndroidSAFDialog(path, ask, openInSystemAppAllowed) else azuEnd(ask, true)"))
        assertFalse("顯示完就結束的寫法不能再出現", handle.contains("azuEnd(ask, false)"))

        val act = code("org/fossify/commons/extensions/Activity.kt")
        val notice = act.substringAfter("internal fun BaseSimpleActivity.azuShowAndroidSAFDialog(path: String, ask: org.fossify.commons.helpers.AzuSystemAsk.Ask,")
            .substringBefore("\nfun BaseSimpleActivity.launchSystemFileManager(")
        // 關掉時：沒有打開檔案管理的才算沒拿到授權；兩種說明框都接
        assertTrue(notice.contains("val closed = { if (!opened) azuPickerFailed(ask) }"))
        assertEquals(2, Regex("""\.onDismiss\(closed\)""").findAll(notice).count())
        // 真的打開了、這個要求還在進行中，才記成已送出
        assertTrue(notice.contains("if (launchSystemFileManager(uri) && org.fossify.commons.helpers.AzuSystemAsk.sending(ask)) opened = true"))
        assertEquals(1, Regex("""opened = true""").findAll(notice).count())
        // 這個函式自己不直接結束要求（只在關掉時）
        assertFalse(notice.contains("AzuSystemAsk.finish("))
        assertEquals(1, Regex("""azuPickerFailed\(ask\)""").findAll(notice).count())
        assertTrue(act.contains("fun BaseSimpleActivity.launchSystemFileManager(uri: Uri): Boolean {"))

        // 兩個對話框的「關掉時」：沒開成就馬上叫，開成了掛在對話框關閉上（按鈕、返回鍵、點外面都會到）
        for (rel in listOf("org/fossify/commons/dialogs/ConfirmationDialog.kt", "org/fossify/commons/dialogs/ConfirmationAdvancedDialog.kt")) {
            val hook = code(rel).substringAfter("fun onDismiss(block: () -> Unit) {").substringBefore("\n    }")
            assertTrue(rel, hook.contains("val shown = dialog"))
            assertTrue(rel, hook.contains("if (shown == null) block() else shown.setOnDismissListener { block() }"))
        }
    }
}
