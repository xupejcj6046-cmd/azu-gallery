package org.fossify.commons.helpers

import android.content.Context

/**
 * azu27 第七輪（原則 2）：系統確認的編號（[AzuSystemAsk.Ask.id]）用存進設定檔的流水號。
 * App 被砍掉再開，新的要求不會馬上拿到跟上一次一樣的編號——上一次送出的系統畫面如果還開著，它晚到的結果
 * 就不會被當成新要求的結果；回收桶的處理中紀錄也用這個編號認「是哪一個系統請求」。
 * 編號在 1～[AzuAskCode.MAX_ID] 之間循環。
 */
object AzuAskNumbers {
    private const val PREFS = "azu_ask_numbers"
    private const val KEY = "last"

    /** 上次行程最後幾個編號可能還沒寫進設定檔：開 App 時跳過一段 */
    private const val GAP = 16

    @Volatile
    private var installed = false
    private var last = 0

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            last = wrap(prefs.getInt(KEY, 0) + GAP)
            prefs.edit().putInt(KEY, last).apply()
            AzuSystemAsk.numbers = {
                synchronized(this) {
                    last = wrap(last + 1)
                    prefs.edit().putInt(KEY, last).apply()
                    last
                }
            }
            installed = true
        }
    }

    /** 收進 1～[AzuAskCode.MAX_ID] */
    fun wrap(n: Int): Int = Math.floorMod(n - 1, AzuAskCode.MAX_ID) + 1
}
