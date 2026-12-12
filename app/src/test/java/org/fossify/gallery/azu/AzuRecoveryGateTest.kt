package org.fossify.gallery.azu

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** 開 App 時改名修復（檔案先改回來、資料庫後跟上）做完之前，「檔案不見就刪紀錄、刪最愛」的清理要等 */
class AzuRecoveryGateTest {
    @Test
    fun cleanupWaitsUntilRecoveryIsDone() {
        val gate = AzuRecoveryGate.Gate()
        val cleaned = AtomicBoolean(false)
        val cleanup = Thread {
            gate.await(5_000)
            cleaned.set(true)
        }
        cleanup.start()
        Thread.sleep(200)
        assertFalse("修復還沒做完，清理不能先跑", cleaned.get())
        gate.open()
        cleanup.join(2_000)
        assertTrue(cleaned.get())
    }

    @Test
    fun neverWaitsForeverIfRecoveryHangs() {
        val gate = AzuRecoveryGate.Gate()
        val start = System.nanoTime()
        assertFalse(gate.await(100))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000)
    }

    @Test
    fun openGateDoesNotWait() {
        val gate = AzuRecoveryGate.Gate()
        gate.open()
        assertTrue(gate.await(0))
    }

    @Test
    fun cleanupSkippedIfRecoveryTooSlow() {
        // azu23 崩潰測試 3：修復 3354 筆的資料庫要超過 20 秒，清理等到逾時照樣跑，把還沒搬到新路徑的最愛刪了。
        // 等不到就這次不清（下次開 App 再清），不能照樣刪
        val gate = AzuRecoveryGate.Gate()
        val ran = AtomicBoolean(false)
        assertFalse(gate.runWhenDone(100) { ran.set(true) })
        assertFalse(ran.get())
        gate.open()
        assertTrue(gate.runWhenDone(100) { ran.set(true) })
        assertTrue(ran.get())
    }

    @Test
    fun recoveryFailedMeansNoCleanup() {
        // 修復中途出錯（Codex 審查）：有些檔已經搬了、資料庫還沒跟上，這次不能清
        val gate = AzuRecoveryGate.Gate()
        val ran = AtomicBoolean(false)
        gate.fail()
        assertFalse(gate.await(100))
        assertFalse(gate.runWhenDone(100) { ran.set(true) })
        assertFalse(ran.get())
    }
}
