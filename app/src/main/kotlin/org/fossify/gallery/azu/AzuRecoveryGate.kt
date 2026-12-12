package org.fossify.gallery.azu

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 開 App 時的改名修復（AzuRenameJournal）是先把檔案改回來／改完，再更新資料庫的路徑。
 * 中間這段時間，資料庫裡還是暫時檔名，但那個檔已經不在了；這時候跑「檔案不見就刪紀錄、刪最愛」的清理，
 * 最愛就會被刪掉（模擬器實測：互換 5000 張改到一半被砍，重開後 330 張都改回來了，最愛卻不見）。
 * 所以清理要先等修復做完。
 */
object AzuRecoveryGate {
    class Gate {
        private val latch = CountDownLatch(1)

        @Volatile
        private var failed = false

        fun open() = latch.countDown()

        /** 修復中途出錯：有些檔可能已經搬了、資料庫還沒跟上，這次執行都不清（下次開 App 再修、再清） */
        fun fail() {
            failed = true
            latch.countDown()
        }

        /** 等修復做完；最多等 [timeoutMs]（修復卡住也不會讓清理永遠不跑）。回傳是不是真的做完了 */
        fun await(timeoutMs: Long = 120_000): Boolean = try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS) && !failed
        } catch (e: InterruptedException) {
            false
        }

        /**
         * 修復做完才跑 [block]；等不到（修復太久或卡住）這次就不跑，回傳 false。
         * azu23 崩潰測試 3：修復 3354 筆的資料庫超過 20 秒，清理等到逾時照樣跑，把還沒搬到新路徑的最愛刪了。
         */
        fun runWhenDone(timeoutMs: Long = 120_000, block: () -> Unit): Boolean {
            if (!await(timeoutMs)) return false
            block()
            return true
        }
    }

    val renameRecovery = Gate()
}
