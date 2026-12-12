package org.fossify.gallery.azu

import java.util.concurrent.atomic.AtomicInteger

/**
 * 批次改名進行中：暫停「媒體庫有變動」的監聽（SimpleActivity 的 observer）。
 * 那個監聽每收到一則通知就查一次媒體庫、寫一次資料庫；批次改名每一步會產生好幾則通知，
 * azu23 模擬器實測 5000 張改到一千多張時通知塞爆，App 被系統結束。改名自己會把紀錄搬好，做完畫面也會重新整理。
 */
object AzuRenamePause {
    /** 超過這麼久沒有進度（某一步的回呼一直沒回來）就恢復監聽，不能永遠停著 */
    private const val STALL_MS = 60_000L
    private val count = AtomicInteger()

    @Volatile
    private var lastBeat = 0L

    /** 測試用 */
    @Volatile
    internal var clock: () -> Long = { System.currentTimeMillis() }

    val active: Boolean get() = count.get() > 0 && clock() - lastBeat < STALL_MS

    fun begin() {
        lastBeat = clock()
        count.incrementAndGet()
    }

    /** 每改好一步報一次進度 */
    fun beat() {
        lastBeat = clock()
    }

    fun end() {
        count.updateAndGet { if (it > 0) it - 1 else 0 }
    }
}
