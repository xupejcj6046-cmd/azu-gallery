package org.fossify.gallery.azu

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 批次改名時暫停「媒體庫有變動」的監聽（azu23 模擬器實測：5000 張改到一千多張時，通知塞爆，App 被系統結束）。
 * 兩批同時改（例如兩個畫面）要兩批都做完才恢復；多呼叫一次 end 不會變成負的。
 */
class AzuRenamePauseTest {
    @After
    fun reset() {
        repeat(5) { AzuRenamePause.end() }
    }

    @Test
    fun pausedWhileRenaming() {
        assertFalse(AzuRenamePause.active)
        AzuRenamePause.begin()
        assertTrue(AzuRenamePause.active)
        AzuRenamePause.end()
        assertFalse(AzuRenamePause.active)
    }

    @Test
    fun twoBatchesNeedBothDone() {
        AzuRenamePause.begin()
        AzuRenamePause.begin()
        AzuRenamePause.end()
        assertTrue(AzuRenamePause.active)
        AzuRenamePause.end()
        assertFalse(AzuRenamePause.active)
    }

    @Test
    fun extraEndDoesNotGoNegative() {
        AzuRenamePause.end()
        AzuRenamePause.begin()
        assertTrue(AzuRenamePause.active)
    }

    @Test
    fun pauseExpiresIfBatchStopsReporting() {
        // 某一步的回呼一直沒回來（例如記憶卡的授權畫面被按返回）：不能讓監聽永遠停著
        var now = 1_000_000L
        AzuRenamePause.clock = { now }
        try {
            AzuRenamePause.begin()
            now += 30_000
            AzuRenamePause.beat()
            now += 50_000
            assertTrue("還在報進度就繼續暫停", AzuRenamePause.active)
            now += 20_000
            assertFalse("超過一分鐘沒進度就恢復監聽", AzuRenamePause.active)
        } finally {
            AzuRenamePause.clock = { System.currentTimeMillis() }
        }
    }
}
