package org.fossify.gallery.azu

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * azu27 第七輪（Codex 第 28 項）：批次裡「等一張的結果」。
 * 原本每張一個 CountDownLatch、await() 沒有結束條件：回呼裡丟例外就數不到，結果一直不來（畫面已經關掉）也永遠等下去。
 * - [finish]：結果來了。只算第一次（重複來的不理）；[onResult] 丟例外也照樣算完成。
 * - [await]：等到完成回傳 true。等的期間每隔 [stepMs] 問一次 [gone]（畫面關掉了嗎），成立就不等了、回傳 false：
 *   呼叫的人整批停、不開始下一張（不會這一張還在背景寫、下一張又開始）。
 * - 放棄之後才到的結果改叫 [onLate]（補做掃描這類收尾），不會漏掉、也不會再去動已經收掉的批次清單。
 */
class AzuOneResult<T>(private val onResult: (T) -> Unit, private val onLate: (T) -> Unit = {}) {
    private val latch = CountDownLatch(1)

    // 0 等待中、1 結果來了、2 不等了（之後才到的算晚到）、3 晚到的結果也收過了
    private var state = 0

    fun finish(value: T) {
        val late = synchronized(this) {
            when (state) {
                0 -> {
                    state = 1
                    false
                }

                2 -> {
                    state = 3
                    true
                }

                else -> return
            }
        }
        try {
            if (late) onLate(value) else onResult(value)
        } catch (_: Throwable) {
        } finally {
            latch.countDown()
        }
    }

    fun await(gone: () -> Boolean, stepMs: Long = 500L): Boolean {
        while (true) {
            if (latch.await(stepMs, TimeUnit.MILLISECONDS)) return true
            val stop = try {
                gone()
            } catch (_: Throwable) {
                false
            }
            if (!stop) continue
            val abandoned = synchronized(this) {
                if (state == 0) {
                    state = 2
                    true
                } else {
                    false
                }
            }
            if (abandoned) return false
            // 剛好在這時候來了：等它收完
            latch.await()
            return true
        }
    }
}
